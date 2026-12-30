package io.github.atengk.boot.web.ratelimit.store;

/**
 * 单次原子限流许可获取结果契约
 * 由单次原子操作（单机锁或单次 1-RTT Redis/Redisson Lua 脚本）同步返回，彻底消除二次查询残余配额的额外 RTT 与竞态偏差
 *
 * @param acquired         是否成功获取令牌许可（true 放行，false 超限拦截）
 * @param remaining        当前时间窗口内剩余可用许可数（未知或回退模式时可为 {@code -1}）
 * @param retryAfterMillis 被限流时建议重试等待的精确毫秒数（放行时为 0）
 * @author Ateng
 * @since 2026-12-25
 */
public record RateLimitResult(
        boolean acquired,
        long remaining,
        long retryAfterMillis
) {

    /**
     * 计算符合 RFC 7231 / HTTP {@code Retry-After} 规范的向上取整等待秒数（被限流时至少为 1 秒）
     *
     * @return 等待秒数；放行时返回 0
     */
    public long retryAfterSeconds() {
        if (acquired) {
            return 0L;
        }
        if (retryAfterMillis <= 0L) {
            return 1L;
        }
        return Math.max(1L, (retryAfterMillis + 999L) / 1000L);
    }
}
