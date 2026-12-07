package io.github.atengk.boot.job.local.sync;

import java.util.function.Consumer;

/**
 * 零开销空操作集群动态同步提供者
 * <p>
 * 在单机部署、未显式开启集群同步或缺失 Redis 基础设施依赖时自动装配，保证零外部建连与零运行时开销。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class NoopLocalJobClusterSyncProvider implements LocalJobClusterSyncProvider {

    private final String nodeId;
    private final String topic;

    public NoopLocalJobClusterSyncProvider() {
        this(null, null);
    }

    public NoopLocalJobClusterSyncProvider(String configuredNodeId, String configuredTopic) {
        this.nodeId = ClusterSyncNodeIdSupport.resolveNodeId(configuredNodeId);
        this.topic = ClusterSyncNodeIdSupport.resolveTopic(configuredTopic);
    }

    @Override
    public void publish(LocalJobSyncMessage message) {
        // 空实现：本地模式无需向外发布广播
    }

    @Override
    public void subscribe(Consumer<LocalJobSyncMessage> listener) {
        // 空实现：本地模式无需订阅外部同步频道
    }

    @Override
    public String getNodeId() {
        return nodeId;
    }

    @Override
    public boolean isEnabled() {
        return false;
    }

    @Override
    public String getProviderName() {
        return "NOOP";
    }

    @Override
    public String getTopic() {
        return topic;
    }
}
