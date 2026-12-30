package io.github.atengk.boot.realtime.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 令牌不可逆指纹（Token Fingerprint）计算工具
 * <p>
 * 使用标准 SHA-256 算法将原始访问令牌压缩为 64 位小写十六进制不可逆摘要，
 * 用于在 {@code RealtimeSession}、短票据与集群单端强退广播中精准关联特定会话令牌，
 * 同时确保内存、日志与 Redis 广播载荷中绝不留存任何明文凭据。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public final class RealtimeTokenFingerprintUtil {

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private RealtimeTokenFingerprintUtil() {
    }

    /**
     * 计算原始令牌的 SHA-256 不可逆十六进制指纹
     *
     * @param rawToken 原始访问令牌（为空或空白时返回 {@code null}）
     * @return 64 位小写十六进制指纹摘要，入参为空时返回 {@code null}
     */
    public static String fingerprint(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.trim().getBytes(StandardCharsets.UTF_8));
            char[] hex = new char[hash.length * 2];
            for (int i = 0; i < hash.length; i++) {
                int v = hash[i] & 0xFF;
                hex[i * 2] = HEX_DIGITS[v >>> 4];
                hex[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
            }
            return new String(hex);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少标准 SHA-256 摘要算法实现", ex);
        }
    }
}
