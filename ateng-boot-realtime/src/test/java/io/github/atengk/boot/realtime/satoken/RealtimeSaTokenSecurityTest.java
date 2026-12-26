package io.github.atengk.boot.realtime.satoken;

import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterPacket;
import io.github.atengk.boot.realtime.cluster.StandaloneRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * Sa-Token 账号下线/封禁与长连接跨集群切断联动测试
 *
 * @author Ateng
 * @since 2026-10-21
 */
@DisplayName("RealtimeSaTokenListener 封禁注销跨集群即时切断测试")
class RealtimeSaTokenSecurityTest {

    private RealtimeSessionManager sessionManager;
    private RealtimeGroupManager groupManager;
    private RealtimeProperties properties;
    private RealtimeClusterBroadcaster clusterBroadcaster;
    private RealtimeTemplate template;
    private RealtimeSaTokenListener listener;

    @BeforeEach
    void setUp() {
        properties = new RealtimeProperties();
        sessionManager = new RealtimeSessionManager(properties);
        groupManager = new RealtimeGroupManager();
        clusterBroadcaster = mock(RealtimeClusterBroadcaster.class);
        when(clusterBroadcaster.isClusterEnabled()).thenReturn(true);
        when(clusterBroadcaster.getNodeId()).thenReturn("node-source");

        template = new RealtimeTemplate(sessionManager, groupManager, properties, clusterBroadcaster);
        listener = new RealtimeSaTokenListener(template);
    }

