package io.github.atengk.boot.sample.webhook.service;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.sample.webhook.config.EmbeddedWebhookReceiverServer;
import io.github.atengk.boot.sample.webhook.config.SampleWebhookAuditStore;
import io.github.atengk.boot.sample.webhook.dto.AfterCommitDemoRequest;
import io.github.atengk.boot.sample.webhook.dto.BackoffPlanRequest;
import io.github.atengk.boot.sample.webhook.dto.BatchDeliveryRequest;
import io.github.atengk.boot.sample.webhook.dto.DeadLetterReplayRequest;
import io.github.atengk.boot.sample.webhook.dto.DualKeySignRequest;
import io.github.atengk.boot.sample.webhook.dto.FailureSimulationRequest;
import io.github.atengk.boot.sample.webhook.dto.OrderPaidDeliveryRequest;
import io.github.atengk.boot.sample.webhook.dto.SignatureVerifyRequest;
import io.github.atengk.boot.sample.webhook.dto.SsrfDrillRequest;
import io.github.atengk.boot.sample.webhook.dto.ValidateEndpointRequest;
import io.github.atengk.boot.sample.webhook.vo.AfterCommitDemoVO;
import io.github.atengk.boot.sample.webhook.vo.BackoffPlanVO;
import io.github.atengk.boot.sample.webhook.vo.DeadLetterSummaryVO;
import io.github.atengk.boot.sample.webhook.vo.EndpointValidationVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookAuditTrailVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookDeliveryVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookSecretVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookSignedPayloadVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookVerifyVO;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.core.WebhookUrlMasker;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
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
import io.github.atengk.boot.webhook.template.WebhookTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Webhook 样例业务编排服务
 * <p>
 * 围绕电商订单支付、物流发货多合作方广播、双密钥轮换验签、订阅安全预检与攻防演练、退避试算与死信无损重放提供端到端演示能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Service
public class WebhookScenarioService {

    private final WebhookTemplate webhookTemplate;
    private final WebhookProperties webhookProperties;
    private final SampleWebhookAuditStore auditStore;
    private final ObjectProvider<EmbeddedWebhookReceiverServer> receiverServerProvider;
    private final String configuredReceiverBaseUrl;
    private final String configuredDefaultSecret;

    public WebhookScenarioService(WebhookTemplate webhookTemplate,
                                  WebhookProperties webhookProperties,
                                  SampleWebhookAuditStore auditStore,
                                  ObjectProvider<EmbeddedWebhookReceiverServer> receiverServerProvider,
                                  @Value("${sample.webhook.receiver-base-url:}") String configuredReceiverBaseUrl,
                                  @Value("${sample.webhook.default-secret:whsec_sample_demo_secret}") String configuredDefaultSecret) {
        this.webhookTemplate = webhookTemplate;
        this.webhookProperties = webhookProperties;
        this.auditStore = auditStore;
        this.receiverServerProvider = receiverServerProvider;
        this.configuredReceiverBaseUrl = configuredReceiverBaseUrl;
        this.configuredDefaultSecret = configuredDefaultSecret;
    }

    /**
     * 执行订单支付事件单次出站投递
     *
     * @param request 请求参数
     * @param strict  true 时采用 {@code deliverOrThrow}
     * @return 投递回执视图
     */
    public WebhookDeliveryVO deliverOrderPaid(OrderPaidDeliveryRequest request, boolean strict) {
        WebhookEndpoint endpoint = buildOrderPaidEndpoint(request, "/receiver/ok");
        WebhookEventEnvelope<Map<String, Object>> envelope = buildOrderPaidEnvelope(
                request.getOrderNo(), request.getAmountFen(), request.getTenantId());
        WebhookDeliveryResult result = strict
                ? webhookTemplate.deliverOrThrow(endpoint, envelope)
                : webhookTemplate.deliver(endpoint, envelope);
        return WebhookDeliveryVO.from(result);
    }

