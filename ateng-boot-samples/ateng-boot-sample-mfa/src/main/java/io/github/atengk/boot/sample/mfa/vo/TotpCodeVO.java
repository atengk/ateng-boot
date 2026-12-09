package io.github.atengk.boot.sample.mfa.vo;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import lombok.Builder;
import lombok.Data;

/**
 * TOTP 动态口令生成响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class TotpCodeVO {

    private String code;
    private long timeStep;
    private long periodSeconds;
    private int digits;
    private TotpAlgorithm algorithm;
}
