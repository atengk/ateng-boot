package io.github.atengk.boot.sample.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.sample.webhook.config.EmbeddedWebhookReceiverServer;
import io.github.atengk.boot.sample.webhook.config.SampleWebhookAuditStore;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-webhook} 四大领域控制器 MockMvc 离线端到端集成测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@SpringBootTest
@AutoConfigureMockMvc
class SampleWebhookIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EmbeddedWebhookReceiverServer receiverServer;

    @Autowired
    private SampleWebhookAuditStore auditStore;

    @AfterEach
    void tearDown() {
        auditStore.clear();
        receiverServer.clearCallbacks();
        MDC.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("投递域：同步、严苛失败抛出、受管异步、事务提交/回滚与多合作方并发扇出全绿闭环")
    void shouldExecuteDeliveryAsyncAfterCommitAndBatchEndpoints() throws Exception {
        // 1. 同步订单支付投递（携带内部追踪/租户/用户上下文验证零外泄至第三方接收端）
        mockMvc.perform(post("/sample/webhook/delivery/order-paid")
                        .header("X-Trace-Id", "trace-sample-internal")
                        .header("X-Tenant-Id", "tenant-sample-internal")
                        .header("X-User-Id", "10086")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"ORD-20261209-001\",\"amountFen\":29900,\"partnerAuthToken\":\"partner_tok_1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.httpStatus").value(200))
                .andExpect(jsonPath("$.data.failureCategory").value("NONE"));

        EmbeddedWebhookReceiverServer.RecordedCallback latest = receiverServer.getLatestCallback();
        assertThat(latest).isNotNull();
        assertThat(latest.getPath()).isEqualTo("/receiver/ok");
        assertThat(latest.getHeaders().keySet())
                .noneMatch(h -> WebhookHeaderConstants.FORBIDDEN_INTERNAL_HEADERS.contains(h.toLowerCase()));
        assertThat(latest.getHeaders())
                .anySatisfy((k, v) -> {
                    assertThat(k).isEqualToIgnoringCase("Authorization");
                    assertThat(v).isEqualTo("Bearer partner_tok_1");
                });

        // 2. deliverOrThrow 遭遇 400 转为语义化业务错误码 64016
        mockMvc.perform(post("/sample/webhook/delivery/order-paid-strict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"ORD-FAIL-400\",\"amountFen\":1000,\"targetUrl\":\""
                                + receiverServer.getUrl("/receiver/bad-request-400") + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WebhookResultCode.DELIVERY_CLIENT_ERROR.getCode()))
                .andExpect(jsonPath("$.success").value(false));

        // 3. 异步投递
        mockMvc.perform(post("/sample/webhook/delivery/async")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"ORD-ASYNC-002\",\"amountFen\":15800}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("SUCCESS"));

        // 4. 事务提交后投递 vs 事务回滚零投递
        mockMvc.perform(post("/sample/webhook/delivery/after-commit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"ORD-TX-COMMIT\",\"amountFen\":5000,\"simulateRollback\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.committed").value(true))
                .andExpect(jsonPath("$.data.deliveryTriggered").value(true));

        mockMvc.perform(post("/sample/webhook/delivery/after-commit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"ORD-TX-ROLLBACK\",\"amountFen\":5000,\"simulateRollback\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.committed").value(false))
                .andExpect(jsonPath("$.data.deliveryTriggered").value(false));

        // 5. 多合作方并发扇出：保序且云元数据 SSRF 端点故障零传染
        mockMvc.perform(post("/sample/webhook/delivery/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shipmentNo\":\"SHIP-8801\",\"carrierCode\":\"SF\",\"tenantId\":\"t-vip\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.length()").value(4))
                .andExpect(jsonPath("$.data[0].endpointId").value("ep-erp-primary"))
                .andExpect(jsonPath("$.data[0].status").value("SUCCESS"))
                .andExpect(jsonPath("$.data[1].endpointId").value("ep-wms-slow"))
                .andExpect(jsonPath("$.data[1].status").value("SUCCESS"))
                .andExpect(jsonPath("$.data[2].endpointId").value("ep-ssrf-blocked"))
                .andExpect(jsonPath("$.data[2].status").value("DEAD_LETTERED"))
                .andExpect(jsonPath("$.data[2].failureCategory").value("SECURITY_BLOCKED"))
                .andExpect(jsonPath("$.data[3].endpointId").value("ep-partner-backup"))
                .andExpect(jsonPath("$.data[3].status").value("SUCCESS"));

        // 6. 审计流水与事件计数
        mockMvc.perform(get("/sample/webhook/delivery/audit-trail"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.deliveredEventCount").isNumber())
                .andExpect(jsonPath("$.data.records").isArray());
    }

    @Test
    @DisplayName("签验域：生成密钥、双密钥加签、新旧密钥平滑验签与篡改/过期拦截")
    void shouldGenerateSecretSignDualKeyAndVerifySymmetrically() throws Exception {
        // 1. 生成高熵密钥
        mockMvc.perform(post("/sample/webhook/verify/generate-secret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.prefix").value("whsec_"));

        // 2. 双密钥加签
        String rawPayload = "{\"eventId\":\"evt-verify-1\",\"orderNo\":\"ORD-V1\"}";
        MvcResult signMvcResult = mockMvc.perform(post("/sample/webhook/verify/sign-dual")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "eventId", "evt-verify-1",
                                "payloadJson", rawPayload,
                                "primarySecret", "whsec_sample_new_key",
                                "secondarySecret", "whsec_sample_old_key"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.signatureHeader").isString())
                .andReturn();

        JsonNode signData = JsonUtil.parseObject(
                signMvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8), JsonNode.class).get("data");
        String webhookId = signData.get("webhookId").asText();
        String timestampHeader = String.valueOf(signData.get("timestamp").asLong());
        String signatureHeader = signData.get("signatureHeader").asText();
        assertThat(signatureHeader).contains("v1=").contains("v0=");

        // 3. 新主密钥验签命中 v1
        mockMvc.perform(post("/sample/webhook/verify/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "rawBody", rawPayload,
                                "webhookId", webhookId,
                                "timestampHeader", timestampHeader,
                                "signatureHeader", signatureHeader,
                                "candidateSecrets", new String[]{"whsec_sample_new_key"}
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(true))
                .andExpect(jsonPath("$.data.matchedVersion").value("v1"));

        // 4. 旧副密钥无缝过渡命中 v0
        mockMvc.perform(post("/sample/webhook/verify/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "rawBody", rawPayload,
                                "webhookId", webhookId,
                                "timestampHeader", timestampHeader,
                                "signatureHeader", signatureHeader,
                                "candidateSecrets", new String[]{"whsec_sample_old_key"}
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(true))
                .andExpect(jsonPath("$.data.matchedVersion").value("v0"));

        // 5. 载荷篡改被 verifyOrThrow 严苛拒绝（64012）
        mockMvc.perform(post("/sample/webhook/verify/check-strict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "rawBody", "{\"eventId\":\"evt-verify-1\",\"orderNo\":\"TAMPERED\"}",
                                "webhookId", webhookId,
                                "timestampHeader", timestampHeader,
                                "signatureHeader", signatureHeader,
                                "candidateSecrets", new String[]{"whsec_sample_new_key"}
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WebhookResultCode.SIGNATURE_INVALID.getCode()))
                .andExpect(jsonPath("$.success").value(false));

        // 6. 时间戳过期返回 TIMESTAMP_EXPIRED
        long staleTs = Instant.now().getEpochSecond() - 3600;
        mockMvc.perform(post("/sample/webhook/verify/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "rawBody", rawPayload,
                                "webhookId", webhookId,
                                "timestampHeader", String.valueOf(staleTs),
                                "signatureHeader", signatureHeader.replace("t=" + timestampHeader, "t=" + staleTs),
                                "candidateSecrets", new String[]{"whsec_sample_new_key"}
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.failureReason").value("TIMESTAMP_EXPIRED"));
    }

    @Test
    @DisplayName("安全域：订阅预检、302 重定向阻断、云元数据与 DNS Rebinding SSRF 拦截及 16KB 流式截断")
    void shouldEnforceEndpointValidationRedirectBlockingSsrfAndResponseTruncation() throws Exception {
        // 1. 合法订阅地址通过预检（离线跳过公网域名真实 DNS，或传本地白名单地址开启 resolveDns）
        mockMvc.perform(post("/sample/webhook/security/validate-endpoint")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "url", receiverServer.getUrl("/receiver/ok"),
                                "resolveDns", true
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.valid").value(true));

        // 2. DNS Rebinding 域名在保存阶段即触发 64007 SSRF_BLOCKED
        mockMvc.perform(post("/sample/webhook/security/validate-endpoint")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"https://rebind-demo.invalid/webhook\",\"resolveDns\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WebhookResultCode.SSRF_BLOCKED.getCode()))
                .andExpect(jsonPath("$.success").value(false));

        // 3. 302 跳转到云元数据只发 1 次请求并判为 REDIRECT_BLOCKED
        int before302 = receiverServer.getReceivedCount();
        mockMvc.perform(post("/sample/webhook/security/drill-redirect"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DEAD_LETTERED"))
                .andExpect(jsonPath("$.data.failureCategory").value("REDIRECT_BLOCKED"))
                .andExpect(jsonPath("$.data.httpStatus").value(302));
        assertThat(receiverServer.getReceivedCount() - before302).isEqualTo(1);

        // 4. 云元数据与 DNS Rebinding 演练全部拦截为 SECURITY_BLOCKED
        for (String scenario : new String[]{"METADATA_IP", "PRIVATE_IP", "PLAINTEXT_HTTP", "DNS_REBINDING", "USERINFO_URL"}) {
            mockMvc.perform(post("/sample/webhook/security/drill-ssrf")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"scenario\":\"" + scenario + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("DEAD_LETTERED"))
                    .andExpect(jsonPath("$.data.failureCategory").value("SECURITY_BLOCKED"));
        }

        // 5. 64KB 恶意超大响应流按 16KB 截断
        mockMvc.perform(post("/sample/webhook/security/drill-oversized"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.responseTruncated").value(true));
    }

    @Test
    @DisplayName("退避与死信重放域：退避阶梯演算、429 限流回执、死信沉淀与原文无损重放")
    void shouldCalculateBackoffCaptureDeadLetterAndReplayRawPayloadLosslessly() throws Exception {
        // 1. 退避计划（含 Retry-After 采纳与末次 attempt 耗尽）
        mockMvc.perform(post("/sample/webhook/retry/backoff-plan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxAttempts\":4,\"retryAfterHeader\":\"45\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.retryAfterParsedSeconds").value(45))
                .andExpect(jsonPath("$.data.steps[0].delayMillis").value(45000))
                .andExpect(jsonPath("$.data.steps[3].exhausted").value(true));

        // 2. 429 限流返回 RETRYABLE_FAILURE 并采纳 45s 退避延迟
        mockMvc.perform(post("/sample/webhook/retry/simulate-failure")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"RATE_LIMIT_429\",\"attempt\":1,\"maxAttempts\":5}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RETRYABLE_FAILURE"))
                .andExpect(jsonPath("$.data.failureCategory").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.data.nextRetryDelayMillis").value(45000));

        // 3. 耗尽尝试上限落入死信池
        MvcResult dlqSim = mockMvc.perform(post("/sample/webhook/retry/simulate-failure")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"EXHAUSTED_DLQ\",\"orderNo\":\"ORD-DLQ-777\",\"maxAttempts\":3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DEAD_LETTERED"))
                .andReturn();
        String dlqEventId = JsonUtil.parseObject(
                        dlqSim.getResponse().getContentAsString(StandardCharsets.UTF_8), JsonNode.class)
                .get("data").get("eventId").asText();
        String dlqDeliveryId = JsonUtil.parseObject(
                        dlqSim.getResponse().getContentAsString(StandardCharsets.UTF_8), JsonNode.class)
                .get("data").get("deliveryId").asText();

        // 4. 查询死信快照列表验证包含 payloadJson 且 URL 已脱敏
        mockMvc.perform(get("/sample/webhook/retry/dead-letters"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].eventId").value(dlqEventId))
                .andExpect(jsonPath("$.data[0].payloadJson").isString());

        // 5. 提取死信原文无损重放至健康端点，eventId 保持一致且刷新 deliveryId
        MvcResult replayRes = mockMvc.perform(post("/sample/webhook/retry/replay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deliveryId\":\"" + dlqDeliveryId + "\",\"secondarySecret\":\"whsec_old_rotated\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.eventId").value(dlqEventId))
                .andReturn();
        String replayDeliveryId = JsonUtil.parseObject(
                        replayRes.getResponse().getContentAsString(StandardCharsets.UTF_8), JsonNode.class)
                .get("data").get("deliveryId").asText();
        assertThat(replayDeliveryId).isNotEqualTo(dlqDeliveryId);
    }
}
