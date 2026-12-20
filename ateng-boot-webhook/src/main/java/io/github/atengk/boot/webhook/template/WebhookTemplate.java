package io.github.atengk.boot.webhook.template;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.AsyncUtil;
import io.github.atengk.boot.core.util.BatchSliceUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.webhook.core.WebhookHeaderValidator;
import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.core.WebhookUrlMasker;
import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.event.WebhookDeadLetterEvent;
import io.github.atengk.boot.webhook.event.WebhookDeliveredEvent;
import io.github.atengk.boot.webhook.exception.WebhookBlockedHostException;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.metrics.WebhookMetricsRecorder;
import io.github.atengk.boot.webhook.model.WebhookDeadLetter;
import io.github.atengk.boot.webhook.model.WebhookDeliveryRequest;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.github.atengk.boot.webhook.model.WebhookEndpoint;
import io.github.atengk.boot.webhook.model.WebhookEventEnvelope;
import io.github.atengk.boot.webhook.model.WebhookSecret;
import io.github.atengk.boot.webhook.model.WebhookSignatureHeaders;
import io.github.atengk.boot.webhook.model.WebhookVerifyResult;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.retry.WebhookBackoffCalculator;
import io.github.atengk.boot.webhook.security.WebhookSafeApacheDnsResolver;
import io.github.atengk.boot.webhook.security.WebhookSecurityPolicy;
import io.github.atengk.boot.webhook.spi.WebhookDeadLetterHandler;
import io.github.atengk.boot.webhook.spi.WebhookDeliveryListener;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import io.github.atengk.boot.webhook.spi.WebhookRetryPolicy;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;

import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;

