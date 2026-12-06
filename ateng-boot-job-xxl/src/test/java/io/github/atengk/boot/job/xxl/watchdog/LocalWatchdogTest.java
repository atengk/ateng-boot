package io.github.atengk.boot.job.xxl.watchdog;

import com.xxl.job.core.context.XxlJobContext;
import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.job.xxl.event.JobTimeoutEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * XXL-Job 本地硬超时看门狗单测
 *
 * @author Ateng
 * @since 2026-10-31
 */
class LocalWatchdogTest {

    private LocalWatchdog watchdog;
    private AtomicReference<JobTimeoutEvent> capturedEvent;
    private CountDownLatch eventLatch;

    @BeforeEach
    void setUp() {
        capturedEvent = new AtomicReference<>();
        eventLatch = new CountDownLatch(1);
        ApplicationEventPublisher eventPublisher = event -> {
            if (event instanceof JobTimeoutEvent timeoutEvent) {
                capturedEvent.set(timeoutEvent);
                eventLatch.countDown();
            }
        };
        watchdog = new LocalWatchdog(eventPublisher);
    }

    @AfterEach
    void tearDown() {
        if (watchdog != null) {
            watchdog.destroy();
        }
    }

    @Test
    @DisplayName("测试正常完成的任务：看门狗取消后不触发中断也不发布超时事件")
    void testNormalExecutionNoInterruption() throws InterruptedException {
        JobExecutionMetadata metadata = new JobExecutionMetadata(1L, "quickJob", 1001L, "trace-1", "tenant-1");
        LocalWatchdog.WatchdogSession session = watchdog.startWatch(Thread.currentThread(), Duration.ofMillis(500), metadata);

        // 快速模拟业务完成
        Thread.sleep(50);
        session.cancel();

        // 等待看门狗周期过后验证无中断、无超时事件
        Thread.sleep(600);
        assertThat(session.isTimedOut()).isFalse();
        assertThat(capturedEvent.get()).isNull();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    @DisplayName("测试超时任务：看门狗精准触发 Thread.interrupt() 强中断并广播 JobTimeoutEvent 事件")
    void testTimeoutTriggersInterruptionAndEvent() throws InterruptedException {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean wasInterrupted = new AtomicBoolean(false);

        Thread worker = new Thread(() -> {
            JobExecutionMetadata metadata = new JobExecutionMetadata(99L, "slowJob", 8888L, "trace-888", "tenant-999");
            LocalWatchdog.WatchdogSession session = watchdog.startWatch(Thread.currentThread(), Duration.ofMillis(200), metadata);
            try {
                // 模拟长时间阻塞
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                wasInterrupted.set(true);
            } finally {
                session.cancel();
                latch.countDown();
            }
        }, "test-worker-thread");

        worker.start();
        boolean finished = latch.await(2000, TimeUnit.MILLISECONDS);

        assertThat(finished).isTrue();
        assertThat(wasInterrupted.get()).isTrue();

        // 等待并校验超时事件已发布接收
        boolean eventReceived = eventLatch.await(2000, TimeUnit.MILLISECONDS);
        assertThat(eventReceived).isTrue();

        // 校验广播发布的超时事件详情
        JobTimeoutEvent event = capturedEvent.get();
        assertThat(event).isNotNull();
        assertThat(event.getJobId()).isEqualTo(99L);
        assertThat(event.getJobName()).isEqualTo("slowJob");
        assertThat(event.getLogId()).isEqualTo(8888L);
        assertThat(event.getTraceId()).isEqualTo("trace-888");
        assertThat(event.getTenantId()).isEqualTo("tenant-999");
        assertThat(event.getThreadName()).isEqualTo("test-worker-thread");
        assertThat(event.getTimeout()).isEqualTo(Duration.ofMillis(200));
        assertThat(event.getExecutionDuration().toMillis()).isGreaterThanOrEqualTo(150);
    }

    @Test
    @DisplayName("测试时间轮回调透传并还原 XxlJobContext：真实写入 handleCode=502 与红色超时日志且不污染看门狗线程")
    void testWatchdogTimeoutWritesXxlJobHelperHandleTimeoutAndLog(@TempDir Path tempDir) throws Exception {
        Path logFile = tempDir.resolve("watchdog-timeout.log");
        XxlJobContext jobContext = new XxlJobContext(301L, "", 9001L, System.currentTimeMillis(), logFile.toString(), 0, 1);

        CountDownLatch latch = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            XxlJobContext.setXxlJobContext(jobContext);
            JobExecutionMetadata metadata = new JobExecutionMetadata(301L, "logTimeoutJob", 9001L, "trace-wd-log", "tenant-wd");
            LocalWatchdog.WatchdogSession session = watchdog.startWatch(Thread.currentThread(), Duration.ofMillis(120), metadata, jobContext);
            try {
                Thread.sleep(2000);
            } catch (InterruptedException ignored) {
            } finally {
                session.cancel();
                XxlJobContext.setXxlJobContext(null);
                latch.countDown();
            }
        }, "test-wd-worker");

