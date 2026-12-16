package io.github.atengk.boot.job.local.enums;

/**
 * 三阶防风暴告警状态存储驱动类型枚举
 *
 * @author Ateng
 * @since 2026-12-16
 */
public enum AlertStateStoreType {

    /**
     * 自动探测模式：当启用告警且具备 Redis 集群条件时自动共享状态，否则使用本地内存状态存储
     */
    AUTO,

    /**
     * 强制使用原生 Redis 共享告警聚合状态（缺 StringRedisTemplate 时启动期快速失败）
     */
    REDIS,

    /**
     * 强制使用本地 JVM 内存告警聚合状态
     */
    LOCAL
}
