package io.github.atengk.boot.oauth2.server.spi;

import io.github.atengk.boot.oauth2.server.model.OAuth2UserClaims;

import java.util.Set;

/**
 * OIDC 用户标准声明装载 SPI
 * 由宿主业务层按需提供用户档案字段，引擎内部将在 {@code id_token}（按需）及 {@code /oauth2/userinfo} 端点
 * 自动基于已授权 Scope 实施字段白名单裁剪与权威 {@code sub} 强一致覆盖
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface OAuth2UserClaimsProvider {

    /**
     * 根据主体标识、租户及本次实际授予的 Scope 集合加载用户声明视图
     *
     * @param subjectId     资源拥有者主体标识
     * @param tenantId      可选多租户标识
     * @param grantedScopes 本次令牌实际已授权的 Scope 集合
     * @param clientId      目标客户端标识
     * @return 用户声明载体（若无更多用户扩展字段，至少应确保 {@code sub} 与入参一致）
     */
    OAuth2UserClaims loadUserClaims(String subjectId, String tenantId, Set<String> grantedScopes, String clientId);
}