    @AfterEach
    void tearDown() {
        for (RealtimeSession s : sessionManager.getAllSessions()) {
            sessionManager.removeAndClose(s.getSessionKey(), CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("doLogout 登出事件联动: 切断本地活跃长连接 (4002 状态码) 并全网广播 KICKOUT 信令")
    void testDoLogoutKicksOutUserAndBroadcasts() throws Exception {
        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("user-logout", "device-pc", "c1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs));

        assertThat(sessionManager.containsSession(key)).isTrue();

        // 模拟 Sa-Token 触发登出事件
        listener.doLogout("login", "user-logout", "token-xxx");

        // 1. 验证本地会话已被移除
        assertThat(sessionManager.containsSession(key)).isFalse();
        // 2. 验证底层 WebSocket 连接被以 4002 (USER_KICKED_OUT) 状态码切断
        ArgumentCaptor<CloseStatus> statusCaptor = ArgumentCaptor.forClass(CloseStatus.class);
        verify(mockWs, times(1)).close(statusCaptor.capture());
        assertThat(statusCaptor.getValue().getCode()).isEqualTo(RealtimeCloseStatus.USER_KICKED_OUT.getCode());

        // 3. 验证触发全集群广播 KICKOUT 信令
        ArgumentCaptor<RealtimeClusterPacket> packetCaptor = ArgumentCaptor.forClass(RealtimeClusterPacket.class);
        verify(clusterBroadcaster, times(1)).broadcast(packetCaptor.capture());
        RealtimeClusterPacket packet = packetCaptor.getValue();
        assertThat(packet.getBroadcastType()).isEqualTo(ClusterBroadcastType.KICKOUT);
        assertThat(packet.getTargetKey()).isEqualTo("user-logout");
        assertThat(packet.getCloseStatusCode()).isEqualTo(RealtimeCloseStatus.USER_KICKED_OUT.getCode());
    }

    @Test
    @DisplayName("doKickout 踢人事件联动: 切断本地连接并全网广播")
    void testDoKickoutKicksOutUser() throws Exception {
        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("user-kick", "device-app", "c2");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs));

        listener.doKickout("login", "user-kick", "token-yyy");

        assertThat(sessionManager.containsSession(key)).isFalse();
        verify(mockWs, times(1)).close(any(CloseStatus.class));
        verify(clusterBroadcaster, times(1)).broadcast(any(RealtimeClusterPacket.class));
    }

    @Test
    @DisplayName("doDisable 封号事件联动: 仅受管封禁域 (默认 login) 触发全网切断，细粒度业务封禁 (如 comment) 默认不误伤长连接")
    void testDoDisableKicksOutUser() throws Exception {
        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("user-ban", "client-1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs));

        // 1. 业务域封禁 comment 默认不触发长连接强退
        listener.doDisable("login", "user-ban", "comment", 1, 86400L);
        assertThat(sessionManager.containsSession(key)).isTrue();
        verify(mockWs, never()).close(any());

        // 2. 登录主域 login 封禁立即触发本地关闭 + 全网广播
        listener.doDisable("login", "user-ban", "login", 1, 86400L);

        assertThat(sessionManager.containsSession(key)).isFalse();
        verify(mockWs, times(1)).close(any(CloseStatus.class));
        verify(clusterBroadcaster, times(1)).broadcast(any(RealtimeClusterPacket.class));
    }

    @Test
    @DisplayName("doReplaced 顶人下线事件联动: 挤号时切断旧设备")
    void testDoReplacedKicksOutUser() throws Exception {
        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("user-replaced", "client-1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs));

        listener.doReplaced("login", "user-replaced", "token-old");

        assertThat(sessionManager.containsSession(key)).isFalse();
        verify(mockWs, times(1)).close(any(CloseStatus.class));
        verify(clusterBroadcaster, times(1)).broadcast(any(RealtimeClusterPacket.class));
    }

    @Test
    @DisplayName("doLogin 登录事件防御: 登录不执行任何切断操作")
    void testDoLoginDoesNothing() {
        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("user-login", "client-1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs));

        listener.doLogin("login", "user-login", "token-new", null);

        // 会话依然在线活跃
        assertThat(sessionManager.containsSession(key)).isTrue();
        verify(clusterBroadcaster, never()).broadcast(any());
    }

    @Test
    @DisplayName("远端节点消费 KICKOUT 信令: 远端节点收到广播包后精准切断本地匹配会话")
    void testRemoteKickoutPacketHandling() throws Exception {
        // 创建对端模拟节点
        RealtimeClusterBroadcaster remoteBroadcaster = mock(RealtimeClusterBroadcaster.class);
        when(remoteBroadcaster.getNodeId()).thenReturn("node-remote");
        when(remoteBroadcaster.isClusterEnabled()).thenReturn(true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.function.Consumer<RealtimeClusterPacket>> consumerCaptor =
                ArgumentCaptor.forClass(java.util.function.Consumer.class);

        RealtimeTemplate remoteTemplate = new RealtimeTemplate(sessionManager, groupManager, properties, remoteBroadcaster);
        verify(remoteBroadcaster).addConsumer(consumerCaptor.capture());
        java.util.function.Consumer<RealtimeClusterPacket> remoteConsumer = consumerCaptor.getValue();

        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("user-remote-target", "client-1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs));

        // 模拟接收到来自 node-source 的 KICKOUT 数据包
        RealtimeClusterPacket packet = RealtimeClusterPacket.ofKickout(
                "node-source", "user-remote-target", 4002, "Sa-Token Ban");

        // 触发远端广播消费回调
        remoteConsumer.accept(packet);

        // 验证远端节点上的目标会话被关闭
        assertThat(sessionManager.containsSession(key)).isFalse();
        ArgumentCaptor<CloseStatus> statusCaptor = ArgumentCaptor.forClass(CloseStatus.class);
        verify(mockWs, times(1)).close(statusCaptor.capture());
        assertThat(statusCaptor.getValue().getCode()).isEqualTo(4002);
    }

    @Test
    @DisplayName("边界防御: null loginId 安全拦截不抛出异常")
    void testNullLoginIdSafety() {
        listener.doLogout("login", null, null);
        listener.doKickout("login", null, null);
        listener.doDisable("login", null, "service", 1, 100);
        listener.doReplaced("login", null, null);

        verify(clusterBroadcaster, never()).broadcast(any());
    }

    @Test
    @DisplayName("容错防御: 当底层踢人广播异常时受控拦截，防止阻断业务事务")
    void testExceptionSafetyWhenKickoutFails() {
        RealtimeTemplate mockTemplate = mock(RealtimeTemplate.class);
        doThrow(new RuntimeException("Redis cluster timeout"))
                .when(mockTemplate).kickoutUser(any(), any());

        RealtimeSaTokenListener defensiveListener = new RealtimeSaTokenListener(mockTemplate);

        // 验证执行登出和封禁均不向上层抛出异常
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                defensiveListener.doLogout("login", "user-error", "token-xxx")
        );
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                defensiveListener.doDisable("login", "user-error", "user", 1, 3600)
        );
    }

    @Test
    @DisplayName("多账号隔离：非目标 loginType 的注销/踢人/顶下线/封禁事件全部忽略")
    void testIgnoresNonMatchingLoginType() throws Exception {
        RealtimeProperties adminProps = new RealtimeProperties();
        adminProps.getAuth().setLoginType("admin");
        RealtimeSaTokenListener adminListener = new RealtimeSaTokenListener(
                template, adminProps, new io.github.atengk.boot.realtime.auth.DefaultRealtimeUserIdResolver());

        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("1001", "WEB", "c1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs, 100L, null));

        adminListener.doLogout("login", "100_1001", "t1");
        adminListener.doKickout("member", "100_1001", "t2");
        adminListener.doReplaced("login", "100_1001", "t3");
        adminListener.doDisable("member", "100_1001", "all", 1, 60L);

        assertThat(sessionManager.containsSession(key)).isTrue();
        verify(mockWs, never()).close(any());
        verify(clusterBroadcaster, never()).broadcast(any());

        // 匹配 admin loginType 的事件应准确切断
        adminListener.doKickout("admin", "100_1001", "t-admin");
        assertThat(sessionManager.containsSession(key)).isFalse();
        verify(mockWs, times(1)).close(any(CloseStatus.class));
        verify(clusterBroadcaster, times(1)).broadcast(any(RealtimeClusterPacket.class));
    }

    @Test
    @DisplayName("复合 loginId (100_1001) 与含下划线用户名 (user_abc) 强退精确匹配且不误伤异租户")
    void testCompositeLoginIdAndUnderlinedUserKickoutIsolation() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getAuth().setLoginType("admin");
        RealtimeSaTokenListener adminListener = new RealtimeSaTokenListener(
                template, props, new io.github.atengk.boot.realtime.auth.DefaultRealtimeUserIdResolver());

        WebSocketSession ws100 = mock(WebSocketSession.class);
        WebSocketSession ws200 = mock(WebSocketSession.class);
        WebSocketSession wsUnderlined = mock(WebSocketSession.class);
        when(ws100.isOpen()).thenReturn(true);
        when(ws200.isOpen()).thenReturn(true);
        when(wsUnderlined.isOpen()).thenReturn(true);

        SessionKey k100 = SessionKey.of("1001", "WEB", "c-100");
        SessionKey k200 = SessionKey.of("1001", "WEB", "c-200");
        SessionKey kUnderlined = SessionKey.of("user_abc", "WEB", "c-under");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k100, ws100, 100L, null));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k200, ws200, 200L, null));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(kUnderlined, wsUnderlined));

        // 租户 100 的 1001 注销：仅切断租户 100，保留租户 200 的 1001
        adminListener.doLogout("admin", "100_1001", "t-100");
        assertThat(sessionManager.containsSession(k100)).isFalse();
        assertThat(sessionManager.containsSession(k200)).isTrue();
        verify(ws100, times(1)).close(any(CloseStatus.class));
        verify(ws200, never()).close(any());

        ArgumentCaptor<RealtimeClusterPacket> captor = ArgumentCaptor.forClass(RealtimeClusterPacket.class);
        verify(clusterBroadcaster, times(1)).broadcast(captor.capture());
        assertThat(captor.getValue().getTargetKey()).isEqualTo("1001");
        assertThat(captor.getValue().getTenantId()).isEqualTo(100L);

        // 无租户含下划线 user_abc 被踢：完整匹配并关闭
        adminListener.doKickout("admin", "user_abc", "t-under");
        assertThat(sessionManager.containsSession(kUnderlined)).isFalse();
        verify(wsUnderlined, times(1)).close(any(CloseStatus.class));
    }

