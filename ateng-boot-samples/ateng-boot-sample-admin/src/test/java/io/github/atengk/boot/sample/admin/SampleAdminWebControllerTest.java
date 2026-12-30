package io.github.atengk.boot.sample.admin;

import de.codecentric.boot.admin.server.domain.entities.InstanceRepository;
import io.github.atengk.boot.admin.eventstore.AtengInMemoryEventStore;
import io.github.atengk.boot.admin.notifier.AtengAdminNotificationNotifier;
import io.github.atengk.boot.admin.properties.AtengAdminServerProperties;
import io.github.atengk.boot.admin.silence.AdminSilenceManager;
import io.github.atengk.boot.admin.silence.SilenceRule;
import io.github.atengk.boot.sample.admin.config.RecordingNotificationTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 4 大领域 Controller 黑盒契约回归测试
 * 全面验证 /sample/admin/** 路由映射、JSR-303 Fail-Fast、Zero-Entity-Leakage VO、凭据脱敏与 Result<T> 契约
 *
 * @author Ateng
 * @since 2026-11-11
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Spring Boot Admin 样例 4 领域 Controller 黑盒测试")
class SampleAdminWebControllerTest {

    private static SampleAdminTestSupport.LocalHealthStub healthyProbeStub;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AtengAdminServerProperties properties;

    @Autowired
    private InstanceRepository instanceRepository;

    @Autowired(required = false)
    private AtengInMemoryEventStore eventStore;

    @Autowired
    private AtengAdminNotificationNotifier notificationNotifier;

    @Autowired(required = false)
    private RecordingNotificationTemplate recordingNotificationTemplate;

    @Autowired(required = false)
    private AdminSilenceManager silenceManager;

    @BeforeAll
    static void startProbeStub() {
        healthyProbeStub = SampleAdminTestSupport.startHealthyHealthStub();
    }

    @AfterAll
    static void stopProbeStub() {
        if (healthyProbeStub != null) {
            healthyProbeStub.close();
            healthyProbeStub = null;
        }
    }

    @BeforeEach
    void setUp() {
        tearDown();
    }

    @AfterEach
    void tearDown() {
        if (silenceManager != null) {
            for (SilenceRule rule : silenceManager.listActiveSilences()) {
                silenceManager.revokeSilence(rule.getId());
            }
        }
        SampleAdminTestSupport.resetSandboxState(
                instanceRepository,
                eventStore,
                notificationNotifier,
                properties,
                recordingNotificationTemplate
        );
    }

    @Test
    @DisplayName("准入领域控制器：评估合规/违规/SSRF 实例、认证 SPI 与路径规范化，且拦截空入参")
    void shouldVerifyAdmissionControllerContracts() throws Exception {
        String baseUrl = healthyProbeStub.baseUrl();
        String healthUrl = healthyProbeStub.healthUrl();
        String validReq = """
                {
                    "serviceName": "order-core-service",
                    "serviceUrl": "%s",
                    "healthUrl": "%s",
                    "clientSecret": "CLUSTER_SECRET_DEMO_2026"
                }
                """.formatted(baseUrl, healthUrl);
        mockMvc.perform(post("/sample/admin/admission/evaluate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.allowed").value(true))
                .andExpect(jsonPath("$.data.httpStatus").value(200))
                .andExpect(jsonPath("$.data.policyClass").value("SampleInstanceAdmissionPolicy"));

        String forbiddenReq = """
                {
                    "serviceName": "forbidden-order-svc",
                    "serviceUrl": "%s",
                    "clientSecret": "CLUSTER_SECRET_DEMO_2026"
                }
                """.formatted(baseUrl);
        mockMvc.perform(post("/sample/admin/admission/evaluate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(forbiddenReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(false))
                .andExpect(jsonPath("$.data.httpStatus").value(403))
                .andExpect(jsonPath("$.data.reason", containsString("forbidden-order-svc")));

        String ftpReq = """
                {
                    "serviceName": "legacy-ftp-svc",
                    "serviceUrl": "ftp://127.0.0.1:21/",
                    "clientSecret": "CLUSTER_SECRET_DEMO_2026"
                }
                """;
        mockMvc.perform(post("/sample/admin/admission/evaluate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ftpReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.allowed").value(false))
                .andExpect(jsonPath("$.data.httpStatus").value(403));

        mockMvc.perform(post("/sample/admin/admission/evaluate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serviceName\":\"\",\"serviceUrl\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));

        // 控制台认证 SPI 验证：合法配置账号通过、锁定策略账号拦截
        mockMvc.perform(post("/sample/admin/admission/auth-verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"admin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(true))
                .andExpect(jsonPath("$.data.providerClass").value("SampleAdminAuthProvider"))
                .andExpect(jsonPath("$.data.maskedUsername").value("ad**n"));

        mockMvc.perform(post("/sample/admin/admission/auth-verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"locked-operator\",\"password\":\"admin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(false))
                .andExpect(jsonPath("$.data.providerClass").value("SampleAdminAuthProvider"));

        // 单字符与带首尾空白用户名必须先 trim 并彻底脱敏，禁止原样回显
        mockMvc.perform(post("/sample/admin/admission/auth-verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"a\",\"password\":\"wrong\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(false))
                .andExpect(jsonPath("$.data.maskedUsername").value("*"));

        mockMvc.perform(post("/sample/admin/admission/auth-verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\" admin \",\"password\":\"admin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authenticated").value(true))
                .andExpect(jsonPath("$.data.maskedUsername").value("ad**n"));

        mockMvc.perform(get("/sample/admin/admission/normalize-path").param("path", "admin///"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.normalizedPath").value("/admin"));
    }

    @Test
    @DisplayName("治理领域控制器：只读写守卫切换、出站四阶标头脱敏推导与日志级别调整")
    void shouldVerifyGovernanceControllerContracts() throws Exception {
        mockMvc.perform(post("/sample/admin/governance/write-guard")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enableWriteOperations\":false,\"probeMethod\":\"POST\",\"probeUri\":\"/admin/instances/order-core-01/actuator/loggers/root\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enableWriteOperations").value(false))
                .andExpect(jsonPath("$.data.actuatorProxyEndpoint").value(true))
                .andExpect(jsonPath("$.data.wouldBlock").value(true));

        mockMvc.perform(get("/sample/admin/governance/write-guard")
                        .param("method", "POST")
                        .param("uri", "/admin/instances"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.actuatorProxyEndpoint").value(false))
                .andExpect(jsonPath("$.data.wouldBlock").value(false));

        String basicPreviewReq = """
                {
                    "serviceName": "payment-gateway-service",
                    "metadata": {
                        "user.name": "ops-admin",
                        "user.password": "TOP_SECRET_PASS_999"
                    }
                }
                """;
        mockMvc.perform(post("/sample/admin/governance/headers/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(basicPreviewReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authMode").value("BASIC"))
                .andExpect(jsonPath("$.data.headerName").value("Authorization"))
                .andExpect(jsonPath("$.data.maskedHeaderValue").value("Basic ******"))
                .andExpect(jsonPath("$.data.maskedHeaderValue", not(containsString("TOP_SECRET_PASS_999"))));

        String bearerPreviewReq = """
                {
                    "serviceName": "inventory-stock-service",
                    "metadata": {
                        "bearer-token": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.sample-jwt-token-8888"
                    }
                }
                """;
        mockMvc.perform(post("/sample/admin/governance/headers/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bearerPreviewReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authMode").value("BEARER"))
                .andExpect(jsonPath("$.data.maskedHeaderValue", containsString("Bearer eyJh")))
                .andExpect(jsonPath("$.data.maskedHeaderValue", not(containsString("sample-jwt-token-8888"))));

        mockMvc.perform(post("/sample/admin/governance/headers/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"serviceName\":\"logistics-dispatch-service\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authMode").value("GLOBAL_FALLBACK"))
                .andExpect(jsonPath("$.data.headerName").value("X-Actuator-Token"));

        String actuatorTokenPreviewReq = """
                {
                    "serviceName": "billing-invoice-service",
                    "metadata": {
                        "actuator-token": "BILLING_ACTUATOR_SECRET_777"
                    }
                }
                """;
        mockMvc.perform(post("/sample/admin/governance/headers/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(actuatorTokenPreviewReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authMode").value("ACTUATOR_TOKEN"))
                .andExpect(jsonPath("$.data.headerName").value("X-Actuator-Token"))
                .andExpect(jsonPath("$.data.maskedHeaderValue", not(containsString("BILLING_ACTUATOR_SECRET_777"))));

        mockMvc.perform(post("/sample/admin/governance/loggers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loggerName\":\"io.github.atengk.boot.sample.admin\",\"level\":\"DEBUG\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.effectiveLevel").value("DEBUG"));

        mockMvc.perform(get("/sample/admin/governance/loggers")
                        .param("loggerName", "io.github.atengk.boot.sample.admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.effectiveLevel").value("DEBUG"));

        mockMvc.perform(post("/sample/admin/governance/loggers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"loggerName\":\"io.github.atengk.boot.sample.admin\",\"level\":\"INVALID\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(get("/sample/admin/governance/loggers")
                        .param("loggerName", "   "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("生命周期领域控制器：演练实例 VO 登记查询、僵尸驱逐同时校验 UP 实例零误杀及非法入参拦截")
    void shouldVerifyLifecycleControllerContracts() throws Exception {
        // 1. 非法 URL 入参触发 JSR-303 400 Fail-Fast
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"bad-url-01\",\"serviceName\":\"bad-svc\",\"serviceUrl\":\"not-a-valid-url\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));

        // 2. 使用宿主中立的本地健康探针桩与不可达临时关闭端口隔离 StatusUpdater 轮询，登记 UP 与 OFFLINE 僵尸实例
        healthyProbeStub.prepareProbeLatch("lifecycle-up");
        int closedPort = SampleAdminTestSupport.allocateUnusedLoopbackPort();
        String healthyUpReq = """
                {
                    "instanceId": "sample-healthy-up-01",
                    "serviceName": "order-core-service",
                    "serviceUrl": "%s",
                    "version": "v3.0.0",
                    "zone": "cn-hangzhou-a",
                    "status": "UP"
                }
                """.formatted(healthyProbeStub.baseUrl("lifecycle-up"));
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(healthyUpReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UP"));

        String zombieMockReq = """
                {
                    "instanceId": "sample-zombie-pod-01",
                    "serviceName": "settlement-batch-service",
                    "serviceUrl": "%s",
                    "version": "v2.4.0",
                    "zone": "cn-hangzhou-a",
                    "status": "OFFLINE"
                }
                """.formatted(SampleAdminTestSupport.localBaseUrl(closedPort));
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(zombieMockReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.instanceId").value("sample-zombie-pod-01"))
                .andExpect(jsonPath("$.data.serviceName").value("settlement-batch-service"))
                .andExpect(jsonPath("$.data.status").value("OFFLINE"))
                .andExpect(jsonPath("$.data.registered").value(true));

        healthyProbeStub.awaitProbe("lifecycle-up", Duration.ofSeconds(2));

        mockMvc.perform(get("/sample/admin/lifecycle/instances"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].instanceId", hasItem("sample-zombie-pod-01")))
                .andExpect(jsonPath("$.data[*].instanceId", hasItem("sample-healthy-up-01")));

        // 负阈值覆盖入参触发 JSR-303 400 Fail-Fast
        mockMvc.perform(post("/sample/admin/lifecycle/zombies/clean")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zombieThresholdOverride\":\"-5S\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));

        mockMvc.perform(post("/sample/admin/lifecycle/zombies/clean")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zombieThresholdOverride\":\"PT0S\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.schedulerRunning").value(true))
                .andExpect(jsonPath("$.data.evictedCount", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.remainingRegisteredCount").value(not("0")));

        mockMvc.perform(get("/sample/admin/lifecycle/instances"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.instanceId=='sample-healthy-up-01')].registered", hasItem(true)))
                .andExpect(jsonPath("$.data[?(@.instanceId=='sample-zombie-pod-01')].registered", hasItem(false)));
    }

    @Test
    @DisplayName("告警领域控制器：即时触发宕机告警卡片、恢复闭环与发版静默状态查询")
    void shouldVerifyAlertControllerContracts() throws Exception {
        healthyProbeStub.prepareProbeLatch("alert-order");
        String registerReq = """
                {
                    "instanceId": "sample-order-alert-01",
                    "serviceName": "order-core-service",
                    "serviceUrl": "%s",
                    "version": "v3.0.1",
                    "zone": "cn-shanghai-b",
                    "status": "UP",
                    "metadata": {
                        "user.password": "HIDDEN_PASS_FOR_MASK_TEST"
                    }
                }
                """.formatted(healthyProbeStub.baseUrl("alert-order"));
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerReq))
                .andExpect(status().isOk());
        healthyProbeStub.awaitProbe("alert-order", Duration.ofSeconds(2));

        String downReq = """
                {
                    "instanceId": "sample-order-alert-01",
                    "status": "DOWN",
                    "probeComponent": "diskSpace",
                    "probeError": "Free disk space is below threshold",
                    "immediate": true
                }
                """;
        mockMvc.perform(post("/sample/admin/alert/status-transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(downReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingCount").value(0))
                .andExpect(jsonPath("$.data.alertedInstanceIds", hasItem("sample-order-alert-01")));

        if (recordingNotificationTemplate != null) {
            mockMvc.perform(get("/sample/admin/alert/cards"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].title", containsString("微服务实例异常宕机告警")))
                    .andExpect(jsonPath("$.data[0].content", containsString("order-core-service")))
                    .andExpect(jsonPath("$.data[0].content", containsString("diskSpace")))
                    .andExpect(jsonPath("$.data[0].content", containsString("Free disk space is below threshold")))
                    .andExpect(jsonPath("$.data[0].content", not(containsString("HIDDEN_PASS_FOR_MASK_TEST"))));
        }

        mockMvc.perform(post("/sample/admin/alert/status-transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"sample-order-alert-01\",\"status\":\"UP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.alertedInstanceIds", not(hasItem("sample-order-alert-01"))));

        if (recordingNotificationTemplate != null) {
            mockMvc.perform(get("/sample/admin/alert/cards"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].title", containsString("微服务实例恢复正常通知")));
        }

        mockMvc.perform(post("/sample/admin/alert/graceful-deregister")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"sample-order-alert-01\",\"followUpFaultStatus\":\"OFFLINE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deregisteredSilentInstanceIds", hasItem("sample-order-alert-01")))
                .andExpect(jsonPath("$.data.pendingCount").value(0));

        mockMvc.perform(get("/sample/admin/alert/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.excludedServices", hasItem("silent-*")));

        mockMvc.perform(post("/sample/admin/alert/status-transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"\",\"status\":\"INVALID\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        // 经 HTTP 触发防抖窗口内 DOWN -> UP 自愈取消告警验证（不得生成新告警卡片）
        String debounceSelfHealId = "sample-self-heal-01";
        healthyProbeStub.prepareProbeLatch("self-heal");
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + debounceSelfHealId + "\",\"serviceName\":\"inventory-core-service\",\"serviceUrl\":\"" + healthyProbeStub.baseUrl("self-heal") + "\",\"status\":\"UP\"}"))
                .andExpect(status().isOk());
        healthyProbeStub.awaitProbe("self-heal", Duration.ofSeconds(2));

        mockMvc.perform(post("/sample/admin/alert/status-transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + debounceSelfHealId + "\",\"status\":\"DOWN\",\"immediate\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingInstanceIds", hasItem(debounceSelfHealId)));

        mockMvc.perform(post("/sample/admin/alert/status-transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + debounceSelfHealId + "\",\"status\":\"UP\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingInstanceIds", not(hasItem(debounceSelfHealId))))
                .andExpect(jsonPath("$.data.alertedInstanceIds", not(hasItem(debounceSelfHealId))));

        if (recordingNotificationTemplate != null) {
            mockMvc.perform(get("/sample/admin/alert/cards"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[*].content", not(hasItem(containsString("inventory-core-service")))));
        }
    }

    @Test
    @DisplayName("测试清理方法不得将清理实例写入 60s 发版静默窗以防跨用例污染")
    void shouldResetNotifierWithoutSilencingSubsequentSameInstanceTests() throws Exception {
        String reusedId = "sample-reused-id-01";
        healthyProbeStub.prepareProbeLatch("reused-1");
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + reusedId + "\",\"serviceName\":\"payment-core-service\",\"serviceUrl\":\"" + healthyProbeStub.baseUrl("reused-1") + "\",\"status\":\"UP\"}"))
                .andExpect(status().isOk());
        healthyProbeStub.awaitProbe("reused-1", Duration.ofSeconds(2));

        tearDown();

        org.assertj.core.api.Assertions.assertThat(notificationNotifier.getDeregisteredInstances()).isEmpty();
        de.codecentric.boot.admin.server.domain.values.InstanceId reusedInstanceId =
                de.codecentric.boot.admin.server.domain.values.InstanceId.of(reusedId);
        de.codecentric.boot.admin.server.domain.entities.Instance resetSnapshot =
                instanceRepository.find(reusedInstanceId).block();
        org.assertj.core.api.Assertions.assertThat(resetSnapshot).isNotNull();
        org.assertj.core.api.Assertions.assertThat(resetSnapshot.isRegistered()).isFalse();

        healthyProbeStub.prepareProbeLatch("reused-2");
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + reusedId + "\",\"serviceName\":\"payment-core-service\",\"serviceUrl\":\"" + healthyProbeStub.baseUrl("reused-2") + "\",\"status\":\"UP\"}"))
                .andExpect(status().isOk());
        healthyProbeStub.awaitProbe("reused-2", Duration.ofSeconds(2));
        if (eventStore != null) {
            org.assertj.core.api.Assertions.assertThat(eventStore.find(reusedInstanceId).collectList().block())
                    .anyMatch(de.codecentric.boot.admin.server.domain.events.InstanceRegisteredEvent.class::isInstance);
        }

        mockMvc.perform(post("/sample/admin/alert/status-transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + reusedId + "\",\"status\":\"DOWN\",\"immediate\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingInstanceIds", hasItem(reusedId)));
    }

    @Test
    @DisplayName("并发触发 immediate=true 与 immediate=false 时防抖时长互不串用且即时卡片必达可查")
    void shouldIsolateImmediateDebounceOverrideAndAwaitRecordedCardDeterministically() throws Exception {
        String immId = "sample-concurrent-imm-01";
        String debId = "sample-concurrent-deb-01";
        healthyProbeStub.prepareProbeLatch("imm");
        healthyProbeStub.prepareProbeLatch("deb");
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + immId + "\",\"serviceName\":\"payment-imm-service\",\"serviceUrl\":\"" + healthyProbeStub.baseUrl("imm") + "\",\"status\":\"UP\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/sample/admin/lifecycle/instances/mock")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instanceId\":\"" + debId + "\",\"serviceName\":\"payment-deb-service\",\"serviceUrl\":\"" + healthyProbeStub.baseUrl("deb") + "\",\"status\":\"UP\"}"))
                .andExpect(status().isOk());
        healthyProbeStub.awaitProbe("imm", Duration.ofSeconds(2));
        healthyProbeStub.awaitProbe("deb", Duration.ofSeconds(2));

        CountDownLatch startGate = new CountDownLatch(1);
        CompletableFuture<Void> immediateFuture = CompletableFuture.runAsync(() -> {
            try {
                startGate.await();
                mockMvc.perform(post("/sample/admin/alert/status-transition")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"instanceId\":\"" + immId + "\",\"status\":\"DOWN\",\"immediate\":true}"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.alertedInstanceIds", hasItem(immId)));
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
        CompletableFuture<Void> debouncedFuture = CompletableFuture.runAsync(() -> {
            try {
                startGate.await();
                mockMvc.perform(post("/sample/admin/alert/status-transition")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"instanceId\":\"" + debId + "\",\"status\":\"DOWN\",\"immediate\":false}"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.pendingInstanceIds", hasItem(debId)));
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });

        startGate.countDown();
        CompletableFuture.allOf(immediateFuture, debouncedFuture).join();

        mockMvc.perform(get("/sample/admin/alert/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.debounceDuration").value("PT30S"))
                .andExpect(jsonPath("$.data.pendingInstanceIds", hasItem(debId)))
                .andExpect(jsonPath("$.data.alertedInstanceIds", hasItem(immId)));

        if (recordingNotificationTemplate != null) {
            mockMvc.perform(get("/sample/admin/alert/cards"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[*].content", hasItem(containsString("payment-imm-service"))))
                    .andExpect(jsonPath("$.data[*].content", not(hasItem(containsString("payment-deb-service")))));
        }
    }

    @Test
    @DisplayName("控制台领域接口支持静默规则 CRUD、审计轨迹检索、高危端点守卫预检与自观测摘要查询")
    void shouldSupportSecurityConsoleSilencesAuditsGuardAndObservabilitySummary() throws Exception {
        String createBody = mockMvc.perform(post("/sample/admin/console/silences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pattern\":\"order-*\",\"ttlSeconds\":300,\"reason\":\"订单集群主从切换维护\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.pattern").value("order-*"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        com.fasterxml.jackson.databind.JsonNode createdNode = new com.fasterxml.jackson.databind.ObjectMapper().readTree(createBody);
        String ruleId = createdNode.path("data").path("id").asText();

        mockMvc.perform(get("/sample/admin/console/silences"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].id", hasItem(ruleId)));

        mockMvc.perform(get("/sample/admin/console/audits")
                        .param("action", "SILENCE_CREATED")
                        .param("limit", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].action", hasItem("SILENCE_CREATED")))
                .andExpect(jsonPath("$.data[*].target", hasItem(ruleId)));

        mockMvc.perform(post("/sample/admin/console/endpoint-guard/evaluate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"GET\",\"endpointUri\":\"/admin/instances/demo-01/actuator/heapdump\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.blocked").value(true));

        mockMvc.perform(post("/sample/admin/console/endpoint-guard/evaluate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"GET\",\"endpointUri\":\"/admin/instances/demo-01/actuator/health\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.blocked").value(false));

        mockMvc.perform(post("/sample/admin/console/endpoint-guard/evaluate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"method\":\"POST\",\"endpointUri\":\"/admin/instances/demo-01/actuator/loggers/ROOT\",\"role\":\"VIEWER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("VIEWER"))
                .andExpect(jsonPath("$.data.blocked").value(true));

        mockMvc.perform(get("/sample/admin/console/observability/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeSilenceRules", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.stormThreshold", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.data.statusCounts").isMap());

        mockMvc.perform(delete("/sample/admin/console/silences/" + ruleId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));

        // 验证 JSR-303 校验拦截空模式参数（遵循 ADR-0004 统一返回 HTTP 200 + 业务 code=400）
        mockMvc.perform(post("/sample/admin/console/silences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pattern\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));
    }
}
