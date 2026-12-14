package io.github.atengk.boot.oauth2.server.support;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;

import java.security.SecureRandom;

/**
 * OAuth 2.0 高熵不透明令牌生成与 SHA-256 摘要计算器
 * 基于 256-bit {@link SecureRandom} 生成 URL 安全令牌原文，并通过 {@link DigestUtil#sha256Hex(String)} 计算持久层存储摘要
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2TokenGenerator {

    private static final int TOKEN_BYTE_LENGTH = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private OAuth2TokenGenerator() {
    }

    /**
     * 生成 256-bit（43 位无填充 Base64URL）高熵随机令牌或随机家族 ID
     *
     * @return 高熵随机令牌原文
     */
    public static String generateToken() {
        byte[] bytes = new byte[TOKEN_BYTE_LENGTH];
        SECURE_RANDOM.nextBytes(bytes);
        return CryptoUtil.encodeBase64Url(bytes);
    }

    /**
     * 计算原始令牌的 SHA-256 小写十六进制摘要（用于安全持久层检索，严禁直接落盘明文令牌）
     *
     * @param rawToken 原始令牌文本
     * @return 64 位小写十六进制 SHA-256 摘要
     */
    public static String hashToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("待摘要计算的原始令牌不能为空");
        }
        return DigestUtil.sha256Hex(rawToken);
    }
}
