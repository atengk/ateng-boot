package io.github.atengk.boot.mfa.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * TOTP 校验结果状态与失败原因枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum MfaVerifyFailureReason implements IBaseEnum<String> {

    /**
     * 校验通过（无失败原因）
     */
    NONE("NONE", "校验通过"),

    /**
     * 动态验证码格式非法（非纯 ASCII 数字或位数不符）
     */
    INVALID_FORMAT("INVALID_FORMAT", "验证码格式非法"),

    /**
     * 动态验证码在允许时间偏移窗口内均不匹配
     */
    MISMATCH("MISMATCH", "验证码不匹配或已过期"),

    /**
     * 同一时间窗内动态验证码已被使用，触发防重放拦截
     */
    REPLAYED("REPLAYED", "同时间窗内验证码已被重放");

    private final String code;
    private final String label;
}
