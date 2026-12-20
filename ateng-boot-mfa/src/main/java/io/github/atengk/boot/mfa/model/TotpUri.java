package io.github.atengk.boot.mfa.model;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;

import java.time.Duration;

/**
 * RFC 3986 otpauth://totp/ 绑定链接强类型领域模型
 * <p>
 * 显式覆写 {@link #toString()} 对 {@code secret} 执行掩码，严防意外打印至日志造成密钥泄漏。
 * </p>
 *
 * @param issuer    签发方名称（可能为空串或 null，视解析源而定）
 * @param account   用户账户标识（如邮箱、用户名）
 * @param secret    无填充大写 Base32 密钥
 * @param algorithm HMAC 摘要算法
 * @param digits    动态口令位数
 * @param period    时间步长周期
 * @author Ateng
 * @since 2026-12-09
 */
public record TotpUri(
        String issuer,
        String account,
        String secret,
        TotpAlgorithm algorithm,
        int digits,
        Duration period
) {

    /**
     * 对高敏密钥进行尾缀保留掩码处理
     *
     * @param rawSecret 原始密钥
     * @return 掩码后的脱敏摘要
     */
    public static String maskSecret(String rawSecret) {
        if (rawSecret == null || rawSecret.isEmpty()) {
            return "****";
        }
        if (rawSecret.length() <= 4) {
            return "****";
        }
        return "****" + rawSecret.substring(rawSecret.length() - 4);
    }

    @Override
    public String toString() {
        return "TotpUri["
                + "issuer='" + issuer + '\''
                + ", account='" + account + '\''
                + ", secret='" + maskSecret(secret) + '\''
                + ", algorithm=" + algorithm
                + ", digits=" + digits
                + ", period=" + period
                + ']';
    }
}