        worker.start();
        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(eventLatch.await(2, TimeUnit.SECONDS)).isTrue();

        assertThat(jobContext.getHandleCode()).isEqualTo(XxlJobContext.HANDLE_CODE_TIMEOUT);
        assertThat(jobContext.getHandleMsg()).contains("任务执行本地硬超时");
        assertThat(Files.exists(logFile)).isTrue();
        String logContent = Files.readString(logFile);
        assertThat(logContent).contains("[LOCAL-WATCHDOG]");
    }

    @Test
    @DisplayName("构造期带 XxlJobContext 时时间轮线程仍彻底干净，且后续 null 上下文超时零串染前序日志")
    void testEagerCleanWatchdogPreventsInheritableThreadLocalLeakage(@TempDir Path tempDir) throws Exception {
        Path logFile1 = tempDir.resolve("wd-isolated-1.log");
        XxlJobContext jobContext1 = new XxlJobContext(401L, "", 9101L, System.currentTimeMillis(), logFile1.toString(), 0, 1);

        List<XxlJobContext> seenOnWatchdogThread = java.util.Collections.synchronizedList(new ArrayList<>());
        CountDownLatch event1Latch = new CountDownLatch(1);
        CountDownLatch event2Latch = new CountDownLatch(1);

        ApplicationEventPublisher isolatedPublisher = event -> {
            if (event instanceof JobTimeoutEvent timeoutEvent) {
                // 在时间轮回调前段采样当前线程 XxlJobContext，验证预启动清零与前态还原后始终为 null
                seenOnWatchdogThread.add(XxlJobContext.getXxlJobContext());
                if ("isolatedJob1".equals(timeoutEvent.getJobName())) {
                    event1Latch.countDown();
                } else if ("isolatedNullJob2".equals(timeoutEvent.getJobName())) {
                    event2Latch.countDown();
                }
            }
        };

        // 刻意在当前线程持有 jobContext1 的状态下构造 LocalWatchdog，验证不通过 InheritableThreadLocal 继承污染
        XxlJobContext.setXxlJobContext(jobContext1);
        LocalWatchdog isolatedWatchdog = new LocalWatchdog(isolatedPublisher);
        try {
            CountDownLatch worker1Done = new CountDownLatch(1);
            Thread worker1 = new NamedThreadFactory("wd-isolated-1", false).newThread(() -> {
                LocalWatchdog.WatchdogSession session = isolatedWatchdog.startWatch(
                        Thread.currentThread(),
                        Duration.ofMillis(100),
                        new JobExecutionMetadata(401L, "isolatedJob1", 9101L, "tr-1", "tn-1"),
                        jobContext1
                );
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ignored) {
                } finally {
                    session.cancel();
                    worker1Done.countDown();
                }
            });
            worker1.start();
            assertThat(worker1Done.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(event1Latch.await(2, TimeUnit.SECONDS)).isTrue();

            assertThat(jobContext1.getHandleCode()).isEqualTo(XxlJobContext.HANDLE_CODE_TIMEOUT);
            String afterFirstLog = Files.readString(logFile1);
            assertThat(afterFirstLog.split("\\[LOCAL-WATCHDOG\\]", -1)).hasSize(2);

            // 保持主线程仍持有 jobContext1，显式以 jobContext=null 触发第二次超时，验证既不拾取主线程也不串染任务 1
            CountDownLatch worker2Done = new CountDownLatch(1);
            Thread worker2 = new NamedThreadFactory("wd-isolated-2", false).newThread(() -> {
                LocalWatchdog.WatchdogSession session = isolatedWatchdog.startWatch(
                        Thread.currentThread(),
                        Duration.ofMillis(100),
                        new JobExecutionMetadata(402L, "isolatedNullJob2", 9102L, "tr-2", null),
                        null
                );
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException ignored) {
                } finally {
                    session.cancel();
                    worker2Done.countDown();
                }
            });
            worker2.start();
            assertThat(worker2Done.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(event2Latch.await(2, TimeUnit.SECONDS)).isTrue();

            assertThat(seenOnWatchdogThread).hasSize(2);
            assertThat(seenOnWatchdogThread).containsOnlyNulls();
            String afterSecondLog = Files.readString(logFile1);
            assertThat(afterSecondLog.split("\\[LOCAL-WATCHDOG\\]", -1)).hasSize(2);
        } finally {
            isolatedWatchdog.destroy();
            XxlJobContext.setXxlJobContext(null);
        }
    }

}
