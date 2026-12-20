package io.github.atengk.boot.job.local;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator;
import io.github.atengk.boot.job.local.alert.JobAlertContext;
import io.github.atengk.boot.job.local.alert.LocalJobAlertListener;
import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.enums.JobTenantMode;
import io.github.atengk.boot.job.local.enums.OverlappingStrategy;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobClusterLockErrorEvent;
import io.github.atengk.boot.job.local.event.JobDiscardedEvent;
import io.github.atengk.boot.job.local.event.JobFailedEvent;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobLockHandle;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.registry.ScheduledJobTask;
import io.github.atengk.boot.job.local.storage.InMemoryJobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.InMemoryJobMetadataRepository;
import io.github.atengk.boot.job.local.storage.JobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.JobMetadataRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 单行日志截断、入参上下文安全防护、日志清理频控与配置仲裁对抗性测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
@DisplayName("LocalJob 生产加固、上下文安全防卫与配置仲裁测试")
class LocalJobHardeningAndSecurityTest {

    @AfterEach
    void tearDown() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("单行日志截断：默认 2000 字符截断并追加 [LINE_TRUNCATED]，支持自定义上限与 <=0 不限制")
    void testSingleLogLineTruncation() {
        // 1. 默认上限 2000 字符
        JobContext defaultCtx = JobContext.builder().jobName("truncDefault").build();
        String exactLine = "A".repeat(JobContext.DEFAULT_MAX_LOG_LINE_LENGTH);
        String overLine = "B".repeat(JobContext.DEFAULT_MAX_LOG_LINE_LENGTH + 50);
        defaultCtx.log(exactLine);
        defaultCtx.log(overLine);

        List<String> defaultLogs = defaultCtx.getLogs();
        assertThat(defaultLogs).hasSize(2);
        assertThat(defaultLogs.get(0)).endsWith(exactLine).doesNotContain(JobContext.LINE_TRUNCATED_SUFFIX);
        assertThat(defaultLogs.get(1)).contains("B".repeat(2000) + JobContext.LINE_TRUNCATED_SUFFIX);
        assertThat(defaultLogs.get(1)).doesNotContain("B".repeat(2001));

        // 2. 通过 JobLocalProperties 自定义单行长度限制（如 20 字符）透传至执行上下文
        JobLocalProperties properties = new JobLocalProperties();
        assertThat(properties.getMaxLogLineLength()).isEqualTo(2000);
        properties.setMaxLogLineLength(20);
        InMemoryJobLogStorageProvider logStorage = new InMemoryJobLogStorageProvider(10);
        LocalJobRegistry registry = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                logStorage, null, properties);

        registry.register(JobDefinition.builder()
                .jobName("customLineLimitJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> {
            ctx.log("01234567890123456789XYZ");
            return JobResult.success("OK");
        });
        registry.trigger("customLineLimitJob", null);

