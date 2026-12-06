package io.github.atengk.boot.job.snail.drain;

import com.aizuda.snailjob.client.common.event.SnailClientClosedEvent;
import com.aizuda.snailjob.client.common.rpc.client.grpc.GrpcChannel;
import com.aizuda.snailjob.client.job.core.cache.ThreadPoolCache;
import io.github.atengk.boot.job.snail.properties.SnailJobProperties;
import io.grpc.ManagedChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.core.Ordered;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * SnailJob 执行器三阶平滑停机排空状态机
 *
 * <p>整合 K8s {@code PreStop} 探针拒流事件（{@link ReadinessState#REFUSING_TRAFFIC}）与最高优先级
 * {@link ContextClosedEvent}，严格保证在官方 {@code SnailJobCloseListener} 关闭底层 RPC 通道之前完成三阶停机排空协议：
 * <ol>
 *     <li><b>阶段一：平滑离线标记 (Offline Mark)</b>：标记 {@code draining = true}，切面立即拦截并拒绝新调度与新重试任务接入；</li>
 *     <li><b>阶段二：在途任务排空 (In-Flight Drain)</b>：轮询等待在途调度与重试任务在 {@code drainTimeout} 阈值内平滑处理完毕；</li>
 *     <li><b>阶段三：物理连接销毁与残留周期线程清理 (Resource Teardown)</b>：在官方关闭事件及停机收尾阶段安全释放 gRPC 通道与静态周期调度任务。</li>
 * </ol></p>
 *
 * @author Ateng
 * @since 2026-10-31
 */
public class GracefulDrainStateMachine implements SmartLifecycle, DisposableBean, SmartApplicationListener, ApplicationContextAware, Ordered {

    private static final Logger log = LoggerFactory.getLogger(GracefulDrainStateMachine.class);

    private static final List<String> OFFICIAL_SCHEDULED_EXECUTOR_CLASSES = List.of(
            "com.aizuda.snailjob.client.common.handler.ClientRegister",
            "com.aizuda.snailjob.client.common.rpc.client.grpc.SnailJobGrpcClient",
            "com.aizuda.snailjob.client.common.handler.SyncRemoteConfig"
    );

    private final SnailJobProperties properties;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean draining = new AtomicBoolean(false);
    private final AtomicBoolean preStopTriggered = new AtomicBoolean(false);
    private final AtomicBoolean drained = new AtomicBoolean(false);
    private final AtomicBoolean resourcesTornDown = new AtomicBoolean(false);

    private final AtomicInteger inFlightJobCount = new AtomicInteger(0);
    private final AtomicInteger inFlightRetryCount = new AtomicInteger(0);
    private final ReentrantLock drainLock = new ReentrantLock();

    private volatile ApplicationContext applicationContext;

    public GracefulDrainStateMachine(SnailJobProperties properties) {
        this.properties = properties != null ? properties : new SnailJobProperties();
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public boolean supportsEventType(Class<? extends ApplicationEvent> eventType) {
        if (eventType == null) {
            return false;
        }
        return AvailabilityChangeEvent.class.isAssignableFrom(eventType)
                || ContextClosedEvent.class.isAssignableFrom(eventType)
                || SnailClientClosedEvent.class.isAssignableFrom(eventType);
    }

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        if (event instanceof AvailabilityChangeEvent<?> availabilityEvent) {
            if (ReadinessState.REFUSING_TRAFFIC.equals(availabilityEvent.getState())) {
                triggerPreStopDrain();
            } else if (ReadinessState.ACCEPTING_TRAFFIC.equals(availabilityEvent.getState())) {
                resetDrainFlags();
            }
        } else if (event instanceof ContextClosedEvent closedEvent) {
            if (this.applicationContext == null || closedEvent.getApplicationContext() == this.applicationContext) {
                log.info(">>>>> [ContextClosedEvent/高优先级前置排空] 优先于官方关闭监听器执行在途任务排空...");
                executePhaseOneAndTwo();
            }
        } else if (event instanceof SnailClientClosedEvent) {
            log.info(">>>>> [SnailClientClosedEvent/停机收尾] 触发底层物理通道与官方周期调度器清理...");
            teardownResourcesOnce();
        }
    }

    private void resetDrainFlags() {
        draining.set(false);
        preStopTriggered.set(false);
        drained.set(false);
    }

    /**
     * 触发 PreStop 流量摘除与在途任务预排空（不提前销毁 RPC 通道，保障在途任务顺利上报结果）
     */
    public void triggerPreStopDrain() {
        preStopTriggered.set(true);
        log.info(">>>>> [PreStop/流量拒接] 检测到 ReadinessState.REFUSING_TRAFFIC，立即拒绝新任务并等待在途任务排空...");
        executePhaseOneAndTwo();
    }

    /**
     * 判断是否已触发 PreStop 拒流排空
     *
     * @return 若已触发 PreStop 返回 true
     */
    public boolean isPreStopTriggered() {
        return preStopTriggered.get();
    }

    /**
     * 判断当前是否已处于停机排空状态
     *
     * @return 若处于排空阶段返回 true
     */
    public boolean isDraining() {
        return draining.get();
    }

    /**
     * 显式设置停机排空状态 (主要用于测试或编程式受管触发)
     *
     * @param draining 是否排空中
     */
    public void setDraining(boolean draining) {
        this.draining.set(draining);
        if (!draining) {
            this.preStopTriggered.set(false);
            this.drained.set(false);
        }
    }

    /**
     * 递增在途调度任务计数
     *
     * @return 递增后的计数值
     */
    public int incrementInFlightJob() {
        return inFlightJobCount.incrementAndGet();
    }

    /**
     * 递减在途调度任务计数
     *
     * @return 递减后的计数值
     */
    public int decrementInFlightJob() {
        return inFlightJobCount.decrementAndGet();
    }

    /**
     * 获取当前在途调度任务数
     *
     * @return 在途调度任务计数
     */
    public int getInFlightJobCount() {
        return inFlightJobCount.get();
    }

    /**
     * 递增在途重试任务计数
     *
     * @return 递增后的计数值
     */
    public int incrementInFlightRetry() {
        return inFlightRetryCount.incrementAndGet();
    }

    /**
     * 递减在途重试任务计数
     *
     * @return 递减后的计数值
     */
    public int decrementInFlightRetry() {
        return inFlightRetryCount.decrementAndGet();
    }

    /**
     * 获取当前在途重试任务数
     *
     * @return 在途重试任务计数
     */
    public int getInFlightRetryCount() {
        return inFlightRetryCount.get();
    }

    /**
     * 获取所有在途总任务计数 (调度 + 重试)
     *
     * @return 总在途计数
     */
    public int getTotalInFlightCount() {
        return inFlightJobCount.get() + inFlightRetryCount.get();
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            draining.set(false);
            preStopTriggered.set(false);
            drained.set(false);
            resourcesTornDown.set(false);
            log.info("SnailJob 平滑停机排空状态机已启动就绪 (drainTimeout: {})",
                    properties.getDrainTimeout() != null ? properties.getDrainTimeout() : Duration.ofSeconds(30));
        }
    }

    @Override
    public void stop(Runnable callback) {
        if (!running.get()) {
            if (callback != null) {
                callback.run();
            }
            return;
        }

        drainLock.lock();
        try {
            if (running.get()) {
                log.info(">>>>>>>>>>> 触发 SnailJob 三阶平滑停机排空协议 <<<<<<<<<<<");
                executePhaseOneAndTwo();
                teardownResourcesOnce();
                running.set(false);
                log.info(">>>>>>>>>>> SnailJob 执行器三阶平滑停机排空完成 <<<<<<<<<<<");
            }
        } finally {
            if (drainLock.isHeldByCurrentThread()) {
                drainLock.unlock();
            }
        }

        if (callback != null) {
            callback.run();
        }
    }

    private void executePhaseOneAndTwo() {
        // 阶段一：立即平滑离线标记，确保锁定前亦不放行新调度接入
        if (draining.compareAndSet(false, true)) {
            log.info(">>>>> [阶段一/平滑离线] SnailJob 执行器已进入停机排空阶段，拒绝接收新任务与重试。");
        }

        drainLock.lock();
        try {
            draining.set(true);
            // 阶段二：在途任务与重试排空（若新增在途任务尚未排空则继续执行等待）
            if (!drained.get() || getTotalInFlightCount() > 0) {
                drainInFlightTasks();
                drained.set(true);
            }
        } finally {
            if (drainLock.isHeldByCurrentThread()) {
                drainLock.unlock();
            }
        }
    }

    private void teardownResourcesOnce() {
        drainLock.lock();
        try {
            if (resourcesTornDown.compareAndSet(false, true)) {
                teardownGrpcChannel();
                stopOfficialScheduledExecutors();
            }
        } finally {
            if (drainLock.isHeldByCurrentThread()) {
                drainLock.unlock();
            }
        }
    }

    @Override
    public void stop() {
        stop(() -> {});
    }

    @Override
    public void destroy() {
        stop(() -> {});
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        // 返回 Integer.MAX_VALUE，确保停机时最优先触发生命周期排空
        return Integer.MAX_VALUE;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    /**
     * 等待所有在途调度与重试任务平滑执行完毕
     */
    private void drainInFlightTasks() {
        Duration timeout = (properties != null && properties.getDrainTimeout() != null)
                ? properties.getDrainTimeout()
                : Duration.ofSeconds(30);

        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        log.info(">>>>> [阶段二/排空等待] 正在等待在途任务排空，最长等待超时时限: {} 秒，当前在途: [Job={}, Retry={}]",
                timeout.toSeconds(), inFlightJobCount.get(), inFlightRetryCount.get());

        while (System.nanoTime() < deadlineNanos) {
            boolean jobsDrained = inFlightJobCount.get() <= 0;
            boolean retriesDrained = inFlightRetryCount.get() <= 0;
            boolean poolsIdle = areThreadPoolsIdle();

            if (jobsDrained && retriesDrained && poolsIdle) {
                log.info(">>>>> [阶段二/排空完成] 所有在途调度与重试任务已平滑执行完毕并排空。");
                return;
            }

            try {
                TimeUnit.MILLISECONDS.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn(">>>>> [阶段二/排空中断] 等待排空期间线程收到中断信号，提前终止等待");
                return;
            }
        }

        log.warn(">>>>> [阶段二/排空超时] 达到最大等待阈值 {} 秒，仍有未完成在途任务: [Job={}, Retry={}]，强制推进后续资源销毁",
                timeout.toSeconds(), inFlightJobCount.get(), inFlightRetryCount.get());
    }

    /**
     * 探测 SnailJob 内部任务线程池是否全部空闲
     */
    private boolean areThreadPoolsIdle() {
        try {
            Field field = ThreadPoolCache.class.getDeclaredField("CACHE_THREAD_POOL");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            ConcurrentHashMap<Long, ThreadPoolExecutor> map = (ConcurrentHashMap<Long, ThreadPoolExecutor>) field.get(null);
            if (map != null && !map.isEmpty()) {
                for (ThreadPoolExecutor executor : map.values()) {
                    if (executor != null && !executor.isShutdown() && (executor.getActiveCount() > 0 || !executor.getQueue().isEmpty())) {
                        return false;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    /**
     * 优雅关闭 SnailJob Netty / gRPC 物理通信通道
     */
    private void teardownGrpcChannel() {
        try {
            Field channelField = GrpcChannel.class.getDeclaredField("channel");
            channelField.setAccessible(true);
            Object chan = channelField.get(null);
            if (chan instanceof ManagedChannel managedChannel) {
                if (!managedChannel.isShutdown()) {
                    log.info(">>>>> [阶段三/连接销毁] 正在优雅关闭 Netty / gRPC ManagedChannel 通道...");
                    managedChannel.shutdown();
                    if (!managedChannel.awaitTermination(3, TimeUnit.SECONDS)) {
                        log.warn(">>>>> [阶段三/连接强制销毁] gRPC 通道未在时限内终止，执行强制 shutdownNow()");
                        managedChannel.shutdownNow();
                    }
                    log.info(">>>>> [阶段三/连接销毁] Netty / gRPC 物理通道关闭完成。");
                }
            }
        } catch (Throwable t) {
            log.debug("Netty/gRPC channel 关闭探测与销毁: {}", t.getMessage());
        }
    }

    /**
     * 安全取消官方客户端静态定时调度器中的残留周期任务（禁止调用 shutdownNow，防止同 JVM 多上下文复用抛出 RejectedExecutionException）
     */
    private void stopOfficialScheduledExecutors() {
        for (String className : OFFICIAL_SCHEDULED_EXECUTOR_CLASSES) {
            cleanupStaticScheduledExecutor(className, "SCHEDULE_EXECUTOR");
        }
    }

    private void cleanupStaticScheduledExecutor(String className, String fieldName) {
        try {
            Class<?> clazz = Class.forName(className, false, getClass().getClassLoader());
            Field field = clazz.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object target = field.get(null);
            if (target instanceof ScheduledExecutorService scheduledExecutor) {
                int cancelled = cleanupScheduledExecutor(scheduledExecutor);
                if (cancelled > 0) {
                    log.info(">>>>> [阶段三/周期任务清理] 已安全取消 {}.{} 中 {} 个残留周期任务",
                            clazz.getSimpleName(), fieldName, cancelled);
                }
            }
        } catch (Throwable t) {
            log.debug("探测清理官方静态调度器 {}.{} 跳过: {}", className, fieldName, t.getMessage());
        }
    }

    /**
     * 取消并清理周期调度器队列中的待执行任务且允许核心线程空闲回收，同时保持执行器本身处于可复用开启状态
     *
     * @param executor 定时调度执行器
     * @return 成功取消的任务数量
     */
    public static int cleanupScheduledExecutor(ScheduledExecutorService executor) {
        if (executor == null || executor.isShutdown()) {
            return 0;
        }
        ScheduledThreadPoolExecutor stpe = unwrapScheduledThreadPoolExecutor(executor);
        if (stpe == null || stpe.isShutdown()) {
            return 0;
        }
        int cancelled = 0;
        BlockingQueue<Runnable> queue = stpe.getQueue();
        if (queue != null && !queue.isEmpty()) {
            List<Runnable> snapshot = new ArrayList<>(queue);
            for (Runnable task : snapshot) {
                if (task instanceof Future<?> future && !future.isDone() && future.cancel(false)) {
                    cancelled++;
                }
            }
        }
        stpe.purge();
        stpe.setKeepAliveTime(10, TimeUnit.MILLISECONDS);
        stpe.allowCoreThreadTimeOut(true);
        return cancelled;
    }

    private static ScheduledThreadPoolExecutor unwrapScheduledThreadPoolExecutor(ScheduledExecutorService executor) {
        if (executor instanceof ScheduledThreadPoolExecutor stpe) {
            return stpe;
        }
        Class<?> current = executor.getClass();
        while (current != null && current != Object.class) {
            try {
                Field delegateField = current.getDeclaredField("e");
                delegateField.setAccessible(true);
                Object inner = delegateField.get(executor);
                if (inner instanceof ScheduledThreadPoolExecutor stpe) {
                    return stpe;
                }
                if (inner instanceof ScheduledExecutorService nested && nested != executor) {
                    return unwrapScheduledThreadPoolExecutor(nested);
                }
                return null;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            } catch (Throwable ex) {
                log.debug("无法反射解包定时执行器 [{}]，跳过静态周期任务取消以保持同 JVM 上下文可复用: {}",
                        executor.getClass().getName(), ex.getMessage());
                return null;
            }
        }
        return null;
    }
}
