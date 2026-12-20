package io.github.atengk.boot.sample.job.snail;

import com.aizuda.snailjob.client.core.cache.RetryerInfoCache;
import com.aizuda.snailjob.client.core.intercepter.RetrySiteSnapshot;
import com.aizuda.snailjob.client.core.register.RetryableRegistrar;
import com.aizuda.snailjob.client.core.register.scan.RetryableScanner;
import com.aizuda.snailjob.common.core.enums.StatusEnum;
import com.aizuda.snailjob.model.dto.ExecuteResult;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.job.snail.actuator.SnailJobEndpoint;
import io.github.atengk.boot.job.snail.actuator.SnailJobHealthIndicator;
import io.github.atengk.boot.job.snail.context.SnailJobContextHolder;
import io.github.atengk.boot.job.snail.drain.GracefulDrainStateMachine;
import io.github.atengk.boot.job.snail.governor.SnailJobRuntimeGovernor;
import io.github.atengk.boot.job.snail.helper.SnailJobTestHelper;
import io.github.atengk.boot.job.snail.helper.SnailJobTestHelper.SnailJobTestResult;
import io.github.atengk.boot.job.snail.helper.SnailJobTestHelper.SnailRetryTestResult;
import io.github.atengk.boot.job.snail.metrics.SnailJobMetricsBinder;
import io.github.atengk.boot.job.snail.retry.callback.SnailRetryDeadLetterCallback;
import io.github.atengk.boot.job.snail.retry.context.RedisSnailRetryContextStore;
import io.github.atengk.boot.job.snail.retry.context.SnailRetryContextRegistry;
import io.github.atengk.boot.job.snail.retry.context.SnailRetryContextStore;
import io.github.atengk.boot.job.snail.retry.context.SnailRetryFailureTracker;
import io.github.atengk.boot.job.snail.retry.scanner.AtengSnailRetryScanner;
import io.github.atengk.boot.sample.job.snail.config.SampleJobSnailTestConfig;
import io.github.atengk.boot.sample.job.snail.config.SampleJobSnailTestConfig.SampleDeadLetterEventCollector;
import io.github.atengk.boot.sample.job.snail.handler.*;
import io.github.atengk.boot.sample.job.snail.interceptor.SampleAuditJobInterceptor;
import io.github.atengk.boot.sample.job.snail.service.RetryDemoService;
import io.github.atengk.boot.sample.job.snail.service.SnailJobScenarioService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SnailJob 调度与重试双擎场景工程端到端自验集成测试 (离线自洽沙箱)
 *
 * @author Ateng
 * @since 2026-11-11
 */
@SpringBootTest(classes = SampleJobSnailApplication.class)
@AutoConfigureMockMvc
@Import(SampleJobSnailTestConfig.class)
class SampleJobSnailIntegrationTest {

    @Autowired
    private SnailJobTestHelper testHelper;

    @Autowired
    private SnailJobScenarioService scenarioService;

    @Autowired
    private RetryDemoService retryDemoService;

    @Autowired
    private OrderReconciliationJobHandler reconciliationJobHandler;

    @Autowired
    private BillSettlementJobHandler billSettlementJobHandler;

    @Autowired
    private HistoryDataArchiveJobHandler archiveJobHandler;

    @Autowired
    private LogisticsBatchJobHandler logisticsBatchJobHandler;

    @Autowired
    private SampleAuditJobInterceptor auditJobInterceptor;

    @Autowired
    private SnailJobEndpoint snailJobEndpoint;

    @Autowired
    private SnailJobHealthIndicator healthIndicator;

    @Autowired
    private GracefulDrainStateMachine drainStateMachine;

    @Autowired
    private SnailJobRuntimeGovernor runtimeGovernor;

    @Autowired
    private SnailJobMetricsBinder metricsBinder;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private SnailRetryContextStore retryContextStore;

    @Autowired
    private SnailRetryDeadLetterCallback deadLetterCallback;

    @Autowired
    private SampleDeadLetterEventCollector deadLetterEventCollector;

    @Autowired
    private AtengSnailRetryScanner atengSnailRetryScanner;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private Environment environment;