    @Test
    @DisplayName("自定义 RealtimeUserIdResolver 在下线监听器中生效并决定会话用户主键与租户作用域")
    void testCustomUserIdResolverInListener() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver customResolver =
                (type, id) -> "mapped-" + id;
        RealtimeSaTokenListener customListener = new RealtimeSaTokenListener(template, props, customResolver);

        WebSocketSession mockWs = mock(WebSocketSession.class);
        when(mockWs.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("mapped-raw99", "WEB", "c1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, mockWs));

        customListener.doReplaced("login", "raw99", "token-99");
        assertThat(sessionManager.containsSession(key)).isFalse();
        verify(mockWs, times(1)).close(any(CloseStatus.class));
    }

    @Test
    @DisplayName("远端节点消费带 tenantId 的 KICKOUT 信令包不误伤其他租户同名用户")
    void testRemoteTenantScopedKickoutPacketDoesNotAffectOtherTenant() throws Exception {
        RealtimeClusterBroadcaster remoteBroadcaster = mock(RealtimeClusterBroadcaster.class);
        when(remoteBroadcaster.getNodeId()).thenReturn("node-remote");
        when(remoteBroadcaster.isClusterEnabled()).thenReturn(true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<java.util.function.Consumer<RealtimeClusterPacket>> consumerCaptor =
                ArgumentCaptor.forClass(java.util.function.Consumer.class);
        new RealtimeTemplate(sessionManager, groupManager, properties, remoteBroadcaster);
        verify(remoteBroadcaster).addConsumer(consumerCaptor.capture());
        java.util.function.Consumer<RealtimeClusterPacket> consumer = consumerCaptor.getValue();

        WebSocketSession ws100 = mock(WebSocketSession.class);
        WebSocketSession ws200 = mock(WebSocketSession.class);
        when(ws100.isOpen()).thenReturn(true);
        when(ws200.isOpen()).thenReturn(true);

        SessionKey k100 = SessionKey.of("1001", "c1");
        SessionKey k200 = SessionKey.of("1001", "c2");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k100, ws100, 100L, null));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k200, ws200, 200L, null));

        consumer.accept(RealtimeClusterPacket.ofKickout("node-source", "1001", 100L, 4002, "Tenant 100 logout"));
        assertThat(sessionManager.containsSession(k100)).isFalse();
        assertThat(sessionManager.containsSession(k200)).isTrue();
        verify(ws100, times(1)).close(any(CloseStatus.class));
        verify(ws200, never()).close(any());
    }

    @Test
    @DisplayName("跨服务收到 SaClusterSecuritySyncEvent 仅按 loginType 与 tenantId 精确切断目标长连接并忽略非强退事件")
    void testClusterSecuritySyncEventClosesMatchingTenantAndLoginTypeOnly() throws Exception {
        RealtimeProperties adminProps = new RealtimeProperties();
        adminProps.getAuth().setLoginType("admin");
        RealtimeClusterSecuritySyncListener syncListener = new RealtimeClusterSecuritySyncListener(
                template,
                adminProps,
                new io.github.atengk.boot.realtime.auth.DefaultRealtimeUserIdResolver()
        );

        WebSocketSession wsTarget = mock(WebSocketSession.class);
        WebSocketSession wsOtherTenant = mock(WebSocketSession.class);
        when(wsTarget.isOpen()).thenReturn(true);
        when(wsOtherTenant.isOpen()).thenReturn(true);

        SessionKey kTarget = SessionKey.of("122697454499733504", "c1");
        SessionKey kOther = SessionKey.of("122697454499733504", "c2");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(kTarget, wsTarget, 122697448455745536L, null));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(kOther, wsOtherTenant, 999L, null));

        // 1. 不同 loginType 不触发切断
        syncListener.onClusterSecuritySync(new io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent(
                this,
                io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType.KICKOUT,
                "member",
                "122697448455745536",
                "122697454499733504"
        ));
        assertThat(sessionManager.containsSession(kTarget)).isTrue();

        // 2. 权限刷新事件不触发切断
        syncListener.onClusterSecuritySync(new io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent(
                this,
                io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType.USER_PERMISSION_REFRESH,
                "admin",
                "122697448455745536",
                "122697454499733504"
        ));
        assertThat(sessionManager.containsSession(kTarget)).isTrue();

        // 3. 非数值 tenantId 不得退化为 null 误踢全租户会话
        syncListener.onClusterSecuritySync(new io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent(
                this,
                io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType.KICKOUT,
                "admin",
                "tenant_alpha",
                "122697454499733504"
        ));
        assertThat(sessionManager.containsSession(kTarget)).isTrue();
        assertThat(sessionManager.containsSession(kOther)).isTrue();

        // 4. 匹配 admin + 目标租户 KICKOUT 精准切断当前节点会话且不向集群二次广播 KICKOUT
        syncListener.onClusterSecuritySync(new io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent(
                this,
                io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType.KICKOUT,
                "admin",
                "122697448455745536",
                "122697454499733504"
        ));
        assertThat(sessionManager.containsSession(kTarget)).isFalse();
        assertThat(sessionManager.containsSession(kOther)).isTrue();
        verify(wsTarget, times(1)).close(any(CloseStatus.class));
        verify(wsOtherTenant, never()).close(any());
        verify(clusterBroadcaster, never()).broadcast(any());
    }
}
