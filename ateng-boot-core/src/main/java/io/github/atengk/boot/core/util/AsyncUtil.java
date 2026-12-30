package io.github.atengk.boot.core.util;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.ThreadPoolStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * 平台受管异步任务并发执行与治理统一静态门面
 * 统一调度受管平台线程池与虚拟线程，自动透传四维全链路上下文快照（MDC 链路标识、User 身份标识、Tenant 租户隔离标识及扩展维度），
 * 并提供线程池运行时全景指标探测（{@link ThreadPoolStatus}）与动态在线弹性调优能力
 *
 * @author Ateng
 * @since 2026-10-26
 */
@Slf4j
public final class AsyncUtil {

    private static final String DEFAULT_TASK_EXECUTOR_BEAN = "taskExecutor";
    private static final String APPLICATION_TASK_EXECUTOR_BEAN = "applicationTaskExecutor";
    private static final String TASK_EXECUTOR_SUFFIX = "TaskExecutor";

    private static final Duration DEFAULT_COORDINATION_TIMEOUT = Duration.ofSeconds(30);
    private static final ReentrantLock LOCK = new ReentrantLock();

    private static volatile ThreadPoolTaskExecutor fallbackExecutor;
    private static volatile Thread fallbackShutdownHook;

    private AsyncUtil() {
    }

    /**
     * 在默认受管异步线程池中执行无返回值的 Runnable 任务
     * 自动捕获当前线程四维上下文快照，在工作线程中还原并在任务完成后严格清理现场
     *
     * @param task 待执行的 Runnable 任务
     * @return 异步执行结果 CompletableFuture
     * @throws IllegalArgumentException 当 task 为 null 时抛出
     */
    public static CompletableFuture<Void> run(Runnable task) {
        return run(null, task);
    }

    /**
     * 在指定名称的受管异步线程池中执行无返回值的 Runnable 任务
     *
     * @param poolName 目标线程池 Bean 名称或业务别名（为 null 或空白时使用默认主线程池）
     * @param task     待执行的 Runnable 任务
     * @return 异步执行结果 CompletableFuture
     * @throws IllegalArgumentException 当 task 为 null 或未找到目标线程池时抛出
     */
    public static CompletableFuture<Void> run(String poolName, Runnable task) {
        Objects.requireNonNull(task, "task 不能为空");
        Executor executor = getExecutor(poolName);
        Runnable wrappedTask = AsyncContext.wrap(task);
        return CompletableFuture.runAsync(wrappedTask, executor);
    }

    /**
     * 在默认受管异步线程池中执行有返回值的 Supplier 任务
     * 自动捕获当前线程四维上下文快照，在工作线程中还原并在任务完成后严格清理现场
     *
     * @param task 待执行的 Supplier 任务
     * @param <T>  返回值泛型
     * @return 异步执行结果 CompletableFuture
     * @throws IllegalArgumentException 当 task 为 null 时抛出
     */
    public static <T> CompletableFuture<T> supply(Supplier<T> task) {
        return supply(null, task);
    }

    /**
     * 在指定名称的受管异步线程池中执行有返回值的 Supplier 任务
     *
     * @param poolName 目标线程池 Bean 名称或业务别名（为 null 或空白时使用默认主线程池）
     * @param task     待执行的 Supplier 任务
     * @param <T>      返回值泛型
     * @return 异步执行结果 CompletableFuture
     * @throws IllegalArgumentException 当 task 为 null 或未找到目标线程池时抛出
     */
    public static <T> CompletableFuture<T> supply(String poolName, Supplier<T> task) {
        Objects.requireNonNull(task, "task 不能为空");
        Executor executor = getExecutor(poolName);
        Supplier<T> wrappedSupplier = AsyncContext.wrapSupplier(task);
        return CompletableFuture.supplyAsync(wrappedSupplier, executor);
    }

