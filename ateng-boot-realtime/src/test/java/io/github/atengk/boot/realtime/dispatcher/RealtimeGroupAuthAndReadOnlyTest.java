package io.github.atengk.boot.realtime.dispatcher;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.annotation.RealtimeAction;
import io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration;
import io.github.atengk.boot.realtime.group.RealtimeGroupAuthProvider;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionContextHolder;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 客户端群组订阅鉴权 SPI、Zero-Servlet 权限上下文与只读端点防护测试（Slice 6-7）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("群组订阅鉴权、权限上下文与只读防护测试")
class RealtimeGroupAuthAndReadOnlyTest {

    @AfterEach
    void tearDown() {
        RealtimeSessionContextHolder.clear();
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("默认关闭 clientSubscribeEnabled 且即使开启若无 RealtimeGroupAuthProvider 也坚持 Fail-Closed 拒绝入群")
    void testSubscribeDisabledByDefaultAndFailClosedWithoutProvider() throws Exception {
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        StaticListableBeanFactory emptyBf = new StaticListableBeanFactory();

        // 1. 默认 clientSubscribeEnabled = false
        RealtimeProperties defaultProps = new RealtimeProperties();
        RealtimeMessageDispatcher dispatcher1 = new RealtimeMessageDispatcher(
                emptyBf.getBeanProvider(RealtimeMessageListener.class),
                emptyBf.getBeanProvider(RealtimeActionInterceptor.class),
                defaultProps,
                emptyBf.getBeanProvider(RealtimeGroupManager.class),
                emptyBf.getBeanProvider(RealtimeGroupAuthProvider.class)
        );
        StaticListableBeanFactory gmBf = new StaticListableBeanFactory();
        gmBf.addBean("groupManager", groupManager);
        dispatcher1 = new RealtimeMessageDispatcher(
                emptyBf.getBeanProvider(RealtimeMessageListener.class),
                emptyBf.getBeanProvider(RealtimeActionInterceptor.class),
                defaultProps,
                gmBf.getBeanProvider(RealtimeGroupManager.class),
                emptyBf.getBeanProvider(RealtimeGroupAuthProvider.class)
        );

        WebSocketSession ws1 = mockOpenWs("ws-sub-1");
        RealtimeSession session1 = RealtimeSession.ofWebSocket(SessionKey.of("u1", "pc", "c1"), ws1, 1L, new HashMap<>());
        dispatcher1.dispatch(session1, RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, "room:1"));

        RealtimeMessage<?> reply1 = captureLastSentJson(ws1);
        assertThat(reply1.getEvent()).isEqualTo("$subscribe:reply");
        Result<?> res1 = JsonUtil.parseObject(JsonUtil.toJsonString(reply1.getData()), Result.class);
        assertThat(res1.getCode()).isEqualTo(403);
        assertThat(groupManager.getGroupSessions("room:1")).isEmpty();

        // 2. 开启 clientSubscribeEnabled=true，但未提供 RealtimeGroupAuthProvider -> Fail-Closed
        RealtimeProperties enabledProps = new RealtimeProperties();
        enabledProps.getGroup().setClientSubscribeEnabled(true);
        RealtimeMessageDispatcher dispatcher2 = new RealtimeMessageDispatcher(
                emptyBf.getBeanProvider(RealtimeMessageListener.class),
                emptyBf.getBeanProvider(RealtimeActionInterceptor.class),
                enabledProps,
                gmBf.getBeanProvider(RealtimeGroupManager.class),
                emptyBf.getBeanProvider(RealtimeGroupAuthProvider.class)
        );

        WebSocketSession ws2 = mockOpenWs("ws-sub-2");
        RealtimeSession session2 = RealtimeSession.ofWebSocket(SessionKey.of("u2", "pc", "c2"), ws2, 1L, new HashMap<>());
        dispatcher2.dispatch(session2, RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, "room:1"));

        RealtimeMessage<?> reply2 = captureLastSentJson(ws2);
        assertThat(reply2.getEvent()).isEqualTo("$subscribe:reply");
        Result<?> res2 = JsonUtil.parseObject(JsonUtil.toJsonString(reply2.getData()), Result.class);
        assertThat(res2.getCode()).isEqualTo(403);
        assertThat(groupManager.getGroupSessions("room:1")).isEmpty();

