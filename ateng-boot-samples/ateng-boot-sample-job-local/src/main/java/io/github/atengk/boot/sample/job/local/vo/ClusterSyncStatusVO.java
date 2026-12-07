package io.github.atengk.boot.sample.job.local.vo;

import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 集群动态同步运行态视图对象
 * <p>
 * 用于向 Web 边界只读展示当前集群同步开关、驱动类型、Pub/Sub 频道主题与本机节点标识。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClusterSyncStatusVO implements Serializable {

    /**
     * 是否已激活启用集群同步广播
     */
    private boolean enabled;

    /**
     * 同步驱动提供者名称（如 REDIS / NOOP）
     */
    private String provider;

    /**
     * Pub/Sub 同步广播频道主题名称
     */
    private String topic;

    /**
     * 当前实例唯一节点标识
     */
    private String nodeId;

    /**
     * 由 {@link LocalJobClusterSyncProvider} 安全转换为视图对象
     *
     * @param syncProvider 集群同步提供者（可为 null）
     * @return 集群同步运行态视图对象
     */
    public static ClusterSyncStatusVO from(LocalJobClusterSyncProvider syncProvider) {
        if (syncProvider == null) {
            return ClusterSyncStatusVO.builder()
                    .enabled(false)
                    .provider("NOOP")
                    .topic("ateng:job:local:sync")
                    .nodeId(null)
                    .build();
        }
        return ClusterSyncStatusVO.builder()
                .enabled(syncProvider.isEnabled())
                .provider(syncProvider.getProviderName())
                .topic(syncProvider.getTopic())
                .nodeId(syncProvider.getNodeId())
                .build();
    }
}