    /**
     * 在 Core 受管线程池中异步执行订单支付事件投递
     *
     * @param request 请求参数
     * @return 投递回执视图
     */
    public WebhookDeliveryVO deliverOrderPaidAsync(OrderPaidDeliveryRequest request) {
        WebhookEndpoint endpoint = buildOrderPaidEndpoint(request, "/receiver/ok");
        WebhookEventEnvelope<Map<String, Object>> envelope = buildOrderPaidEnvelope(
                request.getOrderNo(), request.getAmountFen(), request.getTenantId());
        try {
            WebhookDeliveryResult result = webhookTemplate.deliverAsync(endpoint, envelope)
                    .get(10, TimeUnit.SECONDS);
            return WebhookDeliveryVO.from(result);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BusinessException(WebhookResultCode.DELIVERY_FAILED, "异步投递等待被中断", ex);
        } catch (Exception ex) {
            Throwable root = ex.getCause() != null ? ex.getCause() : ex;
            if (root instanceof BusinessException be) {
                throw be;
            }
            throw new BusinessException(WebhookResultCode.DELIVERY_FAILED,
                    "异步投递执行失败: " + root.getMessage(), root);
        }
    }

    /**
     * 演示本地事务提交后异步投递（支持模拟事务提交与事务回滚对比）
     *
     * @param request 请求参数
     * @return 事务同步演练结果视图
     */
    public AfterCommitDemoVO demonstrateAfterCommit(AfterCommitDemoRequest request) {
        String targetUrl = resolveDefaultUrl(request.getTargetUrl(), "/receiver/ok");
        String secret = resolveDefaultSecret(request.getSecret());
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-order-after-commit")
                .url(targetUrl)
                .secret(secret)
                .build();
        WebhookEventEnvelope<Map<String, Object>> envelope = buildOrderPaidEnvelope(
                request.getOrderNo(), request.getAmountFen(), null);

        EmbeddedWebhookReceiverServer server = receiverServerProvider.getIfAvailable();
        int beforeCount = server != null ? server.getReceivedCount() : 0;

        boolean selfManagedSync = !TransactionSynchronizationManager.isSynchronizationActive();
        if (selfManagedSync) {
            TransactionSynchronizationManager.initSynchronization();
            TransactionSynchronizationManager.setActualTransactionActive(true);
        }
        try {
            webhookTemplate.deliverAfterCommit(endpoint, envelope);
            if (selfManagedSync) {
                List<TransactionSynchronization> syncs =
                        new ArrayList<>(TransactionSynchronizationManager.getSynchronizations());
                if (request.isSimulateRollback()) {
                    for (TransactionSynchronization sync : syncs) {
                        sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
                    }
                    sleepQuietly(120L);
                } else {
                    for (TransactionSynchronization sync : syncs) {
                        sync.afterCommit();
                    }
                    awaitReceiverIncrement(server, beforeCount, 3000L);
                }
            }
        } finally {
            if (selfManagedSync) {
                TransactionSynchronizationManager.clearSynchronization();
                TransactionSynchronizationManager.setActualTransactionActive(false);
            }
        }

        int afterCount = server != null ? server.getReceivedCount() : beforeCount;
        return AfterCommitDemoVO.builder()
                .orderNo(request.getOrderNo())
                .committed(!request.isSimulateRollback())
                .deliveryTriggered(afterCount > beforeCount)
                .receivedCountBefore(beforeCount)
                .receivedCountAfter(afterCount)
                .maskedTargetUrl(WebhookUrlMasker.maskUrl(targetUrl))
                .build();
    }

