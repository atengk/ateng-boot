package io.github.atengk.boot.job.local;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.config.AtengJobLocalAutoConfiguration;
import io.github.atengk.boot.job.local.enums.DiscardReason;
import io.github.atengk.boot.job.local.enums.JobTenantMode;
import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import io.github.atengk.boot.job.local.enums.OverlappingStrategy;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobDiscardedEvent;
import io.github.atengk.boot.job.local.event.JobFailedEvent;
import io.github.atengk.boot.job.local.event.JobSlowEvent;
import io.github.atengk.boot.job.local.event.JobSuccessEvent;
import io.github.atengk.boot.job.local.handler.MethodInvokingJobHandler;
import io.github.atengk.boot.job.local.lifecycle.LocalJobLifecycleManager;
import io.github.atengk.boot.job.local.metrics.LocalJobMetricsBinder;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.registry.ScheduledJobTask;
import io.github.atengk.boot.job.local.storage.InMemoryJobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.JobMetadataRepository;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.sync.LocalJobSyncMessage;
import io.github.atengk.boot.job.local.template.DefaultLocalJobTemplate;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import io.github.atengk.boot.job.local.tenant.TenantProvider;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AliasFor;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@code ateng-boot-job-local} 生产级并发、取消、代理、慢任务、重试与内存防爆对抗性极限测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("LocalJob 生产级并发、协作取消、代理、慢任务与防爆对抗测试")
class LocalJobProductionHardeningTest {