    /**
     * 等待多个异步任务全部执行完成
     *
     * @param cfs 待等待的 CompletableFuture 数组
     * @return 聚合后的 CompletableFuture
     */
    public static CompletableFuture<Void> allOf(CompletableFuture<?>... cfs) {
        if (cfs == null || cfs.length == 0) {
            return CompletableFuture.completedFuture(null);
        }
        List<CompletableFuture<?>> valid = new ArrayList<>(cfs.length);
        for (CompletableFuture<?> cf : cfs) {
            Objects.requireNonNull(cf, "cfs 中的任务元素不能为 null");
            valid.add(cf);
        }
        return CompletableFuture.allOf(valid.toArray(new CompletableFuture<?>[0]));
    }

    /**
     * 等待多个异步任务全部执行完成（集合重载）
     *
     * @param cfs 待等待的 CompletableFuture 集合
     * @return 聚合后的 CompletableFuture
     */
    public static CompletableFuture<Void> allOf(Collection<? extends CompletableFuture<?>> cfs) {
        if (cfs == null || cfs.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<CompletableFuture<?>> snapshot = new ArrayList<>(cfs.size());
        for (CompletableFuture<?> cf : cfs) {
            Objects.requireNonNull(cf, "cfs 中的任务元素不能为 null");
            snapshot.add(cf);
        }
        return CompletableFuture.allOf(snapshot.toArray(new CompletableFuture<?>[0]));
    }

    /**
     * 等待一组有返回值的异步任务全部完成并提取结果列表（带超时保护与早期取消）
     * 只要发生超时、中断或任务执行异常，立即取消其余未完成任务并抛出因果异常，严防任务悬挂
     *
     * @param futures 待等待的 CompletableFuture 集合
     * @param timeout 超时上限（强类型 Duration，必须大于 0）
     * @param <T>     结果泛型
     * @return 按输入顺序排列的任务结果不可变列表；futures 为空时安全返回空列表
     * @throws IllegalArgumentException 当 timeout 非法时抛出
     * @throws NullPointerException     当集合内包含 null 元素时抛出
     * @throws BusinessException        当任务执行失败、超时或被中断时抛出
     */
    public static <T> List<T> allOf(Collection<? extends CompletableFuture<T>> futures, Duration timeout) {
        validateTimeout(timeout);
        if (futures == null || futures.isEmpty()) {
            return Collections.emptyList();
        }
        List<CompletableFuture<T>> snapshot = new ArrayList<>(futures.size());
        for (CompletableFuture<T> f : futures) {
            Objects.requireNonNull(f, "futures 中的任务元素不能为 null");
            snapshot.add(f);
        }

        CompletableFuture<Void> coordinator = new CompletableFuture<>();
        AtomicInteger remaining = new AtomicInteger(snapshot.size());

        for (CompletableFuture<T> f : snapshot) {
            f.whenComplete((res, ex) -> {
                if (ex != null) {
                    if (coordinator.completeExceptionally(ex)) {
                        cancelPendingFutures(snapshot);
                    }
                    return;
                }
                if (remaining.decrementAndGet() == 0) {
                    coordinator.complete(null);
                }
            });
        }

        awaitCoordinator(coordinator, snapshot, timeout, "异步任务批量并行汇聚");

        List<T> results = new ArrayList<>(snapshot.size());
        for (CompletableFuture<T> f : snapshot) {
            results.add(f.join());
        }
        return Collections.unmodifiableList(results);
    }

    /**
     * 等待一组同类异步任务中任意一个率先正常完成并返回其结果，同时取消其余未完成任务（带超时保护）
     *
     * @param futures 待竞争的 CompletableFuture 集合（不可为空）
     * @param timeout 超时上限（强类型 Duration，必须大于 0）
     * @param <T>     结果泛型
     * @return 最先正常完成的任务结果
     */
    public static <T> T anyOf(Collection<? extends CompletableFuture<T>> futures, Duration timeout) {
        validateTimeout(timeout);
        if (futures == null || futures.isEmpty()) {
            throw new IllegalArgumentException("futures 不能为空或空集合");
        }
        List<CompletableFuture<T>> snapshot = new ArrayList<>(futures.size());
        for (CompletableFuture<T> f : futures) {
            Objects.requireNonNull(f, "futures 中的任务元素不能为 null");
            snapshot.add(f);
        }

        CompletableFuture<T> winner = new CompletableFuture<>();
        AtomicInteger remainingFailures = new AtomicInteger(snapshot.size());
        for (CompletableFuture<T> f : snapshot) {
            f.whenComplete((res, ex) -> {
                if (ex == null) {
                    if (winner.complete(res)) {
                        cancelPendingFutures(snapshot);
                    }
                    return;
                }
                if (remainingFailures.decrementAndGet() == 0) {
                    winner.completeExceptionally(ex);
                }
            });
        }
        return awaitCoordinator(winner, snapshot, timeout, "异步多源竞争汇聚");
    }

    /**
     * 在默认受管异步线程池中批量并行执行任务并汇总结果（默认 30 秒安全超时）
     *
     * @param tasks 待执行的 Supplier 任务集合
     * @param <T>   结果泛型
     * @return 按输入顺序排列的结果列表
     */
    public static <T> List<T> supplyAll(Collection<? extends Supplier<T>> tasks) {
        return supplyAll(null, tasks, DEFAULT_COORDINATION_TIMEOUT);
    }

    /**
     * 在默认受管异步线程池中批量并行执行任务并汇总结果（指定超时上限）
     *
     * @param tasks   待执行的 Supplier 任务集合
     * @param timeout 超时上限（强类型 Duration，必须大于 0）
     * @param <T>     结果泛型
     * @return 按输入顺序排列的结果列表
     */
    public static <T> List<T> supplyAll(Collection<? extends Supplier<T>> tasks, Duration timeout) {
        return supplyAll(null, tasks, timeout);
    }

    /**
     * 在指定受管异步线程池中批量并行执行任务并汇总结果（指定超时上限）
     *
     * @param poolName 目标线程池 Bean 名称或业务别名（为 null 或空白时使用默认主线程池）
     * @param tasks    待执行的 Supplier 任务集合
     * @param timeout  超时上限（强类型 Duration，必须大于 0）
     * @param <T>      结果泛型
     * @return 按输入顺序排列的结果列表
     */
    public static <T> List<T> supplyAll(String poolName, Collection<? extends Supplier<T>> tasks, Duration timeout) {
        validateTimeout(timeout);
        if (tasks == null || tasks.isEmpty()) {
            return Collections.emptyList();
        }
        for (Supplier<?> task : tasks) {
            Objects.requireNonNull(task, "tasks 中的任务元素不能为 null");
        }

        List<CompletableFuture<T>> futures = new ArrayList<>(tasks.size());
        for (Supplier<T> task : tasks) {
            futures.add(supply(poolName, task));
        }
        return allOf(futures, timeout);
    }

    /**
     * 在默认受管异步线程池中并行执行任务并执行早期短路条件匹配（默认 30 秒安全超时）
     *
     * @param tasks     待执行的 Supplier 任务集合
     * @param predicate 判定条件（非空）
     * @param <T>       结果泛型
     * @return 若所有任务均满足条件返回 true；若任一任务不满足返回 false 并立即短路取消剩余任务
     */
    public static <T> boolean allMatches(Collection<? extends Supplier<T>> tasks, Predicate<? super T> predicate) {
        return allMatches(null, tasks, predicate, DEFAULT_COORDINATION_TIMEOUT);
    }

    /**
     * 在默认受管异步线程池中并行执行任务并执行早期短路条件匹配（指定超时上限）
     *
     * @param tasks     待执行的 Supplier 任务集合
     * @param predicate 判定条件（非空）
     * @param timeout   超时上限（强类型 Duration，必须大于 0）
     * @param <T>       结果泛型
     * @return 若所有任务均满足条件返回 true；若任一任务不满足返回 false 并立即短路取消剩余任务
     */
    public static <T> boolean allMatches(Collection<? extends Supplier<T>> tasks, Predicate<? super T> predicate, Duration timeout) {
        return allMatches(null, tasks, predicate, timeout);
    }

    /**
     * 在指定受管异步线程池中并行执行任务并执行早期短路条件匹配（指定超时上限）
     *
     * @param poolName  目标线程池 Bean 名称或业务别名（为 null 或空白时使用默认主线程池）
     * @param tasks     待执行的 Supplier 任务集合
     * @param predicate 判定条件（非空）
     * @param timeout   超时上限（强类型 Duration，必须大于 0）
     * @param <T>       结果泛型
     * @return 若所有任务均满足条件返回 true；若任一任务不满足返回 false 并立即短路取消剩余任务
     */
    public static <T> boolean allMatches(String poolName, Collection<? extends Supplier<T>> tasks,
                                         Predicate<? super T> predicate, Duration timeout) {
        validateTimeout(timeout);
        Objects.requireNonNull(predicate, "predicate 不能为 null");
        if (tasks == null || tasks.isEmpty()) {
            return true;
        }
        for (Supplier<?> task : tasks) {
            Objects.requireNonNull(task, "tasks 中的任务元素不能为 null");
        }

        CompletableFuture<Boolean> coordinator = new CompletableFuture<>();
        AtomicInteger remainingCount = new AtomicInteger(tasks.size());
        List<CompletableFuture<T>> futures = new CopyOnWriteArrayList<>();

        for (Supplier<T> task : tasks) {
            if (coordinator.isDone()) {
                break;
            }
            CompletableFuture<T> future = supply(poolName, task);
            futures.add(future);
            if (coordinator.isDone()) {
                future.cancel(true);
                break;
            }

            future.whenComplete((result, ex) -> {
                if (coordinator.isDone()) {
                    return;
                }
                if (ex != null) {
                    if (coordinator.completeExceptionally(ex)) {
                        cancelPendingFutures(futures);
                    }
                    return;
                }
                try {
                    boolean matched = predicate.test(result);
                    if (!matched) {
                        if (coordinator.complete(false)) {
                            cancelPendingFutures(futures);
                        }
                        return;
                    }
                } catch (Throwable pex) {
                    if (coordinator.completeExceptionally(pex)) {
                        cancelPendingFutures(futures);
                    }
                    return;
                }
                if (remainingCount.decrementAndGet() == 0) {
                    coordinator.complete(true);
                }
            });
        }

        return awaitCoordinator(coordinator, futures, timeout, "异步条件短路判定");
    }

    private static <R> R awaitCoordinator(CompletableFuture<R> coordinator,
                                          Collection<? extends CompletableFuture<?>> futures,
                                          Duration timeout,
                                          String actionDescription) {
        try {
            long timeoutNanos;
            try {
                timeoutNanos = timeout.toNanos();
            } catch (ArithmeticException ex) {
                timeoutNanos = Long.MAX_VALUE;
            }
            return coordinator.get(timeoutNanos, TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            cancelPendingFutures(futures);
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    actionDescription + "超时 [timeout=" + timeout + "]", ex);
        } catch (ExecutionException ex) {
            cancelPendingFutures(futures);
            Throwable cause = unwrapAsyncException(ex);
            if (cause instanceof VirtualMachineError) {
                throw (Error) cause;
            }
            if (cause instanceof BusinessException be) {
                throw be;
            }
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    actionDescription + "任务执行失败: " + cause.getMessage(), cause);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            cancelPendingFutures(futures);
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    actionDescription + "被中断", ex);
        } catch (Throwable ex) {
            cancelPendingFutures(futures);
            if (ex instanceof VirtualMachineError) {
                throw (Error) ex;
            }
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    actionDescription + "发生未预料异常: " + ex.getMessage(), ex);
        }
    }

    private static Throwable unwrapAsyncException(Throwable ex) {
        Throwable current = ex;
        int depth = 0;
        while ((current instanceof ExecutionException || current instanceof CompletionException)
                && current.getCause() != null
                && depth < 16) {
            current = current.getCause();
            depth++;
        }
        return current;
    }

    private static void validateTimeout(Duration timeout) {
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout 必须非空且大于 0");
        }
    }

    private static void cancelPendingFutures(Collection<? extends CompletableFuture<?>> futures) {
        if (futures != null) {
            for (CompletableFuture<?> f : futures) {
                if (f != null && !f.isDone()) {
                    f.cancel(true);
                }
            }
        }
    }

    /**
     * 获取默认受管主线程池的运行时全景指标快照（自适应平台线程池与虚拟线程）
     *
     * @return 线程池运行时状态快照
     */
    public static ThreadPoolStatus getStatus() {
        return getStatus((String) null);
    }

    /**
     * 获取指定名称受管线程池的运行时全景指标快照（自适应平台线程池与虚拟线程）
     *
     * @param poolName 目标线程池 Bean 名称或业务别名（为 null 或空白时使用默认主线程池）
     * @return 线程池运行时状态快照
     */
    public static ThreadPoolStatus getStatus(String poolName) {
        Executor executor = getExecutor(poolName);
        return getStatus(executor, poolName);
    }

    /**
     * 获取指定执行器的运行时全景指标快照（自适应平台线程池与虚拟线程）
     *
     * @param executor 目标执行器（非空）
     * @return 线程池运行时状态快照
     * @throws NullPointerException 当 executor 为 null 时抛出
     * @throws UnsupportedOperationException 若当前执行器不支持指标提取
     */
    public static ThreadPoolStatus getStatus(Executor executor) {
        return getStatus(executor, null);
    }

    /**
     * 获取指定执行器的运行时全景指标快照（自适应平台线程池与虚拟线程）
     *
     * @param executor 目标执行器（非空）
     * @param poolName 线程池逻辑名称（仅用于异常日志提示）
     * @return 线程池运行时状态快照
     * @throws NullPointerException 当 executor 为 null 时抛出
     * @throws UnsupportedOperationException 若当前执行器不支持指标提取
     */
    public static ThreadPoolStatus getStatus(Executor executor, String poolName) {
        Objects.requireNonNull(executor, "executor 不能为空");
        if (executor instanceof ThreadPoolTaskExecutor taskExecutor) {
            return ThreadPoolStatus.of(taskExecutor);
        }
        if (executor instanceof ThreadPoolExecutor tpe) {
            return ThreadPoolStatus.of(tpe);
        }
        if (executor instanceof org.springframework.core.task.SimpleAsyncTaskExecutor sate) {
            int activeCount = resolveVirtualActiveCount(sate);
            return ThreadPoolStatus.ofVirtual(sate, sate.getConcurrencyLimit(), activeCount);
        }
        throw new UnsupportedOperationException("执行器 [" + (StringUtils.hasText(poolName) ? poolName : "default")
                + "] 类型为 [" + executor.getClass().getName() + "]，不支持获取 ThreadPoolStatus 监控指标");
    }

    private static int resolveVirtualActiveCount(org.springframework.core.task.SimpleAsyncTaskExecutor executor) {
        if (executor instanceof io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory.ObservableVirtualTaskExecutor observable) {
            return observable.getActiveCount();
        }
        return 0;
    }

    /**
     * 动态在线调整默认受管主线程池的核心与最大容量
     * 具备越界防卫机制，自适应根据扩容或缩容时序调整参数，彻底消除 JDK 内部非法状态异常风险
     *
     * @param corePoolSize 新的核心线程数
     * @param maxPoolSize  新的最大线程数
     * @throws IllegalArgumentException 当参数非法时抛出
     * @throws UnsupportedOperationException 若当前执行器不支持动态调参
     */
    public static void resize(int corePoolSize, int maxPoolSize) {
        resize(null, corePoolSize, maxPoolSize);
    }

    /**
     * 动态在线调整指定受管线程池的核心与最大容量
     *
     * @param poolName     目标线程池 Bean 名称或业务别名（为 null 或空白时使用默认主线程池）
     * @param corePoolSize 新的核心线程数
     * @param maxPoolSize  新的最大线程数
     * @throws IllegalArgumentException 当参数非法或未找到目标执行器时抛出
     * @throws UnsupportedOperationException 若当前执行器不支持动态调参
     */
    public static void resize(String poolName, int corePoolSize, int maxPoolSize) {
        if (corePoolSize < 0) {
            throw new IllegalArgumentException("corePoolSize 不能小于 0");
        }
        if (maxPoolSize <= 0) {
            throw new IllegalArgumentException("maxPoolSize 必须大于 0");
        }
        if (corePoolSize > maxPoolSize) {
            throw new IllegalArgumentException("corePoolSize [" + corePoolSize + "] 不能大于 maxPoolSize [" + maxPoolSize + "]");
        }

        Executor executor = getExecutor(poolName);
        if (executor instanceof ThreadPoolTaskExecutor taskExecutor) {
            resizeTaskExecutor(taskExecutor, corePoolSize, maxPoolSize);
            log.info("ateng-boot: 成功动态调整受管线程池 [{}] 容量参数: corePoolSize={}, maxPoolSize={}",
                    StringUtils.hasText(poolName) ? poolName : "default", corePoolSize, maxPoolSize);
            return;
        }
        if (executor instanceof ThreadPoolExecutor tpe) {
            resizeThreadPoolExecutor(tpe, corePoolSize, maxPoolSize);
            log.info("ateng-boot: 成功动态调整原生线程池 [{}] 容量参数: corePoolSize={}, maxPoolSize={}",
                    StringUtils.hasText(poolName) ? poolName : "default", corePoolSize, maxPoolSize);
            return;
        }
        throw new UnsupportedOperationException("执行器 [" + (StringUtils.hasText(poolName) ? poolName : "default")
                + "] 类型为 [" + executor.getClass().getName() + "]，不支持动态在线调参");
    }

    /**
     * 获取默认受管主异步任务执行器
     *
     * @return Executor 实例
     */
    public static Executor getExecutor() {
        return getExecutor(null);
    }

    /**
     * 获取指定名称的受管异步任务执行器
     *
     * @param poolName 线程池 Bean 名称或别名（为 null 或空白时获取默认主执行器）
     * @return Executor 实例
     * @throws IllegalArgumentException 当无法根据名称定位目标 Bean 时抛出
     */
    public static Executor getExecutor(String poolName) {
        if (!StringUtils.hasText(poolName)) {
            return resolveDefaultExecutor();
        }
        return resolveNamedExecutor(poolName.trim());
    }

    private static Executor resolveDefaultExecutor() {
        if (SpringUtil.isInitialized()) {
            Executor executor = findExecutorBean(DEFAULT_TASK_EXECUTOR_BEAN);
            if (executor != null) {
                return executor;
            }
            executor = findExecutorBean(APPLICATION_TASK_EXECUTOR_BEAN);
            if (executor != null) {
                return executor;
            }
            try {
                return SpringUtil.getBean(Executor.class);
            } catch (Exception ignored) {
                // 降级使用保底执行器
            }
        }
        return getOrCreateFallbackExecutor();
    }

    private static Executor resolveNamedExecutor(String poolName) {
        if (!SpringUtil.isInitialized()) {
            throw new IllegalStateException("Spring 容器尚未就绪，无法按名称查找异步线程池: " + poolName);
        }

        // 1. 尝试直接按名称获取
        Executor executor = findExecutorBean(poolName);
        if (executor != null) {
            return executor;
        }

        // 2. 尝试添加 TaskExecutor 后缀获取（如 export -> exportTaskExecutor）
        if (!poolName.endsWith(TASK_EXECUTOR_SUFFIX)) {
            executor = findExecutorBean(poolName + TASK_EXECUTOR_SUFFIX);
            if (executor != null) {
                return executor;
            }
        }

        // 3. 尝试去除 TaskExecutor 后缀查找别名（如 exportTaskExecutor -> export）
        if (poolName.endsWith(TASK_EXECUTOR_SUFFIX)) {
            String candidate = poolName.substring(0, poolName.length() - TASK_EXECUTOR_SUFFIX.length());
            executor = findExecutorBean(candidate);
            if (executor != null) {
                return executor;
            }
        }

        throw new IllegalArgumentException("未找到名称或别名为 [" + poolName + "] 的受管异步执行器 Bean");
    }

    private static Executor findExecutorBean(String beanName) {
        if (StringUtils.hasText(beanName) && SpringUtil.containsBean(beanName)) {
            Object bean = SpringUtil.getBean(beanName);
            if (bean instanceof Executor executor) {
                return executor;
            }
        }
        return null;
    }

    private static void resizeTaskExecutor(ThreadPoolTaskExecutor taskExecutor, int corePoolSize, int maxPoolSize) {
        LOCK.lock();
        try {
            ThreadPoolExecutor underlyingExecutor = null;
            try {
                underlyingExecutor = taskExecutor.getThreadPoolExecutor();
            } catch (IllegalStateException ignored) {
                // 未初始化时忽略
            }

            if (underlyingExecutor != null) {
                resizeThreadPoolExecutorLocked(underlyingExecutor, corePoolSize, maxPoolSize);
            }
            if (corePoolSize > taskExecutor.getMaxPoolSize()) {
                taskExecutor.setMaxPoolSize(maxPoolSize);
                taskExecutor.setCorePoolSize(corePoolSize);
            } else {
                taskExecutor.setCorePoolSize(corePoolSize);
                taskExecutor.setMaxPoolSize(maxPoolSize);
            }
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }

    private static void resizeThreadPoolExecutor(ThreadPoolExecutor executor, int corePoolSize, int maxPoolSize) {
        LOCK.lock();
        try {
            resizeThreadPoolExecutorLocked(executor, corePoolSize, maxPoolSize);
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }

    private static void resizeThreadPoolExecutorLocked(ThreadPoolExecutor executor, int corePoolSize, int maxPoolSize) {
        int currentMax = executor.getMaximumPoolSize();

        // 调参顺序防护：
        // 若 newCore > currentMax，必须先调大 maxPoolSize，否则 setCorePoolSize 会抛出 IllegalArgumentException
        if (corePoolSize > currentMax) {
            executor.setMaximumPoolSize(maxPoolSize);
            executor.setCorePoolSize(corePoolSize);
        } else {
            // 若 newMax < currentCore，必须先调小 corePoolSize，否则 setMaximumPoolSize 会抛出 IllegalArgumentException
            executor.setCorePoolSize(corePoolSize);
            executor.setMaximumPoolSize(maxPoolSize);
        }
    }

    private static ThreadPoolTaskExecutor getOrCreateFallbackExecutor() {
        if (fallbackExecutor == null) {
            LOCK.lock();
            try {
                if (fallbackExecutor == null) {
                    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
                    int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
                    executor.setCorePoolSize(cores);
                    executor.setMaxPoolSize(cores * 2);
                    executor.setQueueCapacity(1000);
                    executor.setThreadNamePrefix("ateng-fallback-async-");
                    executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
                    executor.setWaitForTasksToCompleteOnShutdown(true);
                    executor.setAwaitTerminationSeconds(10);
                    executor.setTaskDecorator(new ContextCopyingTaskDecorator());
                    executor.initialize();

                    Thread hook = new Thread(executor::shutdown, "ateng-fallback-async-shutdown");
                    try {
                        Runtime.getRuntime().addShutdownHook(hook);
                        fallbackShutdownHook = hook;
                    } catch (IllegalStateException ignored) {
                        // JVM 正在关闭时忽略
                    }
                    fallbackExecutor = executor;
                }
            } finally {
                if (LOCK.isHeldByCurrentThread()) {
                    LOCK.unlock();
                }
            }
        }
        return fallbackExecutor;
    }

    /**
     * 重置脱离 Spring 容器时的保底线程池（仅供单元测试清理现场使用）
     */
    static void resetFallbackExecutor() {
        LOCK.lock();
        try {
            if (fallbackShutdownHook != null) {
                try {
                    Runtime.getRuntime().removeShutdownHook(fallbackShutdownHook);
                } catch (IllegalStateException ignored) {
                    // JVM 正在关闭时忽略
                }
                fallbackShutdownHook = null;
            }
            if (fallbackExecutor != null) {
                fallbackExecutor.shutdown();
                fallbackExecutor = null;
            }
        } finally {
            if (LOCK.isHeldByCurrentThread()) {
                LOCK.unlock();
            }
        }
    }
}
