package io.github.atengk.boot.sample.mfa.vo;

import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;
import lombok.Builder;
import lombok.Data;

import java.time.Instant;

/**
 * 零凭据 MFA 校验安全审计事件视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class MfaAuditEventVO {

    private String subjectKey;
    private boolean valid;
    private MfaVerifyFailureReason failureReason;
    private Long matchedStep;
    private Integer stepDrift;
    private Instant occurredAt;
}