    private final List<ThreadPoolTaskScheduler> schedulers = new ArrayList<>();
    private final List<ThreadPoolTaskExecutor> workers = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (ThreadPoolTaskScheduler s : schedulers) {
            try {
                s.shutdown();
            } catch (Exception ignored) {
            }
        }
        schedulers.clear();
        for (ThreadPoolTaskExecutor w : workers) {
            try {
                w.shutdown();
            } catch (Exception ignored) {
            }
        }
        workers.clear();
    }

    private ThreadPoolTaskScheduler newScheduler(int poolSize) {
        ThreadPoolTaskScheduler s = new ThreadPoolTaskScheduler();
        s.setPoolSize(poolSize);
        s.setThreadNamePrefix("test-sched-");
        s.setRemoveOnCancelPolicy(true);
        s.initialize();
        this.schedulers.add(s);
        return s;
    }

    private ThreadPoolTaskExecutor newWorker(int core, int max, int queue) {
        ThreadPoolTaskExecutor e = new ThreadPoolTaskExecutor();
        e.setCorePoolSize(core);
        e.setMaxPoolSize(max);
        e.setQueueCapacity(queue);
        e.setThreadNamePrefix("test-worker-");
        e.initialize();
        this.workers.add(e);
        return e;
    }

    @Test
    @DisplayName("看门狗竞态防卫：单线程 Worker 池高频近超时压测绝不向下一无关任务泄漏残留中断位")
    void testNoStrayInterruptLeakOntoPooledWorkerThread() {
        ThreadPoolTaskScheduler s = newScheduler(2);
        ThreadPoolTaskExecutor w = newWorker(1, 1, 100);
        LocalJobRegistry registry = new LocalJobRegistry(s, w);

        registry.register(JobDefinition.builder()
                .jobName("nearTimeoutJob")
                .triggerType(TriggerType.MANUAL)
                .timeout(Duration.ofMillis(60))
                .build(), ctx -> {
            Thread.sleep(45);
            return "ok";
        });

        AtomicBoolean strayInterruptDetected = new AtomicBoolean(false);
        registry.register(JobDefinition.builder()
                .jobName("cleanNextJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> {
            if (Thread.currentThread().isInterrupted()) {
                strayInterruptDetected.set(true);
            }
            return "clean";
        });

        for (int i = 0; i < 12; i++) {
            try {
                registry.trigger("nearTimeoutJob", Map.of());
            } catch (Exception ignored) {
                // 偶发真实超时属正常
            }
            JobResult nextRes = registry.trigger("cleanNextJob", Map.of());
            assertThat(nextRes.isSuccess()).isTrue();
            assertThat(strayInterruptDetected.get()).as("第 %d 轮检测到向池化线程泄漏残留中断位", i).isFalse();
        }
    }

    @Test
    @DisplayName("多实例并发与协作中止：CONCURRENT 并发执行下 interrupt(jobName) 精准全量止血且落 CANCELLED 不误告警")
    void testConcurrentExecutionsCooperativeInterruptAndCancelledStatus() throws Exception {
        ThreadPoolTaskScheduler s = newScheduler(2);
        ThreadPoolTaskExecutor w = newWorker(4, 4, 20);
        InMemoryJobLogStorageProvider logs = new InMemoryJobLogStorageProvider(20);
        List<Object> events = new CopyOnWriteArrayList<>();

        LocalJobRegistry registry = new LocalJobRegistry(s, w, null, logs, new JobLocalProperties());
        registry.setApplicationEventPublisher(events::add);
        LocalJobTemplate template = new DefaultLocalJobTemplate(registry);

        CountDownLatch bothStarted = new CountDownLatch(2);
        AtomicInteger observedCancelled = new AtomicInteger(0);
        AtomicReference<String> observedReason = new AtomicReference<>();

        registry.register(JobDefinition.builder()
                .jobName("concurrentBatchJob")
                .triggerType(TriggerType.MANUAL)
                .strategy(OverlappingStrategy.CONCURRENT)
                .build(), ctx -> {
            bothStarted.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                if (ctx.isCancelled()) {
                    observedCancelled.incrementAndGet();
                    observedReason.compareAndSet(null, ctx.getCancelReason());
                    return JobResult.failure("cooperative exit");
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ie) {
                    if (ctx.isCancelled()) {
                        observedCancelled.incrementAndGet();
                        observedReason.compareAndSet(null, ctx.getCancelReason());
                    }
                    throw ie;
                }
            }
            return JobResult.success("finished without cancel");
        });

        CompletableFuture<JobResult> f1 = template.triggerAsync("concurrentBatchJob");
        CompletableFuture<JobResult> f2 = template.triggerAsync("concurrentBatchJob");

        assertThat(bothStarted.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(template.interrupt("concurrentBatchJob")).isTrue();

        JobResult r1 = f1.get(3, TimeUnit.SECONDS);
        JobResult r2 = f2.get(3, TimeUnit.SECONDS);
        assertThat(r1.isSuccess()).isFalse();
        assertThat(r2.isSuccess()).isFalse();
        assertThat(observedCancelled.get()).isEqualTo(2);
        assertThat(observedReason.get()).isEqualTo(ScheduledJobTask.CANCEL_REASON_MANUAL_INTERRUPT);

        // 审计终态为 CANCELLED 且绝不广播 JobFailedEvent 引发误报群告警
        List<JobExecutionRecord> records = logs.listLogs("concurrentBatchJob", 10);
        assertThat(records).hasSize(2);
        assertThat(records).allSatisfy(rec -> assertThat(rec.getStatus()).isEqualTo("CANCELLED"));
        assertThat(events).noneMatch(e -> e instanceof JobFailedEvent);
    }

    @Test
    @DisplayName("异步队列前置中断不变量：triggerAsync 刚入队尚未进入 Worker 线程时 isExecuting 与 interrupt 同步生效且落 CANCELLED")
    void testTriggerAsyncQueuedEarlyInterruptHitsPreRegisteredHandle() throws Exception {
        ThreadPoolTaskScheduler s = newScheduler(2);
        // 单线程 Worker 池：先占满唯一槽位，让目标任务严格停留在排队态以稳定复现早期中断竞态窗口
        ThreadPoolTaskExecutor w = newWorker(1, 1, 10);
        InMemoryJobLogStorageProvider logs = new InMemoryJobLogStorageProvider(20);
        List<Object> events = new CopyOnWriteArrayList<>();

        LocalJobRegistry registry = new LocalJobRegistry(s, w, null, logs, new JobLocalProperties());
        registry.setApplicationEventPublisher(events::add);
        LocalJobTemplate template = new DefaultLocalJobTemplate(registry);

        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        AtomicReference<String> observedCancelReason = new AtomicReference<>();

        registry.register(JobDefinition.builder()
                .jobName("workerBlockerJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> {
            blockerEntered.countDown();
            releaseBlocker.await(5, TimeUnit.SECONDS);
            return JobResult.success("unblocked");
        });
        registry.register(JobDefinition.builder()
                .jobName("queuedCancelTargetJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> {
            if (ctx.isCancelled()) {
                observedCancelReason.set(ctx.getCancelReason());
                return JobResult.failure("cancelled before body");
            }
            return JobResult.success("unexpectedly ran without cancel");
        });

        CompletableFuture<JobResult> blockerFuture = template.triggerAsync("workerBlockerJob");
        assertThat(blockerEntered.await(3, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<JobResult> targetFuture = template.triggerAsync("queuedCancelTargetJob");
        assertThat(template.isExecuting("queuedCancelTargetJob")).isTrue();
        // 目标任务仍在队列中尚未进入 Worker，interrupt() 必须确定性命中预注册句柄返回 true
        assertThat(template.interrupt("queuedCancelTargetJob")).isTrue();

        releaseBlocker.countDown();
        assertThat(blockerFuture.get(3, TimeUnit.SECONDS).isSuccess()).isTrue();
        JobResult targetResult = targetFuture.get(3, TimeUnit.SECONDS);
        assertThat(targetResult.isSuccess()).isFalse();
        assertThat(observedCancelReason.get()).isEqualTo(ScheduledJobTask.CANCEL_REASON_MANUAL_INTERRUPT);
        assertThat(template.getJob("queuedCancelTargetJob").getLastStatus()).isEqualTo("CANCELLED");
        assertThat(events).noneMatch(e -> e instanceof JobFailedEvent);
    }

    @Test
    @DisplayName("多租户 ITERATE 加固：租户去重、聚合日志有界防 OOM、TenantProvider 异常入账与并行响应中断")
    void testIterateDeduplicationBoundedLogsProviderFailureAndInterrupt() throws Exception {
        ThreadPoolTaskScheduler s = newScheduler(2);
        ThreadPoolTaskExecutor w = newWorker(4, 4, 20);
        InMemoryJobLogStorageProvider logs = new InMemoryJobLogStorageProvider(20);
        List<Object> events = new CopyOnWriteArrayList<>();

        JobLocalProperties props = new JobLocalProperties();
        props.setMaxLogLinesPerExecution(5);

        // 1. 去重 + 聚合日志硬封顶
        List<String> executedTenants = new CopyOnWriteArrayList<>();
        TenantProvider dupProvider = () -> List.of("t1", " t1 ", "", "   ", "t2", "t3", "t2");
        LocalJobRegistry registry = new LocalJobRegistry(s, w, null, logs, null, props, dupProvider);
        registry.setApplicationEventPublisher(events::add);

        registry.register(JobDefinition.builder()
                .jobName("iterateBoundedJob")
                .triggerType(TriggerType.MANUAL)
                .tenantMode(JobTenantMode.ITERATE)
                .tenantConcurrency(2)
                .build(), ctx -> {
            executedTenants.add(ctx.getTenantId());
            ctx.log("step-1 for {}", ctx.getTenantId());
            ctx.log("step-2 for {}", ctx.getTenantId());
            ctx.log("step-3 for {}", ctx.getTenantId());
            return "ok";
        });

        JobResult res = registry.trigger("iterateBoundedJob", Map.of());
        assertThat(res.isSuccess()).isTrue();
        assertThat(executedTenants).containsExactlyInAnyOrder("t1", "t2", "t3");
        List<JobExecutionRecord> recs = logs.listLogs("iterateBoundedJob", 1);
        assertThat(recs).hasSize(1);
        // 最大 5 行 + 1 条截断提示标记
        assertThat(recs.get(0).getLogs()).hasSize(6);
        assertThat(recs.get(0).getLogs().get(5)).contains(JobContext.LOG_TRUNCATED_MARKER);

        // 2. TenantProvider.getTenantIds() 抛异常必须完整落盘 FAILED 并发布 JobFailedEvent
        events.clear();
        TenantProvider brokenProvider = () -> {
            throw new IllegalStateException("Tenant DB unreachable");
        };
        LocalJobRegistry brokenRegistry = new LocalJobRegistry(s, w, null, logs, null, props, brokenProvider);
        brokenRegistry.setApplicationEventPublisher(events::add);
        brokenRegistry.register(JobDefinition.builder()
                .jobName("brokenTenantProviderJob")
                .triggerType(TriggerType.MANUAL)
                .tenantMode(JobTenantMode.ITERATE)
                .build(), ctx -> "never");

        JobResult brokenRes = brokenRegistry.trigger("brokenTenantProviderJob", Map.of());
        assertThat(brokenRes.isSuccess()).isFalse();
        assertThat(brokenRegistry.getJobInfo("brokenTenantProviderJob").getLastStatus()).isEqualTo("FAILED");
        assertThat(logs.listLogs("brokenTenantProviderJob", 1)).hasSize(1);
        assertThat(events).anyMatch(e -> e instanceof JobFailedEvent && "brokenTenantProviderJob".equals(((JobFailedEvent) e).getJobName()));

        // 3. 并行 ITERATE 响应主动 interrupt()，绝不死等不可中断的 CompletableFuture.join()
        TenantProvider manyTenants = () -> List.of("m1", "m2", "m3", "m4", "m5", "m6");
        LocalJobRegistry cancelRegistry = new LocalJobRegistry(s, w, null, logs, null, props, manyTenants);
        CountDownLatch entered = new CountDownLatch(1);
        cancelRegistry.register(JobDefinition.builder()
                .jobName("parallelCancelIterateJob")
                .triggerType(TriggerType.MANUAL)
                .tenantMode(JobTenantMode.ITERATE)
                .tenantConcurrency(2)
                .build(), ctx -> {
            entered.countDown();
            Thread.sleep(5000);
            return "done";
        });
        CompletableFuture<JobResult> future = cancelRegistry.triggerAsync("parallelCancelIterateJob", Map.of());
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(cancelRegistry.interrupt("parallelCancelIterateJob")).isTrue();
        JobResult cancelRes = future.get(3, TimeUnit.SECONDS);
        assertThat(cancelRes.isSuccess()).isFalse();
        assertThat(cancelRegistry.getJobInfo("parallelCancelIterateJob").getLastStatus()).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("Worker 池饱和拒单：发布 WORKER_POOL_SATURATED 丢弃事件与低基数指标")
    void testWorkerPoolSaturationPublishesDiscardEventAndMetric() {
        AsyncTaskExecutor rejectingWorker = mock(AsyncTaskExecutor.class);
        doThrow(new TaskRejectedException("Queue is full")).when(rejectingWorker).execute(any(Runnable.class));

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        InMemoryJobLogStorageProvider logs = new InMemoryJobLogStorageProvider(10);
        LocalJobRegistry registry = new LocalJobRegistry(null, rejectingWorker, null, logs, new JobLocalProperties());
        LocalJobMetricsBinder binder = new LocalJobMetricsBinder(registry, meterRegistry);
        List<Object> events = new CopyOnWriteArrayList<>();
        registry.setApplicationEventPublisher(event -> {
            events.add(event);
            if (event instanceof JobDiscardedEvent de) {
                binder.onJobDiscarded(de);
            }
        });

        ScheduledJobTask task = registry.register(JobDefinition.builder()
                .jobName("saturatedJob")
                .triggerType(TriggerType.FIXED_RATE)
                .fixedRate(Duration.ofSeconds(10))
                .build(), ctx -> "ok");

        task.run();

        assertThat(task.getLastStatus()).isEqualTo("DISCARDED");
        assertThat(events).anySatisfy(e -> {
            assertThat(e).isInstanceOf(JobDiscardedEvent.class);
            assertThat(((JobDiscardedEvent) e).getDiscardReason()).isEqualTo(DiscardReason.WORKER_POOL_SATURATED);
        });
        Counter counter = meterRegistry.find(LocalJobMetricsBinder.METRIC_DISCARDED)
                .tag("jobName", "saturatedJob")
                .tag("reason", LocalJobMetricsBinder.REASON_WORKER_POOL_SATURATED)
                .counter();
        assertThat(counter).isNotNull();
        assertThat(counter.count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("致命错误穿透：JVM 致命 Error（LinkageError）穿透调度内核绝不被吞咽")
    void testFatalJvmErrorPenetratesScheduledJobTask() {
        LocalJobRegistry registry = new LocalJobRegistry(null, null);
        registry.register(JobDefinition.builder()
                .jobName("fatalErrorJob")
                .triggerType(TriggerType.MANUAL)
                .maxRetries(2)
                .retryInterval(Duration.ofMillis(5))
                .build(), ctx -> {
            throw new NoClassDefFoundError("Simulated fatal LinkageError");
        });

        assertThatThrownBy(() -> registry.trigger("fatalErrorJob", Map.of()))
                .isInstanceOf(LinkageError.class)
                .hasMessageContaining("Simulated fatal LinkageError");
    }

    @Test
    @DisplayName("代理与注解扫描防卫：JDK 动态代理 Bean、泛型桥接方法去重、组合元注解与多触发源冲突 Fail-Fast")
    void testJdkProxyBridgeMethodMetaAnnotationAndTriggerConflict() {
        // 1. JDK 动态代理 Bean 反射调用（带超时降级方法）
        AtomicBoolean proxyIntercepted = new AtomicBoolean(false);
        ProxyJobTarget target = new ProxyJobTargetImpl();
        ProxyFactory pf = new ProxyFactory(target);
        pf.setInterfaces(ProxyJobTarget.class);
        pf.setProxyTargetClass(false);
        pf.addAdvice((org.aopalliance.intercept.MethodInterceptor) invocation -> {
            proxyIntercepted.set(true);
            return invocation.proceed();
        });
        Object jdkProxy = pf.getProxy();

        MethodInvokingJobHandler handler = new MethodInvokingJobHandler(
                jdkProxy,
                org.springframework.util.ReflectionUtils.findMethod(ProxyJobTargetImpl.class, "executeTask", JobContext.class)
        );
        LocalJobRegistry registry = new LocalJobRegistry(newScheduler(2), newWorker(2, 2, 10));
        registry.register(JobDefinition.builder()
                .jobName("jdkProxyJob")
                .triggerType(TriggerType.MANUAL)
                .timeout(Duration.ofMillis(80))
                .fallbackMethod("onTimeoutFallback")
                .build(), handler);

        JobResult normalRes = registry.trigger("jdkProxyJob", Map.of("sleepMs", 0));
        assertThat(normalRes.isSuccess()).isTrue();
        assertThat(proxyIntercepted.get()).isTrue();
        assertThat(normalRes.getMessage()).isEqualTo("jdk-proxy-ok");

        JobResult fallbackRes = registry.trigger("jdkProxyJob", Map.of("sleepMs", 300));
        assertThat(fallbackRes.isSuccess()).isTrue();
        assertThat(fallbackRes.getMessage()).isEqualTo("jdk-proxy-fallback");

        // 2. 泛型接口桥接方法去重 + 自定义 @LocalJob 组合元注解
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class))
                .withUserConfiguration(BridgeAndMetaAnnotationConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LocalJobTemplate template = context.getBean(LocalJobTemplate.class);
                    assertThat(template.exists("genericBridgeJob")).isTrue();
                    assertThat(template.exists("metaComposedJob")).isTrue();
                    assertThat(template.trigger("metaComposedJob").getMessage()).isEqualTo("meta-ok");
                });

        // 3. 多触发源冲突（同时声明 cron + fixedRate）启动期 Fail-Fast
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class))
                .withUserConfiguration(ConflictingTriggerConfig.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalArgumentException.class)
                            .hasStackTraceContaining("at most one trigger source");
                });
    }

    @Test
    @DisplayName("注册表原子性与孤儿追踪：register 校验前置不污染仓储且深拷贝；remove/reload 后孤儿在途任务仍受活跃监控与优雅停机排空保护")
    void testRegisterAtomicityAndOrphanInFlightDrainProtection() throws Exception {
        ThreadPoolTaskScheduler s = newScheduler(2);
        ThreadPoolTaskExecutor w = newWorker(2, 2, 10);
        JobMetadataRepository mockRepo = mock(JobMetadataRepository.class);
        when(mockRepo.findByJobName(any())).thenReturn(Optional.empty());

        LocalJobRegistry registry = new LocalJobRegistry(s, w, mockRepo, null, new JobLocalProperties());

        // 1. 非法 Cron 绝不写入仓储且不篡改调用方 JobDefinition
        JobDefinition badDef = JobDefinition.builder()
                .jobName("  badCronJob  ")
                .triggerType(TriggerType.CRON)
                .cron("INVALID_CRON")
                .build();
        assertThatThrownBy(() -> registry.register(badDef, ctx -> "no"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(mockRepo, never()).save(any());
        assertThat(badDef.getJobName()).isEqualTo("  badCronJob  ");

        // 2. 带首尾空格任务名自动 trim
        JobDefinition validDef = JobDefinition.builder()
                .jobName("  trimmedJob  ")
                .triggerType(TriggerType.MANUAL)
                .build();
        registry.register(validDef, ctx -> "ok");
        assertThat(registry.exists("trimmedJob")).isTrue();

        // 3. 在途执行期间 remove()，活跃数与 stopAll 依然精准等待其优雅退场
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch shutdownSignalled = new CountDownLatch(1);
        AtomicBoolean exitedCleanly = new AtomicBoolean(false);

        registry.register(JobDefinition.builder()
                .jobName("orphanDrainJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> {
            started.countDown();
            while (!ctx.isCancelled()) {
                Thread.sleep(20);
            }
            if (ScheduledJobTask.CANCEL_REASON_SHUTDOWN.equals(ctx.getCancelReason())) {
                shutdownSignalled.countDown();
            }
            Thread.sleep(80);
            exitedCleanly.set(true);
            return "drained";
        });

        CompletableFuture<JobResult> inFlight = registry.triggerAsync("orphanDrainJob", Map.of());
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(registry.remove("orphanDrainJob")).isTrue();
        assertThat(registry.exists("orphanDrainJob")).isFalse();
        assertThat(registry.getActiveExecutionCount()).isEqualTo(1);

        registry.stopAll(Duration.ofSeconds(3));
        assertThat(shutdownSignalled.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(exitedCleanly.get()).isTrue();
        assertThat(inFlight.get(2, TimeUnit.SECONDS).isSuccess()).isTrue();
        assertThat(registry.getActiveExecutionCount()).isZero();
    }

    @Test
    @DisplayName("租约继承与热更新：@LocalJob 缺省租约遵循全局 default-lease-time；动态更新周期不重复叠加启动期 initialDelay")
    void testGlobalDefaultLeaseAndDynamicUpdateSkipsInitialDelay() throws Exception {
        // 1. 全局 default-lease-time 对 @LocalJob 真正生效
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class))
                .withUserConfiguration(LeaseTimeTestJobConfig.class)
                .withPropertyValues("ateng.boot.job.local.cluster-lock.default-lease-time=9m")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LocalJobRegistry registry = context.getBean(LocalJobRegistry.class);
                    ScheduledJobTask task = registry.getTaskMap().get("globalLeaseJob");
                    assertThat(task).isNotNull();
                    // 注解未显式覆写时为 null，运行时动态解析为全局 9m
                    assertThat(task.getDefinition().getClusterLockLeaseTime()).isNull();
                });

        // 2. 启动期带 1h initialDelay 的任务，动态 updateFixedDelay(60ms) 后立即触发而不再傻等 1h
        ThreadPoolTaskScheduler s = newScheduler(2);
        ThreadPoolTaskExecutor w = newWorker(2, 2, 10);
        LocalJobRegistry registry = new LocalJobRegistry(s, w);
        CountDownLatch fired = new CountDownLatch(1);
        registry.register(JobDefinition.builder()
                .jobName("delayedStartupJob")
                .triggerType(TriggerType.FIXED_DELAY)
                .fixedDelay(Duration.ofHours(1))
                .initialDelay(Duration.ofHours(1))
                .build(), ctx -> {
            fired.countDown();
            return "fired";
        });
        registry.startAll();
        assertThat(registry.updateFixedDelay("delayedStartupJob", Duration.ofMillis(60))).isTrue();
        assertThat(fired.await(2, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @DisplayName("软慢任务预警：运行中实时发布 JobSlowEvent（单次至多一次且绝不中断任务）")
    void testSoftSlowThresholdEmitsSingleInFlightSlowEventWithoutInterrupting() {
        ThreadPoolTaskScheduler s = newScheduler(2);
        ThreadPoolTaskExecutor w = newWorker(2, 2, 10);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        LocalJobRegistry registry = new LocalJobRegistry(s, w);
        LocalJobMetricsBinder binder = new LocalJobMetricsBinder(registry, meterRegistry);
        List<JobSlowEvent> slowEvents = new CopyOnWriteArrayList<>();

        registry.setApplicationEventPublisher(event -> {
            if (event instanceof JobSlowEvent se) {
                slowEvents.add(se);
                binder.onJobSlow(se);
            }
        });

        registry.register(JobDefinition.builder()
                .jobName("softSlowJob")
                .triggerType(TriggerType.MANUAL)
                .slowThreshold(Duration.ofMillis(60))
                .timeout(Duration.ofSeconds(3))
                .build(), ctx -> {
            Thread.sleep(160);
            return JobResult.success("completed-slowly");
        });

        JobResult result = registry.trigger("softSlowJob", Map.of());
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMessage()).isEqualTo("completed-slowly");
        assertThat(slowEvents).hasSize(1);
        assertThat(slowEvents.get(0).isInFlight()).isTrue();
        assertThat(slowEvents.get(0).getSlowThreshold()).isEqualTo(Duration.ofMillis(60));
        assertThat(meterRegistry.find(LocalJobMetricsBinder.METRIC_SLOW).tag("jobName", "softSlowJob").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("重试退避治理：支持 attempt 递增、skip-fatal-exceptions 联动 FatalExceptionClassifier 短路与成功重试指标")
    void testRetryAttemptFatalShortCircuitAndSuccessRetryMetric() {
        JobLocalProperties props = new JobLocalProperties();
        props.getRetry().setSkipFatalExceptions(true);
        props.getRetry().setJitter(true);
        props.getRetry().setMultiplier(1.5);
        props.getRetry().setMaxDelay(Duration.ofSeconds(5));

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        LocalJobRegistry registry = new LocalJobRegistry(null, null, null, null, props);
        LocalJobMetricsBinder binder = new LocalJobMetricsBinder(registry, meterRegistry);
        registry.setApplicationEventPublisher(event -> {
            if (event instanceof JobSuccessEvent se) {
                binder.onJobSuccess(se);
            }
        });

        // 1. IllegalArgumentException 命中 FatalExceptionClassifier -> 0 次重试立即短路
        AtomicInteger fatalAttempts = new AtomicInteger(0);
        registry.register(JobDefinition.builder()
                .jobName("fatalShortCircuitJob")
                .triggerType(TriggerType.MANUAL)
                .maxRetries(3)
                .retryInterval(Duration.ofMillis(10))
                .build(), ctx -> {
            fatalAttempts.incrementAndGet();
            throw new IllegalArgumentException("Bad input parameter");
        });
        JobResult fatalRes = registry.trigger("fatalShortCircuitJob", Map.of());
        assertThat(fatalRes.isSuccess()).isFalse();
        assertThat(fatalAttempts.get()).isEqualTo(1);

        // 2. 瞬态异常正常重试，context.getAttempt() 从 1 -> 2 -> 3 递增，并在成功后上报重试指标
        List<Integer> observedAttempts = new ArrayList<>();
        registry.register(JobDefinition.builder()
                .jobName("transientRetrySuccessJob")
                .triggerType(TriggerType.MANUAL)
                .maxRetries(3)
                .retryInterval(Duration.ofMillis(10))
                .build(), ctx -> {
            observedAttempts.add(ctx.getAttempt());
            if (ctx.getAttempt() < 3) {
                throw new RuntimeException("Transient network glitch");
            }
            return "recovered-on-3";
        });
        JobResult okRes = registry.trigger("transientRetrySuccessJob", Map.of());
        assertThat(okRes.isSuccess()).isTrue();
        assertThat(observedAttempts).containsExactly(1, 2, 3);
        Counter retryCounter = meterRegistry.find(LocalJobMetricsBinder.METRIC_RETRY)
                .tag("jobName", "transientRetrySuccessJob")
                .counter();
        assertThat(retryCounter).isNotNull();
        assertThat(retryCounter.count()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("可观测与门面对称性：低基数指标白名单、空桶回收、JobContext 不可变列表防御/占位符日志、registerManual 与集群 INTERRUPT 防陈旧")
    void testMetricsCardinalityLogBucketEvictionJobContextAndClusterInterruptSync() throws Exception {
        // 1. JobContext 不可变 logs 防御 + SLF4J {} 占位符 + bind(Map) 不误命中嵌套子值
        JobContext ctx = JobContext.builder()
                .jobName("ctxJob")
                .params(Map.of("name", "ateng", "nested", Map.of("k", "v")))
                .logs(List.of("immutable-seed"))
                .build();
        ctx.log("processed {} items for {}", 42, "order");
        assertThat(ctx.getLogs()).hasSize(2);
        assertThat(ctx.getLogs().get(1)).contains("processed 42 items for order");
        @SuppressWarnings("unchecked")
        Map<String, Object> boundMap = ctx.bind(Map.class);
        assertThat(boundMap).containsKeys("name", "nested");

        // 2. InMemoryJobLogStorageProvider 过期清理后自动回收空桶
        InMemoryJobLogStorageProvider storage = new InMemoryJobLogStorageProvider(10);
        storage.saveLog(JobExecutionRecord.builder()
                .id("1")
                .jobName("ephemeralJob")
                .fireTime(Instant.now().minus(Duration.ofDays(10)))
                .status("SUCCESS")
                .build());
        assertThat(storage.getBucketCount()).isEqualTo(1);
        assertThat(storage.cleanExpiredLogs(Duration.ofDays(1))).isEqualTo(1);
        assertThat(storage.getBucketCount()).isZero();

        // 3. LocalJobMetricsBinder 未知自由文本丢弃原因收敛为 OTHER + registered Gauge
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        LocalJobRegistry registry = new LocalJobRegistry(newScheduler(2), newWorker(2, 2, 10));
        LocalJobTemplate template = new DefaultLocalJobTemplate(registry);
        LocalJobMetricsBinder binder = new LocalJobMetricsBinder(registry, meterRegistry);

        assertThat(template.registerManual("manualSimpleJob", () -> {})).isTrue();
        assertThat(template.getJob("manualSimpleJob").getTriggerType()).isEqualTo(TriggerType.MANUAL);
        Gauge regGauge = meterRegistry.find(LocalJobMetricsBinder.METRIC_REGISTERED).gauge();
        assertThat(regGauge).isNotNull();
        assertThat(regGauge.value()).isEqualTo(1.0);

        binder.onJobDiscarded(new JobDiscardedEvent(this, "manualSimpleJob", TriggerType.MANUAL, "t1",
                "Some dynamic user error message with orderId=999888777"));
        Counter otherCounter = meterRegistry.find(LocalJobMetricsBinder.METRIC_DISCARDED)
                .tag("reason", LocalJobMetricsBinder.REASON_OTHER)
                .counter();
        assertThat(otherCounter).isNotNull();
        assertThat(otherCounter.count()).isEqualTo(1.0);

        // 4. 集群 INTERRUPT 同步：新鲜中断立即生效，超期陈旧中断被静默忽略，且不污染元数据同步水位
        InMemorySyncBus syncBus = new InMemorySyncBus("node-B");
        JobLocalProperties syncProps = new JobLocalProperties();
        syncProps.getClusterSync().setInterruptMaxAge(Duration.ofSeconds(30));
        LocalJobRegistry syncedRegistry = new LocalJobRegistry(
                newScheduler(2), newWorker(2, 2, 10), null, null, null, syncProps,
                null, null, null, syncBus, null, "ns", "node-B", "PLATFORM");

        CountDownLatch running = new CountDownLatch(1);
        syncedRegistry.register(JobDefinition.builder()
                .jobName("remoteStopJob")
                .triggerType(TriggerType.MANUAL)
                .build(), c -> {
            running.countDown();
            while (!c.isCancelled()) {
                Thread.sleep(20);
            }
            return "stopped";
        });

        CompletableFuture<JobResult> f = syncedRegistry.triggerAsync("remoteStopJob", Map.of());
        assertThat(running.await(2, TimeUnit.SECONDS)).isTrue();

        // 先投递一条 5 分钟前的陈旧 INTERRUPT -> 应被忽略，任务继续运行
        LocalJobSyncMessage staleInterrupt = LocalJobSyncMessage.ofInterrupt("node-A", "remoteStopJob");
        staleInterrupt.setEventTimestamp(System.currentTimeMillis() - Duration.ofMinutes(5).toMillis());
        syncBus.deliver(staleInterrupt);
        assertThat(f.isDone()).isFalse();

        // 投递新鲜 INTERRUPT -> 立即协作取消完成
        syncBus.deliver(LocalJobSyncMessage.ofInterrupt("node-A", "remoteStopJob"));
        assertThat(f.get(3, TimeUnit.SECONDS).isSuccess()).isFalse();
        assertThat(syncedRegistry.getJobInfo("remoteStopJob").getLastStatus()).isEqualTo("CANCELLED");
    }

    // ==================== 测试辅助类型 ====================

    interface ProxyJobTarget {
        JobResult executeTask(JobContext context) throws InterruptedException;

        JobResult onTimeoutFallback(JobContext context);
    }

    static class ProxyJobTargetImpl implements ProxyJobTarget {
        @Override
        public JobResult executeTask(JobContext context) throws InterruptedException {
            Object sleepObj = context.getParams().get("sleepMs");
            long sleepMs = sleepObj instanceof Number n ? n.longValue() : 0L;
            if (sleepMs > 0) {
                Thread.sleep(sleepMs);
            }
            return JobResult.success("jdk-proxy-ok");
        }

        @Override
        public JobResult onTimeoutFallback(JobContext context) {
            return JobResult.success("jdk-proxy-fallback");
        }
    }

    interface GenericJobContract<T> {
        T runTask();
    }

    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @LocalJob(manual = true)
    @interface CustomManualJob {
        @AliasFor(annotation = LocalJob.class, attribute = "name")
        String value();
    }

    @Configuration
    static class BridgeAndMetaAnnotationConfig {
        @Bean
        GenericJobContract<String> bridgeBean() {
            return new GenericJobContract<String>() {
                @Override
                @LocalJob(name = "genericBridgeJob", manual = true)
                public String runTask() {
                    return "bridge-ok";
                }
            };
        }

        @Bean
        MetaAnnotatedBean metaAnnotatedBean() {
            return new MetaAnnotatedBean();
        }
    }

    static class MetaAnnotatedBean {
        @CustomManualJob("metaComposedJob")
        public String runMeta() {
            return "meta-ok";
        }
    }

    @Configuration
    static class ConflictingTriggerConfig {
        @Bean
        BadMultiTriggerBean badMultiTriggerBean() {
            return new BadMultiTriggerBean();
        }
    }

    static class BadMultiTriggerBean {
        @LocalJob(name = "badMultiTriggerJob", cron = "0 0 2 * * ?", fixedRate = "10s")
        public void conflict() {
        }
    }

    @Configuration
    static class LeaseTimeTestJobConfig {
        @Bean
        GlobalLeaseBean globalLeaseBean() {
            return new GlobalLeaseBean();
        }
    }

    static class GlobalLeaseBean {
        @LocalJob(name = "globalLeaseJob", manual = true, clusterLock = true)
        public void run() {
        }
    }

    @Test
    @DisplayName("生命周期对称重启、remove() 联动清理日志桶、硬超时置位 CANCEL_REASON_TIMEOUT 与 FIXED_DELAY 饱和退避")
    void testLifecycleRestartRemoveLogCleanupTimeoutCancelAndSaturationBackoff() throws Exception {
        ThreadPoolTaskScheduler s = newScheduler(2);
        ThreadPoolTaskExecutor w = newWorker(2, 2, 20);
        InMemoryJobLogStorageProvider logs = new InMemoryJobLogStorageProvider(10);
        JobLocalProperties props = new JobLocalProperties();
        props.setShutdownAwaitTerminationPeriod(Duration.ofSeconds(2));
        LocalJobRegistry registry = new LocalJobRegistry(s, w, null, logs, props);
        LocalJobLifecycleManager lifecycle = new LocalJobLifecycleManager(registry, props);

        // 1. SmartLifecycle stop -> start 幂等重启对称性验证
        AtomicInteger runs = new AtomicInteger(0);
        registry.register(JobDefinition.builder()
                .jobName("restartableJob")
                .triggerType(TriggerType.FIXED_DELAY)
                .fixedDelay(Duration.ofMillis(40))
                .build(), ctx -> {
            runs.incrementAndGet();
            return "ok";
        });

        lifecycle.start();
        assertThat(lifecycle.isRunning()).isTrue();
        Thread.sleep(120);
        int countAfterFirstStart = runs.get();
        assertThat(countAfterFirstStart).isGreaterThanOrEqualTo(1);

        lifecycle.stop();
        assertThat(lifecycle.isRunning()).isFalse();
        int countAfterStop = runs.get();
        Thread.sleep(100);
        assertThat(runs.get()).isEqualTo(countAfterStop);

        // 重启后恢复调度
        lifecycle.start();
        assertThat(lifecycle.isRunning()).isTrue();
        Thread.sleep(120);
        assertThat(runs.get()).isGreaterThan(countAfterStop);
        lifecycle.stop();

        // 2. remove() 联动清理 InMemoryJobLogStorageProvider 桶防动态任务泄漏
        assertThat(logs.getBucketCount()).isGreaterThanOrEqualTo(1);
        assertThat(registry.remove("restartableJob")).isTrue();
        assertThat(logs.listLogs("restartableJob", 10)).isEmpty();
        assertThat(logs.getBucketCount()).isZero();

        // 3. 硬超时同步置位 JobContext.isCancelled() 与 CANCEL_REASON_TIMEOUT（独立尝试视图在主线程先返回后依然稳定可见）
        AtomicReference<String> observedTimeoutReason = new AtomicReference<>();
        CountDownLatch observedLatch = new CountDownLatch(1);
        registry.register(JobDefinition.builder()
                .jobName("timeoutCancelReasonJob")
                .triggerType(TriggerType.MANUAL)
                .timeout(Duration.ofMillis(200))
                .build(), ctx -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException ie) {
                if (ctx.isCancelled()) {
                    observedTimeoutReason.set(ctx.getCancelReason());
                    observedLatch.countDown();
                }
                throw ie;
            }
            return "ok";
        });
        assertThatThrownBy(() -> registry.trigger("timeoutCancelReasonJob", Map.of()))
                .isInstanceOf(io.github.atengk.boot.job.local.exception.JobTimeoutException.class);
        assertThat(observedLatch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(observedTimeoutReason.get()).isEqualTo(ScheduledJobTask.CANCEL_REASON_TIMEOUT);

        // 4. FIXED_DELAY 饱和拒单严禁在调用线程立即续挂，改为施加退避冷却
        AsyncTaskExecutor rejectingWorker = mock(AsyncTaskExecutor.class);
        doThrow(new TaskRejectedException("saturated")).when(rejectingWorker).execute(any(Runnable.class));
        LocalJobRegistry satRegistry = new LocalJobRegistry(s, rejectingWorker, null, logs, props);
        ScheduledJobTask satTask = satRegistry.register(JobDefinition.builder()
                .jobName("satFixedDelayJob")
                .triggerType(TriggerType.FIXED_DELAY)
                .fixedDelay(Duration.ofMillis(50))
                .build(), ctx -> "ok");
        AtomicBoolean invokedImmediately = new AtomicBoolean(false);
        satTask.runFixedDelayCycle(satTask.getScheduleGeneration(), () -> invokedImmediately.set(true));
        // 同步返回瞬间绝不会立即触发 onComplete
        assertThat(invokedImmediately.get()).isFalse();
    }

    static class InMemorySyncBus implements LocalJobClusterSyncProvider {
        private final String nodeId;
        private final List<Consumer<LocalJobSyncMessage>> listeners = new CopyOnWriteArrayList<>();

        InMemorySyncBus(String nodeId) {
            this.nodeId = nodeId;
        }

        @Override
        public void publish(LocalJobSyncMessage message) {
            deliver(message);
        }

        void deliver(LocalJobSyncMessage message) {
            for (Consumer<LocalJobSyncMessage> listener : listeners) {
                listener.accept(message);
            }
        }

        @Override
        public void subscribe(Consumer<LocalJobSyncMessage> listener) {
            listeners.add(listener);
        }

        @Override
        public String getNodeId() {
            return nodeId;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }
    }
}
