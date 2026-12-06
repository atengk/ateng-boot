package io.github.atengk.boot.job.snail.drain;

import com.aizuda.snailjob.client.common.event.SnailClientClosedEvent;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.job.snail.aspect.SnailJobContextAspect;
import io.github.atengk.boot.job.snail.properties.SnailJobProperties;
import io.github.atengk.boot.job.snail.retry.aspect.SnailRetryContextAspect;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.Ordered;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

/**
 * GracefulDrainStateMachine 平滑停机排空状态机单元测试
 *
 * @author Ateng
 * @since 2026-10-31
 */
public class GracefulDrainStateMachineTest {

    private SnailJobProperties properties;
    private GracefulDrainStateMachine stateMachine;

    @BeforeEach
    public void setUp() {
        properties = new SnailJobProperties();
        properties.setDrainTimeout(Duration.ofMillis(300));
        stateMachine = new GracefulDrainStateMachine(properties);
    }

    @Test
    public void testLifecycleAndCounters() {
        assertFalse(stateMachine.isRunning());
        stateMachine.start();
        assertTrue(stateMachine.isRunning());
        assertEquals(Integer.MAX_VALUE, stateMachine.getPhase());
        assertTrue(stateMachine.isAutoStartup());
        assertFalse(stateMachine.isDraining());

        assertEquals(1, stateMachine.incrementInFlightJob());
        assertEquals(1, stateMachine.getInFlightJobCount());

        assertEquals(1, stateMachine.incrementInFlightRetry());
        assertEquals(1, stateMachine.getInFlightRetryCount());
        assertEquals(2, stateMachine.getTotalInFlightCount());

        assertEquals(0, stateMachine.decrementInFlightJob());
        assertEquals(0, stateMachine.decrementInFlightRetry());
        assertEquals(0, stateMachine.getTotalInFlightCount());
    }

    @Test
    public void testSmoothDrainExecution() throws Exception {
        stateMachine.start();
        stateMachine.incrementInFlightJob();

        AtomicBoolean completed = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);

        // 异步启动 stop()
        new Thread(() -> {
            stateMachine.stop(() -> {
                completed.set(true);
                latch.countDown();
            });
        }).start();

        // 验证进入排空阶段
        Thread.sleep(50);
        assertTrue(stateMachine.isDraining());
        assertFalse(completed.get());

        // 完成在途任务
        stateMachine.decrementInFlightJob();

