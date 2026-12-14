package io.github.atengk.boot.sample.oauth2.server.vo;

import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Set;

/**
 * 零秘钥 OAuth 2.0 已注册客户端公开视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RegisteredClientVO {

    private String clientId;
    private String clientName;
    private OAuth2ClientType clientType;
    private Set<OAuth2ClientAuthMethod> tokenEndpointAuthMethods;
    private Set<OAuth2GrantType> authorizedGrantTypes;
    private Set<String> redirectUris;
    private Set<String> postLogoutRedirectUris;
    private Set<String> allowedScopes;
    private Boolean requirePkce;
    private boolean autoApprove;
    private String tenantId;

    /**
     * 从零秘钥领域模型转换为对外公开视图
     *
     * @param client OAuth2Client 公开模型
     * @return 公开视图对象
     */
    public static RegisteredClientVO from(OAuth2Client client) {
        return RegisteredClientVO.builder()
                .clientId(client.getClientId())
                .clientName(client.getClientName())
                .clientType(client.getClientType())
                .tokenEndpointAuthMethods(client.getTokenEndpointAuthMethods())
                .authorizedGrantTypes(client.getAuthorizedGrantTypes())
                .redirectUris(client.getRedirectUris())
                .postLogoutRedirectUris(client.getPostLogoutRedirectUris())
                .allowedScopes(client.getAllowedScopes())
                .requirePkce(client.getRequirePkce())
                .autoApprove(client.isAutoApprove())
                .tenantId(client.getTenantId())
                .build();
    }
}
