package io.github.atengk.boot.mybatisplus.util;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.code.IResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.RetryUtil;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 乐观锁并发自旋重试模板门面
 * <p>
 * 依托 core 模块纯原生 {@link RetryUtil} 实现，针对 MyBatis-Plus 乐观锁（{@code @Version}）并发冲突（更新行数 = 0）
 * 提供自动重新加载最新版本、Equal Jitter 随机抖动退避与外层事务 MVCC 旧读陷阱检测；
 * 同时提供 {@link #executeInNewTransaction} 以在每轮自旋中显式开启独立 {@code PROPAGATION_REQUIRES_NEW} 事务刷新快照视图。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class OptimisticLockTemplate {

    private static final Logger log = LoggerFactory.getLogger(OptimisticLockTemplate.class);

    /**
     * 默认最大重试次数（包含首次执行，共 3 次）
     */
    public static final int DEFAULT_MAX_ATTEMPTS = 3;

    /**
     * 允许配置的最大重试尝试次数硬上限（防无限自旋压垮数据库）
     */
    public static final int MAX_ALLOWED_ATTEMPTS = 100;

    /**
     * 默认初始退避等待时长（50ms）
     */
    public static final Duration DEFAULT_INITIAL_DELAY = Duration.ofMillis(50);

    /**
     * 默认指数退避乘数（1.5 倍）
     */
    public static final double DEFAULT_MULTIPLIER = 1.5;

    private static volatile int defaultMaxAttempts = DEFAULT_MAX_ATTEMPTS;
    private static volatile Duration defaultInitialDelay = DEFAULT_INITIAL_DELAY;
    private static volatile boolean defaultJitter = true;
    private static volatile boolean failOnActiveTransaction = false;

    private OptimisticLockTemplate() {
    }

    /**
     * 从模块配置同步乐观锁重试默认策略（由自动装配调用）
     *
     * @param properties 乐观锁配置属性（可为 null，传 null 时重置为安全默认值）
     */
    public static void configure(MybatisPlusProperties.OptimisticLockerProperties properties) {
        if (properties == null) {
            reset();
            return;
        }
        int attempts = properties.getDefaultMaxAttempts();
        defaultMaxAttempts = Math.min(Math.max(1, attempts), MAX_ALLOWED_ATTEMPTS);
        Duration delay = properties.getDefaultInitialDelay();
        defaultInitialDelay = (delay != null && !delay.isNegative()) ? delay : DEFAULT_INITIAL_DELAY;
        defaultJitter = properties.isJitter();
        failOnActiveTransaction = properties.isFailOnActiveTransaction();
    }

    /**
     * 重置全局乐观锁重试默认配置为安全默认值（供容器销毁与单元测试清理）
     */
    public static void reset() {
        defaultMaxAttempts = DEFAULT_MAX_ATTEMPTS;
        defaultInitialDelay = DEFAULT_INITIAL_DELAY;
        defaultJitter = true;
        failOnActiveTransaction = false;
    }

    /**
     * 获取当前全局默认最大尝试次数
     *
     * @return 默认最大尝试次数
     */
    public static int getDefaultMaxAttempts() {
        return defaultMaxAttempts;
    }

    /**
     * 获取当前全局默认初始退避等待时长
     *
     * @return 默认初始退避时长
     */
    public static Duration getDefaultInitialDelay() {
        return defaultInitialDelay;
    }

    /**
     * 获取当前全局是否默认启用随机退避抖动
     *
     * @return true 表示启用 Equal Jitter
     */
    public static boolean isDefaultJitter() {
        return defaultJitter;
    }

    /**
     * 获取检测到活跃外层事务时是否快速失败阻断
     *
     * @return true 表示快速失败抛出 {@link IllegalStateException}；false 表示仅输出 WARN 告警
     */
    public static boolean isFailOnActiveTransaction() {
        return failOnActiveTransaction;
    }

    /**
     * 设置检测到活跃外层事务时是否快速失败阻断
     *
     * @param failOnActiveTransaction 是否快速失败
     */
    public static void setFailOnActiveTransaction(boolean failOnActiveTransaction) {
        OptimisticLockTemplate.failOnActiveTransaction = failOnActiveTransaction;
    }

    /**
     * 执行带乐观锁自旋重试的实体加载与更新操作（采用全局默认重试配置）
     *
     * @param loader  实体加载器（如 {@code () -> mapper.selectById(id)}）
     * @param updater 实体更新断言器（入参为 loader 获取的最新实体，成功返回 true，版本冲突返回 false）
     * @param <T>     实体类型
     * @return 更新成功后的实体对象
     * @throws OptimisticLockConflictException 当重试达到上限仍未成功时抛出
     */
    public static <T> T execute(Supplier<T> loader, Predicate<T> updater) {
        return execute(loader, updater, defaultMaxAttempts, defaultInitialDelay);
    }

    /**
     * 执行带乐观锁自旋重试的实体加载与更新操作（支持自定义重试次数与退避时长，默认启用 Equal Jitter 抖动防惊群）
     *
     * @param loader      实体加载器
     * @param updater     实体更新断言器
     * @param maxAttempts 最大尝试次数（必须在 {@code [1, 100]} 范围内）
     * @param delay       初始退避等待时长
     * @param <T>         实体类型
     * @return 更新成功后的实体对象
     * @throws OptimisticLockConflictException 当重试达到上限仍未成功时抛出
     */
    public static <T> T execute(Supplier<T> loader, Predicate<T> updater, int maxAttempts, Duration delay) {
        int safeAttempts = normalizeMaxAttempts(maxAttempts);
        Duration effectiveDelay = (delay != null && !delay.isNegative()) ? delay : defaultInitialDelay;
        RetryUtil.RetryConfig config = RetryUtil.RetryConfig.builder()
                .maxAttempts(safeAttempts)
                .delay(effectiveDelay)
                .multiplier(DEFAULT_MULTIPLIER)
                .jitter(defaultJitter)
                .retryPredicate(ex -> ex instanceof OptimisticLockConflictException)
                .build();
        return execute(loader, updater, config);
    }

    /**
     * 执行带乐观锁自旋重试的实体加载与更新操作（全功能定制 {@link RetryUtil.RetryConfig}）
     *
     * @param loader      实体加载器
     * @param updater     实体更新断言器
     * @param retryConfig 核心重试配置策略
     * @param <T>         实体类型
     * @return 更新成功后的实体对象
     * @throws OptimisticLockConflictException 当重试达到上限仍未成功时抛出
     */
    public static <T> T execute(Supplier<T> loader, Predicate<T> updater, RetryUtil.RetryConfig retryConfig) {
        Objects.requireNonNull(loader, "Entity loader supplier must not be null");
        Objects.requireNonNull(updater, "Entity updater predicate must not be null");
        Objects.requireNonNull(retryConfig, "RetryConfig must not be null");
        guardAgainstActiveOuterTransaction(retryConfig.maxAttempts());
        return doExecute(loader, updater, retryConfig);
    }

    /**
     * 在每次重试尝试内部独立开启 {@code PROPAGATION_REQUIRES_NEW} 事务执行加载与更新，
     * 即使外层调用栈处于活跃事务中，也能彻底避开 MySQL {@code REPEATABLE READ} 的 MVCC 快照旧读陷阱。
     *
     * @param transactionManager 平台事务管理器，不能为 null
     * @param loader             实体加载器，不能为 null
     * @param updater            实体更新断言器，不能为 null
     * @param <T>                实体类型
     * @return 更新成功后的实体对象
     */
    public static <T> T executeInNewTransaction(
            PlatformTransactionManager transactionManager,
            Supplier<T> loader,
            Predicate<T> updater) {
        return executeInNewTransaction(transactionManager, loader, updater, defaultMaxAttempts, defaultInitialDelay);
    }

    /**
     * 在每次重试尝试内部独立开启 {@code PROPAGATION_REQUIRES_NEW} 事务执行加载与更新（自定义重试次数与退避时长）
     *
     * @param transactionManager 平台事务管理器，不能为 null
     * @param loader             实体加载器，不能为 null
     * @param updater            实体更新断言器，不能为 null
     * @param maxAttempts        最大尝试次数（{@code [1, 100]}）
     * @param delay              初始退避等待时长
     * @param <T>                实体类型
     * @return 更新成功后的实体对象
     */
    public static <T> T executeInNewTransaction(
            PlatformTransactionManager transactionManager,
            Supplier<T> loader,
            Predicate<T> updater,
            int maxAttempts,
            Duration delay) {
        Objects.requireNonNull(transactionManager, "PlatformTransactionManager must not be null");
        Objects.requireNonNull(loader, "Entity loader supplier must not be null");
        Objects.requireNonNull(updater, "Entity updater predicate must not be null");

        int safeAttempts = normalizeMaxAttempts(maxAttempts);
        Duration effectiveDelay = (delay != null && !delay.isNegative()) ? delay : defaultInitialDelay;
        RetryUtil.RetryConfig config = RetryUtil.RetryConfig.builder()
                .maxAttempts(safeAttempts)
                .delay(effectiveDelay)
                .multiplier(DEFAULT_MULTIPLIER)
                .jitter(defaultJitter)
                .retryPredicate(ex -> ex instanceof OptimisticLockConflictException)
                .build();

        TransactionTemplate newTxTemplate = new TransactionTemplate(transactionManager);
        newTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        return doExecute(
                () -> newTxTemplate.execute(status -> {
                    T entity = loader.get();
                    if (entity == null) {
                        status.setRollbackOnly();
                        throw new IllegalArgumentException("OptimisticLock loader returned null entity");
                    }
                    boolean success = updater.test(entity);
                    if (!success) {
                        status.setRollbackOnly();
                        throw new OptimisticLockConflictException("Optimistic lock conflict detected: update affected 0 rows");
                    }
                    return entity;
                }),
                entity -> true,
                config
        );
    }

    private static <T> T doExecute(Supplier<T> loader, Predicate<T> updater, RetryUtil.RetryConfig retryConfig) {
        // 防御外层自定义 RetryConfig 误配置宽泛谓词导致对 IllegalArgumentException 等非冲突异常无效重试
        Predicate<Throwable> safePredicate = ex ->
                ex instanceof OptimisticLockConflictException && retryConfig.retryPredicate().test(ex);
        RetryUtil.RetryConfig guardedConfig = new RetryUtil.RetryConfig(
                Math.min(retryConfig.maxAttempts(), MAX_ALLOWED_ATTEMPTS),
                retryConfig.delay(),
                retryConfig.multiplier(),
                retryConfig.maxDelay(),
                safePredicate,
                retryConfig.jitter(),
                retryConfig.onRetry(),
                retryConfig.delayFunction()
        );

        try {
            return RetryUtil.execute(() -> {
                T entity = loader.get();
                if (entity == null) {
                    throw new IllegalArgumentException("OptimisticLock loader returned null entity");
                }
                boolean success = updater.test(entity);
                if (!success) {
                    throw new OptimisticLockConflictException("Optimistic lock conflict detected: update affected 0 rows");
                }
                return entity;
            }, guardedConfig);
        } catch (OptimisticLockConflictException ex) {
            throw ex;
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception ex) {
            throw new IllegalStateException("Optimistic lock execution failed: " + ex.getMessage(), ex);
        }
    }

    private static int normalizeMaxAttempts(int maxAttempts) {
        if (maxAttempts < 1) {
            return 1;
        }
        if (maxAttempts > MAX_ALLOWED_ATTEMPTS) {
            throw new IllegalArgumentException(
                    "OptimisticLock maxAttempts 超出安全上限 [1, " + MAX_ALLOWED_ATTEMPTS + "]，当前值: " + maxAttempts);
        }
        return maxAttempts;
    }

    /**
     * 检测外层活跃 Spring 事务并预警或快速失败，防止 MySQL REPEATABLE READ 下重试永远读取旧快照
     */
    private static void guardAgainstActiveOuterTransaction(int maxAttempts) {
        if (maxAttempts <= 1) {
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            String message = "检测到当前线程已处于活跃 Spring 事务中执行 OptimisticLockTemplate 自旋重试（maxAttempts="
                    + maxAttempts + "），在 MySQL REPEATABLE READ 隔离级别下重读可能命中旧 MVCC 快照导致持续版本冲突；"
                    + "建议移出外层 @Transactional 或改用 OptimisticLockTemplate.executeInNewTransaction(...)";
            if (failOnActiveTransaction) {
                throw new IllegalStateException(message);
            }
            log.warn(message);
        }
    }

    /**
     * 乐观锁版本并发冲突异常
     * 继承 {@link BusinessException}，默认状态码为 {@link CommonResultCode#CONFLICT}
     */
    public static class OptimisticLockConflictException extends BusinessException {

        public OptimisticLockConflictException(String message) {
            super(CommonResultCode.CONFLICT, message);
        }

        public OptimisticLockConflictException(String message, Throwable cause) {
            super(CommonResultCode.CONFLICT, message, cause);
        }

        public OptimisticLockConflictException(IResultCode resultCode, String message) {
            super(resultCode, message);
        }

        public OptimisticLockConflictException(IResultCode resultCode, String message, Throwable cause) {
            super(resultCode, message, cause);
        }
    }
}
