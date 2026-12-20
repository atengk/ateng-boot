package io.github.atengk.boot.oauth2.server.support;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.oauth2.server.model.OAuth2UserClaims;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwsSigner;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OIDC 1.0 Core {@code id_token} 载荷装配与 {@code RS256} Compact JWS 签发器
 * <p>
 * 自动计算 OIDC Core §3.1.3.6 定义的 {@code at_hash}（取 {@code access_token} ASCII 字节
 * 对应签名摘要算法哈希值的前半段并做无填充 Base64URL 编码），所有时间声明（{@code exp}、{@code iat}、
 * {@code auth_time}）严格以数值秒级 Epoch Seconds 写入，并支持按全局配置开关按需内嵌经过 Scope 裁剪的用户声明。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2IdTokenBuilder {

    private OAuth2IdTokenBuilder() {
    }

    /**
     * 构筑 OIDC 标准 {@code id_token} Claims 并委托 {@link OAuth2JwsSigner} 签发 Compact JWS
     *
     * @param issuer         权威发行方标识 iss
     * @param subjectId      资源拥有者唯一标识 sub
     * @param clientId       目标受众客户端标识（写入 aud 与 azp）
     * @param grantedScopes  本次令牌实际获批的 Scope 集合
     * @param rawAccessToken 关联的不透明访问令牌原文（用于计算 at_hash）
     * @param nonce          授权请求携带的防重放 nonce（可为 null）
     * @param authTime       资源拥有者最近主动认证时间（可为 null）
     * @param issuedAt       签发时间戳
     * @param expiresAt      过期时间戳
     * @param userClaims     可选用户声明对象（仅在 includeUserClaimsInIdToken=true 时裁剪后内嵌）
     * @param properties     授权服务器全局配置属性
     * @param jwsSigner      JWS 签名器 SPI
     * @return 三段式 Compact JWS 格式 id_token
     */
    public static String buildAndSign(String issuer,
                                      String subjectId,
                                      String clientId,
                                      Collection<String> grantedScopes,
                                      String rawAccessToken,
                                      String nonce,
                                      Instant authTime,
                                      Instant issuedAt,
                                      Instant expiresAt,
                                      OAuth2UserClaims userClaims,
                                      OAuth2ServerProperties properties,
                                      OAuth2JwsSigner jwsSigner) {
        if (issuer == null || issuer.isBlank() || subjectId == null || subjectId.isBlank()
                || clientId == null || clientId.isBlank() || issuedAt == null || expiresAt == null
                || jwsSigner == null) {
            throw new IllegalArgumentException("签发 id_token 缺少必填协议声明或签名器");
        }

        Map<String, Object> claims = new LinkedHashMap<>();
        if (properties != null && properties.isIncludeUserClaimsInIdToken() && userClaims != null) {
            claims.putAll(OAuth2ClaimsFilter.filterIdTokenUserClaims(userClaims, grantedScopes, properties));
        }

        claims.put("iss", issuer);
        claims.put("sub", subjectId);
        claims.put("aud", clientId);
        claims.put("azp", clientId);
        claims.put("iat", issuedAt.getEpochSecond());
        claims.put("exp", expiresAt.getEpochSecond());

        if (authTime != null) {
            claims.put("auth_time", authTime.getEpochSecond());
        }
        if (nonce != null && !nonce.isEmpty()) {
            claims.put("nonce", nonce);
        }
        if (rawAccessToken != null && !rawAccessToken.isBlank()) {
            claims.put("at_hash", computeAtHash(rawAccessToken, jwsSigner.getAlgorithm()));
        }

        return jwsSigner.sign(null, claims);
    }

    /**
     * 依据 OIDC Core §3.1.3.6 计算 {@code at_hash} 声明值
     *
     * @param rawAccessToken 访问令牌原文
     * @param jwsAlgorithm   JWS 签名算法（默认 RS256 -> SHA-256 取左 128 bit）
     * @return 无填充 Base64URL 编码的 {@code at_hash}
     */
    public static String computeAtHash(String rawAccessToken, String jwsAlgorithm) {
        if (rawAccessToken == null || rawAccessToken.isBlank()) {
            throw new IllegalArgumentException("计算 at_hash 的访问令牌原文不能为空");
        }
        byte[] asciiBytes = rawAccessToken.getBytes(StandardCharsets.US_ASCII);
        byte[] hash;
        String alg = jwsAlgorithm != null ? jwsAlgorithm.trim().toUpperCase() : "RS256";
        if ("RS384".equals(alg) || "ES384".equals(alg) || "PS384".equals(alg)) {
            hash = digest("SHA-384", asciiBytes);
        } else if ("RS512".equals(alg) || "ES512".equals(alg) || "PS512".equals(alg)) {
            hash = digest("SHA-512", asciiBytes);
        } else {
            hash = DigestUtil.sha256(asciiBytes);
        }
        byte[] leftHalf = Arrays.copyOf(hash, hash.length / 2);
        return CryptoUtil.encodeBase64Url(leftHalf);
    }

    private static byte[] digest(String algorithm, byte[] input) {
        try {
            return MessageDigest.getInstance(algorithm).digest(input);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JDK 缺少摘要算法: " + algorithm, ex);
        }
    }
}
