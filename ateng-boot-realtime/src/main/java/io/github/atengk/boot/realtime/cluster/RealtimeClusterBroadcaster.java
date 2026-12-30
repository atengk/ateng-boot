package io.github.atengk.boot.realtime.cluster;

import java.util.function.Consumer;

/**
 * 跨节点分布式集群广播门面接口
 * <p>
 * 提供面向分布式集群的消息发布抽象、在线状态感知、健康探测与生命周期管理，
 * 单机模式下提供保底降级实现，Redisson 就绪时自动升级为 Redis Pub/Sub 广播。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
public interface RealtimeClusterBroadcaster {

    /**
     * 向集群广播数据包
     *
     * @param packet 集群广播数据包
     */
    void broadcast(RealtimeClusterPacket packet);

    /**
     * 获取当前节点的唯一标识
     *
     * @return 节点唯一标识
     */
    String getNodeId();

    /**
     * 当前是否启用了集群广播能力
     *
     * @return true 为启用集群模式，false 为单机模式
     */
    boolean isClusterEnabled();

    /**
     * 查询指定用户在全集群范围内是否存在活跃长连接
     *
     * @param userId 用户标识
     * @return true 为集群在线，false 为全网离线
     */
    default boolean isUserOnline(Object userId) {
        return false;
    }

    /**
     * 查询指定租户作用域下指定用户在全集群范围内是否存在活跃长连接
     *
     * @param userId   用户标识
     * @param tenantId 可选租户标识（为 null 时退化为全局用户在线查询）
     * @return true 为集群在线，false 为全网离线
     */
    default boolean isUserOnline(Object userId, Long tenantId) {
        return isUserOnline(userId);
    }

    /**
     * 轻量探测底层集群通道连通性健康状态（供 Actuator HealthIndicator 探活使用，单机模式恒为 true）
     *
     * @return true 表示集群广播基础设施健康可用
     */
    default boolean isHealthy() {
        return true;
    }

    /**
     * 注册远端广播报文接收消费者
     *
     * @param consumer 广播消费回调
     */
    void addConsumer(Consumer<RealtimeClusterPacket> consumer);

    /**
     * 注销已注册的远端广播报文接收消费者
     *
     * @param consumer 待移除的广播消费回调
     */
    void removeConsumer(Consumer<RealtimeClusterPacket> consumer);
}
