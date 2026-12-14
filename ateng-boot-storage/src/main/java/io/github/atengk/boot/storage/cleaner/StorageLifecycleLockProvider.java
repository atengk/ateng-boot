package io.github.atengk.boot.storage.cleaner;

import java.time.Duration;

/**
 * 存储生命周期清理分布式锁扩展 SPI
 * 允许集群部署时接入 Redis、数据库或 ZooKeeper 等分布式锁实现，保障多实例下同周期仅单节点执行清理扫描
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface StorageLifecycleLockProvider {

    /**
     * 尝试获取分布式互斥锁并执行生命周期清理任务
     *
     * @param lockKey   锁唯一标识键
     * @param leaseTime 锁期望租约时长（防持锁节点异常宕机死锁）
     * @param action    抢锁成功后待执行的清理动作
     * @return true 表示抢锁成功并已执行 action；false 表示锁被其他实例持有，本轮跳过执行
     */
    boolean tryExecuteWithLock(String lockKey, Duration leaseTime, Runnable action);
}