/**
 * Webhook 安全出站基础设施对外唯一无状态主操作门面
 * <p>
 * 对称提供标准化事件投递（{@link #deliver} / {@link #deliverOrThrow} / {@link #deliverAsync} / {@link #deliverAfterCommit} / {@link #deliverBatch}）、
 * 订阅端点前置校验（{@link #validateEndpoint}）、高熵密钥生成（{@link #generateSecret}）、双密钥线缆签名（{@link #sign}）及无状态对称验签（{@link #verify} / {@link #verifyOrThrow}）。
 * 编程/入参错误在前置阶段立即 Fail-Fast 抛出 {@link BusinessException}；外部投递期异常（含运行期 SSRF 拦截）由 {@link #deliver} 收敛返回结构化回执，
 * 联动 {@link WebhookRetryPolicy}、{@link WebhookBackoffCalculator}、{@link WebhookDeliveryListener}、{@link WebhookDeadLetterHandler}、领域事件与低基数指标，
 * 并严格保证物理请求体字节与签名计算的精确一致、连接期 IP Pinning 与零内部上下文请求头外泄。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class WebhookTemplate {

    private final WebhookProperties properties;
    private final WebhookJsonSerializer jsonSerializer;
    private final WebhookSigner signer;
    private final WebhookHttpTransport transport;
    private final WebhookSecurityPolicy securityPolicy;
    private final WebhookSafeApacheDnsResolver safeDnsResolver;
    private final WebhookBackoffCalculator backoffCalculator;
    private final WebhookRetryPolicy retryPolicy;
    private final List<WebhookDeliveryListener> deliveryListeners;
    private final WebhookDeadLetterHandler deadLetterHandler;
    private final ApplicationEventPublisher eventPublisher;
    private final WebhookMetricsRecorder metricsRecorder;
    private final Executor taskExecutor;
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
     * 构建注入安全策略与原子 DNS 解析器的 WebhookTemplate 主门面实例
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
        this(properties, jsonSerializer, signer, transport, securityPolicy, safeDnsResolver,
                null, null, null, null, null, null, null, clock);
    }

    /**
     * 构建完整治理能力的 WebhookTemplate 主门面实例
     *
     * @param properties        强类型配置属性
     * @param jsonSerializer    确定性 JSON 字节序列化器
     * @param signer            HMAC-SHA256 双密钥签名验签引擎
     * @param transport         物理隔离 HttpClient 5 传输内核
     * @param securityPolicy    SSRF 安全策略引擎（为空时按配置构建默认实例）
     * @param safeDnsResolver   安全 Apache DNS 解析器（为空时按默认策略构建）
     * @param backoffCalculator 退避延迟计算器（为空时按配置构建默认实例）
     * @param retryPolicy       可重试判定策略 SPI（为空时使用默认策略）
     * @param deliveryListeners 投递回执监听器列表（按序执行，空元素自动过滤）
     * @param deadLetterHandler 死信处理器 SPI（为空时回退默认结构化日志处理器）
     * @param eventPublisher    Spring 领域事件发布器（可为 null）
     * @param metricsRecorder   低基数指标记录器（为空时回退 {@link WebhookMetricsRecorder#noop()}）
     * @param taskExecutor      受管异步任务执行器（为空时委托 {@link AsyncUtil#getExecutor()}）
     * @param clock             时钟源（为空时回退 {@link Clock#systemUTC()}）
     */
    public WebhookTemplate(WebhookProperties properties,
                           WebhookJsonSerializer jsonSerializer,
                           WebhookSigner signer,
                           WebhookHttpTransport transport,
                           WebhookSecurityPolicy securityPolicy,
                           WebhookSafeApacheDnsResolver safeDnsResolver,
                           WebhookBackoffCalculator backoffCalculator,
                           WebhookRetryPolicy retryPolicy,
                           List<WebhookDeliveryListener> deliveryListeners,
                           WebhookDeadLetterHandler deadLetterHandler,
                           ApplicationEventPublisher eventPublisher,
                           WebhookMetricsRecorder metricsRecorder,
                           Executor taskExecutor,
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
        this.backoffCalculator = backoffCalculator != null
                ? backoffCalculator
                : new WebhookBackoffCalculator(properties, this.clock);
        this.retryPolicy = retryPolicy != null ? retryPolicy : WebhookRetryPolicy.defaultPolicy();
        this.deliveryListeners = sanitizeListeners(deliveryListeners);
        this.deadLetterHandler = deadLetterHandler != null
                ? deadLetterHandler
                : WebhookDeadLetterHandler.loggingDefault();
        this.eventPublisher = eventPublisher;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : WebhookMetricsRecorder.noop();
        this.taskExecutor = taskExecutor;
    }

    /**
     * 获取当前门面使用的退避计算器
     *
     * @return {@link WebhookBackoffCalculator} 实例
     */
    public WebhookBackoffCalculator getBackoffCalculator() {
        return backoffCalculator;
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
        return executeSingleDelivery(request, null);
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

    /**
     * 在 Core 受管线程池中异步执行单次安全 Webhook 投递
     * <p>
     * 自动捕获当前线程四维上下文快照用于本进程日志链路与监听器/死信本地回调，物理上绝不向外部端点外泄任何内部上下文头。
     * </p>
     *
     * @param endpoint 目标订阅端点
     * @param envelope 事件信封
     * @return 异步投递结果 Future
     */
    public CompletableFuture<WebhookDeliveryResult> deliverAsync(WebhookEndpoint endpoint,
                                                                   WebhookEventEnvelope<?> envelope) {
        return deliverAsync(WebhookDeliveryRequest.of(endpoint, envelope));
    }

    /**
     * 在 Core 受管线程池中异步执行单次安全 Webhook 投递
     * <p>
     * 自动捕获当前线程四维上下文快照用于本进程日志链路与监听器/死信本地回调，物理上绝不向外部端点外泄任何内部上下文头。
     * </p>
     *
     * @param request 双态投递请求
     * @return 异步投递结果 Future
     */
    public CompletableFuture<WebhookDeliveryResult> deliverAsync(WebhookDeliveryRequest request) {
        if (request == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "WebhookDeliveryRequest 不能为空");
        }
        Supplier<WebhookDeliveryResult> task = AsyncContext.wrapSupplier(() -> deliver(request));
        return CompletableFuture.supplyAsync(task, resolveExecutor());
    }

    /**
     * 注册在当前本地事务成功提交后异步执行单次安全 Webhook 投递
     * <p>
     * 若当前存在激活事务且最终回滚，则完全跳过外呼投递；若当前无激活事务则平滑降级为异步调度。
     * 投递及本地回调异常均被受控隔离，绝不污染或逆向影响已提交本地事务。
     * </p>
     *
     * @param endpoint 目标订阅端点
     * @param envelope 事件信封
     */
    public void deliverAfterCommit(WebhookEndpoint endpoint, WebhookEventEnvelope<?> envelope) {
        deliverAfterCommit(WebhookDeliveryRequest.of(endpoint, envelope));
    }

    /**
     * 注册在当前本地事务成功提交后异步执行单次安全 Webhook 投递
     * <p>
     * 立即捕获四维上下文快照并在事务提交后于受管线程池内还原，四维上下文仅限于本进程内日志与回调可见，
     * 绝不注入出站 HTTP 请求头，且异常严格隔离不破坏已提交事务。
     * </p>
     *
     * @param request 双态投递请求
     */
    public void deliverAfterCommit(WebhookDeliveryRequest request) {
        if (request == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "WebhookDeliveryRequest 不能为空");
        }
        TransactionUtil.executeAfterCommitAsync(() -> deliver(request), resolveExecutor());
    }

    /**
     * 将同一事件信封单次序列化后有界并发扇出投递至多个订阅端点
     * <p>
     * 超过 {@code batch.max-endpoints} 时立即 Fail-Fast 抛出 {@link WebhookResultCode#BATCH_LIMIT_EXCEEDED}；
     * 并发执行受 {@code batch.max-concurrency} 严格控流，返回列表顺序与入参端点严格一致，且单个端点故障绝对隔离。
     * </p>
     *
     * @param endpoints 目标订阅端点集合
     * @param envelope  标准事件信封（仅序列化一次）
     * @return 与入参端点一一对应的不可变投递回执列表
     */
    public List<WebhookDeliveryResult> deliverBatch(Collection<WebhookEndpoint> endpoints,
                                                    WebhookEventEnvelope<?> envelope) {
        if (endpoints == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "批量投递目标端点集合 endpoints 不能为空");
        }
        if (envelope == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "WebhookEventEnvelope 不能为空");
        }
        if (endpoints.isEmpty()) {
            return Collections.emptyList();
        }
        int maxEndpoints = properties.getBatch().getMaxEndpoints();
        if (endpoints.size() > maxEndpoints) {
            throw new BusinessException(WebhookResultCode.BATCH_LIMIT_EXCEEDED,
                    "Webhook 批量投递端点数量(" + endpoints.size() + ")超过允许上限(" + maxEndpoints + ")");
        }

        List<BatchEndpointTask> tasks = new ArrayList<>(endpoints.size());
        int index = 0;
        for (WebhookEndpoint endpoint : endpoints) {
            if (endpoint == null) {
                throw new BusinessException(WebhookResultCode.INVALID_PARAMETER,
                        "批量投递 endpoints[" + index + "] 不能为空");
            }
            tasks.add(new BatchEndpointTask(index++, endpoint));
        }

        // 单次固化 JSON UTF-8 字节并提前检验容量上限，杜绝多端点重复序列化
        byte[] serializedPayload = jsonSerializer.serializeToUtf8Bytes(envelope);
        validatePayloadSize(serializedPayload.length);

        WebhookDeliveryResult[] orderedResults = new WebhookDeliveryResult[tasks.size()];
        int maxConcurrency = properties.getBatch().getMaxConcurrency();
        Semaphore limiter = new Semaphore(maxConcurrency);
        Executor executor = resolveExecutor();
        List<CompletableFuture<Void>> futures = new ArrayList<>(tasks.size());

        BatchSliceUtil.forEachSlice(tasks, maxConcurrency, slice -> {
            for (BatchEndpointTask task : slice) {
                try {
                    limiter.acquire();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new BusinessException(WebhookResultCode.DELIVERY_FAILED,
                            "Webhook 批量并发投递等待执行许可时被中断", ex);
                }

                Runnable wrappedWork = AsyncContext.wrap(() -> {
                    try {
                        WebhookDeliveryRequest itemRequest = WebhookDeliveryRequest.builder()
                                .endpoint(task.endpoint())
                                .rawPayload(serializedPayload)
                                .eventId(envelope.getEventId())
                                .eventType(envelope.getEventType())
                                .tenantId(envelope.getTenantId())
                                .build();
                        orderedResults[task.index()] = executeSingleDelivery(itemRequest, serializedPayload);
                    } catch (Throwable ex) {
                        WebhookDeliveryResult isolatedResult =
                                buildIsolatedBatchFailureResult(task.endpoint(), envelope, ex);
                        orderedResults[task.index()] = isolatedResult;
                        onDeliveryFinalized(isolatedResult, serializedPayload);
                    } finally {
                        limiter.release();
                    }
                });

                try {
                    futures.add(CompletableFuture.runAsync(wrappedWork, executor));
                } catch (Throwable submitEx) {
                    limiter.release();
                    WebhookDeliveryResult isolatedResult =
                            buildIsolatedBatchFailureResult(task.endpoint(), envelope, submitEx);
                    orderedResults[task.index()] = isolatedResult;
                    onDeliveryFinalized(isolatedResult, serializedPayload);
                }
            }
        });

        CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0])).join();
        return Collections.unmodifiableList(Arrays.asList(orderedResults));
    }

    private WebhookDeliveryResult executeSingleDelivery(WebhookDeliveryRequest request, byte[] preSerializedBytes) {
        if (request == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "WebhookDeliveryRequest 不能为空");
        }
        WebhookEndpoint endpoint = request.getEndpoint();
        URI targetUri = parseAndValidateBasicUri(endpoint.getUrl());
        Map<String, String> customHeaders = WebhookHeaderValidator.mergeAndValidate(
                endpoint.getCustomHeaders(), request.getCustomHeaders());

        byte[] payloadBytes;
        if (preSerializedBytes != null) {
            payloadBytes = preSerializedBytes;
        } else {
            payloadBytes = request.hasRawPayload()
                    ? request.getRawPayload()
                    : jsonSerializer.serializeToUtf8Bytes(request.getEnvelope());
            validatePayloadSize(payloadBytes.length);
        }

        String deliveryId = IdUtil.fastSimpleUUID();
        WebhookSignatureHeaders signatureHeaders = sign(
                request.getEventId(), deliveryId, payloadBytes, endpoint.getSecret());

        int effectiveMaxAttempts = request.getMaxAttempts() != null
                ? request.getMaxAttempts()
                : properties.getRetry().getMaxAttempts();

        // 零 DNS 静态 SSRF 防线前置拦截（拦截明文 HTTP、userinfo、非法端口、严格白名单与字面量私网地址）
        WebhookSecurityPolicy.SecurityCheckResult securityCheck = securityPolicy.checkTargetUri(targetUri);
        if (!securityCheck.allowed()) {
            WebhookHttpTransport.TransportOutcome blockedOutcome = WebhookHttpTransport.TransportOutcome.failure(
                    WebhookFailureCategory.SECURITY_BLOCKED,
                    securityCheck.blockReason(),
                    new WebhookBlockedHostException(securityCheck.normalizedHost(), null, securityCheck.blockReason())
            );
            WebhookDeliveryResult blockedResult = buildDeliveryResult(
                    request, deliveryId, effectiveMaxAttempts, blockedOutcome, Duration.ZERO, clock.instant());
            onDeliveryFinalized(blockedResult, payloadBytes);
            return blockedResult;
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

        WebhookDeliveryResult result = buildDeliveryResult(
                request, deliveryId, effectiveMaxAttempts, outcome, elapsed, occurredAt);
        onDeliveryFinalized(result, payloadBytes);
        return result;
    }

    private void validatePayloadSize(int length) {
        long maxPayloadBytes = properties.getSecurity().getMaxPayloadBytes().toBytes();
        if (length > maxPayloadBytes) {
            throw new BusinessException(WebhookResultCode.PAYLOAD_TOO_LARGE,
                    "Webhook 出站载荷大小(" + length + " bytes)超过最大允许上限(" + maxPayloadBytes + " bytes)");
        }
    }

    private WebhookDeliveryResult buildDeliveryResult(WebhookDeliveryRequest request,
                                                      String deliveryId,
                                                      int maxAttempts,
                                                      WebhookHttpTransport.TransportOutcome outcome,
                                                      Duration elapsed,
                                                      Instant occurredAt) {
        WebhookEndpoint endpoint = request.getEndpoint();
        String maskedUrl = WebhookUrlMasker.maskUrl(endpoint.getUrl());

        WebhookFailureCategory category;
        String errorMessage = null;

        if (!outcome.responseReceived()) {
            category = outcome.errorCategory() != null ? outcome.errorCategory() : WebhookFailureCategory.NETWORK_ERROR;
            errorMessage = outcome.errorMessage();
        } else {
            int httpStatus = outcome.httpStatus();
            if (httpStatus >= 200 && httpStatus < 300) {
                return WebhookDeliveryResult.builder()
                        .deliveryId(deliveryId)
                        .eventId(request.getEventId())
                        .eventType(request.getEventType())
                        .tenantId(request.getTenantId())
                        .endpointId(endpoint.getEndpointId())
                        .maskedTargetUrl(maskedUrl)
                        .status(WebhookDeliveryStatus.SUCCESS)
                        .failureCategory(WebhookFailureCategory.NONE)
                        .httpStatus(httpStatus)
                        .attempt(request.getAttempt())
                        .maxAttempts(maxAttempts)
                        .retryable(false)
                        .nextRetryDelay(null)
                        .retryAfterHeader(outcome.retryAfterHeader())
                        .responseBodySnippet(outcome.responseBodySnippet())
                        .responseTruncated(outcome.responseTruncated())
                        .resolvedIp(outcome.resolvedIp())
                        .duration(elapsed)
                        .occurredAt(occurredAt)
                        .errorMessage(null)
                        .cause(null)
                        .build();
            } else if (httpStatus >= 300 && httpStatus < 400) {
                category = WebhookFailureCategory.REDIRECT_BLOCKED;
                errorMessage = "目标端点返回 HTTP " + httpStatus + " 重定向，已禁止跟随跳转";
            } else if (httpStatus == 408) {
                category = WebhookFailureCategory.TIMEOUT;
                errorMessage = "目标端点返回 HTTP 408 请求超时";
            } else if (httpStatus == 429) {
                category = WebhookFailureCategory.RATE_LIMITED;
                errorMessage = "目标端点返回 HTTP 429 触发限流";
            } else if (httpStatus >= 400 && httpStatus < 500) {
                category = WebhookFailureCategory.CLIENT_ERROR;
                errorMessage = "目标端点返回 HTTP " + httpStatus + " 客户端错误";
            } else if (httpStatus >= 500 && httpStatus < 600) {
                category = WebhookFailureCategory.SERVER_ERROR;
                errorMessage = "目标端点返回 HTTP " + httpStatus + " 服务端错误";
            } else {
                category = WebhookFailureCategory.CLIENT_ERROR;
                errorMessage = "目标端点返回异常 HTTP 状态码: " + httpStatus;
            }
        }

        boolean retryable = retryPolicy.isRetryable(category, outcome.httpStatus());
        WebhookDeliveryStatus status;
        Duration nextRetryDelay = null;
        if (retryable && request.getAttempt() < maxAttempts) {
            status = WebhookDeliveryStatus.RETRYABLE_FAILURE;
            Duration retryAfterHint = resolveRetryAfterHint(outcome, occurredAt);
            nextRetryDelay = backoffCalculator.calculateDelay(request.getAttempt(), retryAfterHint);
        } else {
            status = WebhookDeliveryStatus.DEAD_LETTERED;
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
                .nextRetryDelay(nextRetryDelay)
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

    private Duration resolveRetryAfterHint(WebhookHttpTransport.TransportOutcome outcome, Instant occurredAt) {
        Integer httpStatus = outcome.httpStatus();
        if (httpStatus == null || (httpStatus != 429 && httpStatus != 503)) {
            return null;
        }
        return backoffCalculator.parseRetryAfter(outcome.retryAfterHeader(), occurredAt).orElse(null);
    }

    private void onDeliveryFinalized(WebhookDeliveryResult result, byte[] payloadBytes) {
        if (result == null) {
            return;
        }
        // 1. 低基数指标上报（异常严格隔离）
        try {
            metricsRecorder.recordDelivery(result);
        } catch (Throwable ex) {
            log.warn("Webhook 指标采集异常已受控隔离: deliveryId={}, err={}", result.getDeliveryId(), ex.getMessage(), ex);
        }

        // 2. 按 @Order 顺序通知投递监听器，单监听器异常绝不影响其余监听器与主流程
        for (WebhookDeliveryListener listener : deliveryListeners) {
            try {
                listener.onDeliveryCompleted(result);
            } catch (Throwable ex) {
                log.warn("WebhookDeliveryListener [{}] 执行异常已受控隔离: deliveryId={}, err={}",
                        listener.getClass().getSimpleName(), result.getDeliveryId(), ex.getMessage(), ex);
            }
        }

        // 3. 若落入死信终态则构建不可变快照并回调死信处理器 SPI
        WebhookDeadLetter deadLetter = null;
        if (result.isDeadLetter()) {
            String payloadJson = payloadBytes != null ? new String(payloadBytes, StandardCharsets.UTF_8) : "";
            deadLetter = WebhookDeadLetter.from(result, payloadJson);
            try {
                deadLetterHandler.handleDeadLetter(deadLetter);
            } catch (Throwable ex) {
                log.warn("WebhookDeadLetterHandler [{}] 处理异常已受控隔离: deliveryId={}, err={}",
                        deadLetterHandler.getClass().getSimpleName(), result.getDeliveryId(), ex.getMessage(), ex);
            }
        }

        // 4. 若开启领域事件发布且注入了 Spring EventPublisher，则发布零凭据领域事件
        if (properties.getEvents().isEnabled() && eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new WebhookDeliveredEvent(this, result));
            } catch (Throwable ex) {
                log.warn("发布 WebhookDeliveredEvent 异常已受控隔离: deliveryId={}, err={}",
                        result.getDeliveryId(), ex.getMessage(), ex);
            }
            if (deadLetter != null) {
                try {
                    eventPublisher.publishEvent(new WebhookDeadLetterEvent(this, deadLetter));
                } catch (Throwable ex) {
                    log.warn("发布 WebhookDeadLetterEvent 异常已受控隔离: deliveryId={}, err={}",
                            result.getDeliveryId(), ex.getMessage(), ex);
                }
            }
        }
    }

    private WebhookDeliveryResult buildIsolatedBatchFailureResult(WebhookEndpoint endpoint,
                                                                  WebhookEventEnvelope<?> envelope,
                                                                  Throwable ex) {
        WebhookFailureCategory category = WebhookFailureCategory.CLIENT_ERROR;
        if (ex instanceof BusinessException be
                && Objects.equals(be.getCode(), WebhookResultCode.SSRF_BLOCKED.getCode())) {
            category = WebhookFailureCategory.SECURITY_BLOCKED;
        }
        String maskedUrl = endpoint != null && endpoint.getUrl() != null
                ? WebhookUrlMasker.maskUrl(endpoint.getUrl())
                : null;
        return WebhookDeliveryResult.builder()
                .deliveryId(IdUtil.fastSimpleUUID())
                .eventId(envelope.getEventId())
                .eventType(envelope.getEventType())
                .tenantId(envelope.getTenantId())
                .endpointId(endpoint != null ? endpoint.getEndpointId() : null)
                .maskedTargetUrl(maskedUrl)
                .status(WebhookDeliveryStatus.DEAD_LETTERED)
                .failureCategory(category)
                .attempt(1)
                .maxAttempts(properties.getRetry().getMaxAttempts())
                .retryable(false)
                .duration(Duration.ZERO)
                .occurredAt(clock.instant())
                .errorMessage(ex.getMessage())
                .cause(ex)
                .build();
    }

    private Executor resolveExecutor() {
        return taskExecutor != null ? taskExecutor : AsyncUtil.getExecutor();
    }

    private static List<WebhookDeliveryListener> sanitizeListeners(List<WebhookDeliveryListener> listeners) {
        if (listeners == null || listeners.isEmpty()) {
            return Collections.emptyList();
        }
        List<WebhookDeliveryListener> filtered = new ArrayList<>(listeners.size());
        for (WebhookDeliveryListener listener : listeners) {
            if (listener != null) {
                filtered.add(listener);
            }
        }
        return filtered.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(filtered);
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

    private record BatchEndpointTask(int index, WebhookEndpoint endpoint) {
    }
}
