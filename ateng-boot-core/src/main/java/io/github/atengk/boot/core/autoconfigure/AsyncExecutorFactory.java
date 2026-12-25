package io.github.atengk.boot.core.autoconfigure;

import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.enums.AsyncExecutionMode;
import io.github.atengk.boot.core.properties.AsyncPoolProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.thread.Threading;
import org.springframework.core.env.Environment;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 受管异步执行器实例构建工厂
 * 统一装配平台线程池与虚拟线程执行器，注入强类型参数并统一挂载四维上下文透传装饰器
 *
 * @author Ateng
 * @since 2026-10-22
 */
@Slf4j
public final class AsyncExecutorFactory {

    private AsyncExecutorFactory() {
    }

    /**
     * 自适应构建受管执行器实例（双模支持平台线程池与虚拟线程）
     *
     * @param poolName    线程池逻辑名称（为 null 或空时使用配置类默认前缀）
     * @param pool        单池配置参数
     * @param environment Spring 运行时环境
     * @return 已配置但尚未启动的 Executor 实例（若为 ThreadPoolTaskExecutor，Spring 容器将在 afterPropertiesSet 自动初始化）
     */
    public static Executor createExecutor(String poolName, AsyncPoolProperties pool, Environment environment) {
        if (pool == null) {
            pool = new AsyncPoolProperties();
        }
        if (isVirtualMode(pool, environment)) {
            return createVirtualExecutor(poolName, pool);
        }
        return createPlatformExecutor(poolName, pool);
    }

    /**
     * 判断当前线程池是否应当启用虚拟线程
     *
     * @param pool        线程池配置
     * @param environment Spring 运行时环境
     * @return 是否启用虚拟线程
     */
    public static boolean isVirtualMode(AsyncPoolProperties pool, Environment environment) {
        if (pool == null) {
            pool = new AsyncPoolProperties();
        }
        AsyncExecutionMode mode = pool.getMode() != null ? pool.getMode() : AsyncExecutionMode.AUTO;
        return switch (mode) {
            case VIRTUAL -> {
                if (Runtime.version().feature() < 21) {
                    log.warn("ateng-boot: 当前 JVM 版本 [{}] 低于 JDK 21，无法使用虚拟线程，线程池将回退为平台线程", Runtime.version().feature());
                    yield false;
                }
                yield true;
            }
            case PLATFORM -> false;
            case AUTO -> environment != null && Threading.VIRTUAL.isActive(environment);
        };
    }

