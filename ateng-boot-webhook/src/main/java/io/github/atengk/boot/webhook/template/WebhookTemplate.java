package io.github.atengk.boot.webhook.template;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.webhook.core.WebhookHeaderValidator;
import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.core.WebhookUrlMasker;
import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.exception.WebhookBlockedHostException;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.model.WebhookDeliveryRequest;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.github.atengk.boot.webhook.model.WebhookEndpoint;
import io.github.atengk.boot.webhook.model.WebhookEventEnvelope;
import io.github.atengk.boot.webhook.model.WebhookSecret;
import io.github.atengk.boot.webhook.model.WebhookSignatureHeaders;
import io.github.atengk.boot.webhook.model.WebhookVerifyResult;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.security.WebhookSafeApacheDnsResolver;
import io.github.atengk.boot.webhook.security.WebhookSecurityPolicy;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Webhook 安全出站基础设施对外唯一无状态主操作门面
 * <p>
 * 对称提供标准化事件投递（{@link #deliver} / {@link #deliverOrThrow}）、订阅端点前置校验（{@link #validateEndpoint}）、
 * 高熵密钥生成（{@link #generateSecret}）、双密钥线缆签名（{@link #sign}）及无状态对称验签（{@link #verify} / {@link #verifyOrThrow}）。
 * 编程/入参错误在前置阶段立即 Fail-Fast 抛出 {@link BusinessException}；外部投递期异常（含运行期 SSRF 拦截）由 {@link #deliver} 收敛返回结构化回执，
 * 并严格保证物理请求体字节与签名计算的精确一致、连接期 IP Pinning 与零内部上下文请求头外泄。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class WebhookTemplate {

    private static final int DEFAULT_MAX_ATTEMPTS = 8;

    private final WebhookProperties properties;
    private final WebhookJsonSerializer jsonSerializer;
    private final WebhookSigner signer;
    private final WebhookHttpTransport transport;
    private final WebhookSecurityPolicy securityPolicy;
    private final WebhookSafeApacheDnsResolver safeDnsResolver;
    private final Clock clock;

    /**
     * 构建 WebhookTemplate 主门面实例
     *
     * @param properties     强类型配置属性
     * @param jsonSerializer 确定性 JSON 字节序列化器
     * @param signer         HMAC-SHA256 双密钥签名验签引擎
     * @param transport      物理隔离 HttpClient 5 传输内核
     */
    public WebhookTemplate(WebhookProperties properties,
                           WebhookJsonSerializer jsonSerializer,
                           WebhookSigner signer,
                           WebhookHttpTransport transport) {
        this(properties, jsonSerializer, signer, transport, Clock.systemUTC());
    }

    /**
     * 构建带显式时钟源的 WebhookTemplate 主门面实例
     *
     * @param properties     强类型配置属性
     * @param jsonSerializer 确定性 JSON 字节序列化器
     * @param signer         HMAC-SHA256 双密钥签名验签引擎
     * @param transport      物理隔离 HttpClient 5 传输内核
     * @param clock          时钟源（为空时回退 {@link Clock#systemUTC()}）
     */
    public WebhookTemplate(WebhookProperties properties,
                           WebhookJsonSerializer jsonSerializer,
                           WebhookSigner signer,
                           WebhookHttpTransport transport,
                           Clock clock) {
        this(properties, jsonSerializer, signer, transport, null, null, clock);
    }

    /**
     * 构建全量注入安全策略与原子 DNS 解析器的 WebhookTemplate 主门面实例
     *
     * @param properties      强类型配置属性
     * @param jsonSerializer  确定性 JSON 字节序列化器
     * @param signer          HMAC-SHA256 双密钥签名验签引擎
     * @param transport       物理隔离 HttpClient 5 传输内核
     * @param securityPolicy  SSRF 安全策略引擎（为空时按配置构建默认实例）
     * @param safeDnsResolver 安全 Apache DNS 解析器（为空时按默认策略构建）
     * @param clock           时钟源（为空时回退 {@link Clock#systemUTC()}）
     */
    public WebhookTemplate(WebhookProperties properties,
                           WebhookJsonSerializer jsonSerializer,
                           WebhookSigner signer,
                           WebhookHttpTransport transport,
                           WebhookSecurityPolicy securityPolicy,
                           WebhookSafeApacheDnsResolver safeDnsResolver,
                           Clock clock) {
        if (properties == null) {
            throw new BusinessException(WebhookResultCode.CONFIG_INVALID, "WebhookProperties 不能为空");
        }
        properties.validate();
        this.properties = properties;
        this.jsonSerializer = jsonSerializer != null ? jsonSerializer : new WebhookJsonSerializer();
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.signer = signer != null ? signer : new WebhookSigner(this.clock);
        this.securityPolicy = securityPolicy != null ? securityPolicy : new WebhookSecurityPolicy(properties);
        this.safeDnsResolver = safeDnsResolver != null
                ? safeDnsResolver
                : new WebhookSafeApacheDnsResolver(
                WebhookDnsResolver.systemDefault(),
                WebhookHostAddressValidator.publicOnly(),
                this.securityPolicy);
        this.transport = transport != null
                ? transport
                : new WebhookHttpTransport(properties, this.safeDnsResolver, null);
    }

    /**
     * 在保存或更新订阅端点前执行全量合规与 SSRF 安全预检（默认开启实时 DNS 安全核验）
     *
     * @param endpoint 待保存的订阅端点配置
     */
    public void validateEndpoint(WebhookEndpoint endpoint) {
        validateEndpoint(endpoint, true);
    }

    /**
     * 在保存或更新订阅端点前执行合规与 SSRF 安全预检
     *
     * @param endpoint   待保存的订阅端点配置
     * @param resolveDns 是否立即执行一次原子 DNS 解析并校验全部解析 IP 是否合法
     */
    public void validateEndpoint(WebhookEndpoint endpoint, boolean resolveDns) {
        if (endpoint == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "WebhookEndpoint 不能为空");
        }
        URI targetUri = parseAndValidateBasicUri(endpoint.getUrl());
        if (properties.getSecurity().isRequireSecret()
                && (endpoint.getSecret() == null || !endpoint.getSecret().hasPrimary())) {
            throw new BusinessException(WebhookResultCode.SECRET_INVALID, "Webhook 签名主密钥不能为空");
        }
        WebhookHeaderValidator.mergeAndValidate(endpoint.getCustomHeaders(), null);

        WebhookSecurityPolicy.SecurityCheckResult securityCheck = securityPolicy.checkTargetUri(targetUri);
        if (!securityCheck.allowed()) {
            throw new BusinessException(WebhookResultCode.SSRF_BLOCKED, securityCheck.blockReason());
        }

        if (resolveDns && !securityPolicy.routesThroughProxy(securityCheck.normalizedHost())) {
            try {
                safeDnsResolver.resolve(securityCheck.normalizedHost());
            } catch (WebhookBlockedHostException ex) {
                throw new BusinessException(WebhookResultCode.SSRF_BLOCKED, ex.getMessage(), ex);
            } catch (UnknownHostException ex) {
                throw new BusinessException(WebhookResultCode.DELIVERY_NETWORK_ERROR,
                        "Webhook 目标端点域名解析失败: " + ex.getMessage(), ex);
            } finally {
                safeDnsResolver.clearLastResolvedIp();
            }
        }
    }

    /**
     * 生成 256-bit 密码学高熵随机签名密钥（{@code whsec_} 前缀）
     *
     * @return 高熵密钥字符串
     */
    public String generateSecret() {
        return signer.generateSecret();
    }

    /**
     * 基于精确字节载荷生成标准化 Webhook 线缆签名头集合
     *
     * @param webhookId  事件级幂等标识
     * @param deliveryId 单次尝试追踪标识
     * @param rawBody    精确 UTF-8 请求体字节
     * @param secret     单密钥或双密钥凭据
     * @return 签名头集合 {@link WebhookSignatureHeaders}
     */
    public WebhookSignatureHeaders sign(String webhookId, String deliveryId, byte[] rawBody, WebhookSecret secret) {
        return signer.sign(webhookId, deliveryId, rawBody, secret, properties.getSecurity().isRequireSecret());
    }

    /**
     * 基于 UTF-8 原始 JSON 文本生成标准化 Webhook 线缆签名头集合
     *
     * @param webhookId  事件级幂等标识
     * @param deliveryId 单次尝试追踪标识
     * @param rawBody    原始 JSON 字符串
     * @param secret     单密钥或双密钥凭据
     * @return 签名头集合 {@link WebhookSignatureHeaders}
     */
    public WebhookSignatureHeaders sign(String webhookId, String deliveryId, String rawBody, WebhookSecret secret) {
        if (rawBody == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "待签名请求体文本 rawBody 不能为 null");
        }
        return sign(webhookId, deliveryId, rawBody.getBytes(StandardCharsets.UTF_8), secret);
    }

    /**
     * 使用默认防重放窗口无状态验签字节数组载荷
     *
     * @param rawBody          原始请求体字节数组
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥数组（支持轮换期多个密钥）
     * @return 结构化验签结果 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verify(byte[] rawBody,
                                      String webhookId,
                                      String timestampHeader,
                                      String signatureHeader,
                                      String... candidateSecrets) {
        return verify(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets != null ? Arrays.asList(candidateSecrets) : null);
    }

    /**
     * 使用默认防重放窗口无状态验签字节数组载荷
     *
     * @param rawBody          原始请求体字节数组
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @return 结构化验签结果 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verify(byte[] rawBody,
                                      String webhookId,
                                      String timestampHeader,
                                      String signatureHeader,
                                      Collection<String> candidateSecrets) {
        return verify(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets, properties.getSecurity().getSignatureTolerance());
    }

    /**
     * 使用指定防重放窗口无状态验签字节数组载荷
     *
     * @param rawBody          原始请求体字节数组
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @param tolerance        防重放时间容差
     * @return 结构化验签结果 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verify(byte[] rawBody,
                                      String webhookId,
                                      String timestampHeader,
                                      String signatureHeader,
                                      Collection<String> candidateSecrets,
                                      Duration tolerance) {
        return signer.verify(rawBody, webhookId, timestampHeader, signatureHeader, candidateSecrets, tolerance);
    }

    /**
     * 使用默认防重放窗口无状态验签 UTF-8 字符串载荷
     *
     * @param rawBody          原始请求体字符串
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥数组
     * @return 结构化验签结果 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verify(String rawBody,
                                      String webhookId,
                                      String timestampHeader,
                                      String signatureHeader,
                                      String... candidateSecrets) {
        return verify(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets != null ? Arrays.asList(candidateSecrets) : null);
    }

    /**
     * 使用默认防重放窗口无状态验签 UTF-8 字符串载荷
     *
     * @param rawBody          原始请求体字符串
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @return 结构化验签结果 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verify(String rawBody,
                                      String webhookId,
                                      String timestampHeader,
                                      String signatureHeader,
                                      Collection<String> candidateSecrets) {
        return verify(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets, properties.getSecurity().getSignatureTolerance());
    }

    /**
     * 使用指定防重放窗口无状态验签 UTF-8 字符串载荷
     *
     * @param rawBody          原始请求体字符串
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @param tolerance        防重放时间容差
     * @return 结构化验签结果 {@link WebhookVerifyResult}
     */
    public WebhookVerifyResult verify(String rawBody,
                                      String webhookId,
                                      String timestampHeader,
                                      String signatureHeader,
                                      Collection<String> candidateSecrets,
                                      Duration tolerance) {
        if (rawBody == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "待验签请求体文本 rawBody 不能为 null");
        }
        return signer.verify(rawBody.getBytes(StandardCharsets.UTF_8),
                webhookId, timestampHeader, signatureHeader, candidateSecrets, tolerance);
    }

    /**
     * 使用默认防重放窗口验签字节数组载荷并在失败时抛出业务异常
     *
     * @param rawBody          原始请求体字节数组
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥数组
     * @return 校验通过结果
     */
    public WebhookVerifyResult verifyOrThrow(byte[] rawBody,
                                             String webhookId,
                                             String timestampHeader,
                                             String signatureHeader,
                                             String... candidateSecrets) {
        return verifyOrThrow(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets != null ? Arrays.asList(candidateSecrets) : null);
    }

    /**
     * 使用默认防重放窗口验签字节数组载荷并在失败时抛出业务异常
     *
     * @param rawBody          原始请求体字节数组
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @return 校验通过结果
     */
    public WebhookVerifyResult verifyOrThrow(byte[] rawBody,
                                             String webhookId,
                                             String timestampHeader,
                                             String signatureHeader,
                                             Collection<String> candidateSecrets) {
        return verifyOrThrow(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets, properties.getSecurity().getSignatureTolerance());
    }

    /**
     * 使用指定防重放窗口验签字节数组载荷并在失败时抛出业务异常
     *
     * @param rawBody          原始请求体字节数组
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @param tolerance        防重放时间容差
     * @return 校验通过结果
     */
    public WebhookVerifyResult verifyOrThrow(byte[] rawBody,
                                             String webhookId,
                                             String timestampHeader,
                                             String signatureHeader,
                                             Collection<String> candidateSecrets,
                                             Duration tolerance) {
        return signer.verifyOrThrow(rawBody, webhookId, timestampHeader, signatureHeader, candidateSecrets, tolerance);
    }

    /**
     * 使用默认防重放窗口验签 UTF-8 字符串载荷并在失败时抛出业务异常
     *
     * @param rawBody          原始请求体字符串
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥数组
     * @return 校验通过结果
     */
    public WebhookVerifyResult verifyOrThrow(String rawBody,
                                             String webhookId,
                                             String timestampHeader,
                                             String signatureHeader,
                                             String... candidateSecrets) {
        return verifyOrThrow(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets != null ? Arrays.asList(candidateSecrets) : null);
    }

    /**
     * 使用默认防重放窗口验签 UTF-8 字符串载荷并在失败时抛出业务异常
     *
     * @param rawBody          原始请求体字符串
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @return 校验通过结果
     */
    public WebhookVerifyResult verifyOrThrow(String rawBody,
                                             String webhookId,
                                             String timestampHeader,
                                             String signatureHeader,
                                             Collection<String> candidateSecrets) {
        return verifyOrThrow(rawBody, webhookId, timestampHeader, signatureHeader,
                candidateSecrets, properties.getSecurity().getSignatureTolerance());
    }

    /**
     * 使用指定防重放窗口验签 UTF-8 字符串载荷并在失败时抛出业务异常
     *
     * @param rawBody          原始请求体字符串
     * @param webhookId        {@code X-Webhook-Id} 请求头
     * @param timestampHeader  {@code X-Webhook-Timestamp} 请求头
     * @param signatureHeader  {@code X-Webhook-Signature} 请求头
     * @param candidateSecrets 候选密钥集合
     * @param tolerance        防重放时间容差
     * @return 校验通过结果
     */
    public WebhookVerifyResult verifyOrThrow(String rawBody,
                                             String webhookId,
                                             String timestampHeader,
                                             String signatureHeader,
                                             Collection<String> candidateSecrets,
                                             Duration tolerance) {
        if (rawBody == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "待验签请求体文本 rawBody 不能为 null");
        }
        return signer.verifyOrThrow(rawBody.getBytes(StandardCharsets.UTF_8),
                webhookId, timestampHeader, signatureHeader, candidateSecrets, tolerance);
    }

    /**
     * 使用标准化事件信封执行单次安全 Webhook 投递
     *
     * @param endpoint 目标订阅端点
     * @param envelope 事件信封
     * @return 结构化投递回执 {@link WebhookDeliveryResult}
     */
    public WebhookDeliveryResult deliver(WebhookEndpoint endpoint, WebhookEventEnvelope<?> envelope) {
        return deliver(WebhookDeliveryRequest.of(endpoint, envelope));
    }

    /**
     * 执行单次安全 Webhook 投递（支持强类型信封与预序列化原文重放）
     *
     * @param request 双态投递请求
     * @return 结构化投递回执 {@link WebhookDeliveryResult}
     */
    public WebhookDeliveryResult deliver(WebhookDeliveryRequest request) {
        if (request == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "WebhookDeliveryRequest 不能为空");
        }
        WebhookEndpoint endpoint = request.getEndpoint();
        URI targetUri = parseAndValidateBasicUri(endpoint.getUrl());
        Map<String, String> customHeaders = WebhookHeaderValidator.mergeAndValidate(
                endpoint.getCustomHeaders(), request.getCustomHeaders());

        byte[] payloadBytes = request.hasRawPayload()
                ? request.getRawPayload()
                : jsonSerializer.serializeToUtf8Bytes(request.getEnvelope());

        long maxPayloadBytes = properties.getSecurity().getMaxPayloadBytes().toBytes();
        if (payloadBytes.length > maxPayloadBytes) {
            throw new BusinessException(WebhookResultCode.PAYLOAD_TOO_LARGE,
                    "Webhook 出站载荷大小(" + payloadBytes.length + " bytes)超过最大允许上限(" + maxPayloadBytes + " bytes)");
        }

        String deliveryId = IdUtil.fastSimpleUUID();
        WebhookSignatureHeaders signatureHeaders = sign(
                request.getEventId(), deliveryId, payloadBytes, endpoint.getSecret());

        int effectiveMaxAttempts = request.getMaxAttempts() != null
                ? request.getMaxAttempts()
                : DEFAULT_MAX_ATTEMPTS;

        // 零 DNS 静态 SSRF 防线前置拦截（拦截明文 HTTP、userinfo、非法端口、严格白名单与字面量私网地址）
        WebhookSecurityPolicy.SecurityCheckResult securityCheck = securityPolicy.checkTargetUri(targetUri);
        if (!securityCheck.allowed()) {
            WebhookHttpTransport.TransportOutcome blockedOutcome = WebhookHttpTransport.TransportOutcome.failure(
                    WebhookFailureCategory.SECURITY_BLOCKED,
                    securityCheck.blockReason(),
                    new WebhookBlockedHostException(securityCheck.normalizedHost(), null, securityCheck.blockReason())
            );
            return buildDeliveryResult(request, deliveryId, effectiveMaxAttempts,
                    blockedOutcome, Duration.ZERO, clock.instant());
        }

        Map<String, String> outboundHeaders = new LinkedHashMap<>(
                signatureHeaders.toHeaderMap().size() + customHeaders.size());
        outboundHeaders.putAll(signatureHeaders.toHeaderMap());
        outboundHeaders.putAll(customHeaders);

        Duration readTimeoutOverride = request.getReadTimeout() != null
                ? request.getReadTimeout()
                : endpoint.getReadTimeout();

        long startNanos = System.nanoTime();
        WebhookHttpTransport.TransportOutcome outcome =
                transport.execute(targetUri, payloadBytes, outboundHeaders, readTimeoutOverride);
        Duration elapsed = Duration.ofNanos(Math.max(0L, System.nanoTime() - startNanos));
        Instant occurredAt = clock.instant();

        return buildDeliveryResult(request, deliveryId, effectiveMaxAttempts, outcome, elapsed, occurredAt);
    }

    /**
     * 使用标准化事件信封执行单次投递，非成功终态立即抛出业务异常
     *
     * @param endpoint 目标订阅端点
     * @param envelope 事件信封
     * @return 成功投递回执
     */
    public WebhookDeliveryResult deliverOrThrow(WebhookEndpoint endpoint, WebhookEventEnvelope<?> envelope) {
        return deliverOrThrow(WebhookDeliveryRequest.of(endpoint, envelope));
    }

    /**
     * 执行单次投递，若投递未成功则按失败分类转译抛出保留原始 {@code cause} 链的 {@link BusinessException}
     *
     * @param request 双态投递请求
     * @return 成功投递回执
     */
    public WebhookDeliveryResult deliverOrThrow(WebhookDeliveryRequest request) {
        WebhookDeliveryResult result = deliver(request);
        if (result.isSuccess()) {
            return result;
        }
        WebhookResultCode errorCode = mapDeliveryFailureCode(result.getFailureCategory());
        String msg = result.getErrorMessage() != null ? result.getErrorMessage() : errorCode.getMsg();
        throw new BusinessException(errorCode, msg, result.getCause());
    }

    private WebhookDeliveryResult buildDeliveryResult(WebhookDeliveryRequest request,
                                                      String deliveryId,
                                                      int maxAttempts,
                                                      WebhookHttpTransport.TransportOutcome outcome,
                                                      Duration elapsed,
                                                      Instant occurredAt) {
        WebhookEndpoint endpoint = request.getEndpoint();
        String maskedUrl = WebhookUrlMasker.maskUrl(endpoint.getUrl());

        WebhookDeliveryStatus status;
        WebhookFailureCategory category;
        boolean retryable;
        String errorMessage = null;

        if (!outcome.responseReceived()) {
            category = outcome.errorCategory() != null ? outcome.errorCategory() : WebhookFailureCategory.NETWORK_ERROR;
            retryable = category != WebhookFailureCategory.SECURITY_BLOCKED;
            status = (retryable && request.getAttempt() < maxAttempts)
                    ? WebhookDeliveryStatus.RETRYABLE_FAILURE
                    : WebhookDeliveryStatus.DEAD_LETTERED;
            errorMessage = outcome.errorMessage();
        } else {
            int httpStatus = outcome.httpStatus();
            if (httpStatus >= 200 && httpStatus < 300) {
                status = WebhookDeliveryStatus.SUCCESS;
                category = WebhookFailureCategory.NONE;
                retryable = false;
            } else if (httpStatus >= 300 && httpStatus < 400) {
                status = WebhookDeliveryStatus.DEAD_LETTERED;
                category = WebhookFailureCategory.REDIRECT_BLOCKED;
                retryable = false;
                errorMessage = "目标端点返回 HTTP " + httpStatus + " 重定向，已禁止跟随跳转";
            } else if (httpStatus == 408) {
                category = WebhookFailureCategory.TIMEOUT;
                retryable = true;
                status = request.getAttempt() < maxAttempts
                        ? WebhookDeliveryStatus.RETRYABLE_FAILURE
                        : WebhookDeliveryStatus.DEAD_LETTERED;
                errorMessage = "目标端点返回 HTTP 408 请求超时";
            } else if (httpStatus == 429) {
                category = WebhookFailureCategory.RATE_LIMITED;
                retryable = true;
                status = request.getAttempt() < maxAttempts
                        ? WebhookDeliveryStatus.RETRYABLE_FAILURE
                        : WebhookDeliveryStatus.DEAD_LETTERED;
                errorMessage = "目标端点返回 HTTP 429 触发限流";
            } else if (httpStatus >= 400 && httpStatus < 500) {
                status = WebhookDeliveryStatus.DEAD_LETTERED;
                category = WebhookFailureCategory.CLIENT_ERROR;
                retryable = false;
                errorMessage = "目标端点返回不可重试的 HTTP " + httpStatus + " 客户端错误";
            } else if (httpStatus >= 500 && httpStatus < 600) {
                category = WebhookFailureCategory.SERVER_ERROR;
                retryable = true;
                status = request.getAttempt() < maxAttempts
                        ? WebhookDeliveryStatus.RETRYABLE_FAILURE
                        : WebhookDeliveryStatus.DEAD_LETTERED;
                errorMessage = "目标端点返回 HTTP " + httpStatus + " 服务端错误";
            } else {
                status = WebhookDeliveryStatus.DEAD_LETTERED;
                category = WebhookFailureCategory.CLIENT_ERROR;
                retryable = false;
                errorMessage = "目标端点返回异常 HTTP 状态码: " + httpStatus;
            }
        }

        return WebhookDeliveryResult.builder()
                .deliveryId(deliveryId)
                .eventId(request.getEventId())
                .eventType(request.getEventType())
                .tenantId(request.getTenantId())
                .endpointId(endpoint.getEndpointId())
                .maskedTargetUrl(maskedUrl)
                .status(status)
                .failureCategory(category)
                .httpStatus(outcome.httpStatus())
                .attempt(request.getAttempt())
                .maxAttempts(maxAttempts)
                .retryable(retryable)
                .retryAfterHeader(outcome.retryAfterHeader())
                .responseBodySnippet(outcome.responseBodySnippet())
                .responseTruncated(outcome.responseTruncated())
                .resolvedIp(outcome.resolvedIp())
                .duration(elapsed)
                .occurredAt(occurredAt)
                .errorMessage(errorMessage)
                .cause(outcome.cause())
                .build();
    }

    private static URI parseAndValidateBasicUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BusinessException(WebhookResultCode.ENDPOINT_URL_INVALID, "Webhook 目标 URL 不能为空");
        }
        String trimmed = rawUrl.trim();
        final URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(WebhookResultCode.ENDPOINT_URL_INVALID,
                    "Webhook 目标 URL 语法非法: " + WebhookUrlMasker.maskUrl(trimmed), ex);
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new BusinessException(WebhookResultCode.ENDPOINT_URL_INVALID,
                    "Webhook 目标 URL 缺少协议头: " + WebhookUrlMasker.maskUrl(trimmed));
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
            throw new BusinessException(WebhookResultCode.ENDPOINT_URL_INVALID,
                    "Webhook 仅支持 http/https 协议: " + WebhookUrlMasker.maskUrl(trimmed));
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BusinessException(WebhookResultCode.ENDPOINT_URL_INVALID,
                    "Webhook 目标 URL 缺少合法主机名: " + WebhookUrlMasker.maskUrl(trimmed));
        }
        return uri;
    }

    private static WebhookResultCode mapDeliveryFailureCode(WebhookFailureCategory category) {
        if (category == null) {
            return WebhookResultCode.DELIVERY_FAILED;
        }
        return switch (category) {
            case REDIRECT_BLOCKED -> WebhookResultCode.REDIRECT_BLOCKED;
            case SECURITY_BLOCKED -> WebhookResultCode.SSRF_BLOCKED;
            case RATE_LIMITED -> WebhookResultCode.DELIVERY_RATE_LIMITED;
            case TIMEOUT -> WebhookResultCode.DELIVERY_TIMEOUT;
            case TLS_ERROR -> WebhookResultCode.DELIVERY_TLS_ERROR;
            case NETWORK_ERROR -> WebhookResultCode.DELIVERY_NETWORK_ERROR;
            case CLIENT_ERROR -> WebhookResultCode.DELIVERY_CLIENT_ERROR;
            case SERVER_ERROR -> WebhookResultCode.DELIVERY_SERVER_ERROR;
            case NONE -> WebhookResultCode.DELIVERY_FAILED;
        };
    }
}
