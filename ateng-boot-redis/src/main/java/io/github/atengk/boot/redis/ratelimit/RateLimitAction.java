package io.github.atengk.boot.redis.ratelimit;

/**
 * 分布式限流无返回值受保护业务闭包
 *
 * @param <E> 允许抛出的受控业务异常类型
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface RateLimitAction<E extends Throwable> {

    /**
     * 执行受限流保护的业务逻辑
     *
     * @throws E 业务受控异常
     */
    void run() throws E;
}
