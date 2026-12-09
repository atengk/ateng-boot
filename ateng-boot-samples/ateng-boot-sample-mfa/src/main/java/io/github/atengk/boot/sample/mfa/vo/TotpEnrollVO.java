package io.github.atengk.boot.sample.mfa.vo;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import lombok.Builder;
import lombok.Data;

/**
 * TOTP 首次启用开户响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class TotpEnrollVO {

    private String secret;
    private String otpAuthUri;
    private String issuer;
    private String account;
    private TotpAlgorithm algorithm;
    private int digits;
    private long periodSeconds;
}
