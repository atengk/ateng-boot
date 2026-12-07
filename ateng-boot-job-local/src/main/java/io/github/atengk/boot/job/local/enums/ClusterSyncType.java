package io.github.atengk.boot.job.local.enums;

/**
 * 轻量集群动态同步自动装配驱动类型枚举
 *
 * @author Ateng
 * @since 2026-12-07
 */
public enum ClusterSyncType {

    /**
     * 自动探测模式：存在 StringRedisTemplate 与 RedisConnectionFactory 时装配 Redis Pub/Sub 同步，缺失时平滑降级为 Noop
     */
    AUTO,

    /**
     * 强制 Redis 模式：启用集群同步时必须具备 StringRedisTemplate 与 RedisConnectionFactory，否则启动期快速失败
     */
    REDIS,

    /**
     * 强制关闭同步模式：始终使用空操作同步提供者
     */
    NONE
}
