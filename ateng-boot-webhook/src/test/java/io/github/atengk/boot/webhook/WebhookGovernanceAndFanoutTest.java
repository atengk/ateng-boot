package io.github.atengk.boot.webhook;

import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.enums.WebhookJitterMode;
import io.github.atengk.boot.webhook.event.WebhookDeadLetterEvent;
import io.github.atengk.boot.webhook.event.WebhookDeliveredEvent;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.metrics.WebhookMetricsRecorder;
import io.github.atengk.boot.webhook.model.WebhookDeadLetter;
import io.github.atengk.boot.webhook.model.WebhookDeliveryRequest;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.github.atengk.boot.webhook.model.WebhookEndpoint;
import io.github.atengk.boot.webhook.model.WebhookEventEnvelope;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.retry.WebhookBackoffCalculator;
import io.github.atengk.boot.webhook.spi.WebhookDeadLetterHandler;
import io.github.atengk.boot.webhook.spi.WebhookDeliveryListener;
import io.github.atengk.boot.webhook.spi.WebhookRetryPolicy;
import io.github.atengk.boot.webhook.template.WebhookTemplate;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link WebhookTemplate} 重试策略、监听器、死信 SPI、领域事件、异步/事务后投递与有界批量扇出单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class WebhookGovernanceAndFanoutTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-09T11:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    private MockWebServer server;
    private String callbackUrl;
    private WebhookHttpTransport transport;
    private WebhookProperties properties;
    private ThreadPoolTaskExecutor executor;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start(InetAddress.getLoopbackAddress(), 0);
        callbackUrl = loopbackUrl("/webhook/hook?token=url_secret_abc");

        properties = new WebhookProperties();
        properties.getPool().setConnectTimeout(Duration.ofSeconds(1));
        properties.getPool().setReadTimeout(Duration.ofSeconds(2));
        properties.getPool().setMaxReadTimeout(Duration.ofSeconds(5));
        properties.getSecurity().setHttpAllowedHosts(List.of("127.0.0.1", "localhost"));
        properties.getSecurity().setPrivateAddressAllowedHosts(List.of("127.0.0.1", "localhost"));
        properties.getRetry().setMaxAttempts(4);
        properties.getRetry().setInitialDelay(Duration.ofSeconds(10));
        properties.getRetry().setMultiplier(2.0);
        properties.getRetry().setMaxDelay(Duration.ofMinutes(10));
        properties.getRetry().setMaxRetryAfterDelay(Duration.ofSeconds(90));
        properties.getRetry().setJitterMode(WebhookJitterMode.NONE);

        transport = new WebhookHttpTransport(properties);

        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(16);
        executor.setMaxPoolSize(32);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("webhook-test-");
        executor.setTaskDecorator(new ContextCopyingTaskDecorator());
        executor.initialize();
    }

    @AfterEach
    void tearDown() throws IOException {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
        MDC.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
        if (executor != null) {
            executor.shutdown();
            executor = null;
        }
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
    @DisplayName("状态机与 Retry-After/WebhookRetryPolicy：常规 4xx 与 3xx 直进死信，408/429/503 计算退避并支持自定义策略")
    void shouldApplyRetryPolicyAndPopulateBoundedNextRetryDelay() {
        List<WebhookDeadLetter> deadLetters = new CopyOnWriteArrayList<>();
        WebhookTemplate template = new WebhookTemplate(
                properties,
                new WebhookJsonSerializer(),
                new WebhookSigner(FIXED_CLOCK),
                transport,
                null,
                null,
                new WebhookBackoffCalculator(properties, FIXED_CLOCK),
                WebhookRetryPolicy.defaultPolicy(),
                null,
                deadLetters::add,
                null,
                WebhookMetricsRecorder.noop(),
                executor,
                FIXED_CLOCK
        );

        WebhookEndpoint endpoint = WebhookEndpoint.of(callbackUrl, "whsec_policy_secret");
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("order.created", "ok");

        // 401/403/404/410 非 408/429 4xx 首次即进入死信并触发死信 SPI
        for (int status : new int[]{401, 403, 404, 410}) {
            server.enqueue(new MockResponse().setResponseCode(status).setBody("client-" + status));
            WebhookDeliveryResult r = template.deliver(endpoint, envelope);
            assertThat(r.isDeadLetter()).isTrue();
            assertThat(r.getFailureCategory()).isEqualTo(WebhookFailureCategory.CLIENT_ERROR);
            assertThat(r.getNextRetryDelay()).isNull();
        }
        assertThat(deadLetters).hasSize(4);

        // 408 返回可重试并填充默认第 1 次 10s 退避
        server.enqueue(new MockResponse().setResponseCode(408).setBody("request-timeout"));
        WebhookDeliveryResult r408 = template.deliver(endpoint, envelope);
        assertThat(r408.isRetryableFailure()).isTrue();
        assertThat(r408.getFailureCategory()).isEqualTo(WebhookFailureCategory.TIMEOUT);
        assertThat(r408.getNextRetryDelay()).isEqualTo(Duration.ofSeconds(10));

        // 429 携带 HTTP-Date 且超出 90s 上限时硬钳位到 90s
        server.enqueue(new MockResponse()
                .setResponseCode(429)
                .setHeader("Retry-After", "Wed, 09 Dec 2026 11:10:00 GMT"));
        WebhookDeliveryResult r429 = template.deliver(endpoint, envelope);
        assertThat(r429.isRetryableFailure()).isTrue();
        assertThat(r429.getFailureCategory()).isEqualTo(WebhookFailureCategory.RATE_LIMITED);
        assertThat(r429.getNextRetryDelay()).isEqualTo(Duration.ofSeconds(90));

        // 503 携带秒数 Retry-After: 35 被精确采纳
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "35"));
        WebhookDeliveryResult r503 = template.deliver(endpoint, envelope);
        assertThat(r503.isRetryableFailure()).isTrue();
        assertThat(r503.getNextRetryDelay()).isEqualTo(Duration.ofSeconds(35));

        // 自定义 WebhookRetryPolicy：将 422 视作可重试，而 500 直接进死信
        WebhookRetryPolicy customPolicy = (category, httpStatus) ->
                (httpStatus != null && httpStatus == 422)
                        || (category == WebhookFailureCategory.SERVER_ERROR && (httpStatus == null || httpStatus != 500));
        WebhookTemplate customTemplate = new WebhookTemplate(
                properties,
                new WebhookJsonSerializer(),
                new WebhookSigner(FIXED_CLOCK),
                transport,
                null,
                null,
                new WebhookBackoffCalculator(properties, FIXED_CLOCK),
                customPolicy,
                null,
                deadLetters::add,
                null,
                WebhookMetricsRecorder.noop(),
                executor,
                FIXED_CLOCK
        );

        server.enqueue(new MockResponse().setResponseCode(422));
        WebhookDeliveryResult r422Custom = customTemplate.deliver(endpoint, envelope);
        assertThat(r422Custom.isRetryableFailure()).isTrue();
        assertThat(r422Custom.getNextRetryDelay()).isEqualTo(Duration.ofSeconds(10));

        server.enqueue(new MockResponse().setResponseCode(500));
        WebhookDeliveryResult r500Custom = customTemplate.deliver(endpoint, envelope);
        assertThat(r500Custom.isDeadLetter()).isTrue();
        assertThat(r500Custom.isRetryable()).isFalse();
    }

    @Test
    @DisplayName("多监听器按序回调且异常隔离、死信携带可重放脱敏快照、领域事件受 events.enabled 开关控制")
    void shouldInvokeOrderedListenersIsolateFailuresEmitMaskedDeadLetterAndEvents() {
        List<String> callOrder = new CopyOnWriteArrayList<>();
        WebhookDeliveryListener first = r -> callOrder.add("first:" + r.getStatus().getCode());
        WebhookDeliveryListener failing = r -> {
            callOrder.add("failing");
            throw new IllegalStateException("listener boom");
        };
        WebhookDeliveryListener third = r -> callOrder.add("third:" + r.getEventId());

        List<WebhookDeadLetter> deadLetters = new CopyOnWriteArrayList<>();
        WebhookDeadLetterHandler capturingDlq = deadLetters::add;

        List<Object> publishedEvents = new CopyOnWriteArrayList<>();
        ApplicationEventPublisher publisher = publishedEvents::add;

        WebhookTemplate template = new WebhookTemplate(
                properties,
                new WebhookJsonSerializer(),
                new WebhookSigner(FIXED_CLOCK),
                transport,
                null,
                null,
                new WebhookBackoffCalculator(properties, FIXED_CLOCK),
                WebhookRetryPolicy.defaultPolicy(),
                List.of(first, failing, third),
                capturingDlq,
                publisher,
                WebhookMetricsRecorder.noop(),
                executor,
                FIXED_CLOCK
        );

        WebhookEndpoint endpoint = WebhookEndpoint.builder()
                .endpointId("ep-dlq-1")
                .url(callbackUrl)
                .secret("whsec_top_secret_dlq_key")
                .build();
        WebhookEventEnvelope<Map<String, Object>> envelope = WebhookEventEnvelope.<Map<String, Object>>builder()
                .eventId("evt-dlq-9001")
                .eventType("invoice.voided")
                .timestamp(FIXED_NOW)
                .data(Map.of("invoiceId", "INV-9001"))
                .build();

        // 达到最大重试上限触发死信与双事件
        server.enqueue(new MockResponse().setResponseCode(500).setBody("server crash"));
        WebhookDeliveryResult result = template.deliver(WebhookDeliveryRequest.builder()
                .endpoint(endpoint)
                .envelope(envelope)
                .attempt(4)
                .maxAttempts(4)
                .build());

        assertThat(result.isDeadLetter()).isTrue();
        assertThat(callOrder).containsExactly("first:DEAD_LETTERED", "failing", "third:evt-dlq-9001");
        assertThat(deadLetters).hasSize(1);

        WebhookDeadLetter dlq = deadLetters.get(0);
        assertThat(dlq.getEventId()).isEqualTo("evt-dlq-9001");
        assertThat(dlq.getEventType()).isEqualTo("invoice.voided");
        assertThat(dlq.getEndpointId()).isEqualTo("ep-dlq-1");
        assertThat(dlq.getMaskedTargetUrl()).doesNotContain("url_secret_abc").contains("?***");
        assertThat(dlq.getPayloadJson()).contains("\"eventId\":\"evt-dlq-9001\"", "\"invoiceId\":\"INV-9001\"");
        assertThat(dlq.toString())
                .doesNotContain("whsec_top_secret_dlq_key")
                .doesNotContain("url_secret_abc");

        assertThat(publishedEvents).hasSize(2);
        assertThat(publishedEvents.get(0)).isInstanceOf(WebhookDeliveredEvent.class);
        assertThat(publishedEvents.get(1)).isInstanceOf(WebhookDeadLetterEvent.class);
        assertThat(publishedEvents.get(0).toString()).doesNotContain("whsec_top_secret_dlq_key").doesNotContain("url_secret_abc");
        assertThat(publishedEvents.get(1).toString()).doesNotContain("whsec_top_secret_dlq_key").doesNotContain("url_secret_abc");

        // 死信 payloadJson 可直接无损用于 WebhookDeliveryRequest.ofRaw 重放成功
        server.enqueue(new MockResponse().setResponseCode(200).setBody("replayed"));
        WebhookDeliveryResult replayed = template.deliver(WebhookDeliveryRequest.ofRaw(
                endpoint, dlq.getEventId(), dlq.getEventType(), dlq.getPayloadJson()));
        assertThat(replayed.isSuccess()).isTrue();

        // 关闭 events.enabled 后不再发布领域事件
        publishedEvents.clear();
        WebhookProperties noEventProps = new WebhookProperties();
        noEventProps.setSecurity(properties.getSecurity());
        noEventProps.setPool(properties.getPool());
        noEventProps.setRetry(properties.getRetry());
        noEventProps.getEvents().setEnabled(false);
        WebhookTemplate silentTemplate = new WebhookTemplate(
                noEventProps,
                new WebhookJsonSerializer(),
                new WebhookSigner(FIXED_CLOCK),
                transport,
                null,
                null,
                new WebhookBackoffCalculator(noEventProps, FIXED_CLOCK),
                WebhookRetryPolicy.defaultPolicy(),
                null,
                WebhookDeadLetterHandler.loggingDefault(),
                publisher,
                WebhookMetricsRecorder.noop(),
                executor,
                FIXED_CLOCK
        );
        server.enqueue(new MockResponse().setResponseCode(200));
        silentTemplate.deliver(endpoint, envelope);
        assertThat(publishedEvents).isEmpty();
    }

    @Test
    @DisplayName("deliverAsync 与 deliverAfterCommit：四维上下文仅限本地回调与日志可见，事务回滚零投递，零内部头外泄")
    void shouldPropagateLocalContextAndRespectTransactionCommitOrRollbackWithoutLeakingHeaders() throws Exception {
        CountDownLatch listenerLatch = new CountDownLatch(2);
        List<String> capturedListenerContexts = new CopyOnWriteArrayList<>();
        WebhookDeliveryListener contextListener = result -> {
            capturedListenerContexts.add(
                    Thread.currentThread().getName()
                            + "|" + MDC.get("traceId")
                            + "|" + UserContextHolder.getUserId()
                            + "|" + TenantContextHolder.getTenantId()
            );
            listenerLatch.countDown();
        };

        WebhookTemplate template = new WebhookTemplate(
                properties,
                new WebhookJsonSerializer(),
                new WebhookSigner(FIXED_CLOCK),
                transport,
                null,
                null,
                new WebhookBackoffCalculator(properties, FIXED_CLOCK),
                WebhookRetryPolicy.defaultPolicy(),
                List.of(contextListener),
                WebhookDeadLetterHandler.loggingDefault(),
                null,
                WebhookMetricsRecorder.noop(),
                executor,
                FIXED_CLOCK
        );

        MDC.put("traceId", "trace-tx-888");
        UserContextHolder.setUserId(66001L);
        TenantContextHolder.setTenantId("tenant-internal-only");
        TenantContextHolder.setIgnoreTenant(true);

        WebhookEndpoint endpoint = WebhookEndpoint.of(callbackUrl, "whsec_async_secret");
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("payment.settled", "ok");

        // 1. deliverAsync：异步线程收到本地四维上下文，出站请求头绝不携带内部头
        server.enqueue(new MockResponse().setResponseCode(200));
        CompletableFuture<WebhookDeliveryResult> asyncFuture = template.deliverAsync(endpoint, envelope);
        WebhookDeliveryResult asyncResult = asyncFuture.get(5, TimeUnit.SECONDS);
        assertThat(asyncResult.isSuccess()).isTrue();

        RecordedRequest asyncReq = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(asyncReq).isNotNull();
        for (String forbiddenHeader : WebhookHeaderConstants.FORBIDDEN_INTERNAL_HEADERS) {
            assertThat(asyncReq.getHeader(forbiddenHeader)).isNull();
        }

        // 2. deliverAfterCommit：事务未提交前不发请求，提交后异步投递并携带上下文至本地监听器
        server.enqueue(new MockResponse().setResponseCode(200));
        int requestsBeforeTx = server.getRequestCount();
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        template.deliverAfterCommit(endpoint, envelope);
        assertThat(server.getRequestCount()).isEqualTo(requestsBeforeTx);

        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);

        assertThat(listenerLatch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(capturedListenerContexts).hasSize(2);
        for (String ctx : capturedListenerContexts) {
            assertThat(ctx).startsWith("webhook-test-").endsWith("|trace-tx-888|66001|tenant-internal-only");
        }

        RecordedRequest commitReq = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(commitReq).isNotNull();
        for (String forbiddenHeader : WebhookHeaderConstants.FORBIDDEN_INTERNAL_HEADERS) {
            assertThat(commitReq.getHeader(forbiddenHeader)).isNull();
        }

        // 3. 事务回滚路径：绝对不触发任何投递
        int requestsBeforeRollback = server.getRequestCount();
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        template.deliverAfterCommit(endpoint, envelope);
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        Thread.sleep(150L);
        assertThat(server.getRequestCount()).isEqualTo(requestsBeforeRollback);
    }

    @Test
    @DisplayName("deliverBatch：校验端点上限、单次 JSON 序列化、受控并发上限、输入保序与单端点故障隔离")
    void shouldFanoutBatchWithSingleSerializationBoundedConcurrencyPreservedOrderAndFaultIsolation() {
        AtomicInteger serializeCount = new AtomicInteger(0);
        WebhookJsonSerializer countingSerializer = new WebhookJsonSerializer() {
            @Override
            public byte[] serializeToUtf8Bytes(WebhookEventEnvelope<?> envelope) {
                serializeCount.incrementAndGet();
                return super.serializeToUtf8Bytes(envelope);
            }
        };

        properties.getBatch().setMaxEndpoints(6);
        properties.getBatch().setMaxConcurrency(2);
        WebhookTemplate template = new WebhookTemplate(
                properties,
                countingSerializer,
                new WebhookSigner(FIXED_CLOCK),
                transport,
                null,
                null,
                new WebhookBackoffCalculator(properties, FIXED_CLOCK),
                WebhookRetryPolicy.defaultPolicy(),
                null,
                WebhookDeadLetterHandler.loggingDefault(),
                null,
                WebhookMetricsRecorder.noop(),
                executor,
                FIXED_CLOCK
        );

        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("inventory.changed", "batch-payload");

        // 超过 batch.max-endpoints 立即 Fail-Fast 且 0 序列化
        List<WebhookEndpoint> tooMany = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            tooMany.add(WebhookEndpoint.of(loopbackUrl("/batch/" + i), "whsec_b"));
        }
        assertThatThrownBy(() -> template.deliverBatch(tooMany, envelope))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.BATCH_LIMIT_EXCEEDED.getCode()));
        assertThat(serializeCount.get()).isZero();

        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxObserved = new AtomicInteger(0);
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                String path = request.getPath();
                if (path != null && path.contains("/timeout")) {
                    Thread.sleep(250L);
                    return new MockResponse().setResponseCode(200).setBody("too-late");
                }
                int current = inFlight.incrementAndGet();
                maxObserved.accumulateAndGet(current, Math::max);
                try {
                    if (path != null && path.contains("/slow-ok")) {
                        Thread.sleep(100L);
                        return new MockResponse().setResponseCode(200).setBody("slow-ok");
                    }
                    if (path != null && path.contains("/fast-ok")) {
                        return new MockResponse().setResponseCode(200).setBody("fast-ok");
                    }
                    if (path != null && path.contains("/server-err")) {
                        return new MockResponse().setResponseCode(500).setBody("err-500");
                    }
                    return new MockResponse().setResponseCode(202).setBody("accepted");
                } finally {
                    // 在返回 MockResponse 给客户端前严格递减，建立严格的因果偏序，消除收尾并发假象
                    inFlight.decrementAndGet();
                }
            }
        });

        // 1. 纯并发上限实证：5 个 100ms 慢端点扇出，真实在途并发数严格受限且真实并发达到 maxConcurrency=2
        List<WebhookEndpoint> concurrentEndpoints = List.of(
                WebhookEndpoint.builder().endpointId("conc-0").url(loopbackUrl("/slow-ok?i=0")).secret("whsec_c0").build(),
                WebhookEndpoint.builder().endpointId("conc-1").url(loopbackUrl("/slow-ok?i=1")).secret("whsec_c1").build(),
                WebhookEndpoint.builder().endpointId("conc-2").url(loopbackUrl("/slow-ok?i=2")).secret("whsec_c2").build(),
                WebhookEndpoint.builder().endpointId("conc-3").url(loopbackUrl("/slow-ok?i=3")).secret("whsec_c3").build(),
                WebhookEndpoint.builder().endpointId("conc-4").url(loopbackUrl("/slow-ok?i=4")).secret("whsec_c4").build()
        );
        List<WebhookDeliveryResult> concurrentResults = template.deliverBatch(concurrentEndpoints, envelope);
        assertThat(serializeCount.get()).isEqualTo(1);
        assertThat(maxObserved.get()).isEqualTo(2);
        assertThat(concurrentResults).extracting(WebhookDeliveryResult::getEndpointId)
                .containsExactly("conc-0", "conc-1", "conc-2", "conc-3", "conc-4");
        assertThat(concurrentResults).allMatch(WebhookDeliveryResult::isSuccess);

        // 2. 混合故障隔离与严格保序验证：单次序列化 + 慢/快/SSRF/500/超时混合互不传染
        serializeCount.set(0);
        List<WebhookEndpoint> endpoints = List.of(
                WebhookEndpoint.builder().endpointId("ep-0").url(loopbackUrl("/slow-ok")).secret("whsec_0").build(),
                WebhookEndpoint.builder().endpointId("ep-1").url(loopbackUrl("/fast-ok")).secret("whsec_1").build(),
                WebhookEndpoint.builder().endpointId("ep-2").url("http://forbidden.example.com/hook").secret("whsec_2").build(),
                WebhookEndpoint.builder().endpointId("ep-3").url(loopbackUrl("/server-err")).secret("whsec_3").build(),
                WebhookEndpoint.builder().endpointId("ep-4").url(loopbackUrl("/timeout")).secret("whsec_4").readTimeout(Duration.ofMillis(60)).build(),
                WebhookEndpoint.builder().endpointId("ep-5").url(loopbackUrl("/accepted-ok")).secret("whsec_5").build()
        );

        List<WebhookDeliveryResult> results = template.deliverBatch(endpoints, envelope);

        assertThat(serializeCount.get()).isEqualTo(1);
        assertThat(results).hasSize(6);
        assertThat(results).extracting(WebhookDeliveryResult::getEndpointId)
                .containsExactly("ep-0", "ep-1", "ep-2", "ep-3", "ep-4", "ep-5");

        assertThat(results.get(0).isSuccess()).isTrue();
        assertThat(results.get(0).getResponseBodySnippet()).isEqualTo("slow-ok");

        assertThat(results.get(1).isSuccess()).isTrue();
        assertThat(results.get(1).getResponseBodySnippet()).isEqualTo("fast-ok");

        assertThat(results.get(2).isDeadLetter()).isTrue();
        assertThat(results.get(2).getFailureCategory()).isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);

        assertThat(results.get(3).isRetryableFailure()).isTrue();
        assertThat(results.get(3).getFailureCategory()).isEqualTo(WebhookFailureCategory.SERVER_ERROR);

        assertThat(results.get(4).isRetryableFailure()).isTrue();
        assertThat(results.get(4).getFailureCategory()).isEqualTo(WebhookFailureCategory.TIMEOUT);

        assertThat(results.get(5).isSuccess()).isTrue();
        assertThat(results.get(5).getHttpStatus()).isEqualTo(202);
    }

    private String loopbackUrl(String path) {
        return "http://127.0.0.1:" + server.getPort() + path;
    }
}
