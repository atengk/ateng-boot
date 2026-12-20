package io.github.atengk.boot.mfa.replay;

import java.time.Duration;

/**
 * 同时间步 TOTP 防重放守卫 SPI
 * <p>
 * 遵循 RFC 6238 §5.2 严格单调高水位契约：针对同一主体标识 {@code subjectKey}，
 * 仅当本次命中的时间步 {@code acceptedStep} 严格大于最近一次已接受步长（或历史记录已过期/不存在）时放行并原子推进水位，
 * 既拦截同一时间周期内的二次重放，也彻底阻断有效漂移窗内的时间步回退重放。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public interface MfaReplayGuard {

    /**
     * 原子的“先检查高水位后推进记录”防重放占锁操作
     *
     * @param subjectKey   受保护主体键（如 {@code user:1001} 或 {@code tenantA:user:1001}，非空白）
     * @param acceptedStep 本次校验命中的服务端 TOTP 时间步长（非负且不超过 {@code 2^53 - 1}）
     * @param ttl          记录保留时长（必须覆盖完整漂移窗口 {@code (2 * skew + 1) * period + extraTtl}）
     * @return 若本次为有效首次消费且原子推进成功返回 {@code true}；若已发生同步长重放或步长回退返回 {@code false}
     */
    boolean tryAcquire(String subjectKey, long acceptedStep, Duration ttl);

    /**
     * 对称清理指定主体的防重放高水位记录（用于重置 MFA 密钥、解绑重绑或测试现场清理）
     *
     * @param subjectKey 受保护主体键
     */
    void clear(String subjectKey);

    /**
     * 只读查询指定主体当前尚未过期的最高已接受时间步长
     *
     * @param subjectKey 受保护主体键
     * @return 最近一次已消费时间步长；不存在或已过期时返回 {@code null}
     */
    Long getLastAcceptedStep(String subjectKey);
}
