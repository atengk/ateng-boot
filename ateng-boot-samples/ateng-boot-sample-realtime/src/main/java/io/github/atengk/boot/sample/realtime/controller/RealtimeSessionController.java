package io.github.atengk.boot.sample.realtime.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.sample.realtime.vo.LocalMetricsVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

/**
 * 实时通信会话治理与在线度量统计控制器
 *
 * @author Ateng
 * @since 2026-11-09
 */
@Slf4j
@RestController
@RequestMapping("/sample/realtime/session")
@RequiredArgsConstructor
public class RealtimeSessionController {

    private final RealtimeTemplate realtimeTemplate;

    /**
     * 获取当前服务节点在线连接指标（总连接数、独立用户数、通道分布）
     */
    @GetMapping("/metrics")
    public Result<LocalMetricsVo> getLocalMetrics() {
        int totalOnline = realtimeTemplate.getOnlineCount();
        int userCount = realtimeTemplate.getOnlineUserCount();
        int wsCount = realtimeTemplate.getOnlineCountByChannel(ChannelType.WEBSOCKET);
        int sseCount = realtimeTemplate.getOnlineCountByChannel(ChannelType.SSE);

        LocalMetricsVo vo = LocalMetricsVo.builder()
                .onlineCount(totalOnline)
                .onlineUserCount(userCount)
                .websocketCount(wsCount)
                .sseCount(sseCount)
                .build();
        return Result.success(vo);
    }

    /**
     * 获取多节点分布式集群全域在线连接汇总总数
     */
    @GetMapping("/cluster-metrics")
    public Result<Integer> getClusterOnlineCount() {
        int clusterTotal = realtimeTemplate.getClusterOnlineCount();
        return Result.success(clusterTotal);
    }

    /**
     * 判断指定用户是否在线
     */
    @GetMapping("/user-online")
    public Result<Boolean> isUserOnline(@RequestParam String userId) {
        boolean online = realtimeTemplate.isUserOnline(userId);
        return Result.success(online);
    }

    /**
     * 主动驱逐指定用户下线（支持可选 tenantId 租户作用域隔离，全集群广播切断长连接并返回 4002 状态码）
     */
    @PostMapping("/kickout-user")
    public Result<Integer> kickoutUser(@RequestParam String userId,
                                       @RequestParam(required = false) Long tenantId) {
        log.info("[Sample] 主动踢出用户下线: userId={}, tenantId={}", userId, tenantId);
        int count = tenantId != null
                ? realtimeTemplate.kickoutUser(userId, tenantId, RealtimeCloseStatus.USER_KICKED_OUT)
                : realtimeTemplate.kickoutUser(userId);
        return Result.success(count);
    }

    /**
     * 按租户批量强制切断全域长连接
     */
    @PostMapping("/kickout-tenant")
    public Result<Integer> kickoutTenant(@RequestParam Long tenantId) {
        log.info("[Sample] 主动踢出租户下线: tenantId={}", tenantId);
        int count = realtimeTemplate.kickoutTenant(tenantId);
        return Result.success(count);
    }

    /**
     * 查询指定逻辑端点（如 default / screen / sse）当前节点在线连接数（O(1)）
     */
    @GetMapping("/endpoint-count")
    public Result<Integer> getEndpointOnlineCount(@RequestParam String endpointId) {
        return Result.success(realtimeTemplate.getOnlineCountByEndpoint(endpointId));
    }

    /**
     * 按逻辑端点批量强制切断全域长连接（典型用于大屏只读端点维护清场）
     */
    @PostMapping("/kickout-endpoint")
    public Result<Integer> kickoutEndpoint(@RequestParam String endpointId) {
        log.info("[Sample] 主动踢出逻辑端点下线: endpointId={}", endpointId);
        int count = realtimeTemplate.kickoutEndpoint(endpointId);
        return Result.success(count);
    }
}
