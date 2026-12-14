package io.github.atengk.boot.oauth2.server.spi;

import io.github.atengk.boot.oauth2.server.model.OAuth2ConsentRecord;

/**
 * OAuth 2.0 / OIDC 用户授权同意记录持久化 SPI
 * 负责维护 {@code (subjectId, tenantId, clientId)} 维度的授权范围同意记录，支持多租户隔离与增量授权记忆
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface OAuth2ConsentStore {

    /**
     * 保存或覆盖用户在指定租户下对指定客户端的授权同意记录
     *
     * @param consent 授权同意记录
     */
    void saveConsent(OAuth2ConsentRecord consent);

    /**
     * 查询用户在指定租户下对指定客户端的历史同意记录
     *
     * @param subjectId 资源拥有者主体标识
     * @param tenantId  多租户标识（单租户时可为 {@code null}）
     * @param clientId  客户端标识
     * @return 历史同意记录；不存在或已失效时返回 {@code null}
     */
    OAuth2ConsentRecord findConsent(String subjectId, String tenantId, String clientId);

    /**
     * 撤销用户在指定租户下对指定客户端的历史授权同意记录
     *
     * @param subjectId 资源拥有者主体标识
     * @param tenantId  多租户标识（单租户时可为 {@code null}）
     * @param clientId  客户端标识
     */
    void revokeConsent(String subjectId, String tenantId, String clientId);
}
