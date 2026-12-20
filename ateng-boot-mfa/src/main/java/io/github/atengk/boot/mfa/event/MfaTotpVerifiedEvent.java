package io.github.atengk.boot.mfa.event;

import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;

/**
 * TOTP 正式校验完成领域事件（零凭据安全审计事件）
 * <p>
 * 仅在带 {@code subjectKey} 的正式校验（{@code verifyTotp} / {@code verifyTotpOrThrow}）完成后发布，
 * 严格排除密钥、动态口令明文等高敏字段，方便上层挂载安全审计与防爆破风控监听器。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public class MfaTotpVerifiedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 受保护主体标识（如 userId / tenant:userId）
     */
    private final String subjectKey;

    /**
     * 校验是否最终放行通过
     */
    private final boolean valid;

    /**
     * 校验结果原因枚举
     */
    private final MfaVerifyFailureReason failureReason;

    /**
     * 命中的服务端时间步长（未命中时为 null）
     */
    private final Long matchedStep;

    /**
     * 相对当前时间步的偏移量（未命中时为 null）
     */
    private final Integer stepDrift;

    /**
     * 校验事件发生时间戳
     */
    private final Instant occurredAt;

    public MfaTotpVerifiedEvent(Object source,
                                String subjectKey,
                                boolean valid,
                                MfaVerifyFailureReason failureReason,
                                Long matchedStep,
                                Integer stepDrift,
                                Instant occurredAt) {
        super(source);
        this.subjectKey = subjectKey;
        this.valid = valid;
        this.failureReason = failureReason;
        this.matchedStep = matchedStep;
        this.stepDrift = stepDrift;
        this.occurredAt = occurredAt != null ? occurredAt : Instant.now();
    }
}
