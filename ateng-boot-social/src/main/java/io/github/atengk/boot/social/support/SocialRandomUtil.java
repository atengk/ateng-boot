package io.github.atengk.boot.social.support;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * 社交登录密码学安全随机串、PKCE 摘要与敏感凭据脱敏辅助工具
 *
 * @author Ateng
 * @since 2026-12-07
 */
public final class SocialRandomUtil {

    private static final int TOKEN_BYTE_LENGTH = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private static final Pattern QUERY_SECRET_PATTERN = Pattern.compile(
            "(?i)([?&](?:client_secret|corpsecret|secret|access_token|refresh_token|id_token)=)([^&\\s]+)"
    );
    private static final Pattern JSON_SECRET_PATTERN = Pattern.compile(
            "(?i)(\"(?:client_secret|corpsecret|clientSecret|access_token|accessToken|refresh_token|refreshToken|id_token|idToken)\"\\s*:\\s*\")([^\"]+)(\")"
    );

    private SocialRandomUtil() {
    }

    /**
     * 基于 256-bit {@link SecureRandom} 生成 URL 安全的 Base64URL 无填充随机令牌
     *
     * @return 高熵随机令牌（43 个字符，256-bit 熵）
     */
    public static String generateSecureToken() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        return CryptoUtil.encodeBase64Url(bytes);
    }

    /**
     * 按 RFC 7636 计算 OAuth 2.1 PKCE {@code S256} 挑战码 {@code BASE64URL-ENCODE(SHA256(ASCII(code_verifier)))}
     *
     * @param codeVerifier 高熵随机 code_verifier
     * @return Base64URL 无填充摘要字符串
     */
    public static String generatePkceCodeChallenge(String codeVerifier) {
        if (codeVerifier == null || codeVerifier.isBlank()) {
            throw new IllegalArgumentException("PKCE code_verifier 不能为空");
        }
        byte[] digest = DigestUtil.sha256(codeVerifier.getBytes(StandardCharsets.US_ASCII));
        return CryptoUtil.encodeBase64Url(digest);
    }

    /**
     * 对异常信息或日志片段中的已知敏感凭据与令牌参数执行确定性脱敏，严防密钥明文泄漏
     *
     * @param text    原始文本
     * @param secrets 已知需强遮蔽的明文凭据列表
     * @return 脱敏后的安全文本
     */
    public static String maskSensitive(String text, String... secrets) {
        if (text == null || text.isBlank()) {
            return text;
        }
        String sanitized = QUERY_SECRET_PATTERN.matcher(text).replaceAll("$1***");
        sanitized = JSON_SECRET_PATTERN.matcher(sanitized).replaceAll("$1***$3");
        if (secrets != null) {
            for (String secret : secrets) {
                if (secret != null && !secret.isBlank()) {
                    sanitized = sanitized.replace(secret, "***");
                }
            }
        }
        return sanitized;
    }
}
