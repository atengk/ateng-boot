package io.github.atengk.boot.redis.lock.template;

/**
 * 带单调递增栅栏令牌（Fencing Token）的分布式锁计算型函数式闭包
 * <p>
 * 配合 {@link DistributedLockTemplate#executeFenced} 使用，在临界区内部获取 Redisson {@code RFencedLock} 颁发的全局单调递增令牌，
 * 供下游数据库乐观更新或外部存储防旧主脑裂覆盖写使用。
 * </p>
 *
 * @param <T> 返回值泛型
 * @param <E> 闭包声明抛出的异常类型
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface FencedLockFunction<T, E extends Throwable> {

    /**
     * 执行受栅栏分布式锁保护的业务逻辑
     *
     * @param fencingToken 本次加锁获得的单调递增栅栏令牌（大于 0）
     * @return 业务执行结果
     * @throws E 业务逻辑抛出的异常
     */
    T apply(long fencingToken) throws E;
}
