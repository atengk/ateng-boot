package io.github.atengk.boot.social.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Duration;

/**
 * 标准通用 OIDC 应用实例专有配置模型
 * <p>
 * 支持通过 {@code issuerUri} 自动发现 {@code .well-known/openid-configuration}，
 * 亦支持针对内网未暴露 Discovery 的 IdP 手动静态覆写授权、令牌、JWKS 与用户信息端点。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OidcAppConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * OIDC 发行方基础地址（用于自动拼接 /.well-known/openid-configuration 与校验 id_token iss）
     */
    private String issuerUri;

    /**
     * 静态授权端点地址（可选，优先覆盖 Discovery 结果）
     */
    private String authorizationUri;

    /**
     * 静态令牌端点地址（可选，优先覆盖 Discovery 结果）
     */
    private String tokenUri;

    /**
     * 静态 UserInfo 端点地址（可选，优先覆盖 Discovery 结果）
     */
    private String userInfoUri;

    /**
     * 静态 JWKS 公钥集端点地址（可选，优先覆盖 Discovery 结果）
     */
    private String jwksUri;

    /**
     * 静态授权吊销端点地址（可选，优先覆盖 Discovery 结果）
     */
    private String revocationUri;

    /**
     * 是否拉取 UserInfo 并强校 userinfo.sub == id_token.sub，默认 true
     */
    @Builder.Default
    private boolean fetchUserInfo = true;

    /**
     * 是否允许当前实例使用明文 http:// 端点（可选，为空时继承全局 ateng.boot.social.oidc.allow-insecure-http）
     */
    private Boolean allowInsecureHttp;

    /**
     * id_token exp/nbf 校验时钟容忍偏移（可选，为空时继承全局 ateng.boot.social.oidc.clock-skew）
     */
    private Duration clockSkew;
}
