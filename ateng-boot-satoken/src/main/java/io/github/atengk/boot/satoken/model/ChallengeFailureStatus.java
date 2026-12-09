package io.github.atengk.boot.satoken.model;

/**
 * 挑战令牌失败记录原子处理状态枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
public enum ChallengeFailureStatus {

    /**
     * 失败次数已原子递增，当前挑战令牌仍在允许试错范围内且保持有效
     */
    RECORDED,

    /**
     * 失败次数已达到最大允许上限（maxAttempts），挑战令牌已在同一原子事务中被立即自毁
     */
    EXHAUSTED_DESTROYED,

    /**
     * 挑战令牌不存在、已自然过期或已被提前消费/销毁
     */
    NOT_FOUND_OR_EXPIRED
}