    /**
     * 单次序列化物流发货事件后并发扇出至多个合作方端点
     *
     * @param request 请求参数
     * @return 保序的各端点投递回执视图列表
     */
    public List<WebhookDeliveryVO> deliverShipmentBatch(BatchDeliveryRequest request) {
        WebhookEventEnvelope<Map<String, Object>> envelope = WebhookEventEnvelope.<Map<String, Object>>builder()
                .eventType("logistics.shipment.dispatched")
                .tenantId(request.getTenantId())
                .apiVersion("2026-12-01")
                .data(Map.of(
                        "shipmentNo", request.getShipmentNo(),
                        "carrierCode", request.getCarrierCode(),
                        "status", "IN_TRANSIT"
                ))
                .build();

        String secret = resolveDefaultSecret(null);
        List<WebhookEndpoint> endpoints = new ArrayList<>();
        if (request.getTargetUrls() != null && !request.getTargetUrls().isEmpty()) {
            int idx = 1;
            for (String url : request.getTargetUrls()) {
                endpoints.add(WebhookEndpoint.builder()
                        .endpointId("ep-partner-" + idx++)
                        .url(url)
                        .secret(secret)
                        .build());
            }
        } else {
            endpoints.add(WebhookEndpoint.builder()
                    .endpointId("ep-erp-primary")
                    .url(resolveDefaultUrl(null, "/receiver/ok"))
                    .secret(secret)
                    .build());
            endpoints.add(WebhookEndpoint.builder()
                    .endpointId("ep-wms-slow")
                    .url(resolveDefaultUrl(null, "/receiver/slow-ok"))
                    .secret(secret)
                    .build());
            endpoints.add(WebhookEndpoint.builder()
                    .endpointId("ep-ssrf-blocked")
                    .url("http://169.254.169.254/latest/meta-data/")
                    .secret(secret)
                    .build());
            endpoints.add(WebhookEndpoint.builder()
                    .endpointId("ep-partner-backup")
                    .url(resolveDefaultUrl(null, "/receiver/ok"))
                    .secret(secret)
                    .build());
        }

        List<WebhookDeliveryResult> results = webhookTemplate.deliverBatch(endpoints, envelope);
        return results.stream().map(WebhookDeliveryVO::from).toList();
    }

    /**
     * 查询当前内存审计流水、死信与领域事件统计
     *
     * @return 审计流水总览
     */
    public WebhookAuditTrailVO getAuditTrail() {
        return WebhookAuditTrailVO.builder()
                .deliveredEventCount(auditStore.getDeliveredEventCount())
                .deadLetterEventCount(auditStore.getDeadLetterEventCount())
                .totalDeadLetters(auditStore.listDeadLetters().size())
                .records(auditStore.listAuditRecords())
                .build();
    }

    /**
     * 生成 256-bit {@code whsec_} 高熵随机签名密钥
     *
     * @return 密钥视图
     */
    public WebhookSecretVO generateSecret() {
        String secret = webhookTemplate.generateSecret();
        return WebhookSecretVO.builder()
                .secret(secret)
                .prefix(WebhookHeaderConstants.SECRET_PREFIX)
                .length(secret.length())
                .build();
    }

    /**
     * 使用双密钥为原始 JSON 载荷签发线缆签名头
     *
     * @param request 签名请求
     * @return 签发头结果视图
     */
    public WebhookSignedPayloadVO signDualKey(DualKeySignRequest request) {
        String deliveryId = IdUtil.fastSimpleUUID();
        WebhookSecret secret = StringUtils.hasText(request.getSecondarySecret())
                ? WebhookSecret.of(request.getPrimarySecret(), request.getSecondarySecret())
                : WebhookSecret.of(request.getPrimarySecret());
        WebhookSignatureHeaders headers = webhookTemplate.sign(
                request.getEventId(), deliveryId, request.getPayloadJson(), secret);
        return WebhookSignedPayloadVO.builder()
                .webhookId(headers.webhookId())
                .deliveryId(headers.deliveryId())
                .timestamp(headers.timestamp())
                .signatureHeader(headers.signatureHeader())
                .headers(headers.toHeaderMap())
                .rawBody(request.getPayloadJson())
                .build();
    }

