package io.github.atengk.boot.job.local;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.job.local.actuator.LocalJobEndpoint;
import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.config.AtengJobLocalAutoConfiguration;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobClusterLockRenewFailedEvent;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobLockHandle;
import io.github.atengk.boot.job.local.metrics.LocalJobMetricsBinder;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.model.LocalJobRuntimeInfo;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.storage.InMemoryJobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.InMemoryJobMetadataRepository;
import io.github.atengk.boot.job.local.template.DefaultLocalJobTemplate;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 集群锁 Watchdog 自动续期、调度池非阻塞解耦、triggerAsync 异步触发与运行态自省测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("LocalJob Watchdog 锁续期、非阻塞调度与 triggerAsync 测试")
class LocalJobWatchdogAndAsyncTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("集群锁 Watchdog 自动续期：周期调用 renew、结束确定性停止并解锁")
    void testClusterLockAutoRenewWatchdogLifecycle() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.initialize();

        ThreadPoolTaskExecutor worker = new ThreadPoolTaskExecutor();
        worker.setCorePoolSize(2);
        worker.setMaxPoolSize(2);
        worker.initialize();

        try {
            AtomicInteger renewCount = new AtomicInteger(0);
            AtomicBoolean unlocked = new AtomicBoolean(false);
            JobClusterLockProvider lockProvider = new JobClusterLockProvider() {
                @Override
                public JobLockHandle tryLock(String jobName, Duration leaseTime) {
                    return JobLockHandle.success(jobName, "node-1@owner", Instant.now().plus(leaseTime));
                }

                @Override
                public boolean unlock(JobLockHandle handle) {
                    unlocked.set(true);
                    return true;
                }

                @Override
                public boolean renew(JobLockHandle handle, Duration leaseTime) {
                    renewCount.incrementAndGet();
                    return true;
                }

                @Override
                public String getProviderName() {
                    return "CUSTOM";
                }
            };

            JobLocalProperties properties = new JobLocalProperties();
            properties.getClusterLock().setAutoRenew(true);
            LocalJobRegistry registry = new LocalJobRegistry(
                    scheduler, worker, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                    lockProvider, properties);

            registry.register(JobDefinition.builder()
                    .jobName("autoRenewLongJob")
                    .triggerType(TriggerType.MANUAL)
                    .clusterLock(true)
                    .clusterLockLeaseTime(Duration.ofMillis(180))
                    .build(), ctx -> {
                Thread.sleep(320);
                return JobResult.success("done");
            });

            JobResult result = registry.trigger("autoRenewLongJob", null);
            assertThat(result.isSuccess()).isTrue();
            assertThat(renewCount.get()).isGreaterThanOrEqualTo(2);
            assertThat(unlocked.get()).isTrue();

            int countAfterDone = renewCount.get();
            Thread.sleep(150);
            // 任务结束释放锁后，Watchdog 必须已停止，绝不再继续续期
            assertThat(renewCount.get()).isEqualTo(countAfterDone);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            worker.shutdown();
            scheduler.shutdown();
        }
    }

    @Test
    @DisplayName("Watchdog 续期失败：默认保守不强杀但发事件与指标；开启 interruptOnRenewFailure 则中断 Worker")
    void testAutoRenewFailureEventMetricsAndOptionalInterrupt() throws Exception {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.initialize();

        ThreadPoolTaskExecutor worker = new ThreadPoolTaskExecutor();
        worker.setCorePoolSize(2);
        worker.setMaxPoolSize(2);
        worker.initialize();

        try {
            SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
            List<JobClusterLockRenewFailedEvent> failedEvents = new CopyOnWriteArrayList<>();

            JobClusterLockProvider failingRenewLock = new JobClusterLockProvider() {
                @Override
                public JobLockHandle tryLock(String jobName, Duration leaseTime) {
                    return JobLockHandle.success(jobName, "node-1@owner", Instant.now().plus(leaseTime));
                }

                @Override
                public boolean unlock(JobLockHandle handle) {
                    return true;
                }

                @Override
                public boolean renew(JobLockHandle handle, Duration leaseTime) {
                    return false;
                }
            };

            // 1. 默认不中断模式：发布事件、记录指标，但允许任务正常落库完成
            JobLocalProperties conservativeProps = new JobLocalProperties();
            conservativeProps.getClusterLock().setInterruptOnRenewFailure(false);

            LocalJobRegistry conservativeRegistry = new LocalJobRegistry(
                    scheduler, worker, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                    failingRenewLock, conservativeProps);
            LocalJobMetricsBinder binder = new LocalJobMetricsBinder(conservativeRegistry, meterRegistry);
            conservativeRegistry.setApplicationEventPublisher(ev -> {
                if (ev instanceof JobClusterLockRenewFailedEvent e) {
                    failedEvents.add(e);
                    binder.onJobClusterLockRenewFailed(e);
                }
            });

            AtomicBoolean interruptedDefault = new AtomicBoolean(false);
            conservativeRegistry.register(JobDefinition.builder()
                    .jobName("renewFailConservative")
                    .triggerType(TriggerType.MANUAL)
                    .clusterLock(true)
                    .clusterLockLeaseTime(Duration.ofMillis(150))
                    .build(), ctx -> {
                try {
                    Thread.sleep(220);
                } catch (InterruptedException ie) {
                    interruptedDefault.set(true);
                    Thread.currentThread().interrupt();
                }
                return JobResult.success("finished");
            });

            JobResult conservativeRes = conservativeRegistry.trigger("renewFailConservative", null);
            assertThat(conservativeRes.isSuccess()).isTrue();
            assertThat(interruptedDefault.get()).isFalse();
            assertThat(failedEvents).isNotEmpty();
            Counter counter = meterRegistry.find(LocalJobMetricsBinder.METRIC_CLUSTER_LOCK_RENEW_FAILED)
                    .tag("jobName", "renewFailConservative")
                    .counter();
            assertThat(counter).isNotNull();
            assertThat(counter.count()).isGreaterThanOrEqualTo(1.0);

            // 2. 开启 interruptOnRenewFailure=true：失锁时立即中断 Worker（等待 Worker 实际进入执行体后再令续期失败，消除高负载抢跑抖动）
            AtomicBoolean workerEnteredStrict = new AtomicBoolean(false);
            JobClusterLockProvider gatedFailingRenewLock = new JobClusterLockProvider() {
                @Override
                public JobLockHandle tryLock(String jobName, Duration leaseTime) {
                    return JobLockHandle.success(jobName, "node-1@owner", Instant.now().plus(leaseTime));
                }

                @Override
                public boolean unlock(JobLockHandle handle) {
                    return true;
                }

                @Override
                public boolean renew(JobLockHandle handle, Duration leaseTime) {
                    return !workerEnteredStrict.get();
                }
            };
            JobLocalProperties strictProps = new JobLocalProperties();
            strictProps.getClusterLock().setInterruptOnRenewFailure(true);
            LocalJobRegistry strictRegistry = new LocalJobRegistry(
                    scheduler, worker, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                    gatedFailingRenewLock, strictProps);
            AtomicBoolean interruptedStrict = new AtomicBoolean(false);
            CountDownLatch interruptedLatch = new CountDownLatch(1);
            strictRegistry.register(JobDefinition.builder()
                    .jobName("renewFailInterrupt")
                    .triggerType(TriggerType.MANUAL)
                    .clusterLock(true)
                    .clusterLockLeaseTime(Duration.ofMillis(150))
                    .build(), ctx -> {
                workerEnteredStrict.set(true);
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ie) {
                    interruptedStrict.set(true);
                    interruptedLatch.countDown();
                    throw ie;
                }
                return JobResult.success("unexpected");
            });

            JobResult strictRes = strictRegistry.trigger("renewFailInterrupt", null);
            assertThat(strictRes.isSuccess()).isFalse();
            assertThat(interruptedLatch.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(interruptedStrict.get()).isTrue();
        } finally {
            worker.shutdown();
            scheduler.shutdown();
        }
    }

    @Test
    @DisplayName("调度池非阻塞解耦：单线程调度器运行长任务期间同节点短周期 Cron 仍准点触发，且 FIXED_DELAY 保持完成后延迟")
    void testNonBlockingSchedulerAndFixedDelaySemantics() throws Exception {
        contextRunner
                .withUserConfiguration(NonBlockingScheduleConfig.class)
                .withPropertyValues(
                        "ateng.boot.job.local.pool-size=1",
                        "ateng.boot.job.local.worker.core-pool-size=3",
                        "ateng.boot.job.local.worker.max-pool-size=4"
                )
                .run(context -> {
                    NonBlockingTasks tasks = context.getBean(NonBlockingTasks.class);
                    // 等待长任务进入执行中
                    assertThat(tasks.slowStartedLatch.await(2, TimeUnit.SECONDS)).isTrue();
                    // 虽然调度池 pool-size=1 且长任务持续阻塞 1.5s，但短周期 Cron 仍能在 Worker 上多次触发
                    assertThat(tasks.fastCronLatch.await(3, TimeUnit.SECONDS)).isTrue();
                    // FIXED_DELAY（执行 120ms + 延迟 100ms）相邻两次开始间隔必须 >= 180ms
                    assertThat(tasks.fixedDelayLatch.await(3, TimeUnit.SECONDS)).isTrue();
                    assertThat(tasks.fixedDelayStarts.size()).isGreaterThanOrEqualTo(2);
                    long gapMs = Duration.between(tasks.fixedDelayStarts.get(0), tasks.fixedDelayStarts.get(1)).toMillis();
                    assertThat(gapMs).isGreaterThanOrEqualTo(180L);

                    tasks.slowReleaseLatch.countDown();
                });
    }

    @Test
    @DisplayName("triggerAsync 上下文透传、Actuator triggerAsync、满队拒绝、审计 nodeId/tenantId 与 getRuntimeInfo()")
    void testTriggerAsyncRuntimeInfoAndAuditDimensions() throws Exception {
        contextRunner
                .withUserConfiguration(AsyncAndRuntimeConfig.class)
                .withPropertyValues(
                        "spring.application.name=billing-svc",
                        "ateng.boot.job.local.node-id=billing-node-01",
                        "ateng.boot.job.local.zone=Asia/Shanghai",
                        "ateng.boot.job.local.worker.core-pool-size=1",
                        "ateng.boot.job.local.worker.max-pool-size=1",
                        "ateng.boot.job.local.worker.queue-capacity=1"
                )
                .run(context -> {
                    LocalJobTemplate template = context.getBean(LocalJobTemplate.class);
                    LocalJobEndpoint endpoint = context.getBean(LocalJobEndpoint.class);
                    AsyncTasks tasks = context.getBean(AsyncTasks.class);

                    // 1. 统一运行态自省 getRuntimeInfo() 与 /actuator/localjobs
                    LocalJobRuntimeInfo runtimeInfo = template.getRuntimeInfo();
                    assertThat(runtimeInfo.getNodeId()).isEqualTo("billing-node-01");
                    assertThat(runtimeInfo.getNamespace()).isEqualTo("billing-svc");
                    assertThat(runtimeInfo.getZone()).isEqualTo("Asia/Shanghai");
                    assertThat(runtimeInfo.getClusterLockProvider()).isEqualTo("LOCAL");

                    Map<String, Object> actuatorResp = endpoint.listJobs();
                    assertThat(actuatorResp.get("runtimeInfo")).isInstanceOf(LocalJobRuntimeInfo.class);

                    // 2. triggerAsync 完整透传调用方 User / TenantId / MDC，并记录审计 nodeId 与 tenantId
                    MDC.put("traceId", "caller-trace");
                    UserContextHolder.set("admin-1001");
                    TenantContextHolder.setTenantId("tenant-99");
                    CompletableFuture<JobResult> future = template.triggerAsync("asyncAuditJob", Map.of("op", "sync"));
                    MDC.clear();
                    UserContextHolder.clear();
                    TenantContextHolder.clear();

                    JobResult asyncRes = future.get(3, TimeUnit.SECONDS);
                    assertThat(asyncRes.isSuccess()).isTrue();
                    assertThat(tasks.capturedUser.get()).isEqualTo("admin-1001");
                    assertThat(tasks.capturedTenant.get()).isEqualTo("tenant-99");

                    List<JobExecutionRecord> logs = template.listRecentLogs("asyncAuditJob", 1);
                    assertThat(logs).hasSize(1);
                    assertThat(logs.get(0).getNodeId()).isEqualTo("billing-node-01");
                    assertThat(logs.get(0).getTenantId()).isEqualTo("tenant-99");

                    // 3. Actuator action=triggerAsync 立即返回受理响应
                    Map<String, Object> actuatorAsync = endpoint.executeAction("asyncAuditJob", "triggerAsync", null);
                    assertThat(actuatorAsync.get("success")).isEqualTo(true);
                    assertThat(actuatorAsync.get("accepted")).isEqualTo(true);

                    // 等待上述异步任务彻底退出 Worker 线程池并排空队列，确保随后满队压测确定性
                    ThreadPoolTaskExecutor workerPool = context.getBean("localJobWorkerExecutor", ThreadPoolTaskExecutor.class);
                    long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                    while ((workerPool.getActiveCount() > 0
                            || !workerPool.getThreadPoolExecutor().getQueue().isEmpty()
                            || template.listRecentLogs("asyncAuditJob", 10).size() < 2)
                            && System.nanoTime() < waitDeadline) {
                        Thread.sleep(10);
                    }
                    assertThat(template.listRecentLogs("asyncAuditJob", 10)).hasSizeGreaterThanOrEqualTo(2);

                    // 4. 满队拒绝时同步抛出 TaskRejectedException
                    tasks.holdLatch = new CountDownLatch(1);
                    tasks.enteredHoldLatch = new CountDownLatch(1);
                    CompletableFuture<JobResult> running = template.triggerAsync("holdSlotJob");
                    assertThat(tasks.enteredHoldLatch.await(2, TimeUnit.SECONDS)).isTrue();
                    CompletableFuture<JobResult> queued = template.triggerAsync("holdSlotJob");
                    assertThatThrownBy(() -> template.triggerAsync("holdSlotJob"))
                            .isInstanceOf(TaskRejectedException.class);
                    tasks.holdLatch.countDown();
                    CompletableFuture.allOf(running, queued).get(3, TimeUnit.SECONDS);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class NonBlockingScheduleConfig {
        @Bean
        NonBlockingTasks nonBlockingTasks() {
            return new NonBlockingTasks();
        }
    }

    static class NonBlockingTasks {
        final CountDownLatch slowStartedLatch = new CountDownLatch(1);
        final CountDownLatch slowReleaseLatch = new CountDownLatch(1);
        final CountDownLatch fastCronLatch = new CountDownLatch(2);
        final CountDownLatch fixedDelayLatch = new CountDownLatch(2);
        final List<Instant> fixedDelayStarts = new CopyOnWriteArrayList<>();

        @LocalJob(name = "blockingLongRateJob", fixedRate = "10s")
        public void blockingLongJob() throws InterruptedException {
            slowStartedLatch.countDown();
            slowReleaseLatch.await(3, TimeUnit.SECONDS);
        }

        @LocalJob(name = "fastCronJob", cron = "0/1 * * * * ?")
        public void fastCronJob() {
            fastCronLatch.countDown();
        }

        @LocalJob(name = "spacedFixedDelayJob", fixedDelay = "100ms")
        public void spacedFixedDelayJob() throws InterruptedException {
            fixedDelayStarts.add(Instant.now());
            Thread.sleep(120);
            fixedDelayLatch.countDown();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class AsyncAndRuntimeConfig {
        @Bean
        AsyncTasks asyncTasks() {
            return new AsyncTasks();
        }
    }

    static class AsyncTasks {
        final AtomicReference<String> capturedUser = new AtomicReference<>();
        final AtomicReference<String> capturedTenant = new AtomicReference<>();
        volatile CountDownLatch holdLatch = new CountDownLatch(0);
        volatile CountDownLatch enteredHoldLatch = new CountDownLatch(1);

        @LocalJob(name = "asyncAuditJob", manual = true, tenantMode = io.github.atengk.boot.job.local.enums.JobTenantMode.PARAM)
        public JobResult asyncAuditJob(JobContext ctx) {
            capturedUser.set(UserContextHolder.get());
            capturedTenant.set(TenantContextHolder.getTenantId());
            return JobResult.success("ok:" + ctx.getParams().get("op"));
        }

        @LocalJob(name = "holdSlotJob", manual = true)
        public JobResult holdSlotJob() throws InterruptedException {
            enteredHoldLatch.countDown();
            holdLatch.await(3, TimeUnit.SECONDS);
            return JobResult.success("released");
        }
    }
}
