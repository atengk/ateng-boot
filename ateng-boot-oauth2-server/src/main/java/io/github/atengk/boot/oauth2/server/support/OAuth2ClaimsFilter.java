package io.github.atengk.boot.oauth2.server.support;

import io.github.atengk.boot.oauth2.server.model.OAuth2UserClaims;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OIDC Core Scope 声明白名单裁剪与自定义声明映射过滤器
 * <p>
 * 强制依据令牌实际获批的 {@code grantedScopes} 执行严格白名单字段裁剪，
 * 合并 {@link OAuth2ServerProperties#getCustomScopeClaims()} 扩展映射，
 * 并保证 {@code sub} 声明不可丢失、不可被业务 SPI 覆盖。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2ClaimsFilter {

    private static final Map<String, List<String>> STANDARD_SCOPE_CLAIMS = Map.of(
            "profile", List.of(
                    "name", "family_name", "given_name", "middle_name", "nickname",
                    "preferred_username", "profile", "picture", "website", "gender",
                    "birthdate", "zoneinfo", "locale", "updated_at"
            ),
            "email", List.of("email", "email_verified"),
            "phone", List.of("phone_number", "phone_number_verified"),
            "address", List.of("address")
    );

    private static final Set<String> RESERVED_ID_TOKEN_PROTOCOL_CLAIMS = Set.of(
            "iss", "sub", "aud", "exp", "iat", "auth_time", "nonce", "azp", "at_hash"
    );

    private OAuth2ClaimsFilter() {
    }

    /**
     * 按已授权 Scope 与配置扩展字典执行 UserInfo 返回字段裁剪（强制包含权威 {@code sub}）
     *
     * @param authoritativeSub 授权令牌绑定的权威主体标识 sub
     * @param userClaims       业务 SPI 返回的用户声明对象（可为 null）
     * @param grantedScopes    实际获批的 Scope 集合
     * @param properties       全局配置属性
     * @return 严格裁剪后的 UserInfo 字典
     */
    public static Map<String, Object> filterUserInfoClaims(String authoritativeSub,
                                                           OAuth2UserClaims userClaims,
                                                           Collection<String> grantedScopes,
                                                           OAuth2ServerProperties properties) {
        Map<String, Object> filtered = new LinkedHashMap<>();
        filtered.put("sub", authoritativeSub);
        Map<String, Object> allowedUserClaims = extractAllowedUserClaims(userClaims, grantedScopes, properties);
        for (Map.Entry<String, Object> entry : allowedUserClaims.entrySet()) {
            if (!"sub".equals(entry.getKey())) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(filtered);
    }

    /**
     * 按已授权 Scope 提取允许内嵌至 {@code id_token} 的用户声明子集（自动排除核心协议保留字段）
     *
     * @param userClaims    业务 SPI 返回的用户声明对象
     * @param grantedScopes 实际获批的 Scope 集合
     * @param properties    全局配置属性
     * @return 过滤后的可内嵌声明字典
     */
    public static Map<String, Object> filterIdTokenUserClaims(OAuth2UserClaims userClaims,
                                                              Collection<String> grantedScopes,
                                                              OAuth2ServerProperties properties) {
        Map<String, Object> allowed = extractAllowedUserClaims(userClaims, grantedScopes, properties);
        if (allowed.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Object> safe = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : allowed.entrySet()) {
            if (!RESERVED_ID_TOKEN_PROTOCOL_CLAIMS.contains(entry.getKey())) {
                safe.put(entry.getKey(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(safe);
    }

    /**
     * 解析给定 Scope 集合被授权放行的全部 Claim 名称白名单（始终包含 {@code sub}）
     *
     * @param grantedScopes 已授权 Scope 集合
     * @param properties    全局配置属性
     * @return 允许输出的 Claim 名称白名单
     */
    public static Set<String> resolveAllowedClaimNames(Collection<String> grantedScopes,
                                                       OAuth2ServerProperties properties) {
        Set<String> allowed = new LinkedHashSet<>();
        allowed.add("sub");
        if (grantedScopes == null || grantedScopes.isEmpty()) {
            return allowed;
        }
        Map<String, List<String>> customMapping = properties != null ? properties.getCustomScopeClaims() : null;
        for (String scope : grantedScopes) {
            if (scope == null || scope.isBlank()) {
                continue;
            }
            List<String> stdClaims = STANDARD_SCOPE_CLAIMS.get(scope);
            if (stdClaims != null) {
                allowed.addAll(stdClaims);
            }
            if (customMapping != null) {
                List<String> customClaims = customMapping.get(scope);
                if (customClaims != null) {
                    for (String claimName : customClaims) {
                        if (claimName != null && !claimName.isBlank()) {
                            allowed.add(claimName.trim());
                        }
                    }
                }
            }
        }
        return Collections.unmodifiableSet(allowed);
    }

    private static Map<String, Object> extractAllowedUserClaims(OAuth2UserClaims userClaims,
                                                                Collection<String> grantedScopes,
                                                                OAuth2ServerProperties properties) {
        if (userClaims == null) {
            return Collections.emptyMap();
        }
        Set<String> allowedNames = resolveAllowedClaimNames(grantedScopes, properties);
        Map<String, Object> rawClaims = userClaims.toClaimsMap();
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawClaims.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value != null && allowedNames.contains(key)) {
                result.put(key, value);
            }
        }
        return result;
    }
}
