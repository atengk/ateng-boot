package io.github.atengk.boot.sample.mail.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 动态发信账号缓存与集群驱逐广播状态视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DynamicCacheStatusVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 是否启用动态账号有界 LRU 缓存
     */
    private boolean dynamicCacheEnabled;

    /**
     * 动态账号缓存最大容量上限
     */
    private int maxDynamicAccounts;

    /**
     * 当前活跃动态账号缓存条目数（已自动剔除过期条目）
     */
    private int dynamicSize;

    /**
     * 动态缓存过期时长（秒；0 表示永不按时长过期）
     */
    private long dynamicCacheTtlSeconds;

    /**
     * 是否开启 Redis Pub/Sub 集群驱逐广播开关
     */
    private boolean evictPubSubEnabled;

    /**
     * Redis Pub/Sub 驱逐广播主题频道名称
     */
    private String evictTopic;

    /**
     * 当前容器中集群广播器是否已激活（非 Redis 环境下平滑降级为 false）
     */
    private boolean clusterBroadcasterActive;
}
