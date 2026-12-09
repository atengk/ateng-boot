package io.github.atengk.boot.sample.mfa.vo;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import lombok.Builder;
import lombok.Data;

/**
 * 自定义策略（如租户高敏策略）TOTP 开户、口令生成与防重放闭环演示视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class CustomOptionsDemoVO {

    private String subjectKey;
    private String maskedSecret;
    private String otpAuthUriMasked;
    private TotpAlgorithm algorithm;
    private int digits;
    private long periodSeconds;
    private int allowedSkew;
    private boolean firstVerifyValid;
    private boolean replayBlocked;
}
