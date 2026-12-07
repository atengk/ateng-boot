package io.github.atengk.boot.job.local.sync;

import io.github.atengk.boot.job.local.actuator.LocalJobEndpoint;
import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobClusterSyncEvent;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.storage.InMemoryJobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.InMemoryJobMetadataRepository;
import io.github.atengk.boot.job.local.storage.JobMetadataRepository;
import io.github.atengk.boot.job.local.template.DefaultLocalJobTemplate;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 多节点轻量集群动态同步、RELOAD 重建、64 条带锁并发隔离与 Actuator 端到端测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
@DisplayName("LocalJob 轻量集群动态同步、RELOAD 与任务级并发隔离测试")
class LocalJobClusterSyncTest {

    private final List<ThreadPoolTaskScheduler> createdSchedulers = new CopyOnWriteArrayList<>();

    @AfterEach
    void tearDownSchedulers() {
        for (ThreadPoolTaskScheduler scheduler : createdSchedulers) {
            scheduler.shutdown();
        }
        createdSchedulers.clear();
    }

    @Test
    @DisplayName("双节点动态生命周期同步闭环：PAUSE/RESUME/UPDATE_CRON/UPDATE_FIXED_RATE/UPDATE_FIXED_DELAY/REMOVE 同步落地且零二次写库与防回环")
    void testTwoNodeLifecycleAndScheduleSyncWithMemoryRepo() {
        InMemorySyncBus bus = new InMemorySyncBus();
        JobMetadataRepository repoA = mock(InMemoryJobMetadataRepository.class);
        JobMetadataRepository repoB = mock(InMemoryJobMetadataRepository.class);
        when(repoA.findByJobName(anyString())).thenReturn(Optional.empty());
        when(repoB.findByJobName(anyString())).thenReturn(Optional.empty());
        when(repoA.updateStatus(anyString(), any())).thenReturn(true);
        when(repoA.updateCron(anyString(), anyString())).thenReturn(true);
        when(repoA.updateFixedRate(anyString(), any())).thenReturn(true);
        when(repoA.updateFixedDelay(anyString(), any())).thenReturn(true);
        when(repoA.delete(anyString())).thenReturn(true);

        JobLocalProperties props = new JobLocalProperties();
        props.getClusterSync().setEnabled(true);

        LocalJobRegistry registryA = new LocalJobRegistry(
                createScheduler("sync-A-"), null, repoA, new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                bus.connect("node-A"), () -> null);
        LocalJobRegistry registryB = new LocalJobRegistry(
                createScheduler("sync-B-"), null, repoB, new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                bus.connect("node-B"), () -> null);

        List<JobClusterSyncEvent> eventsB = new CopyOnWriteArrayList<>();
        registryB.setApplicationEventPublisher(ev -> {
            if (ev instanceof JobClusterSyncEvent syncEvent) {
                eventsB.add(syncEvent);
            }
        });

        try {
            JobDefinition initDef = JobDefinition.builder()
                    .jobName("clusterSyncJob")
                    .triggerType(TriggerType.CRON)
                    .cron("0 0 1 * * ?")
                    .build();
            registryA.register(initDef.copy(), ctx -> JobResult.success("A"));
            registryB.register(initDef.copy(), ctx -> JobResult.success("B"));
            registryA.startAll();
            registryB.startAll();

            // 启动期 register 不应触发 RELOAD 广播
            assertThat(bus.publishedMessages).isEmpty();

            // 1. PAUSE 同步
            assertThat(registryA.pause("clusterSyncJob")).isTrue();
            assertThat(registryB.getJobInfo("clusterSyncJob").getStatus()).isEqualTo(JobStatus.PAUSED);

            // 2. RESUME 同步
            assertThat(registryA.resume("clusterSyncJob")).isTrue();
            assertThat(registryB.getJobInfo("clusterSyncJob").getStatus()).isEqualTo(JobStatus.RUNNING);

            // 3. UPDATE_CRON 同步
            assertThat(registryA.updateCron("clusterSyncJob", "0 0 4 * * ?")).isTrue();
            JobInfo infoAfterCron = registryB.getJobInfo("clusterSyncJob");
            assertThat(infoAfterCron.getTriggerType()).isEqualTo(TriggerType.CRON);
            assertThat(infoAfterCron.getCron()).isEqualTo("0 0 4 * * ?");

            // 4. UPDATE_FIXED_RATE 同步
            assertThat(registryA.updateFixedRate("clusterSyncJob", Duration.ofSeconds(25))).isTrue();
            JobInfo infoAfterRate = registryB.getJobInfo("clusterSyncJob");
            assertThat(infoAfterRate.getTriggerType()).isEqualTo(TriggerType.FIXED_RATE);
            assertThat(infoAfterRate.getFixedRate()).isEqualTo(Duration.ofSeconds(25));
            assertThat(infoAfterRate.getCron()).isNull();

            // 5. UPDATE_FIXED_DELAY 同步
            assertThat(registryA.updateFixedDelay("clusterSyncJob", Duration.ofSeconds(40))).isTrue();
            JobInfo infoAfterDelay = registryB.getJobInfo("clusterSyncJob");
            assertThat(infoAfterDelay.getTriggerType()).isEqualTo(TriggerType.FIXED_DELAY);
            assertThat(infoAfterDelay.getFixedDelay()).isEqualTo(Duration.ofSeconds(40));
            assertThat(infoAfterDelay.getFixedRate()).isNull();

            // 6. REMOVE 同步
            assertThat(registryA.remove("clusterSyncJob")).isTrue();
            assertThat(registryB.exists("clusterSyncJob")).isFalse();

            // 节点 B 作为纯同步消费端，严禁二次写入仓储，仅在初始 register 时调用过 1 次 save
            verify(repoB, times(1)).save(any());
            verify(repoB, times(0)).updateStatus(anyString(), any());
            verify(repoB, times(0)).updateCron(anyString(), anyString());
            verify(repoB, times(0)).updateFixedRate(anyString(), any());
            verify(repoB, times(0)).updateFixedDelay(anyString(), any());
            verify(repoB, times(0)).delete(anyString());
            // 总广播消息恰为 6 条（绝无回环二次广播）
            assertThat(bus.publishedMessages).hasSize(6);
            assertThat(eventsB).hasSize(6);
        } finally {
            registryA.destroy();
            registryB.destroy();
        }
    }

