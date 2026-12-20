package io.github.atengk.boot.oauth2.server.endpoint;

import io.github.atengk.boot.oauth2.server.model.OAuth2DiscoveryMetadata;
import io.github.atengk.boot.oauth2.server.model.OAuth2JwkSetResponse;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * OIDC 1.0 Discovery 与 JWKS 公钥集发布端点控制器
 * 发布 {@code /.well-known/openid-configuration} 与 {@code /.well-known/jwks.json}（路径可配置）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
public class OAuth2DiscoveryEndpoint implements OAuth2ProtocolEndpoint {

    private final OAuth2ServerTemplate serverTemplate;
    private final OAuth2ServerProperties properties;

    public OAuth2DiscoveryEndpoint(OAuth2ServerTemplate serverTemplate, OAuth2ServerProperties properties) {
        this.serverTemplate = serverTemplate;
        this.properties = properties;
    }

    /**
     * 发布 OIDC Discovery 元数据文档
     *
     * @param request 当前 HTTP 请求（未静态配置 issuer 时用于自动推导权威基础 URL）
     * @return 标准 Discovery JSON 响应
     */
    @GetMapping("${ateng.boot.oauth2.server.endpoints.discovery-path:/.well-known/openid-configuration}")
    public ResponseEntity<String> discovery(HttpServletRequest request) {
        String baseUri = ServletUriComponentsBuilder.fromContextPath(request).build().toUriString();
        OAuth2DiscoveryMetadata metadata = serverTemplate.getDiscoveryMetadata(baseUri);
        long maxAgeSeconds = properties.getToken().getJwksCacheMaxAge().getSeconds();
        return OAuth2ProtocolJsonSupport.cacheableJson(metadata, maxAgeSeconds);
    }

    /**
     * 发布标准 RFC 7517 JWKS 公钥集（包含 ACTIVE 与 RETIRED_VERIFY_ONLY 公钥）
     *
     * @return 标准 JWKS JSON 响应
     */
    @GetMapping("${ateng.boot.oauth2.server.endpoints.jwks-path:/.well-known/jwks.json}")
    public ResponseEntity<String> jwks() {
        OAuth2JwkSetResponse jwkSet = serverTemplate.getJwkSet();
        long maxAgeSeconds = properties.getToken().getJwksCacheMaxAge().getSeconds();
        return OAuth2ProtocolJsonSupport.cacheableJson(jwkSet, maxAgeSeconds);
    }
}