    /**
     * 对接收到的 Webhook 线缆签名执行无状态对称验签
     *
     * @param request 验签请求
     * @param strict  true 时采用 {@code verifyOrThrow}
     * @return 验签结果视图
     */
    public WebhookVerifyVO verifySignature(SignatureVerifyRequest request, boolean strict) {
        Duration tolerance = request.getToleranceSeconds() != null
                ? Duration.ofSeconds(request.getToleranceSeconds())
                : webhookProperties.getSecurity().getSignatureTolerance();
        WebhookVerifyResult result = strict
                ? webhookTemplate.verifyOrThrow(
                        request.getRawBody(),
                        request.getWebhookId(),
                        request.getTimestampHeader(),
                        request.getSignatureHeader(),
                        request.getCandidateSecrets(),
                        tolerance)
                : webhookTemplate.verify(
                        request.getRawBody(),
                        request.getWebhookId(),
                        request.getTimestampHeader(),
                        request.getSignatureHeader(),
                        request.getCandidateSecrets(),
                        tolerance);
        return WebhookVerifyVO.from(result);
    }

    /**
     * 订阅端点入驻前置合规与 SSRF 安全预检
     *
     * @param request 预检请求
     * @return 预检结果视图
     */
    public EndpointValidationVO validateEndpoint(ValidateEndpointRequest request) {
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-onboarding-check")
                .url(request.getUrl())
                .secret(resolveDefaultSecret(request.getSecret()))
                .build();
        webhookTemplate.validateEndpoint(endpoint, request.isResolveDns());
        return EndpointValidationVO.builder()
                .valid(true)
                .maskedUrl(WebhookUrlMasker.maskUrl(request.getUrl()))
                .dnsResolved(request.isResolveDns())
                .message("订阅端点通过 HTTPS、端口、白名单与 DNS 安全校验")
                .build();
    }

    /**
     * 演练 3xx 自动重定向拦截防线
     *
     * @return 投递回执视图
     */
    public WebhookDeliveryVO drillRedirectBlocked() {
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-drill-302")
                .url(resolveDefaultUrl(null, "/receiver/redirect-302"))
                .secret(resolveDefaultSecret(null))
                .build();
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("security.redirect.drill", "ok");
        return WebhookDeliveryVO.from(webhookTemplate.deliver(endpoint, envelope));
    }

    /**
     * 演练多类 SSRF 拦截（云元数据、内网 IP、明文 HTTP、DNS Rebinding 与 userinfo URL）
     *
     * @param request 演练请求
     * @return 投递回执视图
     */
    public WebhookDeliveryVO drillSsrf(SsrfDrillRequest request) {
        String scenario = request.getScenario().trim().toUpperCase(Locale.ROOT);
        String targetUrl = switch (scenario) {
            case "METADATA_IP" -> "http://169.254.169.254/latest/meta-data/";
            case "PRIVATE_IP" -> "https://internal-demo.invalid/webhook";
            case "PLAINTEXT_HTTP" -> "http://partner.example.com/webhook";
            case "DNS_REBINDING" -> "https://rebind-demo.invalid/webhook";
            case "USERINFO_URL" -> "https://demo:secret@partner.example.com/webhook";
            case "CUSTOM" -> {
                BusinessAssert.hasText(request.getCustomUrl(), WebhookResultCode.INVALID_PARAMETER);
                yield request.getCustomUrl();
            }
            default -> throw new BusinessException(WebhookResultCode.INVALID_PARAMETER,
                    "不支持的 SSRF 演练场景: " + scenario);
        };
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-ssrf-" + scenario.toLowerCase(Locale.ROOT))
                .url(targetUrl)
                .secret(resolveDefaultSecret(null))
                .build();
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("security.ssrf.drill", scenario);
        return WebhookDeliveryVO.from(webhookTemplate.deliver(endpoint, envelope));
    }

    /**
     * 演练恶意 64KB 超大响应体流式 16KB 截断与连接 abort
     *
     * @return 投递回执视图
     */
    public WebhookDeliveryVO drillOversizedResponse() {
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-drill-oversized")
                .url(resolveDefaultUrl(null, "/receiver/oversized"))
                .secret(resolveDefaultSecret(null))
                .build();
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("security.response.oversized", "ok");
        return WebhookDeliveryVO.from(webhookTemplate.deliver(endpoint, envelope));
    }

