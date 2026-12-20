package io.github.atengk.boot.social.provider.oidc;

import lombok.Builder;
import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;

/**
 * OIDC Discovery 元数据与生效端点不可变值对象
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Getter
@Builder
public class OidcDiscoveryMetadata implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * OIDC 发行方权威标识 iss
     */
    private final String issuer;

    /**
     * 授权端点 URL
     */
    private final String authorizationEndpoint;

    /**
     * 令牌端点 URL
     */
    private final String tokenEndpoint;

    /**
     * UserInfo 用户信息端点 URL
     */
    private final String userInfoEndpoint;

    /**
     * JWKS 公钥集端点 URL
     */
    private final String jwksUri;

    /**
     * 令牌吊销端点 URL（RFC 7009）
     */
    private final String revocationEndpoint;
}
