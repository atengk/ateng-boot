package io.github.atengk.boot.sample.mfa.vo;

import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;
import lombok.Builder;
import lombok.Data;

/**
 * TOTP 校验结果响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class TotpVerifyVO {

    private boolean valid;
    private MfaVerifyFailureReason failureReason;
    private Long matchedStep;
    private Integer stepDrift;
    private Long lastAcceptedStep;
}
