package io.github.atengk.boot.redis.semaphore.enums;

/**
 * 分布式信号量底层运行模式枚举
 *
 * @author Ateng
 * @since 2026-12-26
 */
public enum SemaphoreMode {

    /**
     * 租约型信号量（基于 Redisson {@code RPermitExpirableSemaphore}，每枚许可绑定唯一 permitId 与租约时长，
     * 节点宕机或网络闪断后自动到期回收，彻底消除集群永久死锁风险）
     */
    EXPIRABLE,

    /**
     * 经典计数型信号量（基于 Redisson {@code RSemaphore}，无自动租约回收，仅保留用于历史兼容）
     */
    CLASSIC
}
