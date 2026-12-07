package io.github.atengk.boot.job.local.sync;

import io.github.atengk.boot.core.util.IdUtil;

import java.net.InetAddress;

/**
 * 集群同步节点标识与主题默认值辅助器
 *
 * @author Ateng
 * @since 2026-12-07
 */
final class ClusterSyncNodeIdSupport {

    static final String DEFAULT_TOPIC = "ateng:job:local:sync";

    private ClusterSyncNodeIdSupport() {
    }

    static String resolveNodeId(String configuredNodeId) {
        if (configuredNodeId != null && !configuredNodeId.isBlank()) {
            return configuredNodeId.trim();
        }
        String host = resolveHostName();
        return host + ":" + IdUtil.fastSimpleUUID().substring(0, 8);
    }

    static String resolveTopic(String configuredTopic) {
        return (configuredTopic != null && !configuredTopic.isBlank())
                ? configuredTopic.trim()
                : DEFAULT_TOPIC;
    }

    private static String resolveHostName() {
        try {
            String hostName = InetAddress.getLocalHost().getHostName();
            if (hostName != null && !hostName.isBlank()) {
                return hostName.trim();
            }
        } catch (Exception ignored) {
            // 忽略主机名解析异常并回退默认前缀
        }
        return "node";
    }
}
