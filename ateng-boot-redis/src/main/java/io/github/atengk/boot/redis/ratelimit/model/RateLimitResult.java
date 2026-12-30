package io.github.atengk.boot.redis.ratelimit.model;

/**
 * 分布式连续令牌桶限流原子判定结果模型
 * <p>
 * 由 1-RTT 原子 Lua 脚本直接返回，完整透出放行状态、本次扣减后剩余令牌数、窗口容量上限、
 * 被拒后的精确重试等待毫秒数（{@code Retry-After}）及桶回满预计时间戳。
 * </p>
 *
 * @param acquired         是否成功获取本次请求的令牌
 * @param remaining        当前剩余可用令牌数（向下取整，>= 0）
 * @param limit            当前限流窗口令牌容量上限
 * @param retryAfterMillis 被拒后建议的最小重试等待毫秒数（放行时为 0）
 * @param resetEpochMillis 令牌桶预计回满的 Unix 毫秒时间戳（服务端权威时钟基准）
 * @author Ateng
 * @since 2026-12-26
 */
public record RateLimitResult(
        boolean acquired,
        long remaining,
        long limit,
        long retryAfterMillis,
        long resetEpochMillis
) {
}