    /**
     * 构建平台线程池实例
     * <p>
     * 注意：作为 Spring 受管 Bean 注册时，由容器生命周期（{@code InitializingBean.afterPropertiesSet}）
     * 自动触发 {@code initialize()}，切勿在此处手动调用，以防御二次初始化风险。
     * 若在脱离 Spring 容器的单测或编程式保底场景下使用，调用方需自行显式调用 {@code initialize()}。
     * </p>
     *
     * @param poolName 线程池逻辑名称（为 null 或空时使用配置类默认前缀）
     * @param pool     单池配置参数
     * @return 已配置但尚未启动底层线程池的 ThreadPoolTaskExecutor
     */
    public static ThreadPoolTaskExecutor createPlatformExecutor(String poolName, AsyncPoolProperties pool) {
        if (pool == null) {
            pool = new AsyncPoolProperties();
        }
        int corePoolSize = pool.getCorePoolSize();
        int maxPoolSize = pool.getMaxPoolSize();
        int queueCapacity = pool.getQueueCapacity();
        if (corePoolSize < 1) {
            throw new IllegalArgumentException("核心线程数 corePoolSize 必须大于等于 1，实际为: " + corePoolSize);
        }
        if (maxPoolSize < corePoolSize) {
            throw new IllegalArgumentException(
                    "最大线程数 maxPoolSize (" + maxPoolSize + ") 不能小于核心线程数 corePoolSize (" + corePoolSize + ")");
        }
        if (queueCapacity < 0) {
            throw new IllegalArgumentException("阻塞队列容量 queueCapacity 不能为负数，实际为: " + queueCapacity);
        }
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setKeepAliveSeconds(resolveSeconds(pool.getKeepAlive(), 60));
        executor.setThreadNamePrefix(pool.resolveThreadNamePrefix(poolName));
        executor.setRejectedExecutionHandler(pool.getRejectedPolicy() != null
                ? pool.getRejectedPolicy().getHandler()
                : new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(pool.isWaitForTasksToCompleteOnShutdown());
        executor.setAwaitTerminationSeconds(resolveSeconds(pool.getAwaitTermination(), 60));
        executor.setTaskDecorator(new ContextCopyingTaskDecorator());
        return executor;
    }

    private static int resolveSeconds(Duration duration, int defaultSeconds) {
        if (duration == null) {
            return defaultSeconds;
        }
        long seconds = Math.max(0L, duration.toSeconds());
        return (int) Math.min(seconds, Integer.MAX_VALUE);
    }

    /**
     * 构建可观测虚拟线程执行器实例（自动统计实时活跃虚拟线程数并挂载上下文透传装饰器）
     *
     * @param poolName 线程池逻辑名称（为 null 或空时使用配置类默认前缀）
     * @param pool     单池配置参数
     * @return 已配置的 {@link ObservableVirtualTaskExecutor} 实例
     * @throws IllegalArgumentException 当 {@code concurrencyLimit == 0} 时抛出（防止阻断全部任务提交）
     */
    public static SimpleAsyncTaskExecutor createVirtualExecutor(String poolName, AsyncPoolProperties pool) {
        if (pool == null) {
            pool = new AsyncPoolProperties();
        }
        if (pool.getConcurrencyLimit() < -1 || pool.getConcurrencyLimit() == 0) {
            throw new IllegalArgumentException(
                    "虚拟线程并发上限 concurrencyLimit 必须为 -1（无界）或正整数，实际为: " + pool.getConcurrencyLimit());
        }
        ObservableVirtualTaskExecutor executor = new ObservableVirtualTaskExecutor();
        executor.setVirtualThreads(true);
        executor.setThreadNamePrefix(pool.resolveVirtualThreadNamePrefix(poolName));
        executor.setTaskDecorator(new ContextCopyingTaskDecorator());
        if (pool.isWaitForTasksToCompleteOnShutdown() && pool.getAwaitTermination() != null) {
            long timeoutMs = Math.max(0L, pool.getAwaitTermination().toMillis());
            executor.setTaskTerminationTimeout(timeoutMs);
        }
        if (pool.getConcurrencyLimit() > 0) {
            executor.setConcurrencyLimit(pool.getConcurrencyLimit());
        }
        return executor;
    }

    /**
     * 构建上下文感知的受管定时调度执行器（默认优雅停机等待 30 秒）
     * 自动挂载 {@link NamedThreadFactory}、取消任务自动移除策略、未捕获异常告警处理与四维上下文透传
     *
     * @param poolName 调度器逻辑名称
     * @param poolSize 核心调度线程数（必须 {@code >= 1}）
     * @return 已配置的 {@link ThreadPoolTaskScheduler}（作为 Spring Bean 注册时自动初始化与销毁；脱离容器使用时需手动调用 {@code initialize()} 与 {@code shutdown()}）
     */
    public static ThreadPoolTaskScheduler createScheduledExecutor(String poolName, int poolSize) {
        return createScheduledExecutor(poolName, poolSize, Duration.ofSeconds(30));
    }

    /**
     * 构建上下文感知的受管定时调度执行器
     * 无论是通过 Spring {@code TaskScheduler} 接口还是通过底层 {@code getScheduledExecutor()} 提交定时/周期任务，
     * 均自动捕获提交线程上下文快照并在每次触发时通过 {@link AsyncContext.ContextScope} 对称恢复与清理
     *
     * @param poolName         调度器逻辑名称
     * @param poolSize         核心调度线程数（必须 {@code >= 1}）
     * @param awaitTermination 容器关闭时等待已触发任务完成的最大超时时间（null 时默认 30 秒）
     * @return 已配置的 {@link ThreadPoolTaskScheduler}
     */
    public static ThreadPoolTaskScheduler createScheduledExecutor(String poolName, int poolSize, Duration awaitTermination) {
        if (poolSize < 1) {
            throw new IllegalArgumentException("定时调度线程池大小 poolSize 必须大于等于 1，实际为: " + poolSize);
        }
        String prefix = StringUtils.hasText(poolName) ? "ateng-sched-" + poolName.trim() + "-" : "ateng-sched-";
        ContextAwareThreadPoolTaskScheduler scheduler = new ContextAwareThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setThreadFactory(new NamedThreadFactory(prefix, true));
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(resolveSeconds(awaitTermination, 30));
        scheduler.setErrorHandler(t -> log.error("ateng-boot: 受管定时调度器 [{}] 执行任务发生未捕获异常", prefix, t));
        return scheduler;
    }

    /**
     * 可观测虚拟线程任务执行器
     * 在 {@link SimpleAsyncTaskExecutor} 基础上维护无锁活跃任务计数器，供 {@link io.github.atengk.boot.core.util.AsyncUtil#getThreadPoolStatus}
     * 实时上报虚拟线程活跃并发度
     */
    public static class ObservableVirtualTaskExecutor extends SimpleAsyncTaskExecutor {

        private final AtomicInteger activeCount = new AtomicInteger(0);

        /**
         * 获取当前正在执行的活跃任务数
         *
         * @return 实时活跃任务数
         */
        public int getActiveCount() {
            return Math.max(0, activeCount.get());
        }

        @Override
        protected void doExecute(Runnable task) {
            activeCount.incrementAndGet();
            try {
                super.doExecute(() -> {
                    try {
                        task.run();
                    } finally {
                        activeCount.decrementAndGet();
                    }
                });
            } catch (Throwable ex) {
                activeCount.decrementAndGet();
                throw ex;
            }
        }
    }

    /**
     * 上下文感知定时任务调度器（内部覆盖底层 ScheduledThreadPoolExecutor 的任务装饰钩子）
     */
    private static final class ContextAwareThreadPoolTaskScheduler extends ThreadPoolTaskScheduler {

        @Override
        protected ScheduledExecutorService createExecutor(int poolSize,
                                                          ThreadFactory threadFactory,
                                                          RejectedExecutionHandler rejectedExecutionHandler) {
            return new ScheduledThreadPoolExecutor(poolSize, threadFactory, rejectedExecutionHandler) {
                @Override
                protected <V> RunnableScheduledFuture<V> decorateTask(Runnable runnable, RunnableScheduledFuture<V> task) {
                    return new ContextPropagatingScheduledFuture<>(task, AsyncContext.capture());
                }

                @Override
                protected <V> RunnableScheduledFuture<V> decorateTask(Callable<V> callable, RunnableScheduledFuture<V> task) {
                    return new ContextPropagatingScheduledFuture<>(task, AsyncContext.capture());
                }
            };
        }
    }

    /**
     * 透传提交线程上下文快照的定时任务句柄装饰器（兼容单次与周期定时任务）
     */
    private static final class ContextPropagatingScheduledFuture<V> implements RunnableScheduledFuture<V> {

        private final RunnableScheduledFuture<V> delegate;
        private final AsyncContext.ContextSnapshot snapshot;

        private ContextPropagatingScheduledFuture(RunnableScheduledFuture<V> delegate, AsyncContext.ContextSnapshot snapshot) {
            this.delegate = delegate;
            this.snapshot = snapshot;
        }

        @Override
        public void run() {
            try (AsyncContext.ContextScope ignored = snapshot.openScope()) {
                delegate.run();
            }
        }

        @Override
        public boolean isPeriodic() {
            return delegate.isPeriodic();
        }

        @Override
        public long getDelay(TimeUnit unit) {
            return delegate.getDelay(unit);
        }

        @Override
        public int compareTo(Delayed other) {
            if (other instanceof ContextPropagatingScheduledFuture<?> wrapped) {
                return delegate.compareTo(wrapped.delegate);
            }
            return delegate.compareTo(other);
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            return delegate.cancel(mayInterruptIfRunning);
        }

        @Override
        public boolean isCancelled() {
            return delegate.isCancelled();
        }

        @Override
        public boolean isDone() {
            return delegate.isDone();
        }

        @Override
        public V get() throws InterruptedException, ExecutionException {
            return delegate.get();
        }

        @Override
        public V get(long timeout, TimeUnit unit) throws InterruptedException, ExecutionException, TimeoutException {
            return delegate.get(timeout, unit);
        }
    }
}
