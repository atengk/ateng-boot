package io.github.atengk.boot.observability.health;

import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RealtimeHealthIndicator 实时通信探针单元测试
 *
 * @author Ateng
 * @since 2026-10-22
 */
@DisplayName("RealtimeHealthIndicator 实时通信健康探针单元测试")
class RealtimeHealthIndicatorTest {

    @Test
    @DisplayName("未装配 RealtimeSessionManager 时，返回 UNKNOWN 状态")
    void testNoSessionManagerConfigured() {
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        RealtimeHealthIndicator indicator = new RealtimeHealthIndicator(
                beanFactory.getBeanProvider(RealtimeSessionManager.class),
                beanFactory.getBeanProvider(RealtimeClusterBroadcaster.class)
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(health.getDetails()).containsEntry("message", "未检测到已装配的 RealtimeSessionManager 实例");
    }

    @Test
    @DisplayName("装配会话管理器与健康集群广播器，以 O(1) 计数返回 UP 状态与在线指标")
    void testSessionManagerWithClusterBroadcasterUp() {
        RealtimeSessionManager mockManager = mock(RealtimeSessionManager.class);
        when(mockManager.getOnlineCount()).thenReturn(5);
        when(mockManager.getOnlineUserCount()).thenReturn(3);
        when(mockManager.getOnlineCountByChannel(ChannelType.WEBSOCKET)).thenReturn(2);
        when(mockManager.getOnlineCountByChannel(ChannelType.SSE)).thenReturn(1);

        RealtimeClusterBroadcaster mockBroadcaster = mock(RealtimeClusterBroadcaster.class);
        when(mockBroadcaster.isClusterEnabled()).thenReturn(true);
        when(mockBroadcaster.getNodeId()).thenReturn("node-shanghai-1");
        when(mockBroadcaster.isHealthy()).thenReturn(true);

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("realtimeSessionManager", mockManager);
        beanFactory.addBean("realtimeClusterBroadcaster", mockBroadcaster);

        RealtimeHealthIndicator indicator = new RealtimeHealthIndicator(
                beanFactory.getBeanProvider(RealtimeSessionManager.class),
                beanFactory.getBeanProvider(RealtimeClusterBroadcaster.class),
                Duration.ofSeconds(1),
                null
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("onlineCount", 5);
        assertThat(health.getDetails()).containsEntry("onlineUserCount", 3);
        assertThat(health.getDetails()).containsEntry("websocketSessions", 2);
        assertThat(health.getDetails()).containsEntry("sseSessions", 1);
        assertThat(health.getDetails()).containsEntry("draining", false);
        // 严禁 O(N) 拷贝会话列表
        verify(mockManager, never()).getSessionsByChannel(ChannelType.WEBSOCKET);
        verify(mockManager, never()).getSessionsByChannel(ChannelType.SSE);

        @SuppressWarnings("unchecked")
        Map<String, Object> clusterDetails = (Map<String, Object>) health.getDetails().get("cluster");
        assertThat(clusterDetails).containsEntry("clusterEnabled", true);
        assertThat(clusterDetails).containsEntry("nodeId", "node-shanghai-1");
        assertThat(clusterDetails).containsEntry("status", "UP");
    }

    @Test
    @DisplayName("单机模式下无集群广播器，仍正常返回 UP 状态与会话数")
    void testStandaloneModeUp() {
        RealtimeSessionManager mockManager = mock(RealtimeSessionManager.class);
        when(mockManager.getOnlineCount()).thenReturn(0);
        when(mockManager.getOnlineUserCount()).thenReturn(0);
        when(mockManager.getOnlineCountByChannel(ChannelType.WEBSOCKET)).thenReturn(0);
        when(mockManager.getOnlineCountByChannel(ChannelType.SSE)).thenReturn(0);

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("realtimeSessionManager", mockManager);

        RealtimeHealthIndicator indicator = new RealtimeHealthIndicator(
                beanFactory.getBeanProvider(RealtimeSessionManager.class),
                beanFactory.getBeanProvider(RealtimeClusterBroadcaster.class)
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("onlineCount", 0);
        assertThat(health.getDetails()).containsEntry("websocketSessions", 0);
        assertThat(health.getDetails()).containsEntry("sseSessions", 0);
    }

    @Test
    @DisplayName("停机排空态 (isDraining=true) 返回 OUT_OF_SERVICE 便于 K8s 立即摘流")
    void testDrainingReturnsOutOfService() {
        RealtimeSessionManager mockManager = mock(RealtimeSessionManager.class);
        when(mockManager.getOnlineCount()).thenReturn(12);
        when(mockManager.getOnlineUserCount()).thenReturn(8);
        when(mockManager.getOnlineCountByChannel(ChannelType.WEBSOCKET)).thenReturn(10);
        when(mockManager.getOnlineCountByChannel(ChannelType.SSE)).thenReturn(2);

        RealtimeGracefulShutdownHandler shutdownHandler = mock(RealtimeGracefulShutdownHandler.class);
        when(shutdownHandler.isDraining()).thenReturn(true);

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("realtimeSessionManager", mockManager);
        beanFactory.addBean("realtimeGracefulShutdownHandler", shutdownHandler);

        RealtimeHealthIndicator indicator = new RealtimeHealthIndicator(
                beanFactory.getBeanProvider(RealtimeSessionManager.class),
                beanFactory.getBeanProvider(RealtimeClusterBroadcaster.class),
                beanFactory.getBeanProvider(RealtimeGracefulShutdownHandler.class),
                Duration.ofSeconds(1),
                null
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(health.getDetails()).containsEntry("draining", true);
        assertThat(health.getDetails()).containsEntry("onlineCount", 12);
    }

    @Test
    @DisplayName("集群模式下广播通道探活失败或抛异常时准确上报 DOWN 并脱敏凭据")
    void testClusterUnhealthyReportsDownAndSanitizesCredentials() {
        RealtimeSessionManager mockManager = mock(RealtimeSessionManager.class);
        RealtimeClusterBroadcaster mockBroadcaster = mock(RealtimeClusterBroadcaster.class);
        when(mockBroadcaster.isClusterEnabled()).thenReturn(true);
        when(mockBroadcaster.getNodeId()).thenReturn("node-broken");
        when(mockBroadcaster.isHealthy()).thenThrow(new RuntimeException("Connect failed redis://admin:s3cr3t@10.0.0.1:6379 password=abc"));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("realtimeSessionManager", mockManager);
        beanFactory.addBean("realtimeClusterBroadcaster", mockBroadcaster);

        RealtimeHealthIndicator indicator = new RealtimeHealthIndicator(
                beanFactory.getBeanProvider(RealtimeSessionManager.class),
                beanFactory.getBeanProvider(RealtimeClusterBroadcaster.class),
                Duration.ofSeconds(1),
                null
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        @SuppressWarnings("unchecked")
        Map<String, Object> clusterDetails = (Map<String, Object>) health.getDetails().get("cluster");
        assertThat(clusterDetails).containsEntry("status", "DOWN");
        String error = String.valueOf(clusterDetails.get("error"));
        assertThat(error).doesNotContain("s3cr3t").doesNotContain("abc");
    }
}
