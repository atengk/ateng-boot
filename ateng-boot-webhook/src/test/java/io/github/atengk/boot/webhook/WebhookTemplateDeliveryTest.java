package io.github.atengk.boot.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.model.WebhookDeliveryRequest;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.github.atengk.boot.webhook.model.WebhookEndpoint;
import io.github.atengk.boot.webhook.model.WebhookEventEnvelope;
import io.github.atengk.boot.webhook.model.WebhookSecret;
import io.github.atengk.boot.webhook.model.WebhookVerifyResult;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.template.WebhookTemplate;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WebhookTemplate} 离线端到端投递、协议头闭环、3xx 阻断与脱敏单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class WebhookTemplateDeliveryTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-09T09:15:30Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC);

    private MockWebServer server;
    private String callbackUrl;
    private WebhookHttpTransport transport;
    private WebhookProperties properties;
    private WebhookTemplate template;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start(InetAddress.getLoopbackAddress(), 0);
        callbackUrl = "http://127.0.0.1:" + server.getPort() + "/webhook/receiver";

        properties = new WebhookProperties();
        properties.getPool().setConnectTimeout(Duration.ofSeconds(1));
        properties.getPool().setReadTimeout(Duration.ofSeconds(2));
        properties.getPool().setMaxReadTimeout(Duration.ofSeconds(5));
        properties.getSecurity().setHttpAllowedHosts(List.of("127.0.0.1", "localhost"));
        properties.getSecurity().setPrivateAddressAllowedHosts(List.of("127.0.0.1", "localhost"));
        transport = new WebhookHttpTransport(properties);
        template = new WebhookTemplate(
                properties, new WebhookJsonSerializer(), new WebhookSigner(FIXED_CLOCK), transport, FIXED_CLOCK);
    }

    @AfterEach
    void tearDown() throws IOException {
        MDC.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
        if (transport != null) {
            transport.close();
            transport = null;
        }
        if (server != null) {
            server.shutdown();
            server = null;
        }
    }

    @Test
    @DisplayName("标准事件信封投递：精确字节加签验签闭环、ISO-8601 UTC 时间且不偷读 TenantContextHolder")
    void shouldDeliverEnvelopeWithExactSignedBytesAndNoImplicitTenantLeak() throws Exception {
        MDC.put("traceId", "trace-internal-999");
        TenantContextHolder.setTenantId("tenant-internal-secret");
        UserContextHolder.setUserId(88001L);

        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"accepted\":true}"));

        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-order-1")
                .url(callbackUrl)
                .secret("whsec_test_primary_key")
                .customHeader("Authorization", "Bearer partner-token-xyz")
                .customHeader("X-Api-Key", "partner-api-key")
                .build();

        WebhookEventEnvelope<Map<String, Object>> envelope = WebhookEventEnvelope.<Map<String, Object>>builder()
                .eventId("evt-order-1001")
                .eventType("order.paid")
                .timestamp(FIXED_INSTANT)
                .apiVersion("2026-12-01")
                .data(Map.of("orderNo", "ORD-1001", "amount", 19900))
                .metadata(Map.of("source", "checkout"))
                .build();

        WebhookDeliveryResult result = template.deliver(endpoint, envelope);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getStatus()).isEqualTo(WebhookDeliveryStatus.SUCCESS);
        assertThat(result.getFailureCategory()).isEqualTo(WebhookFailureCategory.NONE);
        assertThat(result.getHttpStatus()).isEqualTo(200);
        assertThat(result.getEventId()).isEqualTo("evt-order-1001");
        assertThat(result.getDeliveryId()).isNotBlank();
        assertThat(result.getTenantId()).isNull();
        assertThat(result.getResponseBodySnippet()).isEqualTo("{\"accepted\":true}");

        RecordedRequest recorded = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recorded).isNotNull();
        assertThat(recorded.getMethod()).isEqualTo("POST");
        assertThat(recorded.getHeader("User-Agent")).startsWith(WebhookHeaderConstants.DEFAULT_USER_AGENT_PREFIX);
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer partner-token-xyz");
        assertThat(recorded.getHeader("X-Api-Key")).isEqualTo("partner-api-key");

        // 严禁向第三方外泄任何内部上下文头
        assertThat(recorded.getHeader("X-Trace-Id")).isNull();
        assertThat(recorded.getHeader("X-Tenant-Id")).isNull();
        assertThat(recorded.getHeader("X-User-Id")).isNull();
        assertThat(recorded.getHeader("Sa-Same-Token")).isNull();

        byte[] rawBody = recorded.getBody().readByteArray();
        String bodyText = new String(rawBody, StandardCharsets.UTF_8);
        assertThat(bodyText).doesNotContain("tenant-internal-secret");

        JsonNode json = JsonUtil.parseObject(bodyText, JsonNode.class);
        assertThat(json.get("eventId").asText()).isEqualTo("evt-order-1001");
        assertThat(json.get("eventType").asText()).isEqualTo("order.paid");
        assertThat(json.get("timestamp").isTextual()).isTrue();
        assertThat(Instant.parse(json.get("timestamp").asText())).isEqualTo(FIXED_INSTANT);
        assertThat(json.has("tenantId")).isFalse();

        WebhookVerifyResult verified = template.verify(
                rawBody,
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_ID),
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_TIMESTAMP),
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_SIGNATURE),
                "whsec_test_primary_key"
        );
        assertThat(verified.valid()).isTrue();
        assertThat(verified.matchedVersion()).isEqualTo("v1");
    }

    @Test
    @DisplayName("预序列化原文重放：保持 X-Webhook-Id 与载荷字节恒定，刷新 deliveryId 与轮换双签名")
    void shouldReplayRawPayloadPreservingEventIdAndRefreshingDeliverySignature() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(202).setBody("queued"));
        String exactRawJson = "{  \"eventId\" : \"evt-raw-7788\", \"orderId\": 99123 }";

        WebhookEndpoint rotatedEndpoint = WebhookEndpoint.of(
                callbackUrl, WebhookSecret.of("whsec_new_secret", "whsec_old_secret"));
        WebhookDeliveryRequest replayRequest = WebhookDeliveryRequest.builder()
                .endpoint(rotatedEndpoint)
                .eventId("evt-raw-7788")
                .eventType("order.refunded")
                .tenantId("tenant-explicit-1")
                .rawPayload(exactRawJson)
                .attempt(2)
                .maxAttempts(5)
                .build();

        WebhookDeliveryResult result = template.deliver(replayRequest);
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getAttempt()).isEqualTo(2);
        assertThat(result.getTenantId()).isEqualTo("tenant-explicit-1");

        RecordedRequest recorded = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recorded).isNotNull();
        assertThat(recorded.getHeader(WebhookHeaderConstants.WEBHOOK_ID)).isEqualTo("evt-raw-7788");
        assertThat(recorded.getHeader(WebhookHeaderConstants.WEBHOOK_DELIVERY_ID)).isEqualTo(result.getDeliveryId());

        byte[] sentBytes = recorded.getBody().readByteArray();
        assertThat(sentBytes).isEqualTo(exactRawJson.getBytes(StandardCharsets.UTF_8));

        WebhookVerifyResult byOld = template.verify(
                sentBytes,
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_ID),
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_TIMESTAMP),
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_SIGNATURE),
                "whsec_old_secret"
        );
        assertThat(byOld.valid()).isTrue();
        assertThat(byOld.matchedVersion()).isEqualTo("v0");

        WebhookVerifyResult byNew = template.verify(
                sentBytes,
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_ID),
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_TIMESTAMP),
                recorded.getHeader(WebhookHeaderConstants.WEBHOOK_SIGNATURE),
                "whsec_new_secret"
        );
        assertThat(byNew.valid()).isTrue();
        assertThat(byNew.matchedVersion()).isEqualTo("v1");
    }

    @Test
    @DisplayName("禁 3xx 自动重定向：拦截 301/302/307/308，仅发 1 次请求并判定不可重试 REDIRECT_BLOCKED")
    void shouldNeverFollow3xxRedirectsAndClassifyAsDeadLettered() {
        WebhookEndpoint endpoint = WebhookEndpoint.of(callbackUrl, "whsec_redirect_test");
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("ping", "ok");

        for (int statusCode : new int[]{301, 302, 307, 308}) {
            int beforeCount = server.getRequestCount();
            server.enqueue(new MockResponse()
                    .setResponseCode(statusCode)
                    .setHeader("Location", "http://169.254.169.254/latest/meta-data/")
                    .setBody("redirect-" + statusCode));

            WebhookDeliveryResult result = template.deliver(endpoint, envelope);
            assertThat(server.getRequestCount() - beforeCount).isEqualTo(1);
            assertThat(result.isSuccess()).isFalse();
            assertThat(result.isDeadLetter()).isTrue();
            assertThat(result.isRetryable()).isFalse();
            assertThat(result.getHttpStatus()).isEqualTo(statusCode);
            assertThat(result.getFailureCategory()).isEqualTo(WebhookFailureCategory.REDIRECT_BLOCKED);

            server.enqueue(new MockResponse()
                    .setResponseCode(statusCode)
                    .setHeader("Location", "http://127.0.0.1/internal"));
            assertThatThrownBy(() -> template.deliverOrThrow(endpoint, envelope))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                            .isEqualTo(WebhookResultCode.REDIRECT_BLOCKED.getCode()));
        }
    }

    @Test
    @DisplayName("状态码与异常分层：4xx 不可重试、429/5xx 可重试达上限转死信、超时保留原始 cause")
    void shouldClassifyFailuresAndPreserveCauseInDeliverOrThrow() {
        WebhookEndpoint endpoint = WebhookEndpoint.of(callbackUrl, "whsec_status_test");
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("invoice.created", "ok");

        // 400 客户端错误直接进死信
        server.enqueue(new MockResponse().setResponseCode(400).setBody("bad payload"));
        WebhookDeliveryResult clientErr = template.deliver(endpoint, envelope);
        assertThat(clientErr.isDeadLetter()).isTrue();
        assertThat(clientErr.isRetryable()).isFalse();
        assertThat(clientErr.getFailureCategory()).isEqualTo(WebhookFailureCategory.CLIENT_ERROR);

        // 429 限流可重试且提取 Retry-After
        server.enqueue(new MockResponse().setResponseCode(429).setHeader("Retry-After", "45").setBody("slow down"));
        WebhookDeliveryResult rateLimited = template.deliver(endpoint, envelope);
        assertThat(rateLimited.isRetryableFailure()).isTrue();
        assertThat(rateLimited.isRetryable()).isTrue();
        assertThat(rateLimited.getFailureCategory()).isEqualTo(WebhookFailureCategory.RATE_LIMITED);
        assertThat(rateLimited.getRetryAfterHeader()).isEqualTo("45");

        // 503 在最后一次尝试达到上限转入死信
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        WebhookDeliveryResult exhausted = template.deliver(WebhookDeliveryRequest.builder()
                .endpoint(endpoint)
                .envelope(envelope)
                .attempt(8)
                .maxAttempts(8)
                .build());
        assertThat(exhausted.isDeadLetter()).isTrue();
        assertThat(exhausted.isRetryable()).isTrue();
        assertThat(exhausted.getFailureCategory()).isEqualTo(WebhookFailureCategory.SERVER_ERROR);

        // 读取超时保留 cause
        server.enqueue(new MockResponse().setBodyDelay(500, TimeUnit.MILLISECONDS).setBody("late"));
        WebhookEndpoint shortTimeoutEndpoint = WebhookEndpoint.builder()
                .url(callbackUrl)
                .secret("whsec_timeout_test")
                .readTimeout(Duration.ofMillis(100))
                .build();
        assertThatThrownBy(() -> template.deliverOrThrow(shortTimeoutEndpoint, envelope))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getCode()).isEqualTo(WebhookResultCode.DELIVERY_TIMEOUT.getCode());
                    assertThat(be.getCause()).isNotNull();
                });
    }

    @Test
    @DisplayName("自定义头防线、载荷上限与全链路凭据/URL 脱敏校验")
    void shouldRejectForbiddenHeadersOversizedPayloadAndMaskCredentials() {
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("user.updated", "ok");

        // 1. 保留头与内部头及 CRLF 注入立即拦截且不发起物理请求
        for (String forbiddenKey : new String[]{
                "X-Webhook-Id", "x-webhook-signature", "Host", "Content-Type",
                "X-Trace-Id", "x-tenant-id", "X-User-Id", "Sa-Same-Token"}) {
            WebhookEndpoint badEndpoint = WebhookEndpoint.builder()
                    .url(callbackUrl)
                    .secret("whsec_1")
                    .customHeader(forbiddenKey, "override")
                    .build();
            assertThatThrownBy(() -> template.deliver(badEndpoint, envelope))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                            .isEqualTo(WebhookResultCode.HEADER_FORBIDDEN.getCode()));
        }

        WebhookEndpoint crlfEndpoint = WebhookEndpoint.builder()
                .url(callbackUrl)
                .secret("whsec_1")
                .customHeader("X-Custom", "bad\r\nInjected: 1")
                .build();
        assertThatThrownBy(() -> template.deliver(crlfEndpoint, envelope))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.HEADER_FORBIDDEN.getCode()));
        assertThat(server.getRequestCount()).isZero();

        // 2. 出站载荷字节上限拦截
        WebhookProperties tinyProps = new WebhookProperties();
        tinyProps.getSecurity().setMaxPayloadBytes(DataSize.ofBytes(16));
        WebhookTemplate tinyTemplate = new WebhookTemplate(
                tinyProps, new WebhookJsonSerializer(), new WebhookSigner(FIXED_CLOCK), transport, FIXED_CLOCK);
        WebhookEndpoint okEndpoint = WebhookEndpoint.of(callbackUrl, "whsec_tiny");
        assertThatThrownBy(() -> tinyTemplate.deliver(okEndpoint, envelope))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.PAYLOAD_TOO_LARGE.getCode()));

        // 3. 模型 toString 强制脱敏密码、密钥、查询参数与自定义鉴权头值
        WebhookSecret secret = WebhookSecret.of("whsec_primary_raw_value", "whsec_secondary_raw_value");
        WebhookEndpoint sensitiveEndpoint = WebhookEndpoint.builder()
                .endpointId("ep-mask")
                .url("https://svc:plainpass@example.com/hook?token=urlsecret999")
                .secret(secret)
                .customHeader("Authorization", "Bearer top_secret_bearer")
                .build();
        WebhookDeliveryRequest req = WebhookDeliveryRequest.ofRaw(
                sensitiveEndpoint, "evt-m-1", "test.mask", "{\"raw\":\"secret\"}");

        String allStrings = secret + " " + sensitiveEndpoint + " " + req;
        assertThat(allStrings)
                .doesNotContain("whsec_primary_raw_value")
                .doesNotContain("whsec_secondary_raw_value")
                .doesNotContain("plainpass")
                .doesNotContain("urlsecret999")
                .doesNotContain("top_secret_bearer")
                .contains("***@example.com/hook?***");
    }
}