        // 3. 服务端受信任 API RealtimeTemplate.joinGroup 不受客户端开关限制，始终直通
        RealtimeTemplate template = new RealtimeTemplate(new RealtimeSessionManager(defaultProps), groupManager, defaultProps);
        assertThat(template.joinGroup("room:99", session1.getSessionKey())).isTrue();
        assertThat(groupManager.getGroupSessions("room:99")).containsExactly(session1.getSessionKey());
    }

    @Test
    @DisplayName("自定义 RealtimeGroupAuthProvider 基于 Zero-Servlet Scopes 审批 $subscribe / $unsubscribe")
    void testCustomGroupAuthProviderApprovesAndRejectsByScopes() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getGroup().setClientSubscribeEnabled(true);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();

        RealtimeGroupAuthProvider authProvider = new RealtimeGroupAuthProvider() {
            @Override
            public boolean canJoin(RealtimeSession session, String groupId) {
                return session.hasScope("screen:view") && ("screen:" + session.getTenantId()).equals(groupId);
            }

            @Override
            public boolean canLeave(RealtimeSession session, String groupId) {
                return !"locked:group".equals(groupId);
            }
        };

        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("groupManager", groupManager);
        bf.addBean("groupAuthProvider", authProvider);
        RealtimeMessageDispatcher dispatcher = new RealtimeMessageDispatcher(
                bf.getBeanProvider(RealtimeMessageListener.class),
                bf.getBeanProvider(RealtimeActionInterceptor.class),
                props,
                bf.getBeanProvider(RealtimeGroupManager.class),
                bf.getBeanProvider(RealtimeGroupAuthProvider.class)
        );

        Map<String, Object> allowedAttrs = new HashMap<>();
        allowedAttrs.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "share_ticket");
        allowedAttrs.put(AtengWebSocketHandler.SCOPES_ATTR, Set.of("screen:view"));
        allowedAttrs.put(AtengWebSocketHandler.ROLES_ATTR, Set.of("viewer"));
        allowedAttrs.put(AtengWebSocketHandler.PERMISSIONS_ATTR, Set.of("screen:read"));
        WebSocketSession wsOk = mockOpenWs("ws-ok");
        RealtimeSession okSession = RealtimeSession.ofWebSocket(SessionKey.of("guest", "screen", "c-ok"), wsOk, 100L, allowedAttrs);

        // 1. 合法订阅
        dispatcher.dispatch(okSession, RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, Map.of("groupId", "screen:100")));
        assertThat(groupManager.getGroupSessions("screen:100")).containsExactly(okSession.getSessionKey());
        RealtimeMessage<?> subOkReply = captureLastSentJson(wsOk);
        assertThat(subOkReply.getEvent()).isEqualTo("$subscribe:reply");
        Result<?> subOkRes = JsonUtil.parseObject(JsonUtil.toJsonString(subOkReply.getData()), Result.class);
        assertThat(subOkRes.getCode()).isEqualTo(200);

        // 2. 跨租户越权订阅被拒绝
        dispatcher.dispatch(okSession, RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, "screen:999"));
        assertThat(groupManager.getGroupSessions("screen:999")).isEmpty();
        RealtimeMessage<?> subDenyReply = captureLastSentJson(wsOk);
        Result<?> subDenyRes = JsonUtil.parseObject(JsonUtil.toJsonString(subDenyReply.getData()), Result.class);
        assertThat(subDenyRes.getCode()).isEqualTo(403);

        // 3. 合法退群成功，锁定群拒退
        dispatcher.dispatch(okSession, RealtimeMessage.of(RealtimeMessage.EVENT_UNSUBSCRIBE, "screen:100"));
        assertThat(groupManager.getGroupSessions("screen:100")).isEmpty();
        Result<?> unsubOkRes = JsonUtil.parseObject(JsonUtil.toJsonString(captureLastSentJson(wsOk).getData()), Result.class);
        assertThat(unsubOkRes.getCode()).isEqualTo(200);

        dispatcher.dispatch(okSession, RealtimeMessage.of(RealtimeMessage.EVENT_UNSUBSCRIBE, "locked:group"));
        Result<?> unsubDenyRes = JsonUtil.parseObject(JsonUtil.toJsonString(captureLastSentJson(wsOk).getData()), Result.class);
        assertThat(unsubDenyRes.getCode()).isEqualTo(403);
    }

    @Test
    @DisplayName("只读会话放行心跳与允许的 $subscribe，严格拦截业务 @RealtimeAction、Listener 与二进制帧")
    void testReadOnlySessionAllowsPingAndAllowedSubscribeWhileBlockingBusinessWritesAndBinary() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getGroup().setClientSubscribeEnabled(true);
        props.getGroup().setAllowSubscribeOnReadOnly(true);

        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        RealtimeGroupAuthProvider authProvider = (s, g) -> "screen:public".equals(g);
        AtomicBoolean actionInvoked = new AtomicBoolean(false);
        AtomicBoolean listenerInvoked = new AtomicBoolean(false);
        AtomicBoolean binaryInvoked = new AtomicBoolean(false);

        GenericApplicationContext appCtx = new GenericApplicationContext();
        appCtx.registerBean("bizAction", BizActionBean.class, () -> new BizActionBean(actionInvoked));
        appCtx.refresh();

        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("groupManager", groupManager);
        bf.addBean("groupAuthProvider", authProvider);
        bf.addBean("fallbackListener", (RealtimeMessageListener) (s, m) -> listenerInvoked.set(true));
        bf.addBean("binaryListener", (RealtimeBinaryMessageListener) (s, bytes) -> binaryInvoked.set(true));

        RealtimeMessageDispatcher dispatcher = new RealtimeMessageDispatcher(
                bf.getBeanProvider(RealtimeMessageListener.class),
                bf.getBeanProvider(RealtimeActionInterceptor.class),
                props,
                bf.getBeanProvider(RealtimeGroupManager.class),
                bf.getBeanProvider(RealtimeGroupAuthProvider.class)
        );
        dispatcher.setApplicationContext(appCtx);
        dispatcher.afterSingletonsInstantiated();

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        AtengWebSocketHandler handler = new AtengWebSocketHandler(
                sessionManager, dispatcher, props, bf.getBeanProvider(RealtimeBinaryMessageListener.class), null);

        WebSocketSession wsRo = mockOpenWs("ws-ro");
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(AtengWebSocketHandler.SESSION_KEY_ATTR, SessionKey.of("screen-u", "screen", "c-ro"));
        attrs.put(AtengWebSocketHandler.READ_ONLY_ATTR, Boolean.TRUE);
        attrs.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "share_ticket");
        attrs.put(AtengWebSocketHandler.SCOPES_ATTR, Set.of("screen:view"));
        when(wsRo.getAttributes()).thenReturn(attrs);
        handler.afterConnectionEstablished(wsRo);

        // 1. 纯文本心跳与 JSON 心跳均放行
        handler.handleMessage(wsRo, new TextMessage("ping"));
        handler.handleMessage(wsRo, new TextMessage(JsonUtil.toJsonString(RealtimeMessage.ping())));

        // 2. 允许的只读订阅放行入群
        handler.handleMessage(wsRo, new TextMessage(JsonUtil.toJsonString(
                RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, "screen:public"))));
        assertThat(groupManager.getGroupSessions("screen:public")).hasSize(1);

        // 3. @RealtimeAction 写动作与兜底 Listener 均被 403 拦截
        handler.handleMessage(wsRo, new TextMessage(JsonUtil.toJsonString(
                RealtimeMessage.of("biz:write", Map.of("msg", "hack")))));
        handler.handleMessage(wsRo, new TextMessage(JsonUtil.toJsonString(
                RealtimeMessage.of("custom:event", "hello"))));
        assertThat(actionInvoked.get()).isFalse();
        assertThat(listenerInvoked.get()).isFalse();

        // 4. 二进制帧被只读拦截，不到达 RealtimeBinaryMessageListener
        handler.handleMessage(wsRo, new BinaryMessage(ByteBuffer.wrap(new byte[]{1, 2, 3})));
        assertThat(binaryInvoked.get()).isFalse();

        // 5. 关闭 allowSubscribeOnReadOnly=false 后，只读会话连 $subscribe 也拦截 403
        props.getGroup().setAllowSubscribeOnReadOnly(false);
        handler.handleMessage(wsRo, new TextMessage(JsonUtil.toJsonString(
                RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, "screen:public2"))));
        assertThat(groupManager.getGroupSessions("screen:public2")).isEmpty();

        verify(wsRo, atLeastOnce()).sendMessage(any(TextMessage.class));
        appCtx.close();
    }

    @Test
    @DisplayName("RealtimeSessionContextHolder 在业务 Action 与异常分支执行后确定性清理，杜绝 ThreadLocal 泄漏")
    void testSessionContextHolderBoundDuringDispatchAndClearedInFinally() {
        RealtimeProperties props = new RealtimeProperties();
        AtomicReference<RealtimeSession> capturedInAction = new AtomicReference<>();

        GenericApplicationContext appCtx = new GenericApplicationContext();
        appCtx.registerBean("inspectAction", ContextInspectAction.class, () -> new ContextInspectAction(capturedInAction));
        appCtx.refresh();

        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        RealtimeMessageDispatcher dispatcher = new RealtimeMessageDispatcher(
                bf.getBeanProvider(RealtimeMessageListener.class),
                bf.getBeanProvider(RealtimeActionInterceptor.class),
                props,
                bf.getBeanProvider(RealtimeGroupManager.class),
                bf.getBeanProvider(RealtimeGroupAuthProvider.class)
        );
        dispatcher.setApplicationContext(appCtx);
        dispatcher.afterSingletonsInstantiated();

        WebSocketSession ws = mockOpenWs("ws-ctx");
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "ws_ticket");
        attrs.put(AtengWebSocketHandler.SCOPES_ATTR, Set.of("order:read", "order:write"));
        attrs.put(AtengWebSocketHandler.ROLES_ATTR, Set.of("operator"));
        attrs.put(AtengWebSocketHandler.PERMISSIONS_ATTR, Set.of("sys:order:edit"));
        RealtimeSession session = RealtimeSession.ofWebSocket(SessionKey.of("u-ctx", "pc", "c-ctx"), ws, 50L, attrs);

        dispatcher.dispatch(session, RealtimeMessage.of("ctx:check", "ok"));
        assertThat(capturedInAction.get()).isSameAs(session);
        assertThat(capturedInAction.get().hasScope("order:read")).isTrue();
        assertThat(capturedInAction.get().hasAnyScope("admin:all", "order:write")).isTrue();
        assertThat(capturedInAction.get().hasRole("operator")).isTrue();
        assertThat(capturedInAction.get().hasPermission("sys:order:edit")).isTrue();
        assertThat(capturedInAction.get().getAuthType()).isEqualTo("ws_ticket");
        assertThat(RealtimeSessionContextHolder.getSession()).isNull();

        dispatcher.dispatch(session, RealtimeMessage.of("ctx:boom", "fail"));
        assertThat(RealtimeSessionContextHolder.getSession()).isNull();
        appCtx.close();
    }

    @Test
    @DisplayName("自动装配容器支持注入自定义 RealtimeGroupAuthProvider 并生效于 Dispatcher")
    void testAutoConfigurationWiresGroupAuthProvider() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withUserConfiguration(CustomGroupAuthConfig.class)
                .withPropertyValues("ateng.boot.realtime.group.client-subscribe-enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeGroupAuthProvider.class);
                    assertThat(context).hasSingleBean(RealtimeMessageDispatcher.class);
                });
    }

    private static WebSocketSession mockOpenWs(String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.getId()).thenReturn(id);
        when(ws.isOpen()).thenReturn(true);
        when(ws.getAttributes()).thenReturn(new HashMap<>());
        return ws;
    }

    private static RealtimeMessage<?> captureLastSentJson(WebSocketSession ws) throws Exception {
        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(ws, atLeastOnce()).sendMessage(captor.capture());
        List<TextMessage> all = captor.getAllValues();
        return JsonUtil.parseObject(all.get(all.size() - 1).getPayload(), RealtimeMessage.class);
    }

    static class BizActionBean {
        private final AtomicBoolean invoked;

        BizActionBean(AtomicBoolean invoked) {
            this.invoked = invoked;
        }

        @RealtimeAction("biz:write")
        public Result<String> write(Map<String, Object> body) {
            invoked.set(true);
            return Result.success("ok");
        }
    }

    static class ContextInspectAction {
        private final AtomicReference<RealtimeSession> captured;

        ContextInspectAction(AtomicReference<RealtimeSession> captured) {
            this.captured = captured;
        }

        @RealtimeAction("ctx:check")
        public Result<String> check() {
            captured.set(RealtimeSessionContextHolder.getSession());
            return Result.success("checked");
        }

        @RealtimeAction("ctx:boom")
        public void boom() {
            throw new IllegalStateException("intentional boom");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomGroupAuthConfig {
        @Bean
        RealtimeGroupAuthProvider groupAuthProvider() {
            return (session, groupId) -> true;
        }
    }

    @Test
    @DisplayName("$subscribe/$unsubscribe 支持 groupIds 批量列表且部分未授权时整批原子拒绝不泄露")
    void testBatchGroupIdsSubscribeAndAtomicReject() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getGroup().setClientSubscribeEnabled(true);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        RealtimeGroupAuthProvider authProvider = (session, groupId) -> groupId.startsWith("screen:");

        GenericApplicationContext appCtx = new GenericApplicationContext();
        appCtx.refresh();
        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("groupManager", groupManager);
        bf.addBean("groupAuthProvider", authProvider);

        RealtimeMessageDispatcher dispatcher = new RealtimeMessageDispatcher(
                bf.getBeanProvider(RealtimeMessageListener.class),
                bf.getBeanProvider(RealtimeActionInterceptor.class),
                props,
                bf.getBeanProvider(RealtimeGroupManager.class),
                bf.getBeanProvider(RealtimeGroupAuthProvider.class)
        );
        dispatcher.setApplicationContext(appCtx);
        dispatcher.afterSingletonsInstantiated();

        WebSocketSession ws = mockOpenWs("ws-batch");
        RealtimeSession session = RealtimeSession.ofWebSocket(SessionKey.of("u-batch", "pc", "c-b"), ws, 1L, new HashMap<>());

        // 1. 合法批量 groupIds 全部放行入群并返回列表回执
        dispatcher.dispatch(session, RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE,
                Map.of("groupIds", List.of("screen:a", "screen:b"))));
        assertThat(groupManager.getGroupSessions("screen:a")).containsExactly(session.getSessionKey());
        assertThat(groupManager.getGroupSessions("screen:b")).containsExactly(session.getSessionKey());
        RealtimeMessage<?> okReply = captureLastSentJson(ws);
        assertThat(okReply.getEvent()).isEqualTo("$subscribe:reply");
        Result<?> okResult = JsonUtil.convertValue(okReply.getData(), Result.class);
        assertThat(okResult.isSuccess()).isTrue();
        assertThat(okResult.getData()).isEqualTo(List.of("screen:a", "screen:b"));

        // 2. 混入未授权群组时整批原子拒绝，合法同批群组 screen:c 也不会被部分加入
        dispatcher.dispatch(session, RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE,
                Map.of("groupIds", List.of("screen:c", "admin:secret"))));
        assertThat(groupManager.getGroupSessions("screen:c")).isEmpty();
        assertThat(groupManager.getGroupSessions("admin:secret")).isEmpty();
        RealtimeMessage<?> denyReply = captureLastSentJson(ws);
        Result<?> denyResult = JsonUtil.convertValue(denyReply.getData(), Result.class);
        assertThat(denyResult.getCode()).isEqualTo(403);

        // 3. 批量 $unsubscribe 全部退出
        dispatcher.dispatch(session, RealtimeMessage.of(RealtimeMessage.EVENT_UNSUBSCRIBE,
                Map.of("groupIds", List.of("screen:a", "screen:b"))));
        assertThat(groupManager.getGroupSessions("screen:a")).isEmpty();
        assertThat(groupManager.getGroupSessions("screen:b")).isEmpty();
        appCtx.close();
    }
}
