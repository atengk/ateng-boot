package io.github.atengk.boot.sample.job.local;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator;
import io.github.atengk.boot.job.local.alert.JobAlertContext;
import io.github.atengk.boot.job.local.enums.DiscardReason;
import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobDiscardedEvent;
import io.github.atengk.boot.job.local.event.JobEvent;
import io.github.atengk.boot.job.local.event.JobFailedEvent;
import io.github.atengk.boot.job.local.event.JobSlowEvent;
import io.github.atengk.boot.job.local.event.JobStartingEvent;
import io.github.atengk.boot.job.local.event.JobSuccessEvent;
import io.github.atengk.boot.job.local.event.JobTimeoutEvent;
import io.github.atengk.boot.job.local.exception.JobTimeoutException;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobLockHandle;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import io.github.atengk.boot.sample.job.local.handler.SampleCustomJobAlertHandler;
import io.github.atengk.boot.sample.job.local.handler.SampleDynamicReportReloadHandler;
import io.github.atengk.boot.sample.job.local.handler.SampleGlobalTimeoutFallbackHandler;
import io.github.atengk.boot.sample.job.local.interceptor.SampleMaintenanceInterceptor;
import io.github.atengk.boot.sample.job.local.job.BatchSettlementSlowCancelScenarioJob;
import io.github.atengk.boot.sample.job.local.job.ClusterDeduplicationScenarioJob;
import io.github.atengk.boot.sample.job.local.job.DailyReconciliationScenarioJob;
import io.github.atengk.boot.sample.job.local.job.MultiTenantBillingScenarioJob;
import io.github.atengk.boot.sample.job.local.job.OrderTimeoutCancelScenarioJob;
import io.github.atengk.boot.sample.job.local.job.PaymentReconcileFallbackScenarioJob;
import io.github.atengk.boot.sample.job.local.job.SystemMetricsSamplingScenarioJob;
import io.github.atengk.boot.sample.job.local.job.TypedParamArchivingScenarioJob;
import io.github.atengk.boot.sample.job.local.listener.SampleJobEventListener;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 工业级单机定时任务样例工程端到端自洽集成测试套件
 * <p>
 * 全真覆盖 7 大专职业务场景任务调度、三大高内聚领域 Controller (Schedule/Manage/Audit) 与 Actuator 运维管控端点交互。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-01
 */