    /**
     * 演算 {@link WebhookBackoffCalculator} 全序列退避延迟与 {@code Retry-After} 采纳
     *
     * @param request 请求参数
     * @return 退避计划视图
     */
    public BackoffPlanVO calculateBackoffPlan(BackoffPlanRequest request) {
        WebhookBackoffCalculator calculator = webhookTemplate.getBackoffCalculator();
        Instant now = Instant.now();
        Duration hint = StringUtils.hasText(request.getRetryAfterHeader())
                ? calculator.parseRetryAfter(request.getRetryAfterHeader(), now).orElse(null)
                : null;
        int maxAttempts = request.getMaxAttempts();
        List<BackoffPlanVO.BackoffStepVO> steps = new ArrayList<>(maxAttempts);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            Duration stepHint = (attempt == 1) ? hint : null;
            Optional<Instant> nextRetryAt = calculator.nextRetryAt(attempt, maxAttempts, now, stepHint);
            Long delayMillis = nextRetryAt.map(next -> Duration.between(now, next).toMillis()).orElse(null);
            steps.add(BackoffPlanVO.BackoffStepVO.builder()
                    .attempt(attempt)
                    .delayMillis(delayMillis)
                    .nextRetryAt(nextRetryAt.orElse(null))
                    .exhausted(nextRetryAt.isEmpty())
                    .build());
        }
        return BackoffPlanVO.builder()
                .maxAttempts(maxAttempts)
                .jitterMode(webhookProperties.getRetry().getJitterMode())
                .retryAfterParsedSeconds(hint != null ? hint.toSeconds() : null)
                .steps(steps)
                .build();
    }

    /**
     * 模拟 429 限流、503 维护、400 直入死信及达到最大重试上限落入死信场景
     *
     * @param request 请求参数
     * @return 投递回执视图
     */
    public WebhookDeliveryVO simulateFailure(FailureSimulationRequest request) {
        String scenario = request.getScenario().trim().toUpperCase(Locale.ROOT);
        String path;
        int attempt = request.getAttempt() != null ? request.getAttempt() : 1;
        int maxAttempts = request.getMaxAttempts() != null
                ? request.getMaxAttempts()
                : webhookProperties.getRetry().getMaxAttempts();
        switch (scenario) {
            case "RATE_LIMIT_429" -> path = "/receiver/rate-limit-429";
            case "SERVER_503" -> path = "/receiver/unavailable-503";
            case "CLIENT_400" -> path = "/receiver/bad-request-400";
            case "EXHAUSTED_DLQ" -> {
                path = "/receiver/unavailable-503";
                attempt = maxAttempts;
            }
            default -> throw new BusinessException(WebhookResultCode.INVALID_PARAMETER,
                    "不支持的失败模拟场景: " + scenario);
        }

        String orderNo = StringUtils.hasText(request.getOrderNo()) ? request.getOrderNo() : "ORD-" + IdUtil.fastSimpleUUID().substring(0, 8);
        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-sim-" + scenario.toLowerCase(Locale.ROOT))
                .url(resolveDefaultUrl(null, path))
                .secret(resolveDefaultSecret(null))
                .build();
        WebhookEventEnvelope<Map<String, Object>> envelope = buildOrderPaidEnvelope(orderNo, 19900L, null);
        WebhookDeliveryResult result = webhookTemplate.deliver(WebhookDeliveryRequest.builder()
                .endpoint(endpoint)
                .envelope(envelope)
                .attempt(attempt)
                .maxAttempts(maxAttempts)
                .build());
        return WebhookDeliveryVO.from(result);
    }

    /**
     * 查看近期落入死信池的脱敏快照列表
     *
     * @return 死信摘要视图列表
     */
    public List<DeadLetterSummaryVO> listDeadLetters() {
        return auditStore.listDeadLetters();
    }

    /**
     * 从死信池提取原始 {@code payloadJson} 并通过 {@link WebhookDeliveryRequest#ofRaw} 执行无损重放
     *
     * @param request 重放请求
     * @return 重放投递回执视图
     */
    public WebhookDeliveryVO replayDeadLetter(DeadLetterReplayRequest request) {
        WebhookDeadLetter dlq = auditStore.findDeadLetter(request.getDeliveryId());
        BusinessAssert.notNull(dlq, WebhookResultCode.INVALID_PARAMETER);

        String targetUrl = resolveDefaultUrl(request.getTargetUrl(), "/receiver/ok");
        String primary = resolveDefaultSecret(request.getPrimarySecret());
        WebhookSecret secret = StringUtils.hasText(request.getSecondarySecret())
                ? WebhookSecret.of(primary, request.getSecondarySecret())
                : WebhookSecret.of(primary);

        WebhookEndpoint recoveryEndpoint = WebhookEndpoint.builder()
                .endpointId(dlq.getEndpointId() != null ? dlq.getEndpointId() : "ep-dlq-recovery")
                .url(targetUrl)
                .secret(secret)
                .build();

        WebhookDeliveryRequest replayRequest = WebhookDeliveryRequest.builder()
                .endpoint(recoveryEndpoint)
                .eventId(dlq.getEventId())
                .eventType(dlq.getEventType())
                .tenantId(dlq.getTenantId())
                .rawPayload(dlq.getPayloadJson())
                .attempt(dlq.getAttempt() + 1)
                .maxAttempts(dlq.getMaxAttempts() + 1)
                .build();
        return WebhookDeliveryVO.from(webhookTemplate.deliver(replayRequest));
    }

    private WebhookEndpoint buildOrderPaidEndpoint(OrderPaidDeliveryRequest request, String fallbackPath) {
        WebhookEndpoint.Builder builder = WebhookEndpoint.builder()
                .endpointId(StringUtils.hasText(request.getEndpointId()) ? request.getEndpointId() : "ep-order-gateway")
                .url(resolveDefaultUrl(request.getTargetUrl(), fallbackPath))
                .secret(resolveDefaultSecret(request.getSecret()));
        if (StringUtils.hasText(request.getPartnerAuthToken())) {
            builder.customHeader("Authorization", "Bearer " + request.getPartnerAuthToken());
        }
        return builder.build();
    }

    private static WebhookEventEnvelope<Map<String, Object>> buildOrderPaidEnvelope(String orderNo,
                                                                                    Long amountFen,
                                                                                    String tenantId) {
        Map<String, Object> data = new LinkedHashMap<>(3);
        data.put("orderNo", orderNo);
        data.put("amountFen", amountFen);
        data.put("currency", "CNY");
        return WebhookEventEnvelope.<Map<String, Object>>builder()
                .eventType("order.paid")
                .tenantId(tenantId)
                .apiVersion("2026-12-01")
                .data(data)
                .metadata(Map.of("source", "checkout-service"))
                .build();
    }

    private String resolveDefaultUrl(String customUrl, String defaultPath) {
        if (StringUtils.hasText(customUrl)) {
            return customUrl.trim();
        }
        EmbeddedWebhookReceiverServer server = receiverServerProvider.getIfAvailable();
        if (server != null) {
            return server.getUrl(defaultPath);
        }
        if (StringUtils.hasText(configuredReceiverBaseUrl)) {
            String base = configuredReceiverBaseUrl.endsWith("/")
                    ? configuredReceiverBaseUrl.substring(0, configuredReceiverBaseUrl.length() - 1)
                    : configuredReceiverBaseUrl;
            String normalizedPath = defaultPath.startsWith("/") ? defaultPath : "/" + defaultPath;
            return base + normalizedPath;
        }
        throw new BusinessException(WebhookResultCode.ENDPOINT_URL_INVALID,
                "local 模式下请配置 sample.webhook.receiver-base-url 或显式传入 targetUrl");
    }

    private String resolveDefaultSecret(String customSecret) {
        return StringUtils.hasText(customSecret) ? customSecret.trim() : configuredDefaultSecret;
    }

    private static void awaitReceiverIncrement(EmbeddedWebhookReceiverServer server, int beforeCount, long timeoutMs) {
        if (server == null) {
            return;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (server.getReceivedCount() > beforeCount) {
                return;
            }
            sleepQuietly(20L);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
