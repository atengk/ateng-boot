package io.github.atengk.boot.mfa.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * MFA 多因素认证模块专属业务状态码枚举 (63001 ~ 63020)
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum MfaResultCode implements IResultCode {

    /**
     * 动态验证码错误或已过期
     */
    TOTP_CODE_INVALID(63001, "动态验证码错误或已过期"),

    /**
     * 动态验证码格式非法
     */
    TOTP_CODE_FORMAT_INVALID(63002, "动态验证码格式非法"),

    /**
     * 动态验证码已被使用（防重放拦截）
     */
    TOTP_CODE_REPLAYED(63003, "动态验证码已被使用，请等待下一时间周期重试"),

    /**
     * MFA 密钥格式非法或熵值不足
     */
    TOTP_SECRET_INVALID(63004, "MFA 密钥格式非法或熵值不足"),

    /**
     * otpauth 绑定 URI 格式非法或包含非法字符
     */
    OTPAUTH_URI_INVALID(63005, "otpauth 绑定 URI 格式非法或包含非法字符"),

    /**
     * 恢复码无效或已被使用
     */
    RECOVERY_CODE_INVALID(63006, "恢复码无效或已被使用"),

    /**
     * 恢复码哈希格式非法
     */
    RECOVERY_CODE_HASH_INVALID(63007, "恢复码哈希格式非法"),

    /**
     * MFA 防重放存储服务不可用
     */
    REPLAY_GUARD_UNAVAILABLE(63008, "MFA 防重放存储服务不可用"),

    /**
     * MFA 参数配置非法
     */
    MFA_CONFIG_INVALID(63009, "MFA 参数配置非法");

    private final Integer code;
    private final String msg;
}
