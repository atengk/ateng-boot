package io.github.atengk.boot.realtime.session;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.annotation.RealtimeAction;
import io.github.atengk.boot.realtime.dispatcher.RealtimeMessageDispatcher;
import io.github.atengk.boot.realtime.dispatcher.RealtimeMessageListener;
import io.github.atengk.boot.realtime.enums.BufferOverflowPolicy;
import io.github.atengk.boot.realtime.enums.CoalesceMode;
import io.github.atengk.boot.realtime.enums.CoalesceOverflowPolicy;
import io.github.atengk.boot.realtime.enums.EvictionPolicy;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.ratelimit.RateLimitDecision;
import io.github.atengk.boot.realtime.ratelimit.SessionRateLimiter;
import io.github.atengk.boot.realtime.sse.AtengSseController;
import io.github.atengk.boot.realtime.sse.AtengSseEmitter;
import io.github.atengk.boot.realtime.sse.SseStreamHelper;
import io.github.atengk.boot.realtime.template.RealtimeCoalescer;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketSessionDecorator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.mock.http.MockHttpOutputMessage;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.SessionLimitExceededException;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 会话引擎、背压装饰器、单调限流、SSE 防缓冲、上行分发泛型/异步与合流器对抗测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("会话引擎、传输背压、限流、SSE 与分发合流对抗测试")
class RealtimeSessionTransportHardeningTest {

