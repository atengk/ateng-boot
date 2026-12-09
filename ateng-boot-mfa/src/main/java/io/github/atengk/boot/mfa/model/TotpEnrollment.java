package io.github.atengk.boot.mfa.model;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;

import java.time.Duration;

/**
 * 一站式 TOTP 启用开户载体
 * <p>
 * 显式覆写 {@link #toString()} 对 {@code secret} 与 {@code otpAuthUri} 执行脱敏掩码，
 * 防止开发期误将开户对象直接序列化打印到控制台或日志系统导致密钥泄漏。
 * </p>
 *
 * @param secret     无填充大写 Base32 密钥
 * @param otpAuthUri 标准 RFC 3986 {@code otpauth://totp/} 绑定 URI
 * @param issuer     签发方名称
 * @param account    账户标识
 * @param algorithm  HMAC 摘要算法
 * @param digits     动态验证码位数
 * @param period     时间步长周期
 * @author Ateng
 * @since 2026-12-09
 */
public record TotpEnrollment(
        String secret,
        String otpAuthUri,
        String issuer,
        String account,
        TotpAlgorithm algorithm,
        int digits,
        Duration period
) {

    @Override
    public String toString() {
        String maskedUri = otpAuthUri != null
                ? otpAuthUri.replaceAll("(secret=)[^&]+", "$1" + TotpUri.maskSecret(secret))
                : null;
        return "TotpEnrollment["
                + "secret='" + TotpUri.maskSecret(secret) + '\''
                + ", otpAuthUri='" + maskedUri + '\''
                + ", issuer='" + issuer + '\''
                + ", account='" + account + '\''
                + ", algorithm=" + algorithm
                + ", digits=" + digits
                + ", period=" + period
                + ']';
    }
}
