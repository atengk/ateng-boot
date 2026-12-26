package io.github.atengk.boot.job.local.sync;

import java.util.function.Consumer;

/**
 * 轻量集群动态变更同步 SPI
 * <p>
 * 面向多实例无中心部署场景，在受管任务发生启停、周期调整、移除或动态重建时广播变更事件，
 * 并在各节点订阅消费后触发纯本地应用路径对齐运行时调度状态。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public interface LocalJobClusterSyncProvider {

    /**
     * 向集群其余节点发布动态变更同步消息
     *
     * @param message 同步事件消息
     */
    void publish(LocalJobSyncMessage message);

    /**
     * 注册集群同步消息消费回调监听器
     *
     * @param listener 消息消费处理器
     */
    void subscribe(Consumer<LocalJobSyncMessage> listener);

    /**
     * 获取当前集群节点唯一标识（用于防回环自过滤）
     *
     * @return 节点标识
     */
    String getNodeId();

    /**
     * 判断当前集群同步能力是否已激活启用
     *
     * @return true 表示已激活广播同步，false 表示当前处于本地空操作模式
     */
    default boolean isEnabled() {
        return false;
    }

    /**
     * 获取当前同步驱动提供者名称（用于 Actuator 状态观测）
     *
     * @return 驱动名称（如 REDIS / NOOP）
     */
    default String getProviderName() {
        return "NOOP";
    }

    /**
     * 获取集群同步使用的频道/主题名称
     *
     * @return 频道主题名称
     */
    default String getTopic() {
        return ClusterSyncNodeIdSupport.DEFAULT_TOPIC;
    }

    /**
     * 执行轻量无副作用的同步通道连通性探活（供云原生健康探针调用）
     *
     * @return true 表示底层同步通道连通可用；false 表示不可达或异常
     */
    default boolean checkHealth() {
        return true;
    }
}