    @Test
    @DisplayName("非内存共享仓储开启 verifyFromRepository=true 时回查权威 DB 状态以对抗乱序，内存仓储依据时间戳拦截旧消息")
    void testAdaptiveRepositoryVerificationAndOutOfOrderGuard() {
        // 1. 共享（非 InMemory）仓储：即便收到滞后旧消息，依然回查仓储权威定义全量对齐
        InMemorySyncBus sharedBus = new InMemorySyncBus();
        JobMetadataRepository sharedRepo = mock(JobMetadataRepository.class);
        JobDefinition latestDbDef = JobDefinition.builder()
                .jobName("dbVerifiedJob")
                .triggerType(TriggerType.FIXED_RATE)
                .fixedRate(Duration.ofSeconds(90))
                .status(JobStatus.RUNNING)
                .build();
        when(sharedRepo.findByJobName("dbVerifiedJob")).thenReturn(Optional.of(latestDbDef));

        JobLocalProperties dbProps = new JobLocalProperties();
        dbProps.getClusterSync().setEnabled(true);
        dbProps.getClusterSync().setVerifyFromRepository(true);

        InMemorySyncBus.NodeSyncEndpoint endpointB = sharedBus.connect("node-db-B");
        LocalJobRegistry registryDbB = new LocalJobRegistry(
                null, null, sharedRepo, new InMemoryJobLogStorageProvider(10),
                null, dbProps, null, () -> List.of(), () -> null,
                endpointB, () -> null);
        registryDbB.register(JobDefinition.builder()
                .jobName("dbVerifiedJob")
                .triggerType(TriggerType.CRON)
                .cron("0 0 1 * * ?")
                .build(), ctx -> JobResult.success("OK"));

        // 注入一条旧的 PAUSE 消息，但共享 DB 权威状态已是 RUNNING + FIXED_RATE 90s
        LocalJobSyncMessage stalePauseMsg = LocalJobSyncMessage.builder()
                .sourceNodeId("node-db-A")
                .eventType(LocalJobSyncEventType.PAUSE)
                .jobName("dbVerifiedJob")
                .eventTimestamp(1000L)
                .build();
        endpointB.deliver(stalePauseMsg);

        JobInfo aligned = registryDbB.getJobInfo("dbVerifiedJob");
        assertThat(aligned.getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(aligned.getTriggerType()).isEqualTo(TriggerType.FIXED_RATE);
        assertThat(aligned.getFixedRate()).isEqualTo(Duration.ofSeconds(90));
        assertThat(aligned.getCron()).isNull();

        // 若权威 DB 返回 empty，即使收到 RESUME 消息也会对齐移除任务
        when(sharedRepo.findByJobName("dbVerifiedJob")).thenReturn(Optional.empty());
        endpointB.deliver(LocalJobSyncMessage.ofResume("node-db-A", "dbVerifiedJob"));
        assertThat(registryDbB.exists("dbVerifiedJob")).isFalse();

        // 2. 内存仓储模式跳过回查，拦截比已应用时间戳更旧的乱序消息
        InMemorySyncBus memBus = new InMemorySyncBus();
        InMemorySyncBus.NodeSyncEndpoint memEndpoint = memBus.connect("node-mem-B");
        LocalJobRegistry registryMemB = new LocalJobRegistry(
                null, null, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                null, dbProps, null, () -> List.of(), () -> null,
                memEndpoint, () -> null);
        registryMemB.register(JobDefinition.builder()
                .jobName("memOrderJob")
                .triggerType(TriggerType.CRON)
                .cron("0 0 1 * * ?")
                .build(), ctx -> JobResult.success("OK"));

        memEndpoint.deliver(LocalJobSyncMessage.builder()
                .sourceNodeId("node-mem-A")
                .eventType(LocalJobSyncEventType.UPDATE_CRON)
                .jobName("memOrderJob")
                .cron("0 0 6 * * ?")
                .eventTimestamp(2000L)
                .build());
        assertThat(registryMemB.getJobInfo("memOrderJob").getCron()).isEqualTo("0 0 6 * * ?");

        // 到达更旧时间戳 1500L 的消息必须被拦截忽略
        memEndpoint.deliver(LocalJobSyncMessage.builder()
                .sourceNodeId("node-mem-A")
                .eventType(LocalJobSyncEventType.UPDATE_CRON)
                .jobName("memOrderJob")
                .cron("0 0 2 * * ?")
                .eventTimestamp(1500L)
                .build());
        assertThat(registryMemB.getJobInfo("memOrderJob").getCron()).isEqualTo("0 0 6 * * ?");

        // 3. 外部非内存仓储显式关闭 verifyFromRepository=false 时直接应用消息，不再回查仓储
        JobMetadataRepository noVerifyRepo = mock(JobMetadataRepository.class);
        when(noVerifyRepo.findByJobName("noVerifyJob")).thenReturn(Optional.empty());
        JobLocalProperties noVerifyProps = new JobLocalProperties();
        noVerifyProps.getClusterSync().setEnabled(true);
        noVerifyProps.getClusterSync().setVerifyFromRepository(false);
        InMemorySyncBus.NodeSyncEndpoint noVerifyEndpoint = memBus.connect("node-noverify-B");
        LocalJobRegistry registryNoVerify = new LocalJobRegistry(
                null, null, noVerifyRepo, new InMemoryJobLogStorageProvider(10),
                null, noVerifyProps, null, () -> List.of(), () -> null,
                noVerifyEndpoint, () -> null);
        registryNoVerify.register(JobDefinition.builder()
                .jobName("noVerifyJob")
                .triggerType(TriggerType.CRON)
                .cron("0 0 1 * * ?")
                .build(), ctx -> JobResult.success("OK"));
        noVerifyEndpoint.deliver(LocalJobSyncMessage.ofUpdateCron("node-noverify-A", "noVerifyJob", "0 0 7 * * ?"));
        assertThat(registryNoVerify.getJobInfo("noVerifyJob").getCron()).isEqualTo("0 0 7 * * ?");
        verify(noVerifyRepo, times(1)).findByJobName("noVerifyJob");
    }

    @Test
    @DisplayName("RELOAD 动态重建事件闭环：支持跨节点新增、替换处理器与返回 empty 自动注销，缺 Handler 优雅降级")
    void testReloadLifecycleAndActuatorAlignment() {
        InMemorySyncBus bus = new InMemorySyncBus();
        JobLocalProperties props = new JobLocalProperties();
        props.getClusterSync().setEnabled(true);

        // 1. 无 LocalJobDynamicReloadHandler 时调用 reload 安全降级返回 false 且不广播
        LocalJobRegistry noHandlerRegistry = new LocalJobRegistry(
                null, null, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                bus.connect("node-no-handler"), () -> null);
        assertThat(noHandlerRegistry.reload("anyDynamicJob")).isFalse();
        assertThat(bus.publishedMessages).isEmpty();

        // 2. 双节点配置 LocalJobDynamicReloadHandler 演示新增 -> 替换 -> 下线移除
        AtomicReference<String> dynamicCron = new AtomicReference<>("0 0 6 * * ?");
        AtomicBoolean dynamicActive = new AtomicBoolean(true);
        LocalJobDynamicReloadHandler sharedHandler = jobName -> {
            if (!"dynamicBillingReportJob".equals(jobName) || !dynamicActive.get()) {
                return Optional.empty();
            }
            return Optional.of(LocalJobRegistration.of(
                    JobDefinition.builder()
                            .jobName("dynamicBillingReportJob")
                            .triggerType(TriggerType.CRON)
                            .cron(dynamicCron.get())
                            .description("动态报表生成任务")
                            .build(),
                    ctx -> JobResult.success("Report cron=" + dynamicCron.get())
            ));
        };

        InMemorySyncBus.NodeSyncEndpoint syncA = bus.connect("node-reload-A");
        InMemorySyncBus.NodeSyncEndpoint syncB = bus.connect("node-reload-B");
        LocalJobRegistry registryA = new LocalJobRegistry(
                null, null, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                syncA, () -> sharedHandler);
        LocalJobRegistry registryB = new LocalJobRegistry(
                null, null, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                syncB, () -> sharedHandler);

        LocalJobTemplate templateA = new DefaultLocalJobTemplate(registryA);
        LocalJobEndpoint endpointA = new LocalJobEndpoint(templateA, syncA);

        // 初始均无该动态任务
        assertThat(registryA.exists("dynamicBillingReportJob")).isFalse();
        assertThat(registryB.exists("dynamicBillingReportJob")).isFalse();

        // 通过 Actuator reload 新增上线并跨节点同步
        Map<String, Object> reloadResp = endpointA.executeAction("dynamicBillingReportJob", "reload", null);
        assertThat(reloadResp.get("success")).isEqualTo(true);
        assertThat(registryA.exists("dynamicBillingReportJob")).isTrue();
        assertThat(registryB.exists("dynamicBillingReportJob")).isTrue();
        assertThat(registryB.getJobInfo("dynamicBillingReportJob").getCron()).isEqualTo("0 0 6 * * ?");

        // 修改配置并再次 reload 原子替换
        dynamicCron.set("0 0 9 * * ?");
        assertThat(templateA.reload("dynamicBillingReportJob")).isTrue();
        assertThat(registryA.getJobInfo("dynamicBillingReportJob").getCron()).isEqualTo("0 0 9 * * ?");
        assertThat(registryB.getJobInfo("dynamicBillingReportJob").getCron()).isEqualTo("0 0 9 * * ?");
        assertThat(registryB.trigger("dynamicBillingReportJob", null).getMessage()).contains("0 0 9 * * ?");

        // 下线（Handler 返回 Optional.empty()）后双节点自动注销移除
        dynamicActive.set(false);
        assertThat(templateA.reload("dynamicBillingReportJob")).isTrue();
        assertThat(registryA.exists("dynamicBillingReportJob")).isFalse();
        assertThat(registryB.exists("dynamicBillingReportJob")).isFalse();

        // 远端 RELOAD 返回不匹配 jobName 时应 Fail-Fast 且不污染本地注册表，同时触发 RECEIVE/RELOAD/FAILED 事件
        List<JobClusterSyncEvent> syncEventsB = new CopyOnWriteArrayList<>();
        registryB.setApplicationEventPublisher(ev -> {
            if (ev instanceof JobClusterSyncEvent syncEvent) {
                syncEventsB.add(syncEvent);
            }
        });
        LocalJobDynamicReloadHandler mismatchedHandler = requested -> Optional.of(LocalJobRegistration.of(
                JobDefinition.builder()
                        .jobName("mismatchedOtherJob")
                        .triggerType(TriggerType.MANUAL)
                        .build(),
                ctx -> JobResult.success("mismatched")
        ));
        LocalJobRegistry registryMismatch = new LocalJobRegistry(
                null, null, new InMemoryJobMetadataRepository(), new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                syncB, () -> mismatchedHandler);
        registryMismatch.setApplicationEventPublisher(ev -> {
            if (ev instanceof JobClusterSyncEvent syncEvent) {
                syncEventsB.add(syncEvent);
            }
        });
        syncB.deliver(LocalJobSyncMessage.ofReload("node-reload-A", "expectedDynamicJob"));
        assertThat(registryMismatch.exists("expectedDynamicJob")).isFalse();
        assertThat(registryMismatch.exists("mismatchedOtherJob")).isFalse();
        assertThat(syncEventsB).anySatisfy(ev -> {
            assertThat(ev.getDirection()).isEqualTo("RECEIVE");
            assertThat(ev.getEventType()).isEqualTo(LocalJobSyncEventType.RELOAD);
            assertThat(ev.getJobName()).isEqualTo("expectedDynamicJob");
            assertThat(ev.getOutcome()).isEqualTo("FAILED");
        });

        // 本地 reload 返回不匹配 jobName 时同样 Fail-Fast 且零写入仓储与注册表
        JobMetadataRepository mockReloadRepo = mock(JobMetadataRepository.class);
        LocalJobRegistry localMismatchRegistry = new LocalJobRegistry(
                null, null, mockReloadRepo, new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                syncA, () -> mismatchedHandler);
        assertThatThrownBy(() -> localMismatchRegistry.reload("expectedDynamicJob"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not match");
        verify(mockReloadRepo, never()).save(any());
        assertThat(localMismatchRegistry.exists("expectedDynamicJob")).isFalse();
        assertThat(localMismatchRegistry.exists("mismatchedOtherJob")).isFalse();

        // 本地 reload 返回非法 Cron 时提前检验失败，原旧任务与仓储均保持未破坏原子状态
        AtomicReference<String> atomicJobCron = new AtomicReference<>("0 0 10 * * ?");
        LocalJobDynamicReloadHandler invalidCronHandler = req -> Optional.of(LocalJobRegistration.of(
                JobDefinition.builder()
                        .jobName("atomicPreserveJob")
                        .triggerType(TriggerType.CRON)
                        .cron(atomicJobCron.get())
                        .build(),
                ctx -> JobResult.success("OK")
        ));
        InMemoryJobMetadataRepository atomicRepo = new InMemoryJobMetadataRepository();
        LocalJobRegistry atomicRegistry = new LocalJobRegistry(
                createScheduler("atomic-"), null, atomicRepo, new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                bus.connect("node-atomic"), () -> invalidCronHandler);
        try {
            atomicRegistry.startAll();
            assertThat(atomicRegistry.reload("atomicPreserveJob")).isTrue();
            assertThat(atomicRegistry.getJobInfo("atomicPreserveJob").getStatus()).isEqualTo(JobStatus.RUNNING);

            atomicJobCron.set("invalid-cron-expression");
            assertThatThrownBy(() -> atomicRegistry.reload("atomicPreserveJob"))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThat(atomicRegistry.getJobInfo("atomicPreserveJob").getStatus()).isEqualTo(JobStatus.RUNNING);
            assertThat(atomicRegistry.getJobInfo("atomicPreserveJob").getCron()).isEqualTo("0 0 10 * * ?");
            assertThat(atomicRepo.findByJobName("atomicPreserveJob").orElseThrow().getCron()).isEqualTo("0 0 10 * * ?");
        } finally {
            atomicRegistry.destroy();
        }

        // 远端无 LocalJobDynamicReloadHandler 接收 RELOAD 事件时发布 RECEIVE/RELOAD/IGNORED 观测事件
        List<JobClusterSyncEvent> noHandlerEvents = new CopyOnWriteArrayList<>();
        noHandlerRegistry.setApplicationEventPublisher(ev -> {
            if (ev instanceof JobClusterSyncEvent syncEvent) {
                noHandlerEvents.add(syncEvent);
            }
        });
        ((InMemorySyncBus.NodeSyncEndpoint) noHandlerRegistry.getClusterSyncProvider())
                .deliver(LocalJobSyncMessage.ofReload("node-reload-A", "unknownRemoteJob"));
        assertThat(noHandlerEvents).anySatisfy(ev -> {
            assertThat(ev.getDirection()).isEqualTo("RECEIVE");
            assertThat(ev.getEventType()).isEqualTo(LocalJobSyncEventType.RELOAD);
            assertThat(ev.getJobName()).isEqualTo("unknownRemoteJob");
            assertThat(ev.getOutcome()).isEqualTo("IGNORED");
        });

        // 验证 Actuator listJobs 暴露 clusterSync 只读摘要
        Map<String, Object> listResp = endpointA.listJobs();
        @SuppressWarnings("unchecked")
        Map<String, Object> clusterSyncSummary = (Map<String, Object>) listResp.get("clusterSync");
        assertThat(clusterSyncSummary).isNotNull();
        assertThat(clusterSyncSummary.get("enabled")).isEqualTo(true);
        assertThat(clusterSyncSummary.get("nodeId")).isEqualTo("node-reload-A");
        assertThat(clusterSyncSummary.get("topic")).isEqualTo("ateng:job:local:sync");
    }

    @Test
    @DisplayName("发布 Fail-Open 容错与 64 条带锁并发隔离：广播异常不回滚本地/DB 变更，高频并发变更不产生状态撕裂")
    void testPublishFailOpenAndConcurrentStripeLock() throws Exception {
        LocalJobClusterSyncProvider failingPublisher = new LocalJobClusterSyncProvider() {
            @Override
            public void publish(LocalJobSyncMessage message) {
                throw new IllegalStateException("Simulated Redis publish failure");
            }

            @Override
            public void subscribe(Consumer<LocalJobSyncMessage> listener) {
            }

            @Override
            public String getNodeId() {
                return "node-fail-open";
            }

            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public String getProviderName() {
                return "FAILING_REDIS";
            }

            @Override
            public String getTopic() {
                return "ateng:job:local:sync";
            }
        };

        InMemoryJobMetadataRepository repo = new InMemoryJobMetadataRepository();
        JobLocalProperties props = new JobLocalProperties();
        props.getClusterSync().setEnabled(true);
        LocalJobRegistry registry = new LocalJobRegistry(
                createScheduler("concurrent-"), null, repo, new InMemoryJobLogStorageProvider(10),
                null, props, null, () -> List.of(), () -> null,
                failingPublisher, () -> null);

        List<JobClusterSyncEvent> syncEvents = new CopyOnWriteArrayList<>();
        registry.setApplicationEventPublisher(ev -> {
            if (ev instanceof JobClusterSyncEvent syncEvent) {
                syncEvents.add(syncEvent);
            }
        });

        try {
            registry.register(JobDefinition.builder()
                    .jobName("failOpenJob")
                    .triggerType(TriggerType.CRON)
                    .cron("0 0 1 * * ?")
                    .build(), ctx -> JobResult.success("OK"));
            registry.startAll();

            // 发布广播失败时，本地状态与仓储依然更新成功（Fail-Open），同时记录 FAILED 观测事件
            assertThat(registry.pause("failOpenJob")).isTrue();
            assertThat(registry.getJobInfo("failOpenJob").getStatus()).isEqualTo(JobStatus.PAUSED);
            assertThat(repo.findByJobName("failOpenJob").orElseThrow().getStatus()).isEqualTo(JobStatus.PAUSED);
            assertThat(syncEvents).anySatisfy(ev -> {
                assertThat(ev.getDirection()).isEqualTo("PUBLISH");
                assertThat(ev.getEventType()).isEqualTo(LocalJobSyncEventType.PAUSE);
                assertThat(ev.getOutcome()).isEqualTo("FAILED");
            });

            // 高并发修改同一任务，验证无未捕获异常且最终状态与调度任务保持严格自洽
            assertThat(registry.resume("failOpenJob")).isTrue();
            List<CompletableFuture<Void>> futures = new CopyOnWriteArrayList<>();
            for (int i = 0; i < 20; i++) {
                final int idx = i;
                futures.add(CompletableFuture.runAsync(() -> {
                    if (idx % 2 == 0) {
                        registry.updateCron("failOpenJob", "0 0 " + ((idx % 12) + 1) + " * * ?");
                    } else {
                        registry.updateFixedRate("failOpenJob", Duration.ofSeconds(10 + idx));
                    }
                }));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

            JobInfo finalInfo = registry.getJobInfo("failOpenJob");
            assertThat(finalInfo).isNotNull();
            assertThat(finalInfo.getStatus()).isEqualTo(JobStatus.RUNNING);
            if (finalInfo.getTriggerType() == TriggerType.CRON) {
                assertThat(finalInfo.getCron()).isNotBlank();
                assertThat(finalInfo.getFixedRate()).isNull();
            } else {
                assertThat(finalInfo.getFixedRate()).isNotNull();
                assertThat(finalInfo.getCron()).isNull();
            }
        } finally {
            registry.destroy();
        }
    }

    private ThreadPoolTaskScheduler createScheduler(String prefix) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix(prefix);
        scheduler.initialize();
        createdSchedulers.add(scheduler);
        return scheduler;
    }

    /**
     * 测试专用内存多节点 Pub/Sub 同步总线（模拟 Redis Pub/Sub 向所有已订阅节点广播）
     */
    static class InMemorySyncBus {

        final List<LocalJobSyncMessage> publishedMessages = new CopyOnWriteArrayList<>();
        private final Map<String, NodeSyncEndpoint> endpoints = new ConcurrentHashMap<>();

        NodeSyncEndpoint connect(String nodeId) {
            NodeSyncEndpoint endpoint = new NodeSyncEndpoint(nodeId);
            endpoints.put(nodeId, endpoint);
            return endpoint;
        }

        void broadcast(LocalJobSyncMessage message) {
            publishedMessages.add(message);
            for (NodeSyncEndpoint endpoint : endpoints.values()) {
                endpoint.deliver(message);
            }
        }

        class NodeSyncEndpoint implements LocalJobClusterSyncProvider {

            private final String nodeId;
            private final List<Consumer<LocalJobSyncMessage>> listeners = new CopyOnWriteArrayList<>();

            NodeSyncEndpoint(String nodeId) {
                this.nodeId = nodeId;
            }

            @Override
            public void publish(LocalJobSyncMessage message) {
                broadcast(message);
            }

            @Override
            public void subscribe(Consumer<LocalJobSyncMessage> listener) {
                if (listener != null) {
                    listeners.add(listener);
                }
            }

            void deliver(LocalJobSyncMessage message) {
                for (Consumer<LocalJobSyncMessage> listener : listeners) {
                    listener.accept(message);
                }
            }

            @Override
            public String getNodeId() {
                return nodeId;
            }

            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public String getProviderName() {
                return "IN_MEMORY_BUS";
            }

            @Override
            public String getTopic() {
                return "ateng:job:local:sync";
            }
        }
    }
}