@SpringBootTest(classes = SampleJobLocalApplication.class)
@AutoConfigureMockMvc
class SampleJobLocalIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private LocalJobTemplate localJobTemplate;

    @Autowired
    private DailyReconciliationScenarioJob dailyReconciliationScenarioJob;

    @Autowired
    private OrderTimeoutCancelScenarioJob orderTimeoutCancelScenarioJob;

    @Autowired
    private MultiTenantBillingScenarioJob multiTenantBillingScenarioJob;

    @Autowired
    private SystemMetricsSamplingScenarioJob systemMetricsSamplingScenarioJob;

    @Autowired
    private TypedParamArchivingScenarioJob typedParamArchivingScenarioJob;

    @Autowired
    private ClusterDeduplicationScenarioJob clusterDeduplicationScenarioJob;

    @Autowired
    private SampleJobEventListener sampleJobEventListener;

    @Autowired
    private SampleCustomJobAlertHandler sampleCustomJobAlertHandler;

    @Autowired
    private PaymentReconcileFallbackScenarioJob paymentReconcileFallbackScenarioJob;

    @Autowired
    private SampleMaintenanceInterceptor sampleMaintenanceInterceptor;

    @Autowired
    private SampleGlobalTimeoutFallbackHandler sampleGlobalTimeoutFallbackHandler;

    @Autowired
    private SampleDynamicReportReloadHandler sampleDynamicReportReloadHandler;

    @Autowired
    private JobClusterLockProvider jobClusterLockProvider;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private Environment environment;

    @Autowired
    private BatchSettlementSlowCancelScenarioJob batchSettlementSlowCancelScenarioJob;

    @Autowired
    private ObjectProvider<AntiStormJobAlertAggregator> alertAggregatorProvider;

    private boolean isLocalProfile() {
        return Arrays.asList(environment.getActiveProfiles()).contains("local");
    }

    private String expectedClusterLockProvider() {
        List<String> profiles = Arrays.asList(environment.getActiveProfiles());
        if (profiles.contains("local-jdbc")) {
            return "JDBC";
        }
        return profiles.contains("local") ? "REDIS" : "LOCAL";
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        MDC.clear();
        TenantContextHolder.clear();
        sampleMaintenanceInterceptor.setMaintenanceMode(false);
        sampleMaintenanceInterceptor.resetCounters();
        sampleGlobalTimeoutFallbackHandler.setEnabled(false);
        paymentReconcileFallbackScenarioJob.setSimulateTimeout(false);
        sampleJobEventListener.clearEvents();
        sampleCustomJobAlertHandler.clearAlerts();
        orderTimeoutCancelScenarioJob.setSimulateTimeout(false);
        orderTimeoutCancelScenarioJob.resetAttemptCount();
        multiTenantBillingScenarioJob.setSimulatedFailedTenant(null);
        multiTenantBillingScenarioJob.clearExecutedTenants();
        sampleDynamicReportReloadHandler.resetDefaults();
        batchSettlementSlowCancelScenarioJob.resetState();
        AntiStormJobAlertAggregator aggregator = alertAggregatorProvider.getIfAvailable();
        if (aggregator != null) {
            aggregator.reset("orderTimeoutCancelJob");
            aggregator.reset("batchSettlementSlowCancelJob");
            aggregator.reset("typedParamArchivingJob");
            aggregator.reset("paymentReconcileFallbackJob");
        }
        if (localJobTemplate.exists(SampleDynamicReportReloadHandler.DYNAMIC_SALES_REPORT_JOB)) {
            localJobTemplate.remove(SampleDynamicReportReloadHandler.DYNAMIC_SALES_REPORT_JOB);
        }
        if (localJobTemplate.exists("manualDynamicAuditJob")) {
            localJobTemplate.remove("manualDynamicAuditJob");
        }
        // 等待集群互斥锁最小持有防时钟漂移窗口自然过期，避免跨用例间抢锁相互干扰
        long deadline = System.currentTimeMillis() + 1500;
        while (localJobTemplate.isClusterLocked("clusterDeduplicationJob") && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        // 等待可能仍在后台运行的周期任务排空，避免跨用例触发 DISCARD 重叠竞争
        waitUntilJobIdle("orderTimeoutCancelJob", 2000);
        waitUntilJobIdle("systemMetricsSamplingJob", 2000);
    }

    private void waitUntilJobIdle(String jobName, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (localJobTemplate.isExecuting(jobName) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
    }

    @Test
    @DisplayName("验证 7 大业务场景任务成功扫描并注册至受管注册表")
    void testAllScenariosRegistered() {
        List<JobInfo> jobs = localJobTemplate.listJobs();
        assertThat(jobs).isNotEmpty();

        List<String> jobNames = jobs.stream().map(JobInfo::getJobName).toList();
        assertThat(jobNames).contains(
                "dailyReconciliationJob",
                "orderTimeoutCancelJob",
                "multiTenantBillingJob",
                "systemMetricsSamplingJob",
                "typedParamArchivingJob",
                "clusterDeduplicationJob",
                "paymentReconcileFallbackJob",
                "batchSettlementSlowCancelJob"
        );
    }

    @Test
    @DisplayName("场景 1：每日财务对账 Cron 任务执行、结构化日志与领域事件验证")
    void testScenario1DailyReconciliationCron() {
        JobResult result = localJobTemplate.trigger("dailyReconciliationJob");
        assertThat(result).isNotNull();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMessage()).contains("对账完成");
        assertThat(dailyReconciliationScenarioJob.getExecutionCount()).isGreaterThanOrEqualTo(1);

        // 验证执行历史审计日志
        List<JobExecutionRecord> records = localJobTemplate.listRecentLogs("dailyReconciliationJob", 5);
        assertThat(records).isNotEmpty();
        JobExecutionRecord latest = records.get(0);
        assertThat(latest.getJobName()).isEqualTo("dailyReconciliationJob");
        assertThat(latest.getStatus()).isEqualTo("SUCCESS");
        assertThat(latest.getTriggerType()).isEqualTo(TriggerType.MANUAL);
        assertThat(latest.getTraceId()).isNotBlank();
        assertThat(latest.getLogs()).anyMatch(log -> log.contains("对账批次加载完成"));

        // 验证领域事件发布
        List<JobEvent> events = sampleJobEventListener.getCapturedEvents();
        assertThat(events).anyMatch(e -> e instanceof JobStartingEvent && "dailyReconciliationJob".equals(e.getJobName()));
        assertThat(events).anyMatch(e -> e instanceof JobSuccessEvent && "dailyReconciliationJob".equals(e.getJobName()));
    }

    @Test
    @DisplayName("场景 2：订单超时关单任务的 FixedDelay 正常执行与硬超时熔断重试及告警")
    void testScenario2OrderTimeoutCancelAndRetry() {
        // 1. 正常调度验证
        JobResult normalResult = localJobTemplate.trigger("orderTimeoutCancelJob");
        assertThat(normalResult.isSuccess()).isTrue();
        assertThat(normalResult.getMessage()).contains("扫描并关闭超时订单");

        // 2. 模拟超时熔断与指数退避重试 (1次初始 + 2次重试 = 3次尝试)
        orderTimeoutCancelScenarioJob.resetAttemptCount();
        orderTimeoutCancelScenarioJob.setSimulateTimeout(true);
        sampleJobEventListener.clearEvents();
        sampleCustomJobAlertHandler.clearAlerts();

        try {
            assertThatThrownBy(() -> localJobTemplate.trigger("orderTimeoutCancelJob"))
                    .isInstanceOf(JobTimeoutException.class)
                    .hasMessageContaining("timed out");

            assertThat(orderTimeoutCancelScenarioJob.getAttemptCount()).isEqualTo(3);

            // 验证捕获超时领域事件
            List<JobEvent> events = sampleJobEventListener.getCapturedEvents();
            assertThat(events).anyMatch(e -> e instanceof JobTimeoutEvent && "orderTimeoutCancelJob".equals(e.getJobName()));

            // 验证告警处理器捕获超时告警
            List<JobAlertContext> alerts = sampleCustomJobAlertHandler.getHandledAlerts();
            assertThat(alerts).isNotEmpty();
            JobAlertContext alert = alerts.get(0);
            assertThat(alert.getJobName()).isEqualTo("orderTimeoutCancelJob");
            assertThat(alert.getAlertType()).isIn("TIMEOUT", "FAILED");
        } finally {
            orderTimeoutCancelScenarioJob.setSimulateTimeout(false);
        }
    }

    @Test
    @DisplayName("场景 3：SaaS 多租户账单 ITERATE 模态全成功与 Fail-Safe 容错隔离")
    void testScenario3MultiTenantBillingIterateAndFailSafe() {
        // 1. 全成功遍历执行
        multiTenantBillingScenarioJob.clearExecutedTenants();
        multiTenantBillingScenarioJob.setSimulatedFailedTenant(null);

        JobResult allSuccessResult = localJobTemplate.trigger("multiTenantBillingJob");
        assertThat(allSuccessResult.isSuccess()).isTrue();
        assertThat(allSuccessResult.getMessage()).isEqualTo("完成 3/3 租户调度，成功 3，失败 0");
        assertThat(multiTenantBillingScenarioJob.getExecutedTenants())
                .containsExactlyInAnyOrder("tenant-corp-a", "tenant-corp-b", "tenant-corp-c");

        // 2. Fail-Safe 容错隔离验证（并发模式下中间租户 tenant-corp-b 报错，不阻断其余租户）
        multiTenantBillingScenarioJob.clearExecutedTenants();
        multiTenantBillingScenarioJob.setSimulatedFailedTenant("tenant-corp-b");

        JobResult failSafeResult = localJobTemplate.trigger("multiTenantBillingJob");
        assertThat(failSafeResult.isSuccess()).isFalse();
        assertThat(failSafeResult.getMessage()).contains("完成 3/3 租户调度，成功 2，失败 1");
        assertThat(failSafeResult.getMessage()).contains("tenant-corp-b");
        assertThat(multiTenantBillingScenarioJob.getExecutedTenants())
                .containsExactlyInAnyOrder("tenant-corp-a", "tenant-corp-b", "tenant-corp-c");

        JobInfo jobInfo = localJobTemplate.getJob("multiTenantBillingJob");
        assertThat(jobInfo.getLastStatus()).isEqualTo("PARTIAL_SUCCESS");
        assertThat(jobInfo.getTenantConcurrency()).isEqualTo(3);
    }

    @Test
    @DisplayName("场景 4：系统指标周期采样 FixedRate 执行与云原生 Micrometer Timer 指标采集")
    void testScenario4SystemMetricsSamplingAndMicrometer() {
        JobResult result = localJobTemplate.trigger("systemMetricsSamplingJob");
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMessage()).contains("指标采集正常");
        assertThat(systemMetricsSamplingScenarioJob.getSampleCount()).isGreaterThanOrEqualTo(1);

        // 验证 Micrometer 执行监控指标已正确记录
        Timer timer = meterRegistry.find("ateng.job.local.execution")
                .tag("jobName", "systemMetricsSamplingJob")
                .tag("status", "SUCCESS")
                .timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("场景 5：数据归档任务强类型 DTO 入参绑定与 JSR-303 Fail-Fast 校验阻断")
    void testScenario5TypedParamArchivingAndFailFastValidation() {
        // 1. 合规 DTO 入参触发
        Map<String, Object> validParams = Map.of(
                "tableName", "t_order_history",
                "retentionDays", 90,
                "batchSize", 500,
                "dryRun", true
        );
        JobResult validResult = localJobTemplate.trigger("typedParamArchivingJob", validParams);
        assertThat(validResult.isSuccess()).isTrue();
        assertThat(validResult.getMessage()).contains("历史记录归档完成");
        assertThat(typedParamArchivingScenarioJob.getLastReceivedParam()).isNotNull();
        assertThat(typedParamArchivingScenarioJob.getLastReceivedParam().getTableName()).isEqualTo("t_order_history");
        assertThat(typedParamArchivingScenarioJob.getLastReceivedParam().getRetentionDays()).isEqualTo(90);
        assertThat(typedParamArchivingScenarioJob.getLastReceivedParam().isDryRun()).isTrue();

        // 2. 违规入参触发 JSR-303 Fail-Fast 校验阻断
        Map<String, Object> invalidParams = Map.of(
                "tableName", "",
                "retentionDays", -5
        );
        JobResult invalidResult = localJobTemplate.trigger("typedParamArchivingJob", invalidParams);
        assertThat(invalidResult.isSuccess()).isFalse();
        assertThat(invalidResult.getMessage()).containsAnyOf("业务表名不能为空", "归档保留天数必须大于0");
    }

    @Test
    @DisplayName("场景 6：分布式多节点集群防重互斥锁抢占、续期与状态探测")
    void testScenario6ClusterDeduplicationLock() {
        JobResult result = localJobTemplate.trigger("clusterDeduplicationJob");
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getMessage()).contains("集群防重互斥锁获取成功");
        assertThat(clusterDeduplicationScenarioJob.getExecutionCount()).isGreaterThanOrEqualTo(1);

        // 验证锁租约续期 (renew) 与解锁对称 SPI
        JobLockHandle handle = jobClusterLockProvider.tryLock("sampleRenewCheckJob", java.time.Duration.ofSeconds(10));
        assertThat(handle.isAcquired()).isTrue();
        assertThat(jobClusterLockProvider.isLocked("sampleRenewCheckJob")).isTrue();
        assertThat(jobClusterLockProvider.renew(handle, java.time.Duration.ofSeconds(20))).isTrue();
        assertThat(jobClusterLockProvider.unlock(handle)).isTrue();
        assertThat(jobClusterLockProvider.isLocked("sampleRenewCheckJob")).isFalse();
    }

    @Test
    @DisplayName("运维端点：Actuator /actuator/localjobs 完整查询、时序预演与启停触发交互")
    void testActuatorLocalJobsEndpoints() throws Exception {
        // 1. GET /actuator/localjobs 任务清单查询（多模自适应：离线 LOCAL/NOOP vs local REDIS/REDIS vs local-jdbc JDBC/REDIS）
        boolean local = isLocalProfile();
        String expectedLock = expectedClusterLockProvider();
        mockMvc.perform(get("/actuator/localjobs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.total").isNumber())
                .andExpect(jsonPath("$.jobs").isArray())
                .andExpect(jsonPath("$.clusterSync.enabled").value(local))
                .andExpect(jsonPath("$.clusterSync.provider").value(local ? "REDIS" : "NOOP"))
                .andExpect(jsonPath("$.clusterSync.topic").value("ateng:job:local:sync:ateng-boot-sample-job-local"))
                .andExpect(jsonPath("$.clusterSync.nodeId").isNotEmpty())
                .andExpect(jsonPath("$.runtimeInfo.namespace").value("ateng-boot-sample-job-local"))
                .andExpect(jsonPath("$.runtimeInfo.nodeId").isNotEmpty())
                .andExpect(jsonPath("$.runtimeInfo.zone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.runtimeInfo.clusterLockProvider").value(expectedLock))
                .andExpect(jsonPath("$.runtimeInfo.clusterLockAutoRenew").value(true))
                .andExpect(jsonPath("$.jobs[?(@.jobName == 'dailyReconciliationJob')]").exists())
                .andExpect(jsonPath("$.jobs[?(@.jobName == 'manualOrderBackfillJob')]").exists())
                .andExpect(jsonPath("$.jobs[?(@.jobName == 'multiTenantBillingJob')]").exists())
                .andExpect(jsonPath("$.jobs[?(@.jobName == 'batchSettlementSlowCancelJob')]").exists());

        // 2. GET /actuator/localjobs 带 Cron 表达式时序预演
        mockMvc.perform(get("/actuator/localjobs")
                        .param("cron", "0 0 2 * * ?")
                        .param("count", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.cron").value("0 0 2 * * ?"))
                .andExpect(jsonPath("$.nextExecutionTimes").isArray());

        // 3. GET /actuator/localjobs/{jobName} 单任务详情查询
        mockMvc.perform(get("/actuator/localjobs/dailyReconciliationJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OK"))
                .andExpect(jsonPath("$.job.jobName").value("dailyReconciliationJob"))
                .andExpect(jsonPath("$.job.status").exists())
                .andExpect(jsonPath("$.recentLogs").isArray());

        // 4. POST /actuator/localjobs/{jobName} (action=trigger & action=triggerAsync)
        mockMvc.perform(post("/actuator/localjobs/dailyReconciliationJob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"trigger\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(post("/actuator/localjobs/dailyReconciliationJob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"triggerAsync\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.accepted").value(true));

        // 5. POST /actuator/localjobs/{jobName} (action=pause)
        mockMvc.perform(post("/actuator/localjobs/dailyReconciliationJob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"pause\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        assertThat(localJobTemplate.getJob("dailyReconciliationJob").getStatus()).isEqualTo(JobStatus.PAUSED);

        // 6. POST /actuator/localjobs/{jobName} (action=resume)
        mockMvc.perform(post("/actuator/localjobs/dailyReconciliationJob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"resume\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        assertThat(localJobTemplate.getJob("dailyReconciliationJob").getStatus()).isEqualTo(JobStatus.RUNNING);

    }

    @Test
    @DisplayName("生命周期：通过 LocalJobTemplate 编程式动态注册与注销任务")
    void testDynamicJobLifecycleViaTemplate() {
        String dynamicJobName = "dynamicCleanupJob";
        boolean registered = localJobTemplate.registerCron(
                dynamicJobName,
                "0 0 3 * * ?",
                () -> {}
        );
        assertThat(registered).isTrue();

        JobInfo registeredJob = localJobTemplate.getJob(dynamicJobName);
        assertThat(registeredJob).isNotNull();
        assertThat(registeredJob.getCron()).isEqualTo("0 0 3 * * ?");

        boolean removed = localJobTemplate.remove(dynamicJobName);
        assertThat(removed).isTrue();
        assertThat(localJobTemplate.getJob(dynamicJobName)).isNull();
    }

    @Test
    @DisplayName("领域控制器 1：LocalJobScheduleController 端到端 HTTP 触发与 JSR-303 防卫")
    void testLocalJobScheduleControllerEndpoints() throws Exception {
        // 1. POST /sample/job-local/schedule/trigger/{jobName} 手动立即触发
        mockMvc.perform(post("/sample/job-local/schedule/trigger/dailyReconciliationJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("对账完成")));

        // 2. POST /sample/job-local/schedule/trigger/archiving 合规参数触发
        String validJson = "{\"tableName\":\"t_order_history\",\"retentionDays\":90,\"batchSize\":500,\"dryRun\":true}";
        mockMvc.perform(post("/sample/job-local/schedule/trigger/archiving")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("历史记录归档完成")));

        // 3. POST /sample/job-local/schedule/trigger/archiving 非法参数触发 JSR-303 Fail-Fast 校验拦截
        String invalidJson = "{\"tableName\":\"\",\"retentionDays\":-5}";
        mockMvc.perform(post("/sample/job-local/schedule/trigger/archiving")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));

        // 4. POST /sample/job-local/schedule/trigger/billing 多租户账单轮询触发
        mockMvc.perform(post("/sample/job-local/schedule/trigger/billing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true));

        // 5. POST /sample/job-local/schedule/trigger/cluster-lock 轻量集群防重互斥锁触发与最小持有窗口探测
        mockMvc.perform(post("/sample/job-local/schedule/trigger/cluster-lock"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("集群防重互斥锁获取成功")));

        // 最小持有窗口（600ms）内非阻塞探测锁状态必为 true
        mockMvc.perform(get("/sample/job-local/audit/jobs/clusterDeduplicationJob/lock-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        // 6. POST /sample/job-local/schedule/trigger/timeout-fallback 硬超时触发同 Bean 降级补偿
        sampleJobEventListener.clearEvents();
        mockMvc.perform(post("/sample/job-local/schedule/trigger/timeout-fallback")
                        .param("simulateTimeout", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("已切入 T+1 异步补账队列")));
        assertThat(sampleJobEventListener.getCapturedEvents())
                .anyMatch(e -> e instanceof JobTimeoutEvent && "paymentReconcileFallbackJob".equals(e.getJobName()));
        assertThat(localJobTemplate.getJob("paymentReconcileFallbackJob").getLastStatus()).isEqualTo("TIMEOUT");

        // 7. POST /sample/job-local/schedule/trigger/global-timeout-fallback 全局 LocalJobTimeoutFallbackHandler SPI 降级
        sampleJobEventListener.clearEvents();
        mockMvc.perform(post("/sample/job-local/schedule/trigger/global-timeout-fallback"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(false))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("全局 SPI 降级兜底")));
        assertThat(sampleJobEventListener.getCapturedEvents())
                .anyMatch(e -> e instanceof JobTimeoutEvent && "orderTimeoutCancelJob".equals(e.getJobName()));
        assertThat(localJobTemplate.getJob("orderTimeoutCancelJob").getLastStatus()).isEqualTo("TIMEOUT");

        // 8. POST /sample/job-local/schedule/trigger/manual-backfill 验证 manual=true 与 YAML 默认参数浅合并
        mockMvc.perform(post("/sample/job-local/schedule/trigger/manual-backfill")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bizDate\":\"2026-12-16\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("batchSize=200")))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("source=sample-yaml")));

        mockMvc.perform(post("/sample/job-local/schedule/trigger/manual-backfill")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bizDate\":\"2026-12-16\",\"batchSize\":350}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("batchSize=350")));

        // 9. POST /sample/job-local/schedule/trigger-async/{jobName} 异步触发回执
        mockMvc.perform(post("/sample/job-local/schedule/trigger-async/dailyReconciliationJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accepted").value(true))
                .andExpect(jsonPath("$.data.status").value("ACCEPTED"));
    }

    @Test
    @DisplayName("领域控制器 2：LocalJobManageController 任务动态生命周期运维管控交互")
    void testLocalJobManageControllerEndpoints() throws Exception {
        String targetJob = "dailyReconciliationJob";

        // 1. POST /sample/job-local/manage/pause/{jobName} 暂停任务
        mockMvc.perform(post("/sample/job-local/manage/pause/" + targetJob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(localJobTemplate.getJob(targetJob).getStatus()).isEqualTo(JobStatus.PAUSED);

        // 2. POST /sample/job-local/manage/resume/{jobName} 恢复任务
        mockMvc.perform(post("/sample/job-local/manage/resume/" + targetJob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(localJobTemplate.getJob(targetJob).getStatus()).isEqualTo(JobStatus.RUNNING);

        // 3. POST /sample/job-local/manage/update/cron 动态修改 Cron
        mockMvc.perform(post("/sample/job-local/manage/update/cron")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobName\":\"" + targetJob + "\",\"cronExpression\":\"0 0 5 * * ?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(localJobTemplate.getJob(targetJob).getCron()).isEqualTo("0 0 5 * * ?");

        // 4. POST /sample/job-local/manage/update/rate 动态修改 FixedRate
        // 先暂停周期调度再热更新，避免 updateFixedRate 取消 initialDelay=1h 后在后台立即触发并与后续用例竞争
        localJobTemplate.pause("systemMetricsSamplingJob");
        waitUntilJobIdle("systemMetricsSamplingJob", 2000);
        mockMvc.perform(post("/sample/job-local/manage/update/rate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobName\":\"systemMetricsSamplingJob\",\"fixedRate\":\"10s\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(localJobTemplate.getJob("systemMetricsSamplingJob").getFixedRate()).isEqualTo(Duration.ofSeconds(10));

        // 5. POST /sample/job-local/manage/update/delay 动态修改 FixedDelay
        // 先暂停周期调度再热更新，验证后恢复调度（resume 会重新套用 initialDelay=1h，防止后台即时触发抢占 DISCARD 锁）
        localJobTemplate.pause("orderTimeoutCancelJob");
        waitUntilJobIdle("orderTimeoutCancelJob", 2000);
        try {
            mockMvc.perform(post("/sample/job-local/manage/update/delay")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"jobName\":\"orderTimeoutCancelJob\",\"fixedDelay\":\"15s\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data").value(true));
            assertThat(localJobTemplate.getJob("orderTimeoutCancelJob").getFixedDelay()).isEqualTo(Duration.ofSeconds(15));
        } finally {
            localJobTemplate.resume("orderTimeoutCancelJob");
        }

        // 6. POST /sample/job-local/manage/dynamic/register 动态注册新任务
        String dynamicJob = "dynamicControllerJob";
        mockMvc.perform(post("/sample/job-local/manage/dynamic/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobName\":\"" + dynamicJob + "\",\"cron\":\"0 0 4 * * ?\",\"description\":\"控制器动态注册任务\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(localJobTemplate.exists(dynamicJob)).isTrue();

        // 7. DELETE /sample/job-local/manage/{jobName} 注销并移除任务
        mockMvc.perform(delete("/sample/job-local/manage/" + dynamicJob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(localJobTemplate.exists(dynamicJob)).isFalse();

        // 8. 验证参数校验防御：传入非法时间格式触发 JSR-303 Fail-Fast 阻断
        mockMvc.perform(post("/sample/job-local/manage/update/rate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobName\":\"systemMetricsSamplingJob\",\"fixedRate\":\"invalid-time\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));

        // 9. POST /sample/job-local/manage/interceptor/maintenance 切换发版维护窗口拦截器（拦截与恢复放行）
        sampleJobEventListener.clearEvents();
        mockMvc.perform(post("/sample/job-local/manage/interceptor/maintenance")
                        .param("enabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        mockMvc.perform(post("/sample/job-local/schedule/trigger/dailyReconciliationJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(false));
        assertThat(localJobTemplate.getJob("dailyReconciliationJob").getLastStatus()).isEqualTo("DISCARDED");
        assertThat(sampleJobEventListener.getCapturedEvents()).anySatisfy(e -> {
            assertThat(e).isInstanceOf(JobDiscardedEvent.class);
            assertThat(((JobDiscardedEvent) e).getDiscardReason()).isEqualTo(DiscardReason.INTERCEPTOR_REJECTED);
        });

        mockMvc.perform(post("/sample/job-local/manage/interceptor/maintenance")
                        .param("enabled", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(false));

        mockMvc.perform(post("/sample/job-local/schedule/trigger/dailyReconciliationJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true));
    }

    @Test
    @DisplayName("领域控制器 3：LocalJobAuditController 任务清单巡检、审计日志与 Cron 预演")
    void testLocalJobAuditControllerEndpoints() throws Exception {
        // 1. GET /sample/job-local/audit/jobs 巡检所有任务
        mockMvc.perform(get("/sample/job-local/audit/jobs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[?(@.jobName == 'dailyReconciliationJob')]").exists());

        // 2. GET /sample/job-local/audit/jobs/{jobName} 查询单任务详情（含 nextExecutionTime、时区与续期扩展元数据）
        mockMvc.perform(get("/sample/job-local/audit/jobs/dailyReconciliationJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.jobName").value("dailyReconciliationJob"))
                .andExpect(jsonPath("$.data.status").exists())
                .andExpect(jsonPath("$.data.zone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.data.clusterLockAutoRenew").value(true))
                .andExpect(jsonPath("$.data.nextExecutionTime").isNotEmpty());

        mockMvc.perform(get("/sample/job-local/audit/jobs/manualOrderBackfillJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.triggerType").value("MANUAL"))
                .andExpect(jsonPath("$.data.zone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.data.nextExecutionTime").doesNotExist());

        mockMvc.perform(get("/sample/job-local/audit/jobs/paymentReconcileFallbackJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fallbackMethod").value("onReconcileTimeoutFallback"))
                .andExpect(jsonPath("$.data.tenantConcurrency").value(1));

        mockMvc.perform(get("/sample/job-local/audit/jobs/clusterDeduplicationJob/lock-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(false));

        // 3. GET /sample/job-local/audit/jobs/{jobName}/logs 查询最近审计历史日志（含 nodeId）
        localJobTemplate.trigger("dailyReconciliationJob");
        mockMvc.perform(get("/sample/job-local/audit/jobs/dailyReconciliationJob/logs")
                        .param("limit", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].nodeId").isNotEmpty());

        // 4. POST /sample/job-local/audit/cron/preview 校验与预演未来触发时钟点（含显式时区预演）
        mockMvc.perform(post("/sample/job-local/audit/cron/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cron\":\"0 0 2 * * ?\",\"count\":3,\"zone\":\"America/New_York\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.valid").value(true))
                .andExpect(jsonPath("$.data.zone").value("America/New_York"))
                .andExpect(jsonPath("$.data.nextExecutionTimes").isArray())
                .andExpect(jsonPath("$.data.nextExecutionTimes.length()").value(3));

        // 4.5 GET /sample/job-local/audit/runtime-info 查询节点统一运行态自省快照
        String expectedLock = expectedClusterLockProvider();
        mockMvc.perform(get("/sample/job-local/audit/runtime-info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.namespace").value("ateng-boot-sample-job-local"))
                .andExpect(jsonPath("$.data.nodeId").isNotEmpty())
                .andExpect(jsonPath("$.data.zone").value("Asia/Shanghai"))
                .andExpect(jsonPath("$.data.clusterLockProvider").value(expectedLock))
                .andExpect(jsonPath("$.data.workerMode").isNotEmpty());

        // 5. DELETE /sample/job-local/audit/logs/expired 滚动清理过期历史记录
        mockMvc.perform(delete("/sample/job-local/audit/logs/expired")
                        .param("retention", "7d"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isNumber());
    }

    @Test
    @DisplayName("集群同步状态探测与动态任务 RELOAD 生命周期闭环（HTTP Controller 与 Actuator）")
    void testClusterSyncStatusAndDynamicReloadEndpoints() throws Exception {
        String dynamicJobName = SampleDynamicReportReloadHandler.DYNAMIC_SALES_REPORT_JOB;

        // 1. GET /sample/job-local/audit/cluster-sync 查询双模集群同步运行态（离线 NOOP vs local REDIS）
        boolean local = isLocalProfile();
        mockMvc.perform(get("/sample/job-local/audit/cluster-sync"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.enabled").value(local))
                .andExpect(jsonPath("$.data.provider").value(local ? "REDIS" : "NOOP"))
                .andExpect(jsonPath("$.data.topic").value("ateng:job:local:sync:ateng-boot-sample-job-local"))
                .andExpect(jsonPath("$.data.nodeId").isNotEmpty());

        // 2. POST /sample/job-local/manage/reload/{jobName} 首次动态重载上线并触发执行
        mockMvc.perform(post("/sample/job-local/manage/reload/" + dynamicJobName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        mockMvc.perform(get("/sample/job-local/audit/jobs/" + dynamicJobName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.jobName").value(dynamicJobName))
                .andExpect(jsonPath("$.data.cron").value(SampleDynamicReportReloadHandler.DEFAULT_CRON));

        mockMvc.perform(post("/sample/job-local/schedule/trigger/" + dynamicJobName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("动态销售报表生成成功")));

        // 3. 更新动态规则 Cron 后再次 reload 原子热替换
        sampleDynamicReportReloadHandler.updateRule(dynamicJobName, "0 30 8 * * ?", true);
        mockMvc.perform(post("/sample/job-local/manage/reload/" + dynamicJobName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        mockMvc.perform(get("/sample/job-local/audit/jobs/" + dynamicJobName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cron").value("0 30 8 * * ?"));

        // 4. 下线规则（active=false -> Optional.empty()）后再调 reload 自动注销移除
        sampleDynamicReportReloadHandler.updateRule(dynamicJobName, "0 30 8 * * ?", false);
        mockMvc.perform(post("/sample/job-local/manage/reload/" + dynamicJobName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        assertThat(localJobTemplate.exists(dynamicJobName)).isFalse();
        mockMvc.perform(get("/sample/job-local/audit/jobs/" + dynamicJobName))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false));

        // 5. 恢复默认规则后通过 Actuator action=reload 验证动态上线
        sampleDynamicReportReloadHandler.resetDefaults();
        mockMvc.perform(post("/actuator/localjobs/" + dynamicJobName)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"reload\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.action").value("reload"));

        assertThat(localJobTemplate.exists(dynamicJobName)).isTrue();
    }

    @Test
    @DisplayName("场景 8：慢任务软预警 (JobSlowEvent + SLOW 孤立桶告警)、SLF4J 格式化日志与协作式中止 (interrupt -> CANCELLED)")
    void testScenario8SlowJobWarningAndCooperativeInterrupt() throws Exception {
        // 1. 校验慢任务阈值已在元数据 VO 正确暴露
        mockMvc.perform(get("/sample/job-local/audit/jobs/batchSettlementSlowCancelJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.triggerType").value("MANUAL"))
                .andExpect(jsonPath("$.data.slowThreshold").value("PT0.12S"));

        // 2. 触发耗时超过 120ms 的批量清算：触发 JobSlowEvent + SLOW 告警，但任务仍正常完成不强杀，且绝不触发假 RECOVERY
        AntiStormJobAlertAggregator aggregator = alertAggregatorProvider.getIfAvailable();
        if (aggregator != null) {
            aggregator.reset("batchSettlementSlowCancelJob");
        }
        sampleJobEventListener.clearEvents();
        sampleCustomJobAlertHandler.clearAlerts();
        mockMvc.perform(post("/sample/job-local/schedule/trigger/batch-settlement")
                        .param("batchCount", "4")
                        .param("stepDelayMs", "55"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("共处理 4 个批次")));

        assertThat(sampleJobEventListener.getCapturedEvents())
                .anyMatch(e -> e instanceof JobSlowEvent && "batchSettlementSlowCancelJob".equals(e.getJobName()));
        assertThat(sampleCustomJobAlertHandler.getHandledAlerts())
                .anyMatch(a -> "batchSettlementSlowCancelJob".equals(a.getJobName())
                        && JobAlertContext.ALERT_TYPE_SLOW.equals(a.getAlertType()));
        assertThat(sampleCustomJobAlertHandler.getHandledAlerts())
                .noneMatch(a -> "batchSettlementSlowCancelJob".equals(a.getJobName())
                        && "RECOVERY".equals(a.getAlertType()));

        Counter slowCounter = meterRegistry.find("ateng.job.local.slow")
                .tag("jobName", "batchSettlementSlowCancelJob")
                .counter();
        assertThat(slowCounter).isNotNull();
        assertThat(slowCounter.count()).isGreaterThanOrEqualTo(1.0);

        List<JobExecutionRecord> slowLogs = localJobTemplate.listRecentLogs("batchSettlementSlowCancelJob", 1);
        assertThat(slowLogs).hasSize(1);
        assertThat(slowLogs.get(0).getLogs()).anyMatch(l -> l.contains("清算第 1/4 批商户交易流水完成"));

        // 3. 异步拉起长耗时批量清算，通过 ManageController 主动协作式 interrupt 优雅止血
        sampleJobEventListener.clearEvents();
        CompletableFuture<JobResult> future = localJobTemplate.triggerAsync("batchSettlementSlowCancelJob",
                Map.of("batchCount", 20, "stepDelayMs", 120));

        // 等待进入运行态
        long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!localJobTemplate.isExecuting("batchSettlementSlowCancelJob") && System.nanoTime() < waitDeadline) {
            Thread.sleep(20);
        }
        assertThat(localJobTemplate.isExecuting("batchSettlementSlowCancelJob")).isTrue();

        mockMvc.perform(post("/sample/job-local/manage/interrupt/batchSettlementSlowCancelJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        JobResult interruptedResult = future.get(3, TimeUnit.SECONDS);
        assertThat(interruptedResult.isSuccess()).isFalse();
        assertThat(localJobTemplate.getJob("batchSettlementSlowCancelJob").getLastStatus()).isEqualTo("CANCELLED");
        assertThat(sampleJobEventListener.getCapturedEvents())
                .noneMatch(e -> e instanceof JobFailedEvent && "batchSettlementSlowCancelJob".equals(e.getJobName()));
    }

    @Test
    @DisplayName("增强治理闭环：registerManual 动态纯手动任务、/actuator/health 健康探针与 Actuator 动态周期/结构化异常响应")
    void testRegisterManualHealthIndicatorAndActuatorEnhancements() throws Exception {
        // 1. 编程式动态注册纯手动运维任务并触发验证
        mockMvc.perform(post("/sample/job-local/manage/dynamic/register-manual")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jobName\":\"manualDynamicAuditJob\",\"description\":\"动态手动核查任务\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value(true));

        assertThat(localJobTemplate.getJob("manualDynamicAuditJob").getTriggerType()).isEqualTo(TriggerType.MANUAL);
        mockMvc.perform(post("/sample/job-local/schedule/trigger/manualDynamicAuditJob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.message").value(org.hamcrest.Matchers.containsString("manualDynamicAuditJob")));

        // 2. /actuator/health 集成 LocalJobHealthIndicator 健康探针
        boolean local = isLocalProfile();
        String expectedLock = expectedClusterLockProvider();
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.localJob.status").value("UP"))
                .andExpect(jsonPath("$.components.localJob.details.clusterLockProvider").value(expectedLock))
                .andExpect(jsonPath("$.components.localJob.details.clusterSyncProvider").value(local ? "REDIS" : "NOOP"))
                .andExpect(jsonPath("$.components.localJob.details.registeredJobs").isNumber());

        // 3. Actuator 动态周期更新 (updateCron / updateFixedRate / updateFixedDelay) 与 interrupt
        mockMvc.perform(post("/actuator/localjobs/dailyReconciliationJob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"updateCron\",\"cron\":\"0 15 3 * * ?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.action").value("updateCron"));
        assertThat(localJobTemplate.getJob("dailyReconciliationJob").getCron()).isEqualTo("0 15 3 * * ?");

        // 先暂停周期调度再通过 Actuator 热更新周期，防止立即触发后台执行与下方手动超时触发及后续用例产生 DISCARD 竞态
        localJobTemplate.pause("systemMetricsSamplingJob");
        waitUntilJobIdle("systemMetricsSamplingJob", 2000);
        mockMvc.perform(post("/actuator/localjobs/systemMetricsSamplingJob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"updateFixedRate\",\"fixedRate\":\"12s\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        assertThat(localJobTemplate.getJob("systemMetricsSamplingJob").getFixedRate()).isEqualTo(Duration.ofSeconds(12));

        localJobTemplate.pause("orderTimeoutCancelJob");
        waitUntilJobIdle("orderTimeoutCancelJob", 2000);
        try {
            mockMvc.perform(post("/actuator/localjobs/orderTimeoutCancelJob")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"updateFixedDelay\",\"fixedDelay\":\"20s\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));
            assertThat(localJobTemplate.getJob("orderTimeoutCancelJob").getFixedDelay()).isEqualTo(Duration.ofSeconds(20));
        } finally {
            localJobTemplate.resume("orderTimeoutCancelJob");
        }

        mockMvc.perform(post("/actuator/localjobs/batchSettlementSlowCancelJob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"interrupt\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.action").value("interrupt"));

        // 4. Actuator 触发超时返回结构化失败 JSON（绝不裸抛 HTTP 500）
        orderTimeoutCancelScenarioJob.setSimulateTimeout(true);
        try {
            mockMvc.perform(post("/actuator/localjobs/orderTimeoutCancelJob")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"trigger\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.errorType").value("JobTimeoutException"));
        } finally {
            orderTimeoutCancelScenarioJob.setSimulateTimeout(false);
        }
    }
}
