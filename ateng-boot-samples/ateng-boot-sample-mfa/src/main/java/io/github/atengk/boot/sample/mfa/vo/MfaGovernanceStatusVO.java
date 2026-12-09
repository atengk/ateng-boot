package io.github.atengk.boot.sample.mfa.vo;

import io.github.atengk.boot.mfa.enums.MfaReplayFailurePolicy;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import lombok.Builder;
import lombok.Data;

/**
 * MFA 运行时治理状态与防重放实现巡检视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class MfaGovernanceStatusVO {

    private boolean enabled;
    private String defaultIssuer;
    private TotpAlgorithm defaultAlgorithm;
    private int defaultDigits;
    private long defaultPeriodSeconds;
    private int defaultAllowedSkew;
    private String replayGuardType;
    private MfaReplayFailurePolicy replayFailurePolicy;
    private String replayKeyPrefix;
    private long replayExtraTtlSeconds;
    private Long subjectLastAcceptedStep;
}