        List<JobExecutionRecord> records = registry.listRecentLogs("customLineLimitJob", 1);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).getLogs().get(0))
                .contains("01234567890123456789" + JobContext.LINE_TRUNCATED_SUFFIX)
                .doesNotContain("XYZ");

        // 3. maxLogLineLength <= 0 表示不限制单行长度
        properties.setMaxLogLineLength(0);
        registry.register(JobDefinition.builder()
                .jobName("unlimitedLineJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> {
            ctx.log("U".repeat(3500));
            return JobResult.success("OK");
        });
        registry.trigger("unlimitedLineJob", null);
        List<JobExecutionRecord> unlimitedRecords = registry.listRecentLogs("unlimitedLineJob", 1);
        assertThat(unlimitedRecords.get(0).getLogs().get(0))
                .contains("U".repeat(3500))
                .doesNotContain(JobContext.LINE_TRUNCATED_SUFFIX);
    }

    @Test
    @DisplayName("入参上下文安全防卫：默认禁止覆写 traceId/userId/已绑定 tenantId，且彻底拦截 null/空白防注入")
    void testParamsContextOverrideGuardAndNullHygiene() {
        JobLocalProperties properties = new JobLocalProperties();
        assertThat(properties.isAllowContextOverrideFromParams()).isFalse();

        LocalJobRegistry registry = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                new InMemoryJobLogStorageProvider(20), null, properties);

        AtomicReference<String> capturedTraceId = new AtomicReference<>();
        AtomicReference<String> capturedUserId = new AtomicReference<>();
        AtomicReference<String> capturedTenantId = new AtomicReference<>();
        AtomicReference<String> capturedCtxTenantId = new AtomicReference<>();

        registry.register(JobDefinition.builder()
                .jobName("paramSecurityJob")
                .triggerType(TriggerType.MANUAL)
                .tenantMode(JobTenantMode.PARAM)
                .build(), ctx -> {
            capturedTraceId.set(ctx.getTraceId());
            capturedUserId.set(UserContextHolder.get());
            capturedTenantId.set(TenantContextHolder.getTenantId());
            capturedCtxTenantId.set(ctx.getTenantId());
            return JobResult.success("OK");
        });

        // 1. 传入含 null / 空白值的 params，默认安全开关下绝不注入 "null"，也不覆写 traceId/userId
        Map<String, Object> nullParams = new HashMap<>();
        nullParams.put("traceId", null);
        nullParams.put("userId", null);
        nullParams.put("tenantId", "   ");
        registry.trigger("paramSecurityJob", nullParams);
        assertThat(capturedTraceId.get()).hasSize(32).isNotEqualTo("null");
        assertThat(capturedUserId.get()).isEqualTo("SYSTEM");
        assertThat(capturedTenantId.get()).isNull();
        assertThat(capturedCtxTenantId.get()).isNull();

        // 2. 默认关闭时，即便传入非空 traceId/userId 也不允许覆写；无上下文的 PARAM 任务可读取非空 tenantId
        Map<String, Object> spoofParams = Map.of(
                "traceId", "forged-trace-id",
                "userId", "forged-admin",
                "tenantId", "tenant-param-01"
        );
        registry.trigger("paramSecurityJob", spoofParams);
        assertThat(capturedTraceId.get()).hasSize(32).isNotEqualTo("forged-trace-id");
        assertThat(capturedUserId.get()).isEqualTo("SYSTEM");
        assertThat(capturedTenantId.get()).isEqualTo("tenant-param-01");
        assertThat(capturedCtxTenantId.get()).isEqualTo("tenant-param-01");

        // 3. 调用方已绑定租户上下文与操作人时，PARAM 任务严禁外部 params 越权篡改已绑定租户或操作人
        UserContextHolder.set("auth-user-88");
        TenantContextHolder.setTenantId("tenant-auth-88");
        registry.trigger("paramSecurityJob", Map.of(
                "traceId", "forged-trace-id-2",
                "userId", "attacker",
                "tenantId", "tenant-victim-99"
        ));
        assertThat(capturedTraceId.get()).hasSize(32).isNotEqualTo("forged-trace-id-2");
        assertThat(capturedUserId.get()).isEqualTo("auth-user-88");
        assertThat(capturedTenantId.get()).isEqualTo("tenant-auth-88");
        assertThat(capturedCtxTenantId.get()).isEqualTo("tenant-auth-88");

        // 4. 开启 allowContextOverrideFromParams=true 后允许非空非空白参数显式覆写（仍拦截 null/空白）
        properties.setAllowContextOverrideFromParams(true);
        registry.trigger("paramSecurityJob", Map.of(
                "traceId", "custom-trace-001",
                "userId", "ops-operator",
                "tenantId", "tenant-override-02"
        ));
        assertThat(capturedTraceId.get()).isEqualTo("custom-trace-001");
        assertThat(capturedUserId.get()).isEqualTo("ops-operator");
        assertThat(capturedTenantId.get()).isEqualTo("tenant-override-02");
        assertThat(capturedCtxTenantId.get()).isEqualTo("tenant-override-02");

        // 开启开关但传 null 时仍绝不写入 "null"
        Map<String, Object> nullOverrideParams = new HashMap<>();
        nullOverrideParams.put("userId", null);
        nullOverrideParams.put("traceId", "");
        registry.trigger("paramSecurityJob", nullOverrideParams);
        assertThat(capturedTraceId.get()).hasSize(32).isNotEqualTo("null");
        assertThat(capturedUserId.get()).isEqualTo("auth-user-88");
    }

    @Test
    @DisplayName("日志热路径限流与抢锁噪声治理：CAS 频控 cleanExpiredLogs，默认跳过落盘 SKIPPED_CLUSTER_LOCKED")
    void testLogCleanupRateLimitAndClusterLockedPersistenceToggle() {
        // 1. 验证默认 logCleanupInterval=1h 下连续多次执行仅触发 1 次过期清理，避免每次执行全表删除放大
        JobLocalProperties rateProps = new JobLocalProperties();
        assertThat(rateProps.getLogCleanupInterval()).isEqualTo(Duration.ofHours(1));
        assertThat(rateProps.isPersistClusterLockedLog()).isFalse();

        JobLogStorageProvider mockStorage = mock(JobLogStorageProvider.class);
        LocalJobRegistry rateRegistry = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                mockStorage, null, rateProps);
        rateRegistry.register(JobDefinition.builder()
                .jobName("hotPathJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> JobResult.success("OK"));
        rateRegistry.register(JobDefinition.builder()
                .jobName("hotPathJobB")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> JobResult.success("OK-B"));

        for (int i = 0; i < 5; i++) {
            rateRegistry.trigger("hotPathJob", null);
        }
        // 触发第二个任务验证跨任务名共享全局 CAS 节流时间戳
        rateRegistry.trigger("hotPathJobB", null);
        verify(mockStorage, times(6)).saveLog(any(JobExecutionRecord.class));
        verify(mockStorage, times(1)).cleanExpiredLogs(any(Duration.class));

        // 2. 将 logCleanupInterval 设为 0s 后彻底关闭热路径清理
        JobLocalProperties disabledCleanProps = new JobLocalProperties();
        disabledCleanProps.setLogCleanupInterval(Duration.ZERO);
        JobLogStorageProvider noCleanStorage = mock(JobLogStorageProvider.class);
        LocalJobRegistry noCleanRegistry = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                noCleanStorage, null, disabledCleanProps);
        noCleanRegistry.register(JobDefinition.builder()
                .jobName("noHotCleanJob")
                .triggerType(TriggerType.MANUAL)
                .build(), ctx -> JobResult.success("OK"));
        noCleanRegistry.trigger("noHotCleanJob", null);
        verify(noCleanStorage, times(1)).saveLog(any(JobExecutionRecord.class));
        verify(noCleanStorage, never()).cleanExpiredLogs(any(Duration.class));

        // 3. 默认 persistClusterLockedLog=false：集群抢锁竞争失败更新 lastStatus 但不落盘日志
        JobClusterLockProvider alwaysContendedLock = new JobClusterLockProvider() {
            @Override
            public JobLockHandle tryLock(String jobName, Duration leaseTime) {
                return JobLockHandle.failed(jobName);
            }

            @Override
            public boolean unlock(JobLockHandle handle) {
                return false;
            }
        };
        InMemoryJobLogStorageProvider lockLogStorage = new InMemoryJobLogStorageProvider(20);
        LocalJobRegistry lockRegistryDefault = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                lockLogStorage, alwaysContendedLock, new JobLocalProperties());
        lockRegistryDefault.register(JobDefinition.builder()
                .jobName("contendedJob")
                .triggerType(TriggerType.MANUAL)
                .clusterLock(true)
                .build(), ctx -> JobResult.success("OK"));
        lockRegistryDefault.trigger("contendedJob", null);
        assertThat(lockRegistryDefault.getJobInfo("contendedJob").getLastStatus()).isEqualTo("SKIPPED_CLUSTER_LOCKED");
        assertThat(lockLogStorage.listLogs("contendedJob", 10)).isEmpty();

        // 4. 开启 persistClusterLockedLog=true 后恢复落盘记录
        JobLocalProperties persistProps = new JobLocalProperties();
        persistProps.setPersistClusterLockedLog(true);
        InMemoryJobLogStorageProvider persistLogStorage = new InMemoryJobLogStorageProvider(20);
        LocalJobRegistry lockRegistryPersist = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                persistLogStorage, alwaysContendedLock, persistProps);
        lockRegistryPersist.register(JobDefinition.builder()
                .jobName("contendedJobPersist")
                .triggerType(TriggerType.MANUAL)
                .clusterLock(true)
                .build(), ctx -> JobResult.success("OK"));
        lockRegistryPersist.trigger("contendedJobPersist", null);
        assertThat(persistLogStorage.listLogs("contendedJobPersist", 10))
                .singleElement()
                .satisfies(rec -> assertThat(rec.getStatus()).isEqualTo("SKIPPED_CLUSTER_LOCKED"));
    }

    @Test
    @DisplayName("preferDatabaseConfig=true 重启仲裁：保留全量在线可调字段且不反向 save 覆写仓储，部分列持久化不抹除注解")
    void testPreferDatabaseConfigFullMergeAndNoOverwrite() {
        // 场景 1：DB 保存了全量在线调优后的配置（含基本类型显式置为 false / 0 / 1 与触发类型切换），重启不被代码注解覆盖
        JobMetadataRepository mockRepo = mock(JobMetadataRepository.class);
        JobDefinition persistedFull = JobDefinition.builder()
                .jobName("fullMergeJob")
                .status(JobStatus.PAUSED)
                .enabled(false)
                .triggerType(TriggerType.FIXED_RATE)
                .fixedRate(Duration.ofSeconds(45))
                .initialDelay(Duration.ofSeconds(12))
                .description("DB在线调整描述")
                .strategy(OverlappingStrategy.QUEUE)
                .timeout(Duration.ofSeconds(20))
                .maxRetries(0)
                .retryInterval(Duration.ofSeconds(9))
                .clusterLock(false)
                .clusterLockLeaseTime(Duration.ofMinutes(8))
                .clusterLockMinHoldTime(Duration.ofMillis(750))
                .fallbackMethod("dbFallbackMethod")
                .tenantMode(JobTenantMode.PARAM)
                .tenantConcurrency(1)
                .build();
        when(mockRepo.findByJobName("fullMergeJob")).thenReturn(Optional.of(persistedFull));

        JobLocalProperties props = new JobLocalProperties();
        props.setPreferDatabaseConfig(true);
        LocalJobRegistry registry = new LocalJobRegistry(null, null, mockRepo,
                new InMemoryJobLogStorageProvider(10), null, props);

        JobDefinition staticAnnotationDef = JobDefinition.builder()
                .jobName("fullMergeJob")
                .status(JobStatus.RUNNING)
                .enabled(true)
                .triggerType(TriggerType.CRON)
                .cron("0 0 2 * * ?")
                .initialDelay(Duration.ofSeconds(3))
                .description("注解初始描述")
                .strategy(OverlappingStrategy.CONCURRENT)
                .timeout(Duration.ofSeconds(5))
                .maxRetries(4)
                .retryInterval(Duration.ofSeconds(1))
                .clusterLock(true)
                .clusterLockLeaseTime(Duration.ofMinutes(2))
                .clusterLockMinHoldTime(Duration.ofMillis(100))
                .fallbackMethod("codeFallbackMethod")
                .tenantMode(JobTenantMode.ITERATE)
                .tenantConcurrency(5)
                .build();

        ScheduledJobTask fullTask = registry.register(staticAnnotationDef, ctx -> JobResult.success("OK"));
        JobDefinition effective = fullTask.getDefinition();
        assertThat(effective.getStatus()).isEqualTo(JobStatus.PAUSED);
        assertThat(effective.isEnabled()).isFalse();
        assertThat(effective.getTriggerType()).isEqualTo(TriggerType.FIXED_RATE);
        assertThat(effective.getFixedRate()).isEqualTo(Duration.ofSeconds(45));
        assertThat(effective.getCron()).isNull();
        assertThat(effective.getInitialDelay()).isEqualTo(Duration.ofSeconds(12));
        assertThat(effective.getDescription()).isEqualTo("DB在线调整描述");
        assertThat(effective.getStrategy()).isEqualTo(OverlappingStrategy.QUEUE);
        assertThat(effective.getTimeout()).isEqualTo(Duration.ofSeconds(20));
        assertThat(effective.getMaxRetries()).isEqualTo(0);
        assertThat(effective.getRetryInterval()).isEqualTo(Duration.ofSeconds(9));
        assertThat(effective.isClusterLock()).isFalse();
        assertThat(effective.getClusterLockLeaseTime()).isEqualTo(Duration.ofMinutes(8));
        assertThat(effective.getClusterLockMinHoldTime()).isEqualTo(Duration.ofMillis(750));
        assertThat(effective.getFallbackMethod()).isEqualTo("dbFallbackMethod");
        assertThat(effective.getTenantMode()).isEqualTo(JobTenantMode.PARAM);
        assertThat(effective.getTenantConcurrency()).isEqualTo(1);
        // 命中持久化记录时绝不反向 save 覆盖仓储
        verify(mockRepo, never()).save(any(JobDefinition.class));

        // 场景 2：DB 仅持久化了部分字段（如仅 status + fixedRate），未持久化的注解字段（如 clusterLock=true, maxRetries=3）不被误抹除
        JobDefinition partialDbDef = JobDefinition.builder()
                .jobName("partialMergeJob")
                .status(JobStatus.PAUSED)
                .triggerType(TriggerType.FIXED_RATE)
                .fixedRate(Duration.ofMinutes(10))
                .build();
        when(mockRepo.findByJobName("partialMergeJob")).thenReturn(Optional.of(partialDbDef));

        ScheduledJobTask partialTask = registry.register(JobDefinition.builder()
                .jobName("partialMergeJob")
                .triggerType(TriggerType.CRON)
                .cron("0 0 1 * * ?")
                .clusterLock(true)
                .maxRetries(3)
                .strategy(OverlappingStrategy.QUEUE)
                .tenantMode(JobTenantMode.ITERATE)
                .tenantConcurrency(4)
                .build(), ctx -> JobResult.success("OK"));

        JobDefinition partialMerged = partialTask.getDefinition();
        assertThat(partialMerged.getStatus()).isEqualTo(JobStatus.PAUSED);
        assertThat(partialMerged.isEnabled()).isFalse();
        assertThat(partialMerged.getTriggerType()).isEqualTo(TriggerType.FIXED_RATE);
        assertThat(partialMerged.getFixedRate()).isEqualTo(Duration.ofMinutes(10));
        assertThat(partialMerged.getCron()).isNull();
        assertThat(partialMerged.isClusterLock()).isTrue();
        assertThat(partialMerged.getMaxRetries()).isEqualTo(3);
        assertThat(partialMerged.getStrategy()).isEqualTo(OverlappingStrategy.QUEUE);
        assertThat(partialMerged.getTenantMode()).isEqualTo(JobTenantMode.ITERATE);
        assertThat(partialMerged.getTenantConcurrency()).isEqualTo(4);
    }

    @Test
    @DisplayName("集群锁存储异常容错策略：FAIL_CLOSED 跳过并发布 JobFailedEvent 联动告警（不发 JobDiscardedEvent），FAIL_OPEN 放行本地执行")
    void testClusterLockFailurePolicyBehavior() {
        JobClusterLockProvider errorLockProvider = new JobClusterLockProvider() {
            @Override
            public JobLockHandle tryLock(String jobName, Duration leaseTime) {
                return JobLockHandle.error(jobName, new IllegalStateException("Redis connection lost"));
            }

            @Override
            public boolean unlock(JobLockHandle handle) {
                return false;
            }
        };

        // 1. 默认 FAIL_CLOSED：跳过执行、落盘 CLUSTER_LOCK_ERROR、仅发 JobClusterLockErrorEvent + JobFailedEvent（不发 JobDiscardedEvent），联动防风暴告警
        JobLocalProperties closedProps = new JobLocalProperties();
        assertThat(closedProps.getClusterLock().getFailurePolicy()).isEqualTo(ClusterLockFailurePolicy.FAIL_CLOSED);
        InMemoryJobLogStorageProvider closedLogStorage = new InMemoryJobLogStorageProvider(20);
        LocalJobRegistry closedRegistry = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                closedLogStorage, errorLockProvider, closedProps);

        List<JobAlertContext> capturedAlerts = new java.util.concurrent.CopyOnWriteArrayList<>();
        AntiStormJobAlertAggregator aggregator = new AntiStormJobAlertAggregator(capturedAlerts::add);
        LocalJobAlertListener alertListener = new LocalJobAlertListener(capturedAlerts::add, aggregator);
        List<Object> publishedEvents = new java.util.concurrent.CopyOnWriteArrayList<>();
        closedRegistry.setApplicationEventPublisher(event -> {
            publishedEvents.add(event);
            if (event instanceof JobFailedEvent failedEvent) {
                alertListener.onJobFailed(failedEvent);
            }
        });

        AtomicInteger closedExecCount = new AtomicInteger(0);
        closedRegistry.register(JobDefinition.builder()
                .jobName("lockErrorClosedJob")
                .triggerType(TriggerType.MANUAL)
                .clusterLock(true)
                .build(), ctx -> {
            closedExecCount.incrementAndGet();
            return JobResult.success("Should not execute");
        });

        JobResult closedResult = closedRegistry.trigger("lockErrorClosedJob", null);
        assertThat(closedResult.isSuccess()).isFalse();
        assertThat(closedResult.getMessage()).contains("Redis connection lost");
        assertThat(closedExecCount.get()).isEqualTo(0);
        assertThat(closedRegistry.getJobInfo("lockErrorClosedJob").getLastStatus()).isEqualTo("CLUSTER_LOCK_ERROR");
        assertThat(closedLogStorage.listLogs("lockErrorClosedJob", 10))
                .singleElement()
                .satisfies(rec -> assertThat(rec.getStatus()).isEqualTo("CLUSTER_LOCK_ERROR"));
        assertThat(publishedEvents).anyMatch(e -> e instanceof JobClusterLockErrorEvent);
        assertThat(publishedEvents).anyMatch(e -> e instanceof JobFailedEvent);
        assertThat(publishedEvents).noneMatch(e -> e instanceof JobDiscardedEvent);
        assertThat(capturedAlerts).hasSize(1);
        assertThat(capturedAlerts.get(0).getErrorMsg()).contains("Redis connection lost");

        // 2. FAIL_OPEN：记录错误事件后放行本次本地执行
        JobLocalProperties openProps = new JobLocalProperties();
        openProps.getClusterLock().setFailurePolicy(ClusterLockFailurePolicy.FAIL_OPEN);
        InMemoryJobLogStorageProvider openLogStorage = new InMemoryJobLogStorageProvider(20);
        LocalJobRegistry openRegistry = new LocalJobRegistry(null, null, new InMemoryJobMetadataRepository(),
                openLogStorage, errorLockProvider, openProps);
        List<Object> openEvents = new java.util.concurrent.CopyOnWriteArrayList<>();
        openRegistry.setApplicationEventPublisher(openEvents::add);

        AtomicInteger openExecCount = new AtomicInteger(0);
        openRegistry.register(JobDefinition.builder()
                .jobName("lockErrorOpenJob")
                .triggerType(TriggerType.MANUAL)
                .clusterLock(true)
                .build(), ctx -> {
            openExecCount.incrementAndGet();
            return JobResult.success("Executed under FAIL_OPEN");
        });

        JobResult openResult = openRegistry.trigger("lockErrorOpenJob", null);
        assertThat(openResult.isSuccess()).isTrue();
        assertThat(openExecCount.get()).isEqualTo(1);
        assertThat(openRegistry.getJobInfo("lockErrorOpenJob").getLastStatus()).isEqualTo("SUCCESS");
        assertThat(openEvents).anySatisfy(e -> {
            assertThat(e).isInstanceOf(JobClusterLockErrorEvent.class);
            assertThat(((JobClusterLockErrorEvent) e).getPolicy()).isEqualTo(ClusterLockFailurePolicy.FAIL_OPEN);
        });
    }
}
