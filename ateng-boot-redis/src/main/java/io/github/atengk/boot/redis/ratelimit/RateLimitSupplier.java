package io.github.atengk.boot.redis.ratelimit;

/**
 * 分布式限流带返回值受保护业务闭包
 *
 * @param <T> 返回值类型
 * @param <E> 允许抛出的受控业务异常类型
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface RateLimitSupplier<T, E extends Throwable> {

    /**
     * 执行受限流保护的业务逻辑
     *
     * @return 业务结果
     * @throws E 业务受控异常
     */
    T get() throws E;
}
