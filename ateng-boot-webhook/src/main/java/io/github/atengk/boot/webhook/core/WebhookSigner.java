package io.github.atengk.boot.webhook.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.HmacUtil;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.enums.WebhookVerifyFailureReason;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.model.WebhookSecret;
import io.github.atengk.boot.webhook.model.WebhookSignatureHeaders;
import io.github.atengk.boot.webhook.model.WebhookVerifyResult;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Webhook 双密钥轮换 HMAC-SHA256 线缆签名与无状态恒定时间验签引擎
 * <p>
 * 待签原文规范固定为 {@code <timestamp>.<webhookId>.<rawBody>}（时间戳取 Unix 秒）；
 * 签名头输出格式为 {@code t=<ts>,v1=<primaryHex>[,v0=<secondaryHex>]}；
 * 验签时执行时间戳一致性核验、防重放/未来时钟偏移检查以及针对多候选密钥的全量无早退常量时间扫描。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class WebhookSigner {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int GENERATED_SECRET_BYTES = 32;

    private final Clock clock;

    /**
     * 使用系统 UTC 时钟构造签名器
     */
    public WebhookSigner() {
        this(Clock.systemUTC());
    }

    /**
     * 使用指定时钟构造签名器（便于单元测试零睡眠确定性校验防重放窗口）
     *
     * @param clock 时钟源（为空时回退 {@link Clock#systemUTC()}）
     */
    public WebhookSigner(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * 生成 256-bit 密码学高熵 Webhook 签名密钥（格式：{@code whsec_<base64Url>}）
     *
     * @return 高熵随机密钥字符串
     */
    public String generateSecret() {
        byte[] randomBytes = new byte[GENERATED_SECRET_BYTES];
        try {
            SECURE_RANDOM.nextBytes(randomBytes);
            return WebhookHeaderConstants.SECRET_PREFIX + CryptoUtil.encodeBase64Url(randomBytes);
        } finally {
            Arrays.fill(randomBytes, (byte) 0);
        }
    }

    /**
     * 基于精确 UTF-8 原始字节载荷生成 Webhook 线缆签名头集合
     *
     * @param webhookId     事件幂等标识（写入 {@code X-Webhook-Id}）
     * @param deliveryId    单次投递追踪标识（写入 {@code X-Webhook-Delivery-Id}）
     * @param rawBody       固化后的原始请求体字节数组
     * @param secret        单密钥或轮换双密钥凭据
     * @param requireSecret 是否强制要求配置非空主签名密钥
     * @return {@link WebhookSignatureHeaders} 实例
     */
    public WebhookSignatureHeaders sign(String webhookId,
                                        String deliveryId,
                                        byte[] rawBody,
                                        WebhookSecret secret,
                                        boolean requireSecret) {
        if (webhookId == null || webhookId.isBlank()) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "webhookId 不能为空");
        }
        if (deliveryId == null || deliveryId.isBlank()) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "deliveryId 不能为空");
        }
        if (rawBody == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "待签名请求体字节 rawBody 不能为 null");
        }

        String normalizedWebhookId = webhookId.trim();
        String normalizedDeliveryId = deliveryId.trim();
        WebhookSecret effectiveSecret = secret != null ? secret : WebhookSecret.empty();
        long timestamp = clock.instant().getEpochSecond();

        if (!effectiveSecret.hasPrimary()) {
            if (requireSecret) {
                throw new BusinessException(WebhookResultCode.SECRET_INVALID, "Webhook 签名主密钥不能为空");
            }
            return new WebhookSignatureHeaders(normalizedWebhookId, normalizedDeliveryId, timestamp, null);
        }

        byte[] canonicalBytes = buildCanonicalPayload(timestamp, normalizedWebhookId, rawBody);
        String primaryHex = computeHmacHex(canonicalBytes, effectiveSecret.getPrimarySecret());
        StringBuilder headerBuilder = new StringBuilder(160);
        headerBuilder.append(WebhookHeaderConstants.SIGNATURE_TIMESTAMP_KEY).append('=').append(timestamp)
                .append(',').append(WebhookHeaderConstants.SIGNATURE_VERSION_PRIMARY).append('=').append(primaryHex);

        if (effectiveSecret.hasSecondary()) {
            String secondaryHex = computeHmacHex(canonicalBytes, effectiveSecret.getSecondarySecret());
            headerBuilder.append(',').append(WebhookHeaderConstants.SIGNATURE_VERSION_SECONDARY).append('=').append(secondaryHex);
        }

        return new WebhookSignatureHeaders(normalizedWebhookId, normalizedDeliveryId, timestamp, headerBuilder.toString());
    }

    /**
     * 对称无状态验证入站 Webhook 请求头与载荷签名（非异常探针模式）
     *
     * @param rawBody          原始请求体字节数组（不可为 null）
     * @param webhookId        请求头 {@code X-Webhook-Id}
     * @param timestampHeader  请求头 {@code X-Webhook-Timestamp}
     * @param signatureHeader  请求头 {@code X-Webhook-Signature}
     * @param candidateSecrets 候选密钥集合（支持轮换期配置多个有效密钥）
     * @param tolerance        时间戳允许的防重放及未来时钟偏移容差（{@code Duration.ZERO} 表示关闭时间窗检查）
     * @return 结构化不可变验签结果 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verify(byte[] rawBody,
                                      String webhookId,
                                      String timestampHeader,
                                      String signatureHeader,
                                      Collection<String> candidateSecrets,
                                      Duration tolerance) {
        if (rawBody == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "待验签请求体字节 rawBody 不能为 null");
        }
        if (tolerance == null || tolerance.isNegative()) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "防重放容差 tolerance 不能为空且不能为负数");
        }
        List<String> validSecrets = extractNonBlankSecrets(candidateSecrets);
        if (validSecrets.isEmpty()) {
            throw new BusinessException(WebhookResultCode.SECRET_INVALID, "候选验签密钥列表不能为空");
        }

        if (isBlank(webhookId) || isBlank(timestampHeader) || isBlank(signatureHeader)) {
            return WebhookVerifyResult.failure(WebhookVerifyFailureReason.MISSING_HEADER);
        }

        Long headerTimestamp = parseUnixSeconds(timestampHeader.trim());
        if (headerTimestamp == null) {
            return WebhookVerifyResult.failure(WebhookVerifyFailureReason.INVALID_HEADER_FORMAT);
        }

        ParsedSignatureHeader parsedHeader = parseSignatureHeader(signatureHeader.trim());
        if (parsedHeader == null) {
            return WebhookVerifyResult.failure(WebhookVerifyFailureReason.INVALID_HEADER_FORMAT);
        }

        if (!Objects.equals(headerTimestamp, parsedHeader.timestamp)) {
            return WebhookVerifyResult.failure(WebhookVerifyFailureReason.TIMESTAMP_MISMATCH, parsedHeader.timestamp);
        }

        if (!tolerance.isZero()) {
            long nowSeconds = clock.instant().getEpochSecond();
            long deltaSeconds = Math.abs(nowSeconds - parsedHeader.timestamp);
            if (deltaSeconds > tolerance.getSeconds()) {
                return WebhookVerifyResult.failure(WebhookVerifyFailureReason.TIMESTAMP_EXPIRED, parsedHeader.timestamp);
            }
        }

        byte[] canonicalBytes = buildCanonicalPayload(parsedHeader.timestamp, webhookId.trim(), rawBody);
        boolean v1Matched = false;
        boolean v0Matched = false;

        // 全量无早退扫描全部候选密钥与 v1/v0 签名项，消除耗时差异侧信道
        for (String candidateSecret : validSecrets) {
            String expectedHex = computeHmacHex(canonicalBytes, candidateSecret);
            if (parsedHeader.v1 != null) {
                v1Matched |= HmacUtil.verifyHex(expectedHex, parsedHeader.v1);
            }
            if (parsedHeader.v0 != null) {
                v0Matched |= HmacUtil.verifyHex(expectedHex, parsedHeader.v0);
            }
        }

        if (v1Matched) {
            return WebhookVerifyResult.success(parsedHeader.timestamp, WebhookHeaderConstants.SIGNATURE_VERSION_PRIMARY);
        }
        if (v0Matched) {
            return WebhookVerifyResult.success(parsedHeader.timestamp, WebhookHeaderConstants.SIGNATURE_VERSION_SECONDARY);
        }
        return WebhookVerifyResult.failure(WebhookVerifyFailureReason.SIGNATURE_MISMATCH, parsedHeader.timestamp);
    }

    /**
     * 对称无状态验证入站 Webhook 请求并在校验未通过时立即抛出语义化业务异常
     *
     * @param rawBody          原始请求体字节数组
     * @param webhookId        请求头 {@code X-Webhook-Id}
     * @param timestampHeader  请求头 {@code X-Webhook-Timestamp}
     * @param signatureHeader  请求头 {@code X-Webhook-Signature}
     * @param candidateSecrets 候选密钥集合
     * @param tolerance        时间戳允许容差
     * @return 校验通过后的 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verifyOrThrow(byte[] rawBody,
                                             String webhookId,
                                             String timestampHeader,
                                             String signatureHeader,
                                             Collection<String> candidateSecrets,
                                             Duration tolerance) {
        WebhookVerifyResult result = verify(rawBody, webhookId, timestampHeader, signatureHeader, candidateSecrets, tolerance);
        if (result.valid()) {
            return result;
        }
        WebhookResultCode errorCode = mapVerifyFailureCode(result.failureReason());
        throw new BusinessException(errorCode, "Webhook 验签未通过: " + result.failureReason().getLabel());
    }

    private static WebhookResultCode mapVerifyFailureCode(WebhookVerifyFailureReason reason) {
        if (reason == null) {
            return WebhookResultCode.SIGNATURE_INVALID;
        }
        return switch (reason) {
            case MISSING_HEADER, INVALID_HEADER_FORMAT -> WebhookResultCode.SIGNATURE_HEADER_INVALID;
            case TIMESTAMP_MISMATCH -> WebhookResultCode.TIMESTAMP_MISMATCH;
            case TIMESTAMP_EXPIRED -> WebhookResultCode.TIMESTAMP_EXPIRED;
            case SIGNATURE_MISMATCH, NONE -> WebhookResultCode.SIGNATURE_INVALID;
        };
    }

    private static byte[] buildCanonicalPayload(long timestamp, String webhookId, byte[] rawBody) {
        byte[] prefix = (timestamp + "." + webhookId + ".").getBytes(StandardCharsets.UTF_8);
        byte[] canonical = new byte[prefix.length + rawBody.length];
        System.arraycopy(prefix, 0, canonical, 0, prefix.length);
        System.arraycopy(rawBody, 0, canonical, prefix.length, rawBody.length);
        return canonical;
    }

    private static String computeHmacHex(byte[] canonicalBytes, String secret) {
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        try {
            return HmacUtil.hmacSha256Hex(canonicalBytes, keyBytes);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    private static List<String> extractNonBlankSecrets(Collection<String> candidateSecrets) {
        if (candidateSecrets == null || candidateSecrets.isEmpty()) {
            return List.of();
        }
        List<String> valid = new ArrayList<>(candidateSecrets.size());
        for (String candidate : candidateSecrets) {
            if (candidate != null && !candidate.isBlank()) {
                valid.add(candidate);
            }
        }
        return valid;
    }

    private static Long parseUnixSeconds(String text) {
        if (text.isEmpty()) {
            return null;
        }
        try {
            long value = Long.parseLong(text);
            return value >= 0 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static ParsedSignatureHeader parseSignatureHeader(String header) {
        String[] parts = header.split(",", -1);
        Long ts = null;
        String v1 = null;
        String v0 = null;

        for (String rawPart : parts) {
            String part = rawPart.trim();
            int eqIdx = part.indexOf('=');
            if (eqIdx <= 0 || eqIdx == part.length() - 1) {
                return null;
            }
            String key = part.substring(0, eqIdx).trim();
            String value = part.substring(eqIdx + 1).trim();
            if (key.isEmpty() || value.isEmpty()) {
                return null;
            }
            switch (key) {
                case WebhookHeaderConstants.SIGNATURE_TIMESTAMP_KEY -> {
                    if (ts != null) {
                        return null;
                    }
                    ts = parseUnixSeconds(value);
                    if (ts == null) {
                        return null;
                    }
                }
                case WebhookHeaderConstants.SIGNATURE_VERSION_PRIMARY -> {
                    if (v1 != null) {
                        return null;
                    }
                    v1 = value;
                }
                case WebhookHeaderConstants.SIGNATURE_VERSION_SECONDARY -> {
                    if (v0 != null) {
                        return null;
                    }
                    v0 = value;
                }
                default -> {
                    return null;
                }
            }
        }

        if (ts == null || (v1 == null && v0 == null)) {
            return null;
        }
        return new ParsedSignatureHeader(ts, v1, v0);
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private record ParsedSignatureHeader(long timestamp, String v1, String v0) {
    }
}