    @AfterEach
    void tearDown() {
        SnailJobContextHolder.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
        MDC.clear();
        RetrySiteSnapshot.removeAll();
        retryContextStore.clear();
        SnailRetryContextRegistry.clear();
        SnailRetryFailureTracker.clear();
        deadLetterEventCollector.clear();
        retryDemoService.resetAttemptCount();
        billSettlementJobHandler.reset();
        archiveJobHandler.reset();
        logisticsBatchJobHandler.clearDeadLetterBatches();
        auditJobInterceptor.reset();
        runtimeGovernor.resumeAll();
        drainStateMachine.setDraining(false);
        AvailabilityChangeEvent.publish(applicationContext, this, ReadinessState.ACCEPTING_TRAFFIC);
    }

    @Test
    @DisplayName("1. 系统冷启动热点预热与健康巡检任务脱网触发实测 (带 MDC traceId 现场自洽)")
    void testSystemWarmupJob() {
        SnailJobTestResult testResult = testHelper.triggerJob("systemWarmupJob", null);

        assertThat(testResult).isNotNull();
        assertThat(testResult.isSuccess()).isTrue();
        assertThat(testResult.result()).isInstanceOf(ExecuteResult.class);
        ExecuteResult result = (ExecuteResult) testResult.result();
        assertThat(result.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(result.getResult().toString()).contains("System warmup and health check completed with traceId:");
        assertThat(SnailJobContextHolder.getContext()).isNull();
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    @DisplayName("2. 超时守卫增强任务实测")
    void testTimeoutGuardedJob() {
        SnailJobTestResult testResult = testHelper.triggerJob("timeoutGuardedJob", null);

        assertThat(testResult).isNotNull();
        assertThat(testResult.isSuccess()).isTrue();
        ExecuteResult result = (ExecuteResult) testResult.result();
        assertThat(result.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(result.getResult().toString()).isEqualTo("Timeout guarded job succeeded");
    }

    @Test
    @DisplayName("3. 强类型入参校验任务实测 - 正常参数通过")
    void testUserSyncParamValidationSuccess() {
        String jsonParam = "{\"batchNo\":\"BATCH-20261111\",\"batchSize\":100,\"departmentId\":\"DEPT-01\"}";
        SnailJobTestResult testResult = testHelper.triggerJob("userSyncJob", jsonParam);

        assertThat(testResult).isNotNull();
        assertThat(testResult.isSuccess()).isTrue();
        ExecuteResult result = (ExecuteResult) testResult.result();
        assertThat(result.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(result.getResult().toString()).isEqualTo("Sync completed for batch BATCH-20261111");
    }

    @Test
    @DisplayName("4. 强类型入参校验任务实测 - 校验失败 Fail-Fast")
    void testUserSyncParamValidationFailFast() {
        String invalidJson = "{\"batchNo\":\"\",\"batchSize\":0}";
        SnailJobTestResult testResult = testHelper.triggerJob("userSyncJob", invalidJson);

        assertThat(testResult).isNotNull();
        assertThat(testResult.isSuccess()).isFalse();
        assertThat(testResult.throwable()).isNotNull();
        assertThat(testResult.throwable().getMessage()).containsAnyOf("不能为空", "大于0", "不合法");
    }

    @Test
    @DisplayName("5. 物流在途单据分布式广播分片流式批处理模板实测 (ShardingContext 过滤与统计)")
    void testLogisticsStatusSyncJob() {
        // 模拟第 0 个分片 (共 2 个分片)
        SnailJobTestResult r0 = testHelper.triggerJob("logisticsStatusSyncJob", null, 0, 2);
        assertThat(r0.isSuccess()).isTrue();
        ExecuteResult result0 = (ExecuteResult) r0.result();
        assertThat(result0.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(result0.getResult().toString()).contains("Logistics batch completed");

        // 模拟第 1 个分片 (共 2 个分片)
        SnailJobTestResult r1 = testHelper.triggerJob("logisticsStatusSyncJob", null, 1, 2);
        assertThat(r1.isSuccess()).isTrue();
        ExecuteResult result1 = (ExecuteResult) r1.result();
        assertThat(result1.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(result1.getResult().toString()).contains("Logistics batch completed");
    }

    @Test
    @DisplayName("6. 多租户隔离调度任务三模实测 (IGNORE / PARAM / ITERATE)")
    void testTenantJobs() {
        // 模式一：全局忽略多租户
        SnailJobTestResult tr1 = testHelper.triggerJob("globalArchiveJob", null);
        assertThat(tr1.isSuccess()).isTrue();
        ExecuteResult r1 = (ExecuteResult) tr1.result();
        assertThat(r1.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(r1.getResult().toString()).contains("ignoreTenant=true");

        // 模式二：单租户绑定
        SnailJobTestResult tr2 = testHelper.triggerJob("tenantScopedJob", null, 0, 1, "TENANT-999");
        assertThat(tr2.isSuccess()).isTrue();
        ExecuteResult r2 = (ExecuteResult) tr2.result();
        assertThat(r2.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(r2.getResult().toString()).contains("tenant=TENANT-999");

        // 模式三：租户批量遍历执行
        SnailJobTestResult tr3 = testHelper.triggerJob("tenantBatchJob", null);
        assertThat(tr3.isSuccess()).isTrue();
        ExecuteResult r3 = (ExecuteResult) tr3.result();
        assertThat(r3.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(r3.getResult().toString()).contains("Tenant batch finished: total=2, success=2");
    }

    @Test
    @DisplayName("7. 分布式协同重试实测 (声明式注解 / 编程式闭包 / 手动上报)")
    void testRetryDemoService() {
        // 7.1 离线反射驱动声明式重试成功
        SnailRetryTestResult res1 = testHelper.triggerRetry("orderPayRetry", "ORD-1001", new BigDecimal("88.00"));
        assertThat(res1.isSuccess()).isTrue();
        assertThat(res1.result().toString()).contains("PAY_SUCCESS:ORD-1001");

        // 7.2 模拟重试抛出异常
        SnailRetryTestResult failRes = testHelper.triggerRetry("orderPayRetry", "FAIL_ORDER", new BigDecimal("88.00"));
        assertThat(failRes.isSuccess()).isFalse();
        assertThat(failRes.throwable()).isNotNull();
        assertThat(failRes.throwable().getMessage()).contains("模拟支付网关网络超时");

        // 7.3 编程式重试闭包
        String res2 = retryDemoService.executeWithProgrammaticRetry("ORD-2002");
        assertThat(res2).isEqualTo("SUCCESS:ORD-2002");

        // 7.4 手动上报（脱网环境保底返回 true；local 联调若服务端未配置场景则返回 false 且不应抛异常）
        boolean reported = retryDemoService.reportFailedOrder("ORD-3003");
        if (!environment.acceptsProfiles(Profiles.of("local"))) {
            assertThat(reported).isTrue();
        }
    }

    @Test
    @DisplayName("8. 订单对账告警防风暴聚合与自愈状态机端到端实测")
    void testOrderReconciliationJobStateMachine() {
        // 第一次失败：触发首发告警
        SnailJobTestResult fail1 = testHelper.triggerJob("orderReconciliationJob", "FAIL");
        assertThat(fail1.isSuccess()).isTrue();
        ExecuteResult er1 = (ExecuteResult) fail1.result();
        assertThat(er1.getStatus()).isEqualTo(StatusEnum.NO.getStatus());

        // 第二次失败：进入静默窗口抑制
        ExecuteResult er2 = (ExecuteResult) testHelper.triggerJob("orderReconciliationJob", "FAIL").result();
        assertThat(er2.getStatus()).isEqualTo(StatusEnum.NO.getStatus());

        // 故障恢复：记录自愈现场并上报恢复
        ExecuteResult recovery = (ExecuteResult) testHelper.triggerJob("orderReconciliationJob", "OK").result();
        assertThat(recovery.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
    }

    @Test
    @DisplayName("9. 跨商户账单 MapReduce 切片拆分与规约汇总任务端到端实测")
    void testBillSettlementMapReduceJob() {
        // 9.1 触发 Map 切片拆分任务
        SnailJobTestResult mapResult = SnailJobTestHelper.triggerMap("billSettlementJob", "splitTask", "1-1000");
        assertThat(mapResult).isNotNull();
        assertThat(mapResult.isSuccess()).isTrue();
        ExecuteResult erMap = (ExecuteResult) mapResult.result();
        assertThat(erMap.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(erMap.getResult().toString()).contains("4 subtasks");
        assertThat(billSettlementJobHandler.getMapExecutionCount()).isEqualTo(1);

        // 9.2 触发 Reduce 规约汇总任务
        SnailJobTestResult reduceResult = SnailJobTestHelper.triggerReduce("billSettlementJob", "{\"summaryId\":\"SUM-001\"}");
        assertThat(reduceResult).isNotNull();
        assertThat(reduceResult.isSuccess()).isTrue();
        ExecuteResult erReduce = (ExecuteResult) reduceResult.result();
        assertThat(erReduce.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(erReduce.getResult().toString()).contains("Reduce aggregated 1 batches");
        assertThat(billSettlementJobHandler.getReduceExecutionCount()).isEqualTo(1);

        // 9.3 触发 MergeReduce 最终合并规约任务
        SnailJobTestResult mergeResult = SnailJobTestHelper.triggerMergeReduce("billSettlementJob", "{\"mergeBatch\":\"MB-999\"}");
        assertThat(mergeResult).isNotNull();
        assertThat(mergeResult.isSuccess()).isTrue();
        ExecuteResult erMerge = (ExecuteResult) mergeResult.result();
        assertThat(erMerge.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(erMerge.getResult().toString()).contains("MergeReduce completed globally");
        assertThat(billSettlementJobHandler.getMergeReduceExecutionCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("10. 调度生命周期责任链与 VIP 专线金丝雀灰度拦截器实测")
    void testLifecycleInterceptorAndCanaryBypass() {
        // 10.1 正常任务放行并触发三阶拦截生命周期
        auditJobInterceptor.reset();
        SnailJobTestResult normalResult = testHelper.triggerJob("systemWarmupJob", null);
        assertThat(normalResult.isSuccess()).isTrue();
        assertThat(auditJobInterceptor.getPreHandleCount()).isGreaterThanOrEqualTo(1);
        assertThat(auditJobInterceptor.getPostHandleCount()).isGreaterThanOrEqualTo(1);
        assertThat(auditJobInterceptor.getAfterCompletionCount()).isGreaterThanOrEqualTo(1);
        assertThat(auditJobInterceptor.getCanaryBypassCount()).isEqualTo(0);
        assertThat(auditJobInterceptor.getExecutionDuration("systemWarmupJob")).isNotNull();

        // 10.2 金丝雀灰度任务命中绕过规则，优雅跳过调度
        SnailJobTestResult canaryResult = testHelper.triggerJob("vipChannelProbeJob", null);
        assertThat(canaryResult.isSuccess()).isTrue();
        ExecuteResult canaryEr = (ExecuteResult) canaryResult.result();
        assertThat(canaryEr.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(canaryEr.getMessage()).contains("[INTERCEPTED] 任务调度被拦截器跳过执行: SampleAuditJobInterceptor");
        assertThat(auditJobInterceptor.getCanaryBypassCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("11. 本地硬看门狗超时中断与就地降级补偿实测")
    void testTimeoutFallbackCompensation() {
        archiveJobHandler.reset();
        SnailJobTestResult testResult = testHelper.triggerJob("historyDataArchiveJob", "PARAM-TIMEOUT-01");

        assertThat(testResult).isNotNull();
        assertThat(testResult.isSuccess()).isTrue();
        ExecuteResult er = (ExecuteResult) testResult.result();
        assertThat(er.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(er.getResult().toString()).contains("Fallback archive compensation executed successfully: PARAM-TIMEOUT-01");
        assertThat(archiveJobHandler.isFallbackExecuted()).isTrue();
        assertThat(archiveJobHandler.getExecutionCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("12. 节点级运行时动态治理总线 (暂停/冒号分级继承/恢复/全量恢复) 实测")
    void testRuntimeGovernorPauseAndResume() {
        // 12.1 暂停普通任务
        runtimeGovernor.pause("systemWarmupJob");
        assertThat(runtimeGovernor.isPaused("systemWarmupJob")).isTrue();
        assertThat(runtimeGovernor.getPausedCount()).isEqualTo(1);

        SnailJobTestResult pausedResult = testHelper.triggerJob("systemWarmupJob", null);
        assertThat(pausedResult.isSuccess()).isTrue();
        ExecuteResult er1 = (ExecuteResult) pausedResult.result();
        assertThat(er1.getMessage()).contains("[SKIPPED] 任务调度已被节点级运行时治理总线暂停: systemWarmupJob");

        // 12.2 切片任务自动继承根任务暂停状态 (冒号分级感知)
        runtimeGovernor.pause("billSettlementJob");
        assertThat(runtimeGovernor.isPaused("billSettlementJob:splitTask")).isTrue();

        SnailJobTestResult slicePausedResult = SnailJobTestHelper.triggerMap("billSettlementJob", "splitTask", "test");
        assertThat(slicePausedResult.isSuccess()).isTrue();
        ExecuteResult erSlice = (ExecuteResult) slicePausedResult.result();
        assertThat(erSlice.getMessage()).contains("[SKIPPED] 任务调度已被节点级运行时治理总线暂停: billSettlementJob:splitTask");

        // 12.3 恢复指定任务
        runtimeGovernor.resume("systemWarmupJob");
        assertThat(runtimeGovernor.isPaused("systemWarmupJob")).isFalse();

        SnailJobTestResult resumedResult = testHelper.triggerJob("systemWarmupJob", null);
        assertThat(resumedResult.isSuccess()).isTrue();
        ExecuteResult erResumed = (ExecuteResult) resumedResult.result();
        assertThat(erResumed.getResult().toString()).contains("System warmup and health check completed with traceId:");

        // 12.4 全量恢复 (resumeAll)
        runtimeGovernor.resumeAll();
        assertThat(runtimeGovernor.getPausedCount()).isEqualTo(0);
        assertThat(runtimeGovernor.isPaused("billSettlementJob")).isFalse();
    }

    @Test
    @DisplayName("13. SnailJobScenarioService 专职场景服务编排与端到端实测")
    void testScenarioServiceEndToEnd() {
        // 13.1 资产汇总状态
        Map<String, Object> summary = scenarioService.getStatusSummary();
        assertThat(summary).containsKeys("registeredJobs", "registeredRetries", "pausedJobs", "retryAttempts");
        assertThat((Integer) summary.get("registeredJobs")).isGreaterThan(0);

        // 13.2 系统预热
        SnailJobTestResult r1 = scenarioService.executeSystemWarmup();
        assertThat(r1.isSuccess()).isTrue();

        // 13.3 强类型用户同步
        SnailJobTestResult r2 = scenarioService.executeUserSync("BATCH-20261111", 50, "DEPT-DEV");
        assertThat(r2.isSuccess()).isTrue();

        // 13.4 物流广播分片批处理
        SnailJobTestResult r3 = scenarioService.executeLogisticsBatch(0, 1, false);
        assertThat(r3.isSuccess()).isTrue();

        // 13.5 Map 切片与规约聚合场景编排驱动
        SnailJobTestResult rMap = scenarioService.executeMapTask("splitTask", "1-1000");
        assertThat(rMap.isSuccess()).isTrue();
        SnailJobTestResult rReduce = scenarioService.executeReduceTask("{\"summaryId\":\"SUM-002\"}");
        assertThat(rReduce.isSuccess()).isTrue();
        SnailJobTestResult rMerge = scenarioService.executeMergeReduceTask("{\"mergeBatch\":\"MB-002\"}");
        assertThat(rMerge.isSuccess()).isTrue();

        // 13.6 超时看门狗与就地降级补偿场景编排驱动
        SnailJobTestResult rTimeout = scenarioService.executeHistoryDataArchive("PARAM-SCENARIO-01");
        assertThat(rTimeout.isSuccess()).isTrue();

        // 13.7 多租户批量遍历执行场景编排
        SnailJobTestResult rTenant = scenarioService.executeTenantBatch();
        assertThat(rTenant.isSuccess()).isTrue();

        // 13.8 金丝雀灰度绕过场景编排
        SnailJobTestResult rCanary = scenarioService.executeCanaryProbe();
        assertThat(rCanary.isSuccess()).isTrue();

        // 13.9 运行时治理联动
        assertThat(scenarioService.pauseJob("systemWarmupJob")).isTrue();
        assertThat(scenarioService.getStatusSummary().get("pausedJobs")).isEqualTo(1);
        assertThat(scenarioService.resumeJob("systemWarmupJob")).isTrue();
        assertThat(scenarioService.getStatusSummary().get("pausedJobs")).isEqualTo(0);

        assertThat(scenarioService.pauseJob("billSettlementJob")).isTrue();
        scenarioService.resumeAll();
        assertThat(scenarioService.getStatusSummary().get("pausedJobs")).isEqualTo(0);

        // 13.10 失败执行结果转译断言
        var failVo = scenarioService.toTriggerVO("orderReconciliationJob", scenarioService.executeReconciliationSimulation(true));
        assertThat(failVo.getStatus()).isEqualTo("FAILURE");
        assertThat(failVo.getStatusCode()).isEqualTo(StatusEnum.NO.getStatus());
    }

    @Test
    @DisplayName("14. Actuator 运维管控与健康探针端到端实测")
    void testActuatorEndpoints() {
        // 14.1 SnailJob 健康探针
        Health health = healthIndicator.health();
        assertThat(health).isNotNull();
        assertThat(health.getDetails()).containsKey("server");
        if (environment.acceptsProfiles(Profiles.of("local"))) {
            assertThat(health.getStatus()).isEqualTo(Status.UP);
        }

        // 14.2 SnailJob 运维端点概览
        Map<String, Object> overview = snailJobEndpoint.listJobs();
        assertThat(overview).containsKeys("server", "enabled", "draining", "inFlightJobs", "inFlightRetries", "pausedJobs", "jobCount");
        assertThat(overview.get("jobCount")).isNotNull();

        // 14.3 平滑排空状态机未处于排空中
        assertThat(drainStateMachine.isDraining()).isFalse();

        // 14.4 Actuator 运行时治理写入操作 (pause / resume)
        Map<String, Object> pauseRes = snailJobEndpoint.manageGovernor("pause", "systemWarmupJob");
        assertThat(pauseRes.get("success")).isEqualTo(true);
        assertThat(pauseRes.get("paused")).isEqualTo(true);
        assertThat(runtimeGovernor.isPaused("systemWarmupJob")).isTrue();

        Map<String, Object> resumeRes = snailJobEndpoint.manageGovernor("resume", "systemWarmupJob");
        assertThat(resumeRes.get("success")).isEqualTo(true);
        assertThat(resumeRes.get("paused")).isEqualTo(false);
        assertThat(runtimeGovernor.isPaused("systemWarmupJob")).isFalse();
    }

    @Test
    @DisplayName("15. 独立 @AtengSnailJob 本地退避重试自愈与 JSR-303 校验 Fail-Fast (0 重试) 实测")
    void testStandaloneLocalRetryAndValidationFailFast() {
        // 15.1 瞬态异常在本地退避重试后自愈成功 (共执行 2 次)
        String recoverJson = "{\"batchNo\":\"RETRY-RECOVER-01\",\"batchSize\":20,\"departmentId\":\"TRANSIENT-FAIL-ONCE\"}";
        SnailJobTestResult recoverResult = testHelper.triggerJob("localRetrySyncJob", recoverJson);
        assertThat(recoverResult.isSuccess()).isTrue();
        ExecuteResult recoverEr = (ExecuteResult) recoverResult.result();
        assertThat(recoverEr.getStatus()).isEqualTo(StatusEnum.YES.getStatus());
        assertThat(String.valueOf(recoverEr.getResult())).contains("attempts=2");

        // 15.2 参数校验失败属于确定性错误，强制 0 重试直接 Fail-Fast
        String invalidJson = "{\"batchNo\":\"\",\"batchSize\":0,\"departmentId\":\"INVALID\"}";
        SnailJobTestResult invalidResult = testHelper.triggerJob("localRetrySyncJob", invalidJson);
        assertThat(invalidResult.isSuccess()).isFalse();
        assertThat(invalidResult.throwable()).isNotNull();
        assertThat(invalidResult.throwable().getMessage()).containsAnyOf("不能为空", "大于0", "不合法");
    }

    @Test
    @DisplayName("16. @AtengSnailRetry 单注解 Redis 分布式现场持久化、跨线程恢复与死信因果闭环实测")
    void testAtengSnailRetryRedisContextAndDeadLetterClosedLoop() {
        // 16.1 验证已自动装配基于 Redis 的 Fail-Open 重试上下文存储
        assertThat(retryContextStore).isInstanceOf(RedisSnailRetryContextStore.class);

        // 16.2 验证纯 @AtengSnailRetry（含 value 别名）与双注解显式 @Retryable 优先注册状态
        RetryableScanner nativeScanner = new RetryableScanner();
        nativeScanner.setApplicationContext(applicationContext);
        RetryableRegistrar registrar = new RetryableRegistrar();
        for (var info : nativeScanner.doScan()) {
            if (RetryerInfoCache.get(info.getScene(), info.getExecutorClassName()) == null) {
                registrar.registerRetryHandler(info);
            }
        }
        for (var info : atengSnailRetryScanner.doScan()) {
            if (RetryerInfoCache.get(info.getScene(), info.getExecutorClassName()) == null) {
                registrar.registerRetryHandler(info);
            }
        }

        String demoClass = RetryDemoService.class.getName();
        assertThat(RetryerInfoCache.get("orderPayRetry", demoClass)).isNotNull();
        assertThat(RetryerInfoCache.get("orderRefundRetry", demoClass)).isNotNull();
        assertThat(RetryerInfoCache.get("legacyDualCompatRetry", demoClass)).isNotNull();
        assertThat(RetryerInfoCache.get("ignoredFallbackScene", demoClass)).isNull();

        // 16.3 验证纯 @AtengSnailRetry 首次执行保存四维现场至 Redis，远程恢复后精准还原并全量清理
        MDC.put("traceId", "trace-sample-recover-1");
        UserContextHolder.set("sample-operator-recover");
        TenantContextHolder.setTenantId("sample-tenant-recover");
        String firstResult = retryDemoService.refundOrder("REFUND-RECOVER-01", new BigDecimal("50.00"));
        assertThat(firstResult).contains("TENANT_sample-tenant-recover:USER_sample-operator-recover");
        assertThat(retryContextStore.get("orderRefundRetry:orderRefundRetry_REFUND-RECOVER-01")).isNotNull();

        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();

        RetrySiteSnapshot.setStage(RetrySiteSnapshot.EnumStage.REMOTE.getStage());
        try {
            String remoteResult = retryDemoService.refundOrder("REFUND-RECOVER-01", new BigDecimal("50.00"));
            assertThat(remoteResult).contains("TENANT_sample-tenant-recover:USER_sample-operator-recover");
        } finally {
            RetrySiteSnapshot.removeAll();
        }
        assertThat(retryContextStore.get("orderRefundRetry:orderRefundRetry_REFUND-RECOVER-01")).isNull();

        // 16.4 验证重试耗尽死信回调自动从 Redis 还原 traceId 并透传幂等键、bizNo 与真实异常因果
        MDC.put("traceId", "trace-sample-dl-99");
        UserContextHolder.set("sample-operator-dl");
        TenantContextHolder.setTenantId("sample-tenant-dl");
        assertThatThrownBy(() -> retryDemoService.refundOrder("FAIL_REFUND", new BigDecimal("66.00")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("模拟退款通道瞬时熔断");

        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();

        deadLetterCallback.doMaxRetryCallback(
                "orderRefundRetry",
                demoClass,
                new Object[]{"FAIL_REFUND", new BigDecimal("66.00")}
        );
        assertThat(deadLetterEventCollector.getEvents()).hasSize(1);
        var event = deadLetterEventCollector.getEvents().get(0);
        assertThat(event.getScene()).isEqualTo("orderRefundRetry");
        assertThat(event.getIdempotentId()).isEqualTo("orderRefundRetry_FAIL_REFUND");
        assertThat(event.getBizNo()).isEqualTo("FAIL_REFUND");
        assertThat(event.getTraceId()).isEqualTo("trace-sample-dl-99");
        assertThat(event.getThrowable())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("模拟退款通道瞬时熔断");
        assertThat(retryContextStore.get("orderRefundRetry:orderRefundRetry_FAIL_REFUND")).isNull();
    }

    @Test
    @DisplayName("17. 并发多租户背压、BatchFailureHandler 死信与 SnailJobEndpoint 统一独立任务发现实测")
    void testParallelTenantBatchFailureAndUnifiedEndpointDiscovery() {
        // 17.1 验证物流分片批处理通过 BatchFailureHandler 回调捕获死信切片
        SnailJobTestResult logisticsFail = testHelper.triggerJob("logisticsStatusSyncJob", "FAIL", 0, 1);
        assertThat(logisticsFail.isSuccess()).isTrue();
        assertThat(logisticsBatchJobHandler.getDeadLetterBatches()).isNotEmpty();

        // 17.2 验证独立 @AtengSnailJob 多租户受管并发背压任务（含容错失败收集）
        SnailJobTestResult parallelOk = scenarioService.executeTenantParallel(null);
        assertThat(parallelOk.isSuccess()).isTrue();
        assertThat(String.valueOf(((ExecuteResult) parallelOk.result()).getResult()))
                .contains("total=3, success=3, fail=0");

        SnailJobTestResult parallelPartialFail = scenarioService.executeTenantParallel("FAIL_ONE");
        assertThat(parallelPartialFail.isSuccess()).isTrue();
        assertThat(String.valueOf(((ExecuteResult) parallelPartialFail.result()).getResult()))
                .contains("total=3, success=2, fail=1");

        // 17.3 验证 SnailJobEndpoint 发现并触发独立 @AtengSnailJob 且执行运行时暂停态拦截
        Map<String, Object> jobsSummary = snailJobEndpoint.listJobs();
        @SuppressWarnings("unchecked")
        java.util.List<String> jobs = (java.util.List<String>) jobsSummary.get("jobs");
        assertThat(jobs).contains("tenantParallelBatchJob", "localRetrySyncJob");

        Map<String, Object> endpointTriggerOk = snailJobEndpoint.triggerJob("tenantParallelBatchJob", null);
        assertThat(endpointTriggerOk.get("success")).isEqualTo(true);

        runtimeGovernor.pause("tenantParallelBatchJob");
        Map<String, Object> endpointPaused = snailJobEndpoint.triggerJob("tenantParallelBatchJob", null);
        assertThat(endpointPaused.get("success")).isEqualTo(false);
        assertThat(String.valueOf(endpointPaused.get("error"))).contains("暂停");
    }

    @Test
    @DisplayName("18. 默认入参操作人防伪造与 K8s PreStop REFUSING_TRAFFIC 平滑排空实测")
    void testParamUserImpersonationBlockedAndPreStopDrainTriggered() {
        UserContextHolder.set("trusted-caller");
        SnailJobTestResult result = testHelper.triggerJob("logisticsStatusSyncJob", "{\"traceId\":\"sample-trace-sec\",\"userId\":\"attacker\"}");
        assertThat(result.isSuccess()).isTrue();
        // 在任务执行期由拦截器真实观测到的上下文应严格保持 trusted-caller（绝不被 attacker 伪造），且 traceId 正常注入
        assertThat(auditJobInterceptor.getLastObservedUser()).isEqualTo("trusted-caller");
        assertThat(auditJobInterceptor.getLastObservedTraceId()).isEqualTo("sample-trace-sec");
        assertThat(UserContextHolder.getExplicit()).isEqualTo("trusted-caller");

        try {
            AvailabilityChangeEvent.publish(applicationContext, this, ReadinessState.REFUSING_TRAFFIC);
            assertThat(drainStateMachine.isPreStopTriggered()).isTrue();
            assertThat(drainStateMachine.isDraining()).isTrue();

            Map<String, Object> jobsSummary = snailJobEndpoint.listJobs();
            assertThat(jobsSummary.get("preStopTriggered")).isEqualTo(true);
            assertThat(jobsSummary.get("draining")).isEqualTo(true);
        } finally {
            AvailabilityChangeEvent.publish(applicationContext, this, ReadinessState.ACCEPTING_TRAFFIC);
            assertThat(drainStateMachine.isDraining()).isFalse();
            assertThat(drainStateMachine.isPreStopTriggered()).isFalse();
        }
    }
}
