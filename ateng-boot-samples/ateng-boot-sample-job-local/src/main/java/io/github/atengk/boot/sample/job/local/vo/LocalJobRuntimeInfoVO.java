package io.github.atengk.boot.sample.job.local.vo;

import io.github.atengk.boot.job.local.model.LocalJobRuntimeInfo;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 任务引擎节点运行态自省视图对象
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LocalJobRuntimeInfoVO implements Serializable {

    private String nodeId;
    private String namespace;
    private String zone;
    private boolean clusterLockEnabled;
    private String clusterLockProvider;
    private boolean clusterLockAutoRenew;
    private boolean clusterSyncEnabled;
    private String clusterSyncProvider;
    private String clusterSyncTopic;
    private String workerMode;
    private int activeExecutionCount;
    private int registeredJobCount;

    /**
     * 从内核运行态模型转换为视图对象
     *
     * @param info 内核运行态模型
     * @return 视图对象
     */
    public static LocalJobRuntimeInfoVO from(LocalJobRuntimeInfo info) {
        if (info == null) {
            return null;
        }
        return LocalJobRuntimeInfoVO.builder()
                .nodeId(info.getNodeId())
                .namespace(info.getNamespace())
                .zone(info.getZone())
                .clusterLockEnabled(info.isClusterLockEnabled())
                .clusterLockProvider(info.getClusterLockProvider())
                .clusterLockAutoRenew(info.isClusterLockAutoRenew())
                .clusterSyncEnabled(info.isClusterSyncEnabled())
                .clusterSyncProvider(info.getClusterSyncProvider())
                .clusterSyncTopic(info.getClusterSyncTopic())
                .workerMode(info.getWorkerMode())
                .activeExecutionCount(info.getActiveExecutionCount())
                .registeredJobCount(info.getRegisteredJobCount())
                .build();
    }
}
