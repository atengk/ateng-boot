package io.github.atengk.boot.redis.idempotent.enums;

/**
 * 分布式防重幂等拦截策略枚举
 *
 * @author Ateng
 * @since 2026-12-26
 */
public enum DuplicateStrategy {

    /**
     * 检测到重复请求时直接抛出 {@link io.github.atengk.boot.core.exception.IdempotentException}（默认，100% 向后兼容）
     */
    THROW_EXCEPTION,

    /**
     * 若目标键处于 {@code SUCCESS} 已成功终态则静默返回 {@code null}（适用于 MQ 消费端直接 ACK 防进死信队列）；
     * 若仍处于 {@code TRYING} 处理中则仍抛出 {@link io.github.atengk.boot.core.exception.IdempotentException} 触发上游重试
     */
    RETURN_NULL_ON_SUCCESS,

    /**
     * 首次执行成功时在体积上限内缓存返回值，后续重复请求命中 {@code SUCCESS} 终态时原样回放缓存结果；
     * 若仍处于 {@code TRYING} 或未缓存结果（如超过体积上限降级）则回退抛出 {@link io.github.atengk.boot.core.exception.IdempotentException}
     */
    REPLAY_RESULT
}