        boolean waitSuccess = latch.await(2, TimeUnit.SECONDS);
        assertTrue(waitSuccess);
        assertTrue(completed.get());
        assertFalse(stateMachine.isRunning());
    }

    @Test
    public void testDrainTimeoutHandling() throws Exception {
        properties.setDrainTimeout(Duration.ofMillis(100));
        stateMachine.start();
        stateMachine.incrementInFlightJob(); // 任务始终未释放

        AtomicBoolean completed = new AtomicBoolean(false);
        CountDownLatch latch = new CountDownLatch(1);

        new Thread(() -> {
            stateMachine.stop(() -> {
                completed.set(true);
                latch.countDown();
            });
        }).start();

        boolean waitSuccess = latch.await(2, TimeUnit.SECONDS);
        assertTrue(waitSuccess, "超时后应当强制继续完成后续销毁");
        assertTrue(completed.get());
        assertFalse(stateMachine.isRunning());
    }

    public static class SampleTarget {
        public void executeJob() {
        }

        public void executeRetry() {
        }
    }

    @Test
    public void testJobAspectRejectsWhenDraining() throws NoSuchMethodException {
        stateMachine.setDraining(true);
        SnailJobContextAspect aspect = new SnailJobContextAspect(null, properties, stateMachine, null, null);

        ProceedingJoinPoint pjp = Mockito.mock(ProceedingJoinPoint.class);
        Method method = SampleTarget.class.getMethod("executeJob");
        MethodSignature signature = Mockito.mock(MethodSignature.class);
        when(signature.getMethod()).thenReturn(method);
        when(pjp.getSignature()).thenReturn(signature);
        when(pjp.getTarget()).thenReturn(new SampleTarget());

        BusinessException exception = assertThrows(BusinessException.class, () -> aspect.aroundJob(pjp));
        assertEquals(CommonResultCode.SERVICE_UNAVAILABLE.getCode(), exception.getCode());
        assertTrue(exception.getMessage().contains("平滑停机排空阶段"));
    }

    @Test
    public void testRetryAspectRejectsWhenDraining() throws NoSuchMethodException {
        stateMachine.setDraining(true);
        SnailRetryContextAspect aspect = new SnailRetryContextAspect(stateMachine, null, null);

        ProceedingJoinPoint pjp = Mockito.mock(ProceedingJoinPoint.class);
        Method method = SampleTarget.class.getMethod("executeRetry");
        MethodSignature signature = Mockito.mock(MethodSignature.class);
        when(signature.getMethod()).thenReturn(method);
        when(pjp.getSignature()).thenReturn(signature);
        when(pjp.getTarget()).thenReturn(new SampleTarget());

        BusinessException exception = assertThrows(BusinessException.class, () -> aspect.aroundRetry(pjp));
        assertEquals(CommonResultCode.SERVICE_UNAVAILABLE.getCode(), exception.getCode());
        assertTrue(exception.getMessage().contains("平滑停机排空阶段"));
    }

    @Test
    @DisplayName("测试 PreStop ReadinessState.REFUSING_TRAFFIC 事件触发排空但不提前销毁资源")
    public void testPreStopAvailabilityChangeEventDrainsInFlight() throws Exception {
        properties.setDrainTimeout(Duration.ofSeconds(2));
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean("drainStateMachine", GracefulDrainStateMachine.class, () -> new GracefulDrainStateMachine(properties));
            ctx.refresh();

            GracefulDrainStateMachine machine = ctx.getBean(GracefulDrainStateMachine.class);
            assertTrue(machine.isRunning());
            assertFalse(machine.isPreStopTriggered());
            machine.incrementInFlightJob();

            CountDownLatch preStopDone = new CountDownLatch(1);
            Thread preStopThread = new Thread(() -> {
                AvailabilityChangeEvent.publish(ctx, this, ReadinessState.REFUSING_TRAFFIC);
                preStopDone.countDown();
            });
            try {
                preStopThread.start();

                Thread.sleep(60);
                assertTrue(machine.isPreStopTriggered());
                assertTrue(machine.isDraining());
                assertEquals(1, preStopDone.getCount(), "在途任务未结束前 PreStop 排空应持续等待");

                machine.decrementInFlightJob();
                assertTrue(preStopDone.await(2, TimeUnit.SECONDS));

                AvailabilityChangeEvent.publish(ctx, this, ReadinessState.ACCEPTING_TRAFFIC);
                assertFalse(machine.isDraining());
                assertFalse(machine.isPreStopTriggered());
            } finally {
                preStopThread.join(2000);
            }
        }
    }

    @Test
    @DisplayName("测试 ContextClosedEvent 优先级高于官方关闭监听器，确保先完成排空再关闭底层通道")
    public void testContextClosedDrainsBeforeDefaultOrderedCloseListener() throws Exception {
        properties.setDrainTimeout(Duration.ofSeconds(2));
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicInteger observedInFlightAtCloseListener = new AtomicInteger(-1);
        AtomicBoolean observedDrainingAtCloseListener = new AtomicBoolean(false);

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean("drainStateMachine", GracefulDrainStateMachine.class, () -> new GracefulDrainStateMachine(properties));
            ctx.registerBean("mockOfficialCloseListener", ApplicationListener.class,
                    () -> (ApplicationListener<ContextClosedEvent>) event -> {
                        GracefulDrainStateMachine machine = ctx.getBean(GracefulDrainStateMachine.class);
                        observedInFlightAtCloseListener.set(machine.getTotalInFlightCount());
                        observedDrainingAtCloseListener.set(machine.isDraining());
                        events.add("official-close-listener");
                    });
            ctx.refresh();

            GracefulDrainStateMachine machine = ctx.getBean(GracefulDrainStateMachine.class);
            assertTrue(machine instanceof Ordered);
            assertEquals(Ordered.HIGHEST_PRECEDENCE, ((Ordered) machine).getOrder());
            machine.incrementInFlightJob();

            Thread finisher = new Thread(() -> {
                try {
                    Thread.sleep(80);
                } catch (InterruptedException ignored) {
                }
                events.add("in-flight-job-finished");
                machine.decrementInFlightJob();
            });
            finisher.start();

            ctx.close();
            finisher.join(2000);
        }

        assertEquals(List.of("in-flight-job-finished", "official-close-listener"), events);
        assertTrue(observedDrainingAtCloseListener.get());
        assertEquals(0, observedInFlightAtCloseListener.get());
    }

    @Test
    @DisplayName("测试 cleanupScheduledExecutor 取消残留周期任务且保持 static 池可复用不抛出 RejectedExecutionException")
    public void testCleanupScheduledExecutorCancelsTasksWithoutPermanentShutdown() throws Exception {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "sj-test-cleanup-thread");
            t.setDaemon(true);
            return t;
        });
        ScheduledExecutorService delegated = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sj-test-delegated-thread");
            t.setDaemon(true);
            return t;
        });
        try {
            AtomicInteger ticks = new AtomicInteger(0);
            ScheduledFuture<?> future = executor.scheduleAtFixedRate(ticks::incrementAndGet, 1, 5, TimeUnit.SECONDS);
            assertFalse(future.isCancelled());

            int cancelled = GracefulDrainStateMachine.cleanupScheduledExecutor(executor);
            assertTrue(cancelled >= 1);
            assertTrue(future.isCancelled());
            assertFalse(executor.isShutdown(), "不可永久 shutdown static final 池以免污染同 JVM 后续上下文");

            CountDownLatch reuseLatch = new CountDownLatch(1);
            executor.schedule(reuseLatch::countDown, 10, TimeUnit.MILLISECONDS);
            assertTrue(reuseLatch.await(2, TimeUnit.SECONDS));

            assertDoesNotThrow(() -> GracefulDrainStateMachine.cleanupScheduledExecutor(delegated));
            assertFalse(delegated.isShutdown(), "包装型执行器在无反射权限下亦不得永久 shutdown");
        } finally {
            executor.shutdownNow();
            delegated.shutdownNow();
        }
    }

    @Test
    @DisplayName("测试 SnailClientClosedEvent 触发幂等资源清理且后续 SmartLifecycle.stop 安全完成")
    public void testSnailClientClosedEventTriggersIdempotentTeardown() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean("drainStateMachine", GracefulDrainStateMachine.class, () -> new GracefulDrainStateMachine(properties));
            ctx.refresh();

            GracefulDrainStateMachine machine = ctx.getBean(GracefulDrainStateMachine.class);
            assertTrue(machine.isRunning());

            assertDoesNotThrow(() -> ctx.publishEvent(new SnailClientClosedEvent()));
            assertDoesNotThrow(() -> machine.stop(() -> {}));
            assertFalse(machine.isRunning());
        }
    }
}
