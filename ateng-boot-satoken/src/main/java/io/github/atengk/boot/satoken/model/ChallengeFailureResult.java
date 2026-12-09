package io.github.atengk.boot.satoken.model;

import java.io.Serial;
import java.io.Serializable;

/**
 * 挑战令牌失败累加与耗尽自毁原子操作结果（不可变值对象）
 *
 * @param status            原子执行结果状态（累计成功 / 满次数自毁 / 令牌不存在或已过期）
 * @param failedAttempts    累计已失败次数
 * @param maxAttempts       允许的最大失败次数上限
 * @param remainingAttempts 剩余可试错次数（已自毁或失效时为 0）
 * @param destroyed         当前挑战令牌是否已在本操作或此前被销毁/失效
 * @author Ateng
 * @since 2026-12-09
 */
public record ChallengeFailureResult(
        ChallengeFailureStatus status,
        int failedAttempts,
        int maxAttempts,
        int remainingAttempts,
        boolean destroyed
) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 构造“失败已记录且挑战令牌仍有效”结果
     *
     * @param failedAttempts 累计失败次数
     * @param maxAttempts    最大允许失败次数
     * @return {@link ChallengeFailureResult}
     */
    public static ChallengeFailureResult recorded(int failedAttempts, int maxAttempts) {
        int remaining = Math.max(0, maxAttempts - failedAttempts);
        return new ChallengeFailureResult(
                ChallengeFailureStatus.RECORDED, failedAttempts, maxAttempts, remaining, false);
    }

    /**
     * 构造“达到最大失败次数并在同一原子事务中自毁”结果
     *
     * @param failedAttempts 累计失败次数
     * @param maxAttempts    最大允许失败次数
     * @return {@link ChallengeFailureResult}
     */
    public static ChallengeFailureResult exhaustedDestroyed(int failedAttempts, int maxAttempts) {
        return new ChallengeFailureResult(
                ChallengeFailureStatus.EXHAUSTED_DESTROYED, failedAttempts, maxAttempts, 0, true);
    }

    /**
     * 构造“挑战令牌不存在、已过期或已销毁”结果
     *
     * @return {@link ChallengeFailureResult}
     */
    public static ChallengeFailureResult notFound() {
        return new ChallengeFailureResult(
                ChallengeFailureStatus.NOT_FOUND_OR_EXPIRED, 0, 0, 0, true);
    }

    /**
     * 判断挑战令牌是否因达到重试上限而原子自毁
     *
     * @return true 表示已耗尽并自毁
     */
    public boolean isExhausted() {
        return status == ChallengeFailureStatus.EXHAUSTED_DESTROYED;
    }

    /**
     * 判断失败是否已记录且挑战令牌仍然有效
     *
     * @return true 表示仍允许后续尝试
     */
    public boolean isRecorded() {
        return status == ChallengeFailureStatus.RECORDED;
    }

    /**
     * 判断挑战令牌是否已不存在或过期
     *
     * @return true 表示不存在或已失效
     */
    public boolean isNotFoundOrExpired() {
        return status == ChallengeFailureStatus.NOT_FOUND_OR_EXPIRED;
    }
}
