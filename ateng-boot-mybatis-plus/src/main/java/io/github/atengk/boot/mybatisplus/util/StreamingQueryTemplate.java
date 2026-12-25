package io.github.atengk.boot.mybatisplus.util;

import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.cursor.Cursor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 受管游标流式查询模板与防 OOM 执行门面
 * <p>
 * 封装基于 MyBatis 原生 {@link Cursor} 的流式查询生命周期，针对百万级大表导出与大规模批处理等场景：
 * <ul>
 *   <li>内置只读事务（{@code readOnly = true}，支持配置 {@code transactionTimeout} 防连接池无界悬挂）；</li>
 *   <li>提供对称事务变体：{@link #executeInNewTransaction}（独立 {@code PROPAGATION_REQUIRES_NEW} 防外层长事务污染）
 *       与 {@link #executeWritable}（允许流式读同时执行同库写入）；</li>
 *   <li>借助 {@code try-with-resources} 100% 确定性闭合游标，消费循环内响应线程中断并校验单批缓冲上限 {@code maxBatchSize}，
 *       从根本上杜绝 JVM 堆内存溢出与数据库连接泄漏。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public final class StreamingQueryTemplate {

    /**
     * 默认分批切片批次大小（1000）
     */
    public static final int DEFAULT_BATCH_SIZE = 1000;

    /**
     * 默认 JDBC FetchSize 建议值（1000）
     */
    public static final int DEFAULT_FETCH_SIZE = 1000;

    /**
     * 默认单批最大缓冲条数上限（10000，防超大 batchSize 诱发 OOM）
     */
    public static final int DEFAULT_MAX_BATCH_SIZE = 10000;

    private final TransactionTemplate transactionTemplate;
    private final PlatformTransactionManager transactionManager;
    private final Duration transactionTimeout;
    private final int maxBatchSize;

    /**
     * 基于平台事务管理器构造流式查询模板
     * 默认强制配置只读事务（readOnly = true）与传播行为 PROPAGATION_REQUIRED（自适应加入外层事务）
     *
     * @param transactionManager 平台事务管理器，不能为 null
     */
    public StreamingQueryTemplate(PlatformTransactionManager transactionManager) {
        this(transactionManager, null);
    }

    /**
     * 基于平台事务管理器与流式强类型配置构造流式查询模板
     *
     * @param transactionManager  平台事务管理器，不能为 null
     * @param streamingProperties 流式游标配置属性（可为 null，缺省使用安全默认值）
     */
    public StreamingQueryTemplate(
            PlatformTransactionManager transactionManager,
            MybatisPlusProperties.StreamingProperties streamingProperties) {
        Objects.requireNonNull(transactionManager, "PlatformTransactionManager must not be null");
        this.transactionManager = transactionManager;
        this.transactionTimeout = (streamingProperties != null && streamingProperties.getTransactionTimeout() != null)
                ? streamingProperties.getTransactionTimeout()
                : Duration.ofMinutes(10);
        this.maxBatchSize = (streamingProperties != null && streamingProperties.getMaxBatchSize() > 0)
                ? streamingProperties.getMaxBatchSize()
                : DEFAULT_MAX_BATCH_SIZE;
        this.transactionTemplate = buildTransactionTemplate(
                transactionManager, true, TransactionDefinition.PROPAGATION_REQUIRED, this.transactionTimeout);
    }

    /**
     * 基于自定义 TransactionTemplate 构造流式查询模板
     *
     * @param transactionTemplate 自定义事务模板，不能为 null
     */
    public StreamingQueryTemplate(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = Objects.requireNonNull(transactionTemplate, "TransactionTemplate must not be null");
        this.transactionManager = transactionTemplate.getTransactionManager();
        int timeoutSec = transactionTemplate.getTimeout();
        this.transactionTimeout = timeoutSec > 0 ? Duration.ofSeconds(timeoutSec) : Duration.ZERO;
        this.maxBatchSize = DEFAULT_MAX_BATCH_SIZE;
    }

    private static TransactionTemplate buildTransactionTemplate(
            PlatformTransactionManager tm,
            boolean readOnly,
            int propagationBehavior,
            Duration timeout) {
        TransactionTemplate template = new TransactionTemplate(tm);
        template.setReadOnly(readOnly);
        template.setPropagationBehavior(propagationBehavior);
        if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
            long seconds = timeout.toSeconds();
            if (seconds > 0L) {
                template.setTimeout((int) Math.min(seconds, Integer.MAX_VALUE));
            }
        }
        return template;
    }

    /**
     * 获取内部受管的 TransactionTemplate 实例
     *
     * @return 事务模板实例
     */
    public TransactionTemplate getTransactionTemplate() {
        return this.transactionTemplate;
    }

    /**
     * 获取当前模板允许的单批次最大缓冲条数上限
     *
     * @return 单批最大缓冲条数上限
     */
    public int getMaxBatchSize() {
        return this.maxBatchSize;
    }

    /**
     * 逐条流式消费游标记录
     * 在受管只读事务中开启 MyBatis 游标，并在遍历结束或异常中断时通过 try-with-resources 确定性闭合游标与释放数据库连接
     *
     * @param cursorSupplier 游标提供者（如 {@code () -> mapper.selectCursor(queryWrapper)}），不能为 null
     * @param consumer       单条记录消费器，不能为 null
     * @param <T>            记录实体类型
     */
    public <T> void forEach(Supplier<Cursor<T>> cursorSupplier, Consumer<T> consumer) {
        Objects.requireNonNull(consumer, "Consumer must not be null");
        execute(cursorSupplier, cursor -> {
            for (T item : cursor) {
                checkInterrupted();
                consumer.accept(item);
            }
            return null;
        });
    }

    /**
     * 条件流式消费游标记录（支持 Predicate 提前短路退出）
     * 在受管只读事务中开启 MyBatis 游标，只要 Predicate 返回 true 则继续遍历消费，
     * 当 Predicate 返回 false 时提前短路退出，并在 finally 中通过 try-with-resources 确定性闭合游标与释放数据库连接
     *
     * @param cursorSupplier 游标提供者，不能为 null
     * @param predicate      条件断言消费器（返回 true 继续消费，返回 false 提前短路退出），不能为 null
     * @param <T>            记录实体类型
     */
    public <T> void forEachWhile(Supplier<Cursor<T>> cursorSupplier, Predicate<T> predicate) {
        Objects.requireNonNull(predicate, "Predicate must not be null");
        execute(cursorSupplier, cursor -> {
            for (T item : cursor) {
                checkInterrupted();
                if (!predicate.test(item)) {
                    break;
                }
            }
            return null;
        });
    }

    /**
     * 分批切片流式消费游标记录（采用默认切片大小 1000）
     *
     * @param cursorSupplier 游标提供者，不能为 null
     * @param batchConsumer  分批记录消费器（入参为不可变切片 List），不能为 null
     * @param <T>            记录实体类型
     */
    public <T> void forEachBatch(Supplier<Cursor<T>> cursorSupplier, Consumer<List<T>> batchConsumer) {
        forEachBatch(cursorSupplier, Math.min(DEFAULT_BATCH_SIZE, maxBatchSize), batchConsumer);
    }

    /**
     * 分批切片流式消费游标记录（支持自定义切片批次大小）
     * 在受管只读事务中开启游标并缓冲指定批次大小后触发批量消费，消费结束后清空缓冲区以防御 JVM 堆内存 OOM
     *
     * @param cursorSupplier 游标提供者，不能为 null
     * @param batchSize      分批切片批次大小（必须在 {@code [1, maxBatchSize]} 范围内）
     * @param batchConsumer  分批记录消费器（入参为不可变切片 List），不能为 null
     * @param <T>            记录实体类型
     */
    public <T> void forEachBatch(Supplier<Cursor<T>> cursorSupplier, int batchSize, Consumer<List<T>> batchConsumer) {
        Objects.requireNonNull(batchConsumer, "Batch consumer must not be null");
        validateBatchSize(batchSize);
        execute(cursorSupplier, cursor -> {
            List<T> buffer = new ArrayList<>(batchSize);
            for (T item : cursor) {
                checkInterrupted();
                buffer.add(item);
                if (buffer.size() >= batchSize) {
                    batchConsumer.accept(Collections.unmodifiableList(buffer));
                    buffer = new ArrayList<>(batchSize);
                }
            }
            if (!buffer.isEmpty()) {
                batchConsumer.accept(Collections.unmodifiableList(buffer));
            }
            return null;
        });
    }

    /**
     * 分批切片条件流式消费游标记录（支持批次级 Predicate 提前短路退出）
     *
     * @param cursorSupplier 游标提供者，不能为 null
     * @param batchSize      分批切片批次大小（必须在 {@code [1, maxBatchSize]} 范围内）
     * @param batchPredicate 批次消费断言器（返回 true 继续下一批，返回 false 提前短路并确定性关闭游标），不能为 null
     * @param <T>            记录实体类型
     */
    public <T> void forEachBatchWhile(Supplier<Cursor<T>> cursorSupplier, int batchSize, Predicate<List<T>> batchPredicate) {
        Objects.requireNonNull(batchPredicate, "Batch predicate must not be null");
        validateBatchSize(batchSize);
        execute(cursorSupplier, cursor -> {
            List<T> buffer = new ArrayList<>(batchSize);
            for (T item : cursor) {
                checkInterrupted();
                buffer.add(item);
                if (buffer.size() >= batchSize) {
                    boolean keepGoing = batchPredicate.test(Collections.unmodifiableList(buffer));
                    buffer = new ArrayList<>(batchSize);
                    if (!keepGoing) {
                        return null;
                    }
                }
            }
            if (!buffer.isEmpty()) {
                batchPredicate.test(Collections.unmodifiableList(buffer));
            }
            return null;
        });
    }

    /**
     * 在受管只读事务中执行自定义游标操作并返回结果
     *
     * @param cursorSupplier 游标提供者，不能为 null
     * @param action         游标执行函数，不能为 null
     * @param <T>            游标数据类型
     * @param <R>            返回值类型
     * @return 执行函数计算结果，若游标提供者返回 null 则返回 null
     */
    public <T, R> R execute(Supplier<Cursor<T>> cursorSupplier, Function<Cursor<T>, R> action) {
        return executeWithTemplate(this.transactionTemplate, cursorSupplier, action);
    }

    /**
     * 在独立的只读新事务（{@code PROPAGATION_REQUIRES_NEW}）中执行自定义游标操作
     * <p>
     * 适用于外层已有写事务、但希望流式游标独占独立只读连接且不污染外层事务状态的场景。
     * </p>
     *
     * @param cursorSupplier 游标提供者，不能为 null
     * @param action         游标执行函数，不能为 null
     * @param <T>            游标数据类型
     * @param <R>            返回值类型
     * @return 执行函数计算结果
     */
    public <T, R> R executeInNewTransaction(Supplier<Cursor<T>> cursorSupplier, Function<Cursor<T>, R> action) {
        PlatformTransactionManager tm = requireTransactionManager();
        TransactionTemplate newTxTemplate = buildTransactionTemplate(
                tm, true, TransactionDefinition.PROPAGATION_REQUIRES_NEW, this.transactionTimeout);
        return executeWithTemplate(newTxTemplate, cursorSupplier, action);
    }

    /**
     * 在可写事务（{@code readOnly = false}）中执行自定义游标操作
     * <p>
     * 适用于“边流式读取边同库更新/写入”的批处理任务，规避部分数据库在 {@code readOnly = true} 连接下拒绝 DML 写入的问题。
     * </p>
     *
     * @param cursorSupplier 游标提供者，不能为 null
     * @param action         游标执行函数，不能为 null
     * @param <T>            游标数据类型
     * @param <R>            返回值类型
     * @return 执行函数计算结果
     */
    public <T, R> R executeWritable(Supplier<Cursor<T>> cursorSupplier, Function<Cursor<T>, R> action) {
        PlatformTransactionManager tm = requireTransactionManager();
        TransactionTemplate writableTemplate = buildTransactionTemplate(
                tm, false, TransactionDefinition.PROPAGATION_REQUIRED, this.transactionTimeout);
        return executeWithTemplate(writableTemplate, cursorSupplier, action);
    }

    private <T, R> R executeWithTemplate(
            TransactionTemplate txTemplate,
            Supplier<Cursor<T>> cursorSupplier,
            Function<Cursor<T>, R> action) {
        Objects.requireNonNull(cursorSupplier, "Cursor supplier must not be null");
        Objects.requireNonNull(action, "Cursor action function must not be null");

        return txTemplate.execute(status -> {
            try (Cursor<T> cursor = cursorSupplier.get()) {
                if (cursor == null) {
                    return null;
                }
                return action.apply(cursor);
            } catch (RuntimeException ex) {
                status.setRollbackOnly();
                throw ex;
            } catch (Exception ex) {
                status.setRollbackOnly();
                throw new IllegalStateException("Streaming query execution failed: " + ex.getMessage(), ex);
            }
        });
    }

    private PlatformTransactionManager requireTransactionManager() {
        if (this.transactionManager == null) {
            throw new IllegalStateException("当前 TransactionTemplate 未绑定 PlatformTransactionManager，无法派生独立或可写流式事务");
        }
        return this.transactionManager;
    }

    private void validateBatchSize(int batchSize) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batchSize must be greater than 0, given: " + batchSize);
        }
        if (batchSize > this.maxBatchSize) {
            throw new IllegalArgumentException(
                    "batchSize exceeds configured maxBatchSize (" + this.maxBatchSize + "), given: " + batchSize);
        }
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Streaming query interrupted by thread interruption signal");
        }
    }
}
