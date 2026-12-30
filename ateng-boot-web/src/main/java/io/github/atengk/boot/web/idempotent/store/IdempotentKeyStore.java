package io.github.atengk.boot.web.idempotent.store;

import java.util.concurrent.TimeUnit;

/**
 * 接口幂等键存储与分布式锁通用 SPI 契约
 *
 * @author Ateng
 * @since 2026-10-16
 */
public interface IdempotentKeyStore {

    /**
     * 尝试对指定幂等键进行原子加锁
     *
     * @param key     全局唯一幂等键
     * @param timeout 锁定持续时长
     * @param unit    时间单位
     * @return true 代表加锁成功（首个请求）；false 代表已被占用（并发重复请求）
     */
    boolean tryLock(String key, long timeout, TimeUnit unit);

    /**
     * 指示当前存储实现是否原生支持基于持有者令牌（ownerToken）的安全对比解锁语义
     *
     * @return true 表示支持 {@link #tryLock(String, String, long, TimeUnit)} 与 {@link #unlock(String, String)}
     */
    default boolean supportsOwnerToken() {
        return false;
    }

    /**
     * 携带唯一持有者令牌原子加锁（防止超时后前序请求误删后序请求的锁）
     *
     * @param key        全局唯一幂等键
     * @param ownerToken 本次请求生成的唯一持有者令牌
     * @param timeout    锁定持续时长
     * @param unit       时间单位
     * @return true 代表加锁成功；false 代表已被占用
     */
    default boolean tryLock(String key, String ownerToken, long timeout, TimeUnit unit) {
        return tryLock(key, timeout, unit);
    }

    /**
     * 主动释放指定幂等键的锁（通常在业务执行发生异常时由切面调用以允许重试）
     *
     * @param key 全局唯一幂等键
     */
    void unlock(String key);

    /**
     * 仅在当前锁持有者与 {@code ownerToken} 匹配时原子释放指定幂等键（防超时误删他人锁）
     *
     * @param key        全局唯一幂等键
     * @param ownerToken 加锁时绑定的唯一持有者令牌
     */
    default void unlock(String key, String ownerToken) {
        unlock(key);
    }

    /**
     * 查询指定幂等键当前是否处于锁定有效状态
     *
     * @param key 全局唯一幂等键
     * @return true 代表处于锁定状态；false 代表未锁定或已过期
     * @throws IllegalArgumentException 当 key 为 null 或空白字符串时抛出
     */
    default boolean isLocked(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Idempotent key must not be blank");
        }
        return false;
    }
}
