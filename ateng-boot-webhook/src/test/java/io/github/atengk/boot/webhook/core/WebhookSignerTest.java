package io.github.atengk.boot.webhook.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.enums.WebhookVerifyFailureReason;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.model.WebhookSecret;
import io.github.atengk.boot.webhook.model.WebhookSignatureHeaders;
import io.github.atengk.boot.webhook.model.WebhookVerifyResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WebhookSigner} 双密钥线缆签名与无状态恒定时间验签单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class WebhookSignerTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-09T08:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC);

    private final WebhookSigner signer = new WebhookSigner(FIXED_CLOCK);

    @Test
    @DisplayName("生成高熵密钥：携带 whsec_ 前缀且每次生成互不相同")
    void shouldGenerateHighEntropyWhsecSecret() {
        String s1 = signer.generateSecret();
        String s2 = signer.generateSecret();

        assertThat(s1).startsWith(WebhookHeaderConstants.SECRET_PREFIX);
        assertThat(s1.length()).isGreaterThan(40);
        assertThat(s2).startsWith(WebhookHeaderConstants.SECRET_PREFIX);
        assertThat(s1).isNotEqualTo(s2);
    }

    @Test
    @DisplayName("单密钥与双密钥轮换签名头格式正确且兼容可选无签名模式")
    void shouldSignSingleAndDualSecretsAndRespectRequireSecret() {
        byte[] body = "{\"event\":\"order.paid\"}".getBytes(StandardCharsets.UTF_8);

        WebhookSignatureHeaders single = signer.sign(
                "evt-001", "del-001", body, WebhookSecret.of("primary-key"), true);
        assertThat(single.timestamp()).isEqualTo(FIXED_INSTANT.getEpochSecond());
        assertThat(single.signatureHeader()).matches("^t=" + FIXED_INSTANT.getEpochSecond() + ",v1=[0-9a-f]{64}$");
        assertThat(single.toHeaderMap()).containsKeys(
                WebhookHeaderConstants.WEBHOOK_ID,
                WebhookHeaderConstants.WEBHOOK_DELIVERY_ID,
                WebhookHeaderConstants.WEBHOOK_TIMESTAMP,
                WebhookHeaderConstants.WEBHOOK_SIGNATURE
        );

        WebhookSignatureHeaders dual = signer.sign(
                "evt-001", "del-002", body, WebhookSecret.of("new-key", "old-key"), true);
        assertThat(dual.signatureHeader()).matches(
                "^t=" + FIXED_INSTANT.getEpochSecond() + ",v1=[0-9a-f]{64},v0=[0-9a-f]{64}$");

        assertThatThrownBy(() -> signer.sign("evt-001", "del-003", body, WebhookSecret.empty(), true))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.SECRET_INVALID.getCode()));

        WebhookSignatureHeaders unsigned = signer.sign(
                "evt-001", "del-004", body, WebhookSecret.empty(), false);
        assertThat(unsigned.signatureHeader()).isNull();
        assertThat(unsigned.toHeaderMap()).doesNotContainKey(WebhookHeaderConstants.WEBHOOK_SIGNATURE);
    }

    @Test
    @DisplayName("双密钥轮换对称验签：支持新旧密钥平滑校验与优先级命中 v1")
    void shouldVerifyPrimaryAndSecondarySecretsInRotation() {
        byte[] body = "{\"amount\":9900}".getBytes(StandardCharsets.UTF_8);
        String webhookId = "evt-rot-1";
        WebhookSignatureHeaders headers = signer.sign(
                webhookId, "del-rot-1", body, WebhookSecret.of("new-secret", "old-secret"), true);
        String tsStr = String.valueOf(headers.timestamp());

        WebhookVerifyResult newOnly = signer.verify(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("new-secret"), Duration.ofMinutes(5));
        assertThat(newOnly.valid()).isTrue();
        assertThat(newOnly.failureReason()).isEqualTo(WebhookVerifyFailureReason.NONE);
        assertThat(newOnly.matchedVersion()).isEqualTo("v1");
        assertThat(newOnly.timestamp()).isEqualTo(headers.timestamp());

        WebhookVerifyResult oldOnly = signer.verify(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("old-secret"), Duration.ofMinutes(5));
        assertThat(oldOnly.valid()).isTrue();
        assertThat(oldOnly.matchedVersion()).isEqualTo("v0");

        WebhookVerifyResult bothPreferV1 = signer.verify(
                body, webhookId, tsStr, headers.signatureHeader(),
                List.of("old-secret", "new-secret"), Duration.ofMinutes(5));
        assertThat(bothPreferV1.valid()).isTrue();
        assertThat(bothPreferV1.matchedVersion()).isEqualTo("v1");
    }

    @Test
    @DisplayName("对抗性验签：防错密钥、防篡改 ID/载荷、防时间戳不一致与防重放/未来偏移")
    void shouldRejectTamperedOrExpiredWebhookRequests() {
        byte[] body = "{\"orderNo\":\"A1001\"}".getBytes(StandardCharsets.UTF_8);
        String webhookId = "evt-sec-1";
        WebhookSignatureHeaders headers = signer.sign(
                webhookId, "del-sec-1", body, WebhookSecret.of("secret-1"), true);
        String tsStr = String.valueOf(headers.timestamp());
        Duration tolerance = Duration.ofMinutes(5);

        // 1. 错误密钥
        WebhookVerifyResult wrongKey = signer.verify(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("wrong-secret"), tolerance);
        assertThat(wrongKey.valid()).isFalse();
        assertThat(wrongKey.failureReason()).isEqualTo(WebhookVerifyFailureReason.SIGNATURE_MISMATCH);
        assertThatThrownBy(() -> signer.verifyOrThrow(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("wrong-secret"), tolerance))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.SIGNATURE_INVALID.getCode()));

        // 2. 篡改 X-Webhook-Id 或载荷体
        WebhookVerifyResult tamperedId = signer.verify(
                body, "evt-evil", tsStr, headers.signatureHeader(), List.of("secret-1"), tolerance);
        assertThat(tamperedId.valid()).isFalse();
        assertThat(tamperedId.failureReason()).isEqualTo(WebhookVerifyFailureReason.SIGNATURE_MISMATCH);

        WebhookVerifyResult tamperedBody = signer.verify(
                "{\"orderNo\":\"A1002\"}".getBytes(StandardCharsets.UTF_8),
                webhookId, tsStr, headers.signatureHeader(), List.of("secret-1"), tolerance);
        assertThat(tamperedBody.valid()).isFalse();
        assertThat(tamperedBody.failureReason()).isEqualTo(WebhookVerifyFailureReason.SIGNATURE_MISMATCH);

        // 3. X-Webhook-Timestamp 与签名内 t=<ts> 不一致
        String mismatchTs = String.valueOf(headers.timestamp() + 1);
        WebhookVerifyResult tsMismatch = signer.verify(
                body, webhookId, mismatchTs, headers.signatureHeader(), List.of("secret-1"), tolerance);
        assertThat(tsMismatch.valid()).isFalse();
        assertThat(tsMismatch.failureReason()).isEqualTo(WebhookVerifyFailureReason.TIMESTAMP_MISMATCH);
        assertThatThrownBy(() -> signer.verifyOrThrow(
                body, webhookId, mismatchTs, headers.signatureHeader(), List.of("secret-1"), tolerance))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.TIMESTAMP_MISMATCH.getCode()));

        // 4. 过去过期与未来超前偏移（±5m 边界）
        WebhookSigner laterSigner = new WebhookSigner(Clock.fixed(FIXED_INSTANT.plusSeconds(301), ZoneOffset.UTC));
        WebhookVerifyResult expired = laterSigner.verify(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("secret-1"), tolerance);
        assertThat(expired.valid()).isFalse();
        assertThat(expired.failureReason()).isEqualTo(WebhookVerifyFailureReason.TIMESTAMP_EXPIRED);

        WebhookSigner earlierSigner = new WebhookSigner(Clock.fixed(FIXED_INSTANT.minusSeconds(301), ZoneOffset.UTC));
        WebhookVerifyResult futureSkew = earlierSigner.verify(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("secret-1"), tolerance);
        assertThat(futureSkew.valid()).isFalse();
        assertThat(futureSkew.failureReason()).isEqualTo(WebhookVerifyFailureReason.TIMESTAMP_EXPIRED);
        assertThatThrownBy(() -> earlierSigner.verifyOrThrow(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("secret-1"), tolerance))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.TIMESTAMP_EXPIRED.getCode()));

        // 5. Duration.ZERO 关闭时间窗检查
        WebhookVerifyResult disabledWindow = laterSigner.verify(
                body, webhookId, tsStr, headers.signatureHeader(), List.of("secret-1"), Duration.ZERO);
        assertThat(disabledWindow.valid()).isTrue();
    }

    @Test
    @DisplayName("畸形与缺失签名头拦截：返回规范原因并 Fail-Fast 校验非法入参")
    void shouldHandleMissingAndMalformedHeadersAndInvalidArguments() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        assertThat(signer.verify(body, null, "1", "t=1,v1=abc", List.of("s"), Duration.ofMinutes(5))
                .failureReason()).isEqualTo(WebhookVerifyFailureReason.MISSING_HEADER);
        assertThat(signer.verify(body, "id", "1", " ", List.of("s"), Duration.ofMinutes(5))
                .failureReason()).isEqualTo(WebhookVerifyFailureReason.MISSING_HEADER);

        assertThat(signer.verify(body, "id", "not-a-num", "t=1,v1=abc", List.of("s"), Duration.ofMinutes(5))
                .failureReason()).isEqualTo(WebhookVerifyFailureReason.INVALID_HEADER_FORMAT);
        assertThat(signer.verify(body, "id", "1", "t=1,t=1,v1=abc", List.of("s"), Duration.ofMinutes(5))
                .failureReason()).isEqualTo(WebhookVerifyFailureReason.INVALID_HEADER_FORMAT);
        assertThat(signer.verify(body, "id", "1", "v1=abc", List.of("s"), Duration.ofMinutes(5))
                .failureReason()).isEqualTo(WebhookVerifyFailureReason.INVALID_HEADER_FORMAT);
        assertThat(signer.verify(body, "id", "1", "t=1,foo=bar", List.of("s"), Duration.ofMinutes(5))
                .failureReason()).isEqualTo(WebhookVerifyFailureReason.INVALID_HEADER_FORMAT);

        assertThatThrownBy(() -> signer.verify(null, "id", "1", "t=1,v1=a", List.of("s"), Duration.ofMinutes(5)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.INVALID_PARAMETER.getCode()));
        assertThatThrownBy(() -> signer.verify(body, "id", "1", "t=1,v1=a", List.of(), Duration.ofMinutes(5)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.SECRET_INVALID.getCode()));
    }
}
