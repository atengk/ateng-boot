package io.github.atengk.boot.oauth2.server.support;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.RsaUtil;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2SigningKey;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwkSetProvider;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OIDC {@code id_token_hint} 非对称 {@code RS256} Compact JWS 验签与声明提取器
 * <p>
 * 专用于 RP-Initiated Logout 端点对 {@code id_token_hint} 实施密码学验签：
 * <ul>
 *     <li>通过 {@link OAuth2JwkSetProvider#findVerificationKey(String)} 检索公钥，同步兼容 {@code ACTIVE} 与 {@code RETIRED_VERIFY_ONLY} 宽限期密钥；</li>
 *     <li>严格核验 {@code alg=RS256} 签名算法、{@code iss} 权威发行方、{@code sub} 与 {@code aud}/{@code azp} 客户端受众；</li>
 *     <li>依据 OIDC RP-Initiated Logout 1.0 §2 规范，显式容忍已过期的 {@code exp} 声明，仅拒绝篡改签名与归属不符的令牌。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2IdTokenVerifier {

    /**
     * 默认从 {@code id_token_hint} 提取可选租户标识的声明键名
     */
    public static final String DEFAULT_TENANT_CLAIM_NAME = "tenant_id";

    private static final String ALG_RS256 = "RS256";

    private static final Set<String> RESERVED_PROTOCOL_CLAIMS = Set.of(
            "iss", "sub", "aud", "azp", "exp", "iat", "auth_time", "nonce", "at_hash"
    );

    private OAuth2IdTokenVerifier() {
    }

    /**
     * 判断给定声明键名是否属于 OIDC 核心协议保留声明
     *
     * @param claimName 待校验的声明键名
     * @return 命中保留声明集合返回 {@code true}
     */
    public static boolean isReservedProtocolClaim(String claimName) {
        return claimName != null && !claimName.isBlank()
                && RESERVED_PROTOCOL_CLAIMS.contains(claimName.trim());
    }

    /**
     * 验签并提取 {@code id_token_hint} 中的核心主体、受众与默认 {@code tenant_id} 声明（容忍已过期 {@code exp}）
     *
     * @param rawIdTokenHint   原始 Compact JWS 字符串
     * @param expectedIssuer   当前授权服务器权威发行方 iss
     * @param expectedClientId 可选期望匹配的客户端标识（用于交叉核对 client_id 参数）
     * @param jwkSetProvider   JWKS 验签公钥提供者
     * @return 验签通过的核心声明视图
     */
    public static VerifiedIdTokenHint verifyIdTokenHint(String rawIdTokenHint,
                                                        String expectedIssuer,
                                                        String expectedClientId,
                                                        OAuth2JwkSetProvider jwkSetProvider) {
        return verifyIdTokenHint(
                rawIdTokenHint,
                expectedIssuer,
                expectedClientId,
                jwkSetProvider,
                DEFAULT_TENANT_CLAIM_NAME
        );
    }

    /**
     * 验签并提取 {@code id_token_hint} 中的核心主体、受众与可选自定义租户声明（容忍已过期 {@code exp}）
     *
     * @param rawIdTokenHint   原始 Compact JWS 字符串
     * @param expectedIssuer   当前授权服务器权威发行方 iss
     * @param expectedClientId 可选期望匹配的客户端标识（用于交叉核对 client_id 参数）
     * @param jwkSetProvider   JWKS 验签公钥提供者
     * @param tenantClaimName  可选租户声明键名（为 null 或空白时显式禁用提取；禁止使用 OIDC 核心保留声明）
     * @return 验签通过的核心声明视图
     */
    public static VerifiedIdTokenHint verifyIdTokenHint(String rawIdTokenHint,
                                                        String expectedIssuer,
                                                        String expectedClientId,
                                                        OAuth2JwkSetProvider jwkSetProvider,
                                                        String tenantClaimName) {
        String normalizedTenantClaimName = (tenantClaimName != null && !tenantClaimName.isBlank())
                ? tenantClaimName.trim() : null;
        if (normalizedTenantClaimName != null && isReservedProtocolClaim(normalizedTenantClaimName)) {
            throw new IllegalArgumentException(
                    "tenantClaimName 不能使用 OIDC 核心保留声明: " + normalizedTenantClaimName);
        }
        if (rawIdTokenHint == null || rawIdTokenHint.isBlank()) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 不能为空");
        }
        if (jwkSetProvider == null) {
            throw OAuth2ProtocolException.signingKeyUnavailable("缺少 OAuth2JwkSetProvider，无法验证 id_token_hint", null);
        }

        String trimmed = rawIdTokenHint.trim();
        String[] parts = trimmed.split("\\.", -1);
        if (parts.length != 3 || parts[0].isBlank() || parts[1].isBlank() || parts[2].isBlank()) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 非合法三段式 Compact JWS 格式");
        }

        Map<String, Object> header;
        Map<String, Object> claims;
        byte[] signatureBytes;
        try {
            String headerJson = new String(CryptoUtil.decodeBase64Url(parts[0]), StandardCharsets.UTF_8);
            String payloadJson = new String(CryptoUtil.decodeBase64Url(parts[1]), StandardCharsets.UTF_8);
            header = JsonUtil.parseMap(headerJson);
            claims = JsonUtil.parseMap(payloadJson);
            signatureBytes = CryptoUtil.decodeBase64Url(parts[2]);
        } catch (Exception ex) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 载荷或签名 Base64URL 解码失败");
        }

        if (header == null || claims == null) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 头部或载荷 JSON 缺失");
        }

        Object algObj = header.get("alg");
        if (!(algObj instanceof String algStr) || !ALG_RS256.equals(algStr.trim())) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 仅支持 RS256 签名算法");
        }

        String kid = header.get("kid") instanceof String k && !k.isBlank() ? k.trim() : null;
        OAuth2SigningKey verificationKey = jwkSetProvider.findVerificationKey(kid);
        if (verificationKey == null || !(verificationKey.getPublicKey() instanceof RSAPublicKey rsaPublicKey)) {
            throw OAuth2ProtocolException.invalidIdTokenHint("未找到与 id_token_hint kid 匹配的可用验签公钥");
        }

        String signingInput = parts[0] + "." + parts[1];
        boolean verified;
        try {
            verified = RsaUtil.verifySha256(
                    signingInput.getBytes(StandardCharsets.US_ASCII),
                    signatureBytes,
                    rsaPublicKey
            );
        } catch (Exception ex) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint JWS RSA 验签执行失败");
        }
        if (!verified) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint JWS 签名验签未通过");
        }

        String iss = extractNonBlankString(claims.get("iss"));
        if (iss == null || (expectedIssuer != null && !stripTrailingSlash(expectedIssuer).equals(stripTrailingSlash(iss)))) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 发行方 iss 与当前授权服务器不一致");
        }

        String sub = extractNonBlankString(claims.get("sub"));
        if (sub == null) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 缺少必填主体声明 sub");
        }

        List<String> audiences = extractAudiences(claims.get("aud"));
        if (audiences.isEmpty()) {
            throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 缺少合法受众声明 aud");
        }

        String azp = extractNonBlankString(claims.get("azp"));
        if (expectedClientId != null && !expectedClientId.isBlank()) {
            String trimmedExpectedClient = expectedClientId.trim();
            if (!audiences.contains(trimmedExpectedClient)) {
                throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 受众 aud 与请求参数 client_id 不一致");
            }
            if (azp != null && !azp.equals(trimmedExpectedClient)) {
                throw OAuth2ProtocolException.invalidIdTokenHint("id_token_hint 授权方 azp 与请求参数 client_id 不一致");
            }
        }

        String resolvedClientId;
        if (expectedClientId != null && !expectedClientId.isBlank()) {
            resolvedClientId = expectedClientId.trim();
        } else if (azp != null && audiences.contains(azp)) {
            resolvedClientId = azp;
        } else {
            resolvedClientId = audiences.get(0);
        }

        String tenantId = normalizedTenantClaimName != null
                ? extractOptionalTenantClaim(claims.get(normalizedTenantClaimName))
                : null;
        return new VerifiedIdTokenHint(sub, resolvedClientId, audiences, iss, tenantId);
    }

    private static String extractOptionalTenantClaim(Object obj) {
        if (obj instanceof String str) {
            return str.isBlank() ? null : str.trim();
        }
        if (obj instanceof Byte || obj instanceof Short || obj instanceof Integer
                || obj instanceof Long || obj instanceof BigInteger) {
            return obj.toString();
        }
        return null;
    }

    private static List<String> extractAudiences(Object audObj) {
        if (audObj instanceof String str) {
            return str.isBlank() ? Collections.emptyList() : List.of(str.trim());
        }
        if (audObj instanceof Collection<?> col) {
            List<String> result = new ArrayList<>(col.size());
            for (Object item : col) {
                if (item instanceof String s && !s.isBlank()) {
                    result.add(s.trim());
                }
            }
            return Collections.unmodifiableList(result);
        }
        return Collections.emptyList();
    }

    private static String extractNonBlankString(Object obj) {
        if (obj instanceof String str && !str.isBlank()) {
            return str.trim();
        }
        return null;
    }

    private static String stripTrailingSlash(String uri) {
        String result = uri.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    /**
     * 验签通过后的 {@code id_token_hint} 不可变核心声明视图
     *
     * @param subjectId 主体唯一标识 sub
     * @param clientId  解析出的目标客户端标识
     * @param audiences 受众 aud 列表
     * @param issuer    发行方 iss
     * @param tenantId  可选租户标识声明（缺失、禁用提取或类型不兼容时为 null）
     */
    public record VerifiedIdTokenHint(
            String subjectId,
            String clientId,
            List<String> audiences,
            String issuer,
            String tenantId
    ) {
        /**
         * 向后兼容的四参构造重载（{@code tenantId} 默认为 {@code null}）
         *
         * @param subjectId 主体唯一标识 sub
         * @param clientId  解析出的目标客户端标识
         * @param audiences 受众 aud 列表
         * @param issuer    发行方 iss
         */
        public VerifiedIdTokenHint(String subjectId,
                                   String clientId,
                                   List<String> audiences,
                                   String issuer) {
            this(subjectId, clientId, audiences, issuer, null);
        }
    }
}
