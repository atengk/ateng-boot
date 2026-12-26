package io.github.atengk.boot.redis.lock.template;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.lock.enums.LockMode;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import org.redisson.RedissonMultiLock;
import org.redisson.api.RFencedLock;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 生产级编程式分布式锁执行模板
 * <p>
 * 提供函数式闭包受管执行，统一收敛：
 * <ul>
 *     <li>六阶锁模式（REENTRANT / FAIR / READ / WRITE / FENCED / SPIN）；</li>
 *     <li>严格毫秒精度对齐的超时与租约换算（根治亚秒等待配置导致秒级租约单位误降级缺陷）；</li>
 *     <li>MultiLock 键上限护栏、字典序防死锁与子锁逆序独立隔离释放（彻底消除 RedissonMultiLock 单子锁过期引发的其余子锁泄漏）；</li>
 *     <li>单调时钟 {@link System#nanoTime()} 慢锁审计、完整 SDK 异常因果转译与可选低基数指标采集；</li>
 *     <li>对称锁状态运维查询（{@code isLocked} / {@code isHeldByCurrentThread} / {@code remainTimeToLive} / {@code forceUnlock}）。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DistributedLockTemplate {

    private static final Logger log = LoggerFactory.getLogger(DistributedLockTemplate.class);
    private static final String DEFAULT_TIMEOUT_MESSAGE = "系统繁忙，获取分布式锁超时，请稍后再试";

    private final RedissonClient redissonClient;
    private final RedisProperties redisProperties;
    private final RedisMetricsRecorder metricsRecorder;

    public DistributedLockTemplate(RedissonClient redissonClient, RedisProperties redisProperties) {
        this(redissonClient, redisProperties, RedisMetricsRecorder.NOOP);
    }

    public DistributedLockTemplate(RedissonClient redissonClient,
                                   RedisProperties redisProperties,
                                   RedisMetricsRecorder metricsRecorder) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "RedissonClient must not be null");
        this.redisProperties = Objects.requireNonNull(redisProperties, "RedisProperties must not be null");
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
    }

    // ==================== 1. 基础单键/多键加锁执行 ====================

    public <T, E extends Throwable> T execute(String key, LockSupplier<T, E> supplier) throws E {
        return execute(Collections.singletonList(key), LockMode.REENTRANT, -1L, -1L, null, null, supplier, null);
    }

    public <E extends Throwable> void execute(String key, LockAction<E> action) throws E {
        Objects.requireNonNull(action, "action must not be null");
        execute(Collections.singletonList(key), LockMode.REENTRANT, -1L, -1L, null, null, () -> {
            action.run();
            return null;
        }, null);
    }

    public <T, E extends Throwable> T execute(String key, LockSupplier<T, E> supplier, LockSupplier<T, E> fallback) throws E {
        return execute(Collections.singletonList(key), LockMode.REENTRANT, -1L, -1L, null, null, supplier, fallback);
    }

    public <E extends Throwable> void execute(String key, LockAction<E> action, LockAction<E> fallback) throws E {
        Objects.requireNonNull(action, "action must not be null");
        execute(Collections.singletonList(key), LockMode.REENTRANT, -1L, -1L, null, null, () -> {
            action.run();
            return null;
        }, fallback != null ? () -> {
            fallback.run();
            return null;
        } : null);
    }

    public <T, E extends Throwable> T execute(String key, LockMode mode, long waitTime, long leaseTime,
                                              TimeUnit timeUnit, LockSupplier<T, E> supplier) throws E {
        return execute(Collections.singletonList(key), mode, waitTime, leaseTime, timeUnit, null, supplier, null);
    }

    public <T, E extends Throwable> T execute(String key, LockMode mode, Duration waitTime, Duration leaseTime,
                                              LockSupplier<T, E> supplier) throws E {
        return execute(Collections.singletonList(key), mode, waitTime, leaseTime, supplier);
    }

    public <E extends Throwable> void execute(String key, LockMode mode, long waitTime, long leaseTime,
                                              TimeUnit timeUnit, LockAction<E> action) throws E {
        Objects.requireNonNull(action, "action must not be null");
        execute(Collections.singletonList(key), mode, waitTime, leaseTime, timeUnit, null, () -> {
            action.run();
            return null;
        }, null);
    }

    public <E extends Throwable> void execute(String key, LockMode mode, Duration waitTime, Duration leaseTime,
                                              LockAction<E> action) throws E {
        execute(Collections.singletonList(key), mode, waitTime, leaseTime, action);
    }

    public <T, E extends Throwable> T execute(List<String> keys, LockMode mode, long waitTime, long leaseTime,
                                              TimeUnit timeUnit, LockSupplier<T, E> supplier) throws E {
        return execute(keys, mode, waitTime, leaseTime, timeUnit, null, supplier, null);
    }

    public <T, E extends Throwable> T execute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                              LockSupplier<T, E> supplier) throws E {
        return execute(keys, mode, waitTime, leaseTime, supplier, null);
    }

    public <T, E extends Throwable> T execute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                              LockSupplier<T, E> supplier, LockSupplier<T, E> fallback) throws E {
        validateDurationArgs(waitTime, leaseTime);
        long waitMillis = waitTime.toMillis();
        long leaseMillis = leaseTime.isZero() ? -1L : leaseTime.toMillis();
        return execute(keys, null, mode, waitMillis, leaseMillis, TimeUnit.MILLISECONDS, null, supplier, fallback);
    }

    public <E extends Throwable> void execute(List<String> keys, LockMode mode, long waitTime, long leaseTime,
                                              TimeUnit timeUnit, LockAction<E> action) throws E {
        Objects.requireNonNull(action, "action must not be null");
        execute(keys, mode, waitTime, leaseTime, timeUnit, null, () -> {
            action.run();
            return null;
        }, null);
    }

    public <E extends Throwable> void execute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                              LockAction<E> action) throws E {
        Objects.requireNonNull(action, "action must not be null");
        execute(keys, mode, waitTime, leaseTime, () -> {
            action.run();
            return null;
        });
    }

    // ==================== 2. 试探加锁与栅栏锁执行 ====================

    public <E extends Throwable> boolean tryExecute(String key, LockAction<E> action) throws E {
        return tryExecute(Collections.singletonList(key), LockMode.REENTRANT, 0L, -1L, null, action);
    }

    public <E extends Throwable> boolean tryExecute(String key, long waitTime, TimeUnit timeUnit, LockAction<E> action) throws E {
        return tryExecute(Collections.singletonList(key), LockMode.REENTRANT, waitTime, -1L, timeUnit, action);
    }

    public <E extends Throwable> boolean tryExecute(String key, Duration waitTime, LockAction<E> action) throws E {
        validateWaitDuration(waitTime);
        return tryExecute(key, waitTime.toMillis(), TimeUnit.MILLISECONDS, action);
    }

    public <E extends Throwable> boolean tryExecute(List<String> keys, LockMode mode, long waitTime, long leaseTime,
                                                    TimeUnit timeUnit, LockAction<E> action) throws E {
        Objects.requireNonNull(action, "action must not be null");
        AtomicBoolean executed = new AtomicBoolean(false);
        execute(keys, mode, waitTime, leaseTime, timeUnit, null, () -> {
            action.run();
            executed.set(true);
            return null;
        }, () -> null);
        return executed.get();
    }

    public <E extends Throwable> boolean tryExecute(List<String> keys, LockMode mode, Duration waitTime, Duration leaseTime,
                                                    LockAction<E> action) throws E {
        validateDurationArgs(waitTime, leaseTime);
        long waitMillis = waitTime.toMillis();
        long leaseMillis = leaseTime.isZero() ? -1L : leaseTime.toMillis();
        return tryExecute(keys, mode, waitMillis, leaseMillis, TimeUnit.MILLISECONDS, action);
    }

    /**
     * 带返回值的争锁试探执行（默认 0 等待非阻塞）：成功返回 {@code Optional.ofNullable(result)}；争锁超时返回 {@code Optional.empty()}
     *
     * @param key      业务锁键
     * @param supplier 受保护业务闭包
     * @param <T>      返回值类型
     * @param <E>      异常类型
     * @return 成功获取锁时返回包含计算结果的 Optional；争锁超时返回空 Optional
     * @throws E 业务抛出的异常
     */
    public <T, E extends Throwable> Optional<T> tryExecute(String key, LockSupplier<T, E> supplier) throws E {
        return tryExecute(key, Duration.ZERO, supplier);
    }

    /**
     * 带返回值的争锁试探执行（自定义等待时长）：成功返回 {@code Optional.ofNullable(result)}；争锁超时返回 {@code Optional.empty()}
     *
     * @param key      业务锁键
     * @param waitTime 最大等待时长
     * @param supplier 受保护业务闭包
     * @param <T>      返回值类型
     * @param <E>      异常类型
     * @return 成功获取锁时返回包含计算结果的 Optional；争锁超时返回空 Optional
     * @throws E 业务抛出的异常
     */
    public <T, E extends Throwable> Optional<T> tryExecute(String key, Duration waitTime, LockSupplier<T, E> supplier) throws E {
        validateWaitDuration(waitTime);
        Objects.requireNonNull(supplier, "supplier must not be null");
        AtomicBoolean executed = new AtomicBoolean(false);
        T value = execute(Collections.singletonList(key), null, LockMode.REENTRANT,
                waitTime.toMillis(), -1L, TimeUnit.MILLISECONDS, null, () -> {
                    executed.set(true);
                    return supplier.get();
                }, () -> null);
        return executed.get() ? Optional.ofNullable(value) : Optional.empty();
    }

    /**
     * 栅栏锁受管执行（默认继承全局等待与看门狗续期策略）：向业务闭包注入全局单调递增 Fencing Token
     *
     * @param key      业务锁键
     * @param function 接收单调递增栅栏令牌的业务闭包
     * @param <T>      返回值类型
     * @param <E>      异常类型
     * @return 业务计算结果
     * @throws E 业务抛出的异常
     */
    public <T, E extends Throwable> T executeFenced(String key, FencedLockFunction<T, E> function) throws E {
        return executeFenced(key, null, -1L, -1L, null, null, function, null);
    }

    /**
     * 栅栏锁受管执行（自定义 Duration 等待/租约与降级闭包）
     *
     * @param key       业务锁键
     * @param waitTime  最大等待时长
     * @param leaseTime 持锁租约时长（Duration.ZERO 表示启用看门狗续期）
     * @param function  接收单调递增栅栏令牌的业务闭包
     * @param fallback  争锁超时降级闭包（可为 null）
     * @param <T>       返回值类型
     * @param <E>       异常类型
     * @return 业务计算结果或降级结果
     * @throws E 业务抛出的异常
     */
    public <T, E extends Throwable> T executeFenced(String key, Duration waitTime, Duration leaseTime,
                                                    FencedLockFunction<T, E> function,
                                                    LockSupplier<T, E> fallback) throws E {
        validateDurationArgs(waitTime, leaseTime);
        long leaseMillis = leaseTime.isZero() ? -1L : leaseTime.toMillis();
        return executeFenced(key, null, waitTime.toMillis(), leaseMillis, TimeUnit.MILLISECONDS, null, function, fallback);
    }

    /**
     * 全参数栅栏锁受管执行核心方法
     */
    public <T, E extends Throwable> T executeFenced(String key, String prefix, long waitTime, long leaseTime,
                                                    TimeUnit timeUnit, String message,
                                                    FencedLockFunction<T, E> function,
                                                    LockSupplier<T, E> fallback) throws E {
        Assert.hasText(key, "key must not be blank");
        Objects.requireNonNull(function, "function must not be null");

        ResolvedTiming timing = resolveTiming(waitTime, leaseTime, timeUnit);
        List<String> resolvedKeys = resolveKeys(Collections.singletonList(key), prefix);
        String resolvedKey = resolvedKeys.get(0);
        RFencedLock fencedLock = redissonClient.getFencedLock(resolvedKey);
        String modeTag = LockMode.FENCED.name().toLowerCase(Locale.ROOT);

        long acquireStartNanos = System.nanoTime();
        Long token;
        try {
            if (timing.leaseValue() > 0) {
                token = fencedLock.tryLockAndGetToken(timing.waitValue(), timing.leaseValue(), timing.unit());
            } else {
                token = fencedLock.tryLockAndGetToken(timing.waitValue(), timing.unit());
            }
        } catch (Exception e) {
            if (e.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                metricsRecorder.recordLock(modeTag, "error", false, null);
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "加锁线程已被中断", e);
            }
            metricsRecorder.recordLock(modeTag, "error", false, null);
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式栅栏锁底层异常: key=" + resolvedKey + ", error=" + e.getMessage(), e);
        }

        long acquireCostMs = elapsedMillis(acquireStartNanos);
        long slowThreshold = resolveSlowThresholdMs();
        boolean slowAcquire = slowThreshold > 0 && acquireCostMs >= slowThreshold;
        if (slowAcquire) {
            log.warn("[DistributedLock] 检测到慢分布式栅栏锁争锁: key={}, acquireCost={}ms, slowThreshold={}ms",
                    resolvedKey, acquireCostMs, slowThreshold);
        }

        if (token == null) {
            if (fallback != null) {
                metricsRecorder.recordLock(modeTag, "fallback", slowAcquire, null);
                return fallback.get();
            }
            metricsRecorder.recordLock(modeTag, "timeout", slowAcquire, null);
            String failMessage = StringUtils.hasText(message) ? message : DEFAULT_TIMEOUT_MESSAGE;
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, failMessage);
        }

        long holdStartNanos = System.nanoTime();
        try {
            return function.apply(token);
        } finally {
            safeUnlockAndAudit(fencedLock, Collections.singletonList(fencedLock), resolvedKeys,
                    LockMode.FENCED, holdStartNanos, slowAcquire);
        }
    }

    // ==================== 3. 核心全能加锁执行入口 ====================

    public <T, E extends Throwable> T execute(List<String> keys, LockMode mode, long waitTime, long leaseTime,
                                              TimeUnit timeUnit, String message,
                                              LockSupplier<T, E> supplier, LockSupplier<T, E> fallback) throws E {
        return execute(keys, null, mode, waitTime, leaseTime, timeUnit, message, supplier, fallback);
    }

    /**
     * 全能分布式锁受管执行核心方法（支持自定义键名前缀、六阶模式与隔离式安全释放）
     */
    public <T, E extends Throwable> T execute(List<String> keys, String prefix, LockMode mode,
                                              long waitTime, long leaseTime, TimeUnit timeUnit,
                                              String message,
                                              LockSupplier<T, E> supplier, LockSupplier<T, E> fallback) throws E {
        Objects.requireNonNull(keys, "keys must not be null");
        Objects.requireNonNull(supplier, "supplier must not be null");

        LockMode actualMode = mode != null ? mode : LockMode.REENTRANT;
        String modeTag = actualMode.name().toLowerCase(Locale.ROOT);
        ResolvedTiming timing = resolveTiming(waitTime, leaseTime, timeUnit);
        List<String> resolvedKeys = resolveKeys(keys, prefix);

        LockBundle bundle = createLockBundle(resolvedKeys, actualMode);
        RLock rLock = bundle.primaryLock();

        long acquireStartNanos = System.nanoTime();
        boolean acquired;
        try {
            if (timing.leaseValue() > 0) {
                acquired = rLock.tryLock(timing.waitValue(), timing.leaseValue(), timing.unit());
            } else {
                // leaseTime <= 0 激活 Redisson 看门狗 Watchdog 自动续期
                acquired = rLock.tryLock(timing.waitValue(), timing.unit());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            metricsRecorder.recordLock(modeTag, "error", false, null);
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, "加锁线程已被中断: keys=" + resolvedKeys, e);
        } catch (Exception e) {
            metricsRecorder.recordLock(modeTag, "error", false, null);
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取分布式锁底层异常: keys=" + resolvedKeys + ", mode=" + actualMode + ", error=" + e.getMessage(), e);
        }

        long acquireCostMs = elapsedMillis(acquireStartNanos);
        long slowThreshold = resolveSlowThresholdMs();
        boolean slowAcquire = slowThreshold > 0 && acquireCostMs >= slowThreshold;
        if (slowAcquire) {
            log.warn("[DistributedLock] 检测到慢分布式锁争锁: keys={}, mode={}, acquireCost={}ms, slowThreshold={}ms",
                    resolvedKeys, actualMode, acquireCostMs, slowThreshold);
        }

        if (!acquired) {
            if (fallback != null) {
                metricsRecorder.recordLock(modeTag, "fallback", slowAcquire, null);
                log.debug("[DistributedLock] 获取分布式锁超时，执行降级逻辑: keys={}", resolvedKeys);
                return fallback.get();
            }
            metricsRecorder.recordLock(modeTag, "timeout", slowAcquire, null);
            String failMessage = StringUtils.hasText(message) ? message : DEFAULT_TIMEOUT_MESSAGE;
            log.warn("[DistributedLock] 获取分布式锁超时，加锁失败: keys={}, mode={}, waitTime={}{}",
                    resolvedKeys, actualMode, timing.waitValue(), timing.unit());
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, failMessage);
        }

        log.debug("[DistributedLock] 加锁成功: keys={}, mode={}", resolvedKeys, actualMode);
        long holdStartNanos = System.nanoTime();
        try {
            return supplier.get();
        } finally {
            safeUnlockAndAudit(rLock, bundle.subLocks(), resolvedKeys, actualMode, holdStartNanos, slowAcquire);
        }
    }

    // ==================== 4. 对称运维状态查询与强拆门面 ====================

    /**
     * 查询指定锁键当前是否处于被任意线程持有状态
     */
    public boolean isLocked(String key) {
        return isLocked(null, key);
    }

    /**
     * 查询指定前缀与锁键当前是否处于被任意线程持有状态
     */
    public boolean isLocked(String prefix, String key) {
        String resolvedKey = resolveSingleKey(prefix, key);
        try {
            return redissonClient.getLock(resolvedKey).isLocked();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "查询分布式锁持有状态底层异常: key=" + resolvedKey, e);
        }
    }

    /**
     * 查询当前线程是否持有指定分布式锁
     */
    public boolean isHeldByCurrentThread(String key) {
        return isHeldByCurrentThread(null, key);
    }

    /**
     * 查询当前线程是否持有指定前缀与锁键的分布式锁
     */
    public boolean isHeldByCurrentThread(String prefix, String key) {
        String resolvedKey = resolveSingleKey(prefix, key);
        try {
            return redissonClient.getLock(resolvedKey).isHeldByCurrentThread();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "查询当前线程持锁状态底层异常: key=" + resolvedKey, e);
        }
    }

    /**
     * 查询指定锁键剩余存活租约时长（未加锁或永不过期时返回 {@code Duration.ZERO} / 负值归一化为空或精确时长）
     *
     * @param key 业务锁键
     * @return 剩余存活时长；键不存在时返回 {@code Duration.ZERO}
     */
    public Duration remainTimeToLive(String key) {
        return remainTimeToLive(null, key);
    }

    /**
     * 查询指定前缀与锁键的剩余存活租约时长
     *
     * @param prefix 自定义前缀（可为 null）
     * @param key    业务锁键
     * @return 剩余存活时长；键不存在或无过期时返回 {@code Duration.ZERO}
     */
    public Duration remainTimeToLive(String prefix, String key) {
        String resolvedKey = resolveSingleKey(prefix, key);
        try {
            long ttlMs = redissonClient.getLock(resolvedKey).remainTimeToLive();
            return ttlMs > 0L ? Duration.ofMillis(ttlMs) : Duration.ZERO;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "查询分布式锁剩余租约底层异常: key=" + resolvedKey, e);
        }
    }

    /**
     * 运维紧急强拆分布式锁（忽略持有线程身份，仅限人工死锁急救场景谨慎调用）
     *
     * @param key 业务锁键
     * @return true 表示锁原本存在且已强拆释放
     */
    public boolean forceUnlock(String key) {
        return forceUnlock(null, key);
    }

    /**
     * 运维紧急强拆指定前缀与锁键的分布式锁
     *
     * @param prefix 自定义前缀（可为 null）
     * @param key    业务锁键
     * @return true 表示锁原本存在且已强拆释放
     */
    public boolean forceUnlock(String prefix, String key) {
        String resolvedKey = resolveSingleKey(prefix, key);
        try {
            boolean unlocked = redissonClient.getLock(resolvedKey).forceUnlock();
            log.warn("[DistributedLock] 运维强拆分布式锁完成: key={}, unlocked={}", resolvedKey, unlocked);
            return unlocked;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "强拆分布式锁底层异常: key=" + resolvedKey, e);
        }
    }

    // ==================== 5. 内部核心解析与安全释放防线 ====================

    private ResolvedTiming resolveTiming(long waitTime, long leaseTime, TimeUnit timeUnit) {
        TimeUnit callerUnit = timeUnit != null ? timeUnit : TimeUnit.MILLISECONDS;
        long waitMillis;
        if (waitTime >= 0) {
            waitMillis = callerUnit.toMillis(waitTime);
        } else {
            Duration configWait = redisProperties.getLock() != null ? redisProperties.getLock().getWaitTime() : null;
            waitMillis = configWait != null ? Math.max(0L, configWait.toMillis()) : 3000L;
        }

        long leaseMillis;
        if (leaseTime >= 0) {
            leaseMillis = leaseTime == 0L ? -1L : callerUnit.toMillis(leaseTime);
        } else {
            Duration configLease = redisProperties.getLock() != null ? redisProperties.getLock().getLeaseTime() : null;
            if (configLease == null || configLease.isNegative() || configLease.isZero()) {
                leaseMillis = -1L;
            } else {
                leaseMillis = configLease.toMillis();
            }
        }

        // 若调用方指定了明确单位且 wait 与 lease 均能无损整除，则保留原单位兼容下游精确桩断言；
        // 否则统一收敛至 MILLISECONDS，彻底杜绝某一方亚秒触发单位切换导致另一方被误降级千倍的缺陷
        long unitMillis = callerUnit.toMillis(1L);
        if (timeUnit != null && unitMillis > 1L
                && waitMillis % unitMillis == 0L
                && (leaseMillis <= 0L || leaseMillis % unitMillis == 0L)) {
            long finalWait = waitMillis / unitMillis;
            long finalLease = leaseMillis <= 0L ? -1L : leaseMillis / unitMillis;
            return new ResolvedTiming(finalWait, finalLease, callerUnit);
        }
        return new ResolvedTiming(waitMillis, leaseMillis, TimeUnit.MILLISECONDS);
    }

    private long resolveSlowThresholdMs() {
        Duration slowThreshold = redisProperties.getLock() != null ? redisProperties.getLock().getSlowThreshold() : null;
        return slowThreshold != null ? slowThreshold.toMillis() : 0L;
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startNanos));
    }

    /**
     * 安全持锁释放、MultiLock 逆序逐锁隔离释放与单调时钟慢锁审计
     */
    private void safeUnlockAndAudit(RLock rLock,
                                    List<RLock> subLocks,
                                    List<String> keys,
                                    LockMode mode,
                                    long holdStartNanos,
                                    boolean slowAcquire) {
        long holdNanos = Math.max(0L, System.nanoTime() - holdStartNanos);
        long holdCostMs = TimeUnit.NANOSECONDS.toMillis(holdNanos);
        long slowThreshold = resolveSlowThresholdMs();
        boolean slowHold = slowThreshold > 0 && holdCostMs >= slowThreshold;
        if (slowHold) {
            log.warn("[DistributedLock] 检测到慢分布式锁持锁: keys={}, mode={}, holdCost={}ms, slowThreshold={}ms",
                    keys, mode, holdCostMs, slowThreshold);
        }
        metricsRecorder.recordLock(mode.name().toLowerCase(Locale.ROOT), "acquired",
                slowAcquire || slowHold, Duration.ofNanos(holdNanos));

        // 真实 RedissonMultiLock.unlock() 内部使用 forEach(Lock::unlock) 无逐锁 catch，
        // 首个子锁过期会立即抛出 IllegalMonitorStateException 导致其余子锁永久泄漏至 TTL 耗尽；
        // 因此按加锁逆序对每个子锁独立执行 isHeldByCurrentThread + try/catch 释放
        if (subLocks.size() > 1 && rLock instanceof RedissonMultiLock) {
            for (int i = subLocks.size() - 1; i >= 0; i--) {
                RLock subLock = subLocks.get(i);
                String subKey = i < keys.size() ? keys.get(i) : "unknown";
                try {
                    if (subLock.isHeldByCurrentThread()) {
                        subLock.unlock();
                    } else {
                        log.warn("[DistributedLock] MultiLock 子锁当前线程已不再持有，跳过释放（可能租约已过期）: key={}", subKey);
                    }
                } catch (Exception e) {
                    log.warn("[DistributedLock] MultiLock 子锁独立释放异常（继续释放其余子锁）: key={}, error={}",
                            subKey, e.getMessage(), e);
                }
            }
            return;
        }

        try {
            boolean shouldUnlock;
            try {
                shouldUnlock = rLock.isHeldByCurrentThread();
            } catch (Exception e) {
                shouldUnlock = true;
            }

            if (shouldUnlock) {
                rLock.unlock();
                log.debug("[DistributedLock] 释放分布式锁成功: keys={}", keys);
            } else {
                log.warn("[DistributedLock] 当前线程未持有锁，跳过释放（可能锁已超时或由其他线程持有）: keys={}", keys);
            }
        } catch (Exception e) {
            log.warn("[DistributedLock] 释放分布式锁异常: keys={}", keys, e);
        }
    }

    private LockBundle createLockBundle(List<String> keys, LockMode mode) {
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("Distributed lock keys must not be empty");
        }
        if (keys.size() == 1) {
            RLock single = createSingleLock(keys.get(0), mode);
            return new LockBundle(single, Collections.singletonList(single));
        }

        List<RLock> subLocks = new ArrayList<>(keys.size());
        for (String key : keys) {
            subLocks.add(createSingleLock(key, mode));
        }
        RLock multiLock = redissonClient.getMultiLock(subLocks.toArray(RLock[]::new));
        return new LockBundle(multiLock, subLocks);
    }

    private RLock createSingleLock(String key, LockMode mode) {
        return switch (mode) {
            case FAIR -> redissonClient.getFairLock(key);
            case READ -> redissonClient.getReadWriteLock(key).readLock();
            case WRITE -> redissonClient.getReadWriteLock(key).writeLock();
            case FENCED -> redissonClient.getFencedLock(key);
            case SPIN -> redissonClient.getSpinLock(key);
            case REENTRANT -> redissonClient.getLock(key);
        };
    }

    private String resolveSingleKey(String customPrefix, String key) {
        Assert.hasText(key, "key must not be blank");
        String lockPrefix = resolveLockPrefix(customPrefix);
        return redisProperties.buildKey(lockPrefix, key.trim());
    }

    private String resolveLockPrefix(String customPrefix) {
        if (StringUtils.hasText(customPrefix)) {
            return customPrefix;
        }
        return (redisProperties.getLock() != null && redisProperties.getLock().getPrefix() != null)
                ? redisProperties.getLock().getPrefix()
                : "lock:";
    }

    /**
     * 校验、修剪、补全前缀并按字典序去重排序（O(N log N) TreeSet 杜绝 AB-BA 死锁与重复锁）
     */
    private List<String> resolveKeys(List<String> keys, String customPrefix) {
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("Distributed lock keys must not be empty");
        }
        String lockPrefix = resolveLockPrefix(customPrefix);
        Set<String> sortedUnique = new TreeSet<>();
        for (String key : keys) {
            Assert.hasText(key, "Distributed lock key must not be blank");
            sortedUnique.add(redisProperties.buildKey(lockPrefix, key.trim()));
        }
        int maxKeys = (redisProperties.getLock() != null && redisProperties.getLock().getMaxMultiLockKeys() > 0)
                ? redisProperties.getLock().getMaxMultiLockKeys()
                : 64;
        if (sortedUnique.size() > maxKeys) {
            throw new IllegalArgumentException(
                    "MultiLock 联锁键数量超过允许上限 (" + maxKeys + "): actual=" + sortedUnique.size());
        }
        return new ArrayList<>(sortedUnique);
    }

    private static void validateWaitDuration(Duration waitTime) {
        if (waitTime == null) {
            throw new IllegalArgumentException("waitTime must not be null");
        }
        if (waitTime.isNegative()) {
            throw new IllegalArgumentException("waitTime must not be negative");
        }
    }

    private static void validateDurationArgs(Duration waitTime, Duration leaseTime) {
        validateWaitDuration(waitTime);
        if (leaseTime == null) {
            throw new IllegalArgumentException("leaseTime must not be null");
        }
        if (leaseTime.isNegative()) {
            throw new IllegalArgumentException("leaseTime must not be negative");
        }
    }

    private record ResolvedTiming(long waitValue, long leaseValue, TimeUnit unit) {
    }

    private record LockBundle(RLock primaryLock, List<RLock> subLocks) {
    }
}
