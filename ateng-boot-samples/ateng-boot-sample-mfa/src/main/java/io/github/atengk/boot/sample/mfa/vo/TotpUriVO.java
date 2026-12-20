package io.github.atengk.boot.sample.mfa.vo;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import lombok.Builder;
import lombok.Data;

/**
 * otpauth://totp/ 链接解析响应视图对象（密钥已脱敏掩码）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class TotpUriVO {

    private String issuer;
    private String account;
    private String maskedSecret;
    private TotpAlgorithm algorithm;
    private int digits;
    private long periodSeconds;
}