    @AfterEach
    void cleanContext() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
        RealtimeSessionContextHolder.clear();
    }

    @Test
    @DisplayName("SessionKey 构造期拦截冒号、控制字符与超长输入，保障 format/parse 严格可逆")
    void testSessionKeyStrictValidation() {
        assertThatThrownBy(() -> SessionKey.of("u1", "pc:evil", "c1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SessionKey.of("u1", "pc", "c1:evil"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SessionKey.of("u1\r\n", "pc", "c1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SessionKey.of("u1", "pc", "a".repeat(200)))
                .isInstanceOf(IllegalArgumentException.class);

        SessionKey valid = SessionKey.of("tenant:u1", "pc", "c-1");
        assertThat(SessionKey.parse(valid.format())).isEqualTo(valid);
    }

    @Test
    @DisplayName("SessionManager 并发配额分段锁、全局上限、LRU/FIFO 驱逐与实例级 CAS 注销防重连误删")
    void testSessionManagerConcurrentQuotaLruAndInstanceCas() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getSession().setMaxConnectionsPerUser(2);
        props.getSession().setMaxTotalConnections(5);
        props.getSession().setEvictionPolicy(EvictionPolicy.LRU);
        RealtimeSessionManager manager = new RealtimeSessionManager(props);

        // 1. LRU 驱逐按 lastActiveTime 而非 createdTime
        WebSocketSession ws1 = mockOpenWs("ws-1");
        WebSocketSession ws2 = mockOpenWs("ws-2");
        WebSocketSession ws3 = mockOpenWs("ws-3");
        RealtimeSession s1 = RealtimeSession.ofWebSocket(SessionKey.of("u-lru", "pc", "c1"), ws1);
        RealtimeSession s2 = RealtimeSession.ofWebSocket(SessionKey.of("u-lru", "pc", "c2"), ws2);
        RealtimeSession s3 = RealtimeSession.ofWebSocket(SessionKey.of("u-lru", "pc", "c3"), ws3);
        ReflectionTestUtils.setField(s1, "createdTime", 1000L);
        ReflectionTestUtils.setField(s1, "lastActiveTime", 5000L); // 创建最早但最近活跃
        ReflectionTestUtils.setField(s2, "createdTime", 2000L);
        ReflectionTestUtils.setField(s2, "lastActiveTime", 2000L); // 最近最久未活跃，应被 LRU 淘汰
        manager.registerSession(s1);
        manager.registerSession(s2);
        manager.registerSession(s3);
        assertThat(manager.containsSession(s1.getSessionKey())).isTrue();
        assertThat(manager.containsSession(s2.getSessionKey())).isFalse();
        assertThat(manager.containsSession(s3.getSessionKey())).isTrue();

        // 2. 实例级 CAS 注销：同 SessionKey 被新实例替换后，旧连接迟到的 removeSession 绝不误删新连接
        RealtimeSession s1Reconnected = RealtimeSession.ofWebSocket(s1.getSessionKey(), mockOpenWs("ws-1-new"));
        manager.registerSession(s1Reconnected);
        assertThat(manager.removeSession(s1.getSessionKey(), s1, CloseStatus.NORMAL)).isNull();
        assertThat(manager.getSession(s1.getSessionKey())).isSameAs(s1Reconnected);

        // 3. 高并发争抢注册严格守住 maxTotalConnections=5 上限
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return manager.registerSession(
                            RealtimeSession.ofWebSocket(SessionKey.of("u-conc-" + idx, "pc", "c-" + idx), mockOpenWs("w-" + idx)));
                }));
            }
            start.countDown();
            for (Future<Boolean> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
            assertThat(manager.getOnlineCount()).isLessThanOrEqualTo(5);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("AtengWebSocketSessionDecorator 发送异常与关闭时缓冲字节守恒非负，超时触发 SessionLimitExceededException")
    void testDecoratorBufferNonNegativeAndSendTimeLimit() throws Exception {
        WebSocketSession delegate = mockOpenWs("ws-dec");
        doThrow(new IOException("broken pipe")).when(delegate).sendMessage(any());

        AtengWebSocketSessionDecorator decorator = new AtengWebSocketSessionDecorator(
                delegate, 1000, 1024, BufferOverflowPolicy.CLOSE);
        assertThatThrownBy(() -> decorator.sendMessage(new TextMessage("hello")))
                .isInstanceOf(IOException.class);
        assertThat(decorator.getBufferSize()).isEqualTo(0);

        // 模拟单次发送耗时超过 sendTimeLimit (50ms)
        WebSocketSession slowDelegate = mockOpenWs("ws-slow");
        doAnswer(inv -> {
            Thread.sleep(90);
            return null;
        }).when(slowDelegate).sendMessage(any());
        AtengWebSocketSessionDecorator slowDecorator = new AtengWebSocketSessionDecorator(
                slowDelegate, 50, 1024, BufferOverflowPolicy.CLOSE);
        assertThatThrownBy(() -> slowDecorator.sendMessage(new TextMessage("slow-msg")))
                .isInstanceOf(SessionLimitExceededException.class);
        assertThat(slowDecorator.getBufferSize()).isEqualTo(0);
    }

    @Test
    @DisplayName("SessionRateLimiter 被拒帧不污染下秒窗口、违规衰减窗口防洗白，且独立心跳频控拦截 Ping 洪泛")
    void testRateLimiterNoPollutionDecayAndPingFlood() {
        AtomicLong clock = new AtomicLong(10_000L);
        SessionRateLimiter limiter = new SessionRateLimiter(2, 3, 2, Duration.ofSeconds(10), clock::get);

        assertThat(limiter.tryAcquire()).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(limiter.tryAcquire()).isEqualTo(RateLimitDecision.ALLOWED);
        // 连续 2 次违规 (不计入 currentCount)
        assertThat(limiter.tryAcquire()).isEqualTo(RateLimitDecision.WARNING);
        assertThat(limiter.tryAcquire()).isEqualTo(RateLimitDecision.WARNING);
        assertThat(limiter.getConsecutiveViolations()).isEqualTo(2);

        // 推进 2.0s（跨完整窗口但未满 10s 衰减窗口）：下秒合法请求不受之前被拒帧污染，但违规计数不洗白归零
        clock.addAndGet(2_000L);
        assertThat(limiter.tryAcquire()).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(limiter.tryAcquire()).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(limiter.getConsecutiveViolations()).isEqualTo(2);
        // 第 3 次违规立即触发 CLOSE
        assertThat(limiter.tryAcquire()).isEqualTo(RateLimitDecision.CLOSE);

        // 独立心跳频控防 Ping 洪泛
        clock.addAndGet(20_000L);
        assertThat(limiter.tryAcquirePing()).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(limiter.tryAcquirePing()).isEqualTo(RateLimitDecision.ALLOWED);
        assertThat(limiter.tryAcquirePing()).isEqualTo(RateLimitDecision.WARNING);
        assertThat(limiter.tryAcquirePing()).isEqualTo(RateLimitDecision.WARNING);
        assertThat(limiter.tryAcquirePing()).isEqualTo(RateLimitDecision.CLOSE);
    }

    @Test
    @DisplayName("AtengSseEmitter 注入反代防缓冲响应头、CRLF 清洗、配额超限 429 与客户端断连识别")
    void testSseEmitterHeadersCrlfQuota429AndClientAbort() {
        // 1. AtengSseEmitter 注入 UTF-8 与防反代缓冲头
        AtengSseEmitter emitter = (AtengSseEmitter) SseStreamHelper.create(Duration.ofSeconds(30));
        ServerHttpResponse mockResp = mock(ServerHttpResponse.class);
        HttpHeaders headers = new HttpHeaders();
        when(mockResp.getHeaders()).thenReturn(headers);
        ReflectionTestUtils.invokeMethod(emitter, "extendResponse", mockResp);
        assertThat(headers.getFirst("X-Accel-Buffering")).isEqualTo("no");
        assertThat(headers.getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-cache", "no-transform");
        assertThat(headers.getFirst(HttpHeaders.CONTENT_TYPE)).contains("text/event-stream").contains("UTF-8");

        // 2. CRLF 注入清洗：通过 SseStreamHelper 发送含 \r\n 的事件名与 ID，验证输出事件块不含注入换行
        SseEmitter capturingEmitter = mock(SseEmitter.class);
        StringBuilder rendered = new StringBuilder();
        try {
            doAnswer(inv -> {
                SseEmitter.SseEventBuilder builder = inv.getArgument(0);
                for (org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
                    rendered.append(part.getData());
                }
                return null;
            }).when(capturingEmitter).send(any(SseEmitter.SseEventBuilder.class));
        } catch (IOException ignored) {
        }
        assertThat(SseStreamHelper.sendEvent(capturingEmitter, "evt\r\ndata:injected", "ok")).isTrue();
        assertThat(rendered.toString()).doesNotContain("evt\r\ndata:injected");
        assertThat(SseStreamHelper.isClientAbortException(new AsyncRequestNotUsableException("closed"))).isTrue();

        // 3. 配额超限返回 HTTP 429
        RealtimeProperties props = new RealtimeProperties();
        props.getAuth().setAllowAnonymous(true);
        props.getSession().setMaxTotalConnections(1);
        RealtimeSessionManager manager = new RealtimeSessionManager(props);
        AtengSseController controller = new AtengSseController(props, manager);
        HttpServletRequest req = mock(HttpServletRequest.class);
        assertThat(controller.connect("c1", null, null, null, req)).isNotNull();
        assertThatThrownBy(() -> controller.connect("c2", null, null, null, req))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }

    @Test
    @DisplayName("Dispatcher 启动期 Fail-Fast、泛型 List<DTO> 级联校验、异步 Action 上下文透传与 $subscribe 群组上限")
    void testDispatcherFailFastGenericsAsyncContextAndSubscribeLimit() throws Exception {
        // 1. 保留 $ 前缀启动期 Fail-Fast
        GenericApplicationContext badCtx = new GenericApplicationContext();
        badCtx.registerBean("badService", ReservedEventService.class, ReservedEventService::new);
        badCtx.refresh();
        RealtimeMessageDispatcher badDispatcher = new RealtimeMessageDispatcher(
                new StaticListableBeanFactory().getBeanProvider(RealtimeMessageListener.class));
        badDispatcher.setApplicationContext(badCtx);
        assertThatThrownBy(badDispatcher::afterSingletonsInstantiated).isInstanceOf(IllegalStateException.class);
        badCtx.close();

        // 2. 泛型 List<BatchItem> 反序列化 + 级联 @Valid + @RealtimeAction(async=true) 透传 RealtimeSessionContextHolder
        RealtimeSessionAsyncContextSnapshotProvider snapshotProvider = new RealtimeSessionAsyncContextSnapshotProvider();
        AsyncContext.registerSnapshotProvider(snapshotProvider);
        ExecutorService asyncPool = Executors.newSingleThreadExecutor();
        GenericApplicationContext ctx = new GenericApplicationContext();
        try {
            HardenedActionService svc = new HardenedActionService();
            ctx.registerBean("hardenedActionService", HardenedActionService.class, () -> svc);
            ctx.refresh();

            RealtimeProperties props = new RealtimeProperties();
            props.getGroup().setClientSubscribeEnabled(true);
            props.getGroup().setMaxGroupsPerSession(1);
            RealtimeGroupManager gm = new RealtimeGroupManager();
            StaticListableBeanFactory bf = new StaticListableBeanFactory();
            bf.addBean("gm", gm);
            bf.addBean("groupAuth", (io.github.atengk.boot.realtime.group.RealtimeGroupAuthProvider) (s, gid) -> true);

            RealtimeMessageDispatcher dispatcher = new RealtimeMessageDispatcher(
                    bf.getBeanProvider(RealtimeMessageListener.class),
                    null, props,
                    bf.getBeanProvider(RealtimeGroupManager.class),
                    bf.getBeanProvider(io.github.atengk.boot.realtime.group.RealtimeGroupAuthProvider.class),
                    asyncPool,
                    null
            );
            dispatcher.setApplicationContext(ctx);
            dispatcher.afterSingletonsInstantiated();

            WebSocketSession ws = mockOpenWs("ws-disp");
            RealtimeSession session = RealtimeSession.ofWebSocket(SessionKey.of("u-disp", "pc", "c1"), ws, 77L, new HashMap<>());

            // 泛型 List<BatchItem> 合法载荷
            RealtimeMessage<List<Map<String, Object>>> validBatch = RealtimeMessage.of(
                    "req-1", "batch:submit", List.of(Map.of("name", "alpha"), Map.of("name", "beta")));
            assertThat(dispatcher.dispatch(session, validBatch)).isTrue();
            assertThat(svc.receivedNames).containsExactly("alpha", "beta");

            // 泛型 List<BatchItem> 元素空名称触发级联 @Valid 拦截（返回 true 表示已由分发器回发 400 校验错误帧，严禁进入业务方法）
            RealtimeMessage<List<Map<String, Object>>> invalidBatch = RealtimeMessage.of(
                    "req-2", "batch:submit", List.of(Map.of("name", "   ")));
            assertThat(dispatcher.dispatch(session, invalidBatch)).isTrue();
            assertThat(svc.receivedNames).containsExactly("alpha", "beta");
            org.mockito.Mockito.verify(ws).sendMessage(org.mockito.ArgumentMatchers.argThat(
                    m -> m instanceof TextMessage tm && tm.getPayload().contains("400")));

            // @RealtimeAction(async = true) 异步执行并透传 Session/User/Tenant/MDC（含 CRLF 的污点 traceId 直接丢弃并重生成干净 UUID 防日志注入）
            RealtimeMessage<String> asyncMsg = RealtimeMessage.of("req-async", "async:work", "go");
            asyncMsg.setTraceId("safe-trace\r\nFAKE_LOG");
            assertThat(dispatcher.dispatch(session, asyncMsg)).isTrue();
            assertThat(svc.asyncLatch.await(5, TimeUnit.SECONDS)).isTrue();
            String captured = svc.asyncCaptured.get();
            assertThat(captured)
                    .startsWith("u-disp|77|")
                    .endsWith("|true")
                    .doesNotContain("FAKE_LOG")
                    .doesNotContain("\r")
                    .doesNotContain("\n");

            // $subscribe 超过 maxGroupsPerSession=1 拒绝第二组（返回 true 表示已由内置协议处理并回发错误帧，目标群组保持为空）
            assertThat(dispatcher.dispatch(session, RealtimeMessage.of("sub-1", "$subscribe", Map.of("groupId", "room-1")))).isTrue();
            assertThat(gm.getGroupSessions("room-1")).contains(session.getSessionKey());
            assertThat(dispatcher.dispatch(session, RealtimeMessage.of("sub-2", "$subscribe", Map.of("groupId", "room-2")))).isTrue();
            assertThat(gm.getGroupSessions("room-2")).isEmpty();
        } finally {
            AsyncContext.unregisterSnapshotProvider(snapshotProvider);
            asyncPool.shutdownNow();
            ctx.close();
        }
    }

    @Test
    @DisplayName("RealtimeCoalescer 容忍 MICRO_BATCH null 元素、保留全 droppable 标记并支持 FLUSH_OLDEST 溢出冲刷")
    void testCoalescerNullBatchElementDroppableAndFlushOldest() {
        RealtimeProperties props = new RealtimeProperties();
        props.getCoalesce().setWindow(Duration.ofSeconds(10));
        props.getCoalesce().setMaxPendingKeys(2);
        props.getCoalesce().setOverflowPolicy(CoalesceOverflowPolicy.FLUSH_OLDEST);

        List<RealtimeMessage<?>> emitted = new CopyOnWriteArrayList<>();
        RealtimeCoalescer coalescer = new RealtimeCoalescer(props, (g, m) -> emitted.add(m), null);

        // 1. MICRO_BATCH 包含 null 元素且全部 droppable=true -> 零 NPE 且保留 droppable=true
        coalescer.submit("g1", "k1", RealtimeMessage.ofDroppable("tick", null), CoalesceMode.MICRO_BATCH);
        coalescer.submit("g1", "k1", RealtimeMessage.ofDroppable("tick", "v2"), CoalesceMode.MICRO_BATCH);
        // 2. 填满第 2 个键后再提交第 3 个键 -> FLUSH_OLDEST 应立即冲刷 k1 而非静默丢弃
        coalescer.submit("g1", "k2", RealtimeMessage.of("tick", "k2v"), CoalesceMode.LATEST_ONLY);
        coalescer.submit("g1", "k3", RealtimeMessage.of("tick", "k3v"), CoalesceMode.LATEST_ONLY);

        assertThat(emitted).hasSize(1);
        assertThat(emitted.get(0).isDroppableFlag()).isTrue();
        @SuppressWarnings("unchecked")
        List<Object> batchData = (List<Object>) emitted.get(0).getData();
        assertThat(batchData).containsExactly(null, "v2");
    }

    private static WebSocketSession mockOpenWs(String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.getId()).thenReturn(id);
        when(ws.isOpen()).thenReturn(true);
        return ws;
    }

    @Data
    static class BatchItem {
        @NotBlank(message = "name must not be blank")
        private String name;
    }

    static class ReservedEventService {
        @RealtimeAction("$evil")
        public void forbidden() {
        }
    }

    static class HardenedActionService {
        final List<String> receivedNames = new CopyOnWriteArrayList<>();
        final CountDownLatch asyncLatch = new CountDownLatch(1);
        final AtomicReference<String> asyncCaptured = new AtomicReference<>();

        @RealtimeAction("batch:submit")
        public void onBatch(@Valid List<BatchItem> items) {
            for (BatchItem item : items) {
                receivedNames.add(item.getName());
            }
        }

        @RealtimeAction(value = "async:work", async = true)
        public void onAsync(String data) {
            asyncCaptured.set(
                    UserContextHolder.getUserId() + "|"
                            + TenantContextHolder.getTenantIdAsLong() + "|"
                            + MDC.get("traceId") + "|"
                            + (RealtimeSessionContextHolder.getSession() != null)
            );
            asyncLatch.countDown();
        }
    }
}
