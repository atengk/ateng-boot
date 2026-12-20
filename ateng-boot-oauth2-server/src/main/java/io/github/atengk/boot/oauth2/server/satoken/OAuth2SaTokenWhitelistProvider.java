package io.github.atengk.boot.oauth2.server.satoken;

import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * OAuth 2.0 / OIDC 标准协议端点 Sa-Token 路由白名单自动提供者
 * <p>
 * 将 7 个可配置标准协议端点注入 {@link SaTokenWhitelistProvider}，
 * 确保未登录访问 {@code /oauth2/authorize} 等协议路径时不被 {@code AtengSaTokenInterceptor} 拦截为业务 401 JSON，
 * 而是平滑放行进入授权端点触发 302 登录页跳转或 {@code prompt=none} 协议回跳。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class OAuth2SaTokenWhitelistProvider implements SaTokenWhitelistProvider {

    private final Set<String> whitelistPaths;

    public OAuth2SaTokenWhitelistProvider(OAuth2ServerProperties properties) {
        if (properties == null || properties.getEndpoints() == null) {
            this.whitelistPaths = Collections.emptySet();
            return;
        }
        OAuth2ServerProperties.EndpointsProperties endpoints = properties.getEndpoints();
        Set<String> paths = new LinkedHashSet<>(7);
        addIfPresent(paths, endpoints.getDiscoveryPath());
        addIfPresent(paths, endpoints.getJwksPath());
        addIfPresent(paths, endpoints.getAuthorizePath());
        addIfPresent(paths, endpoints.getTokenPath());
        addIfPresent(paths, endpoints.getUserInfoPath());
        addIfPresent(paths, endpoints.getRevokePath());
        addIfPresent(paths, endpoints.getLogoutPath());
        this.whitelistPaths = Collections.unmodifiableSet(paths);
    }

    @Override
    public Set<String> getWhitelist() {
        return whitelistPaths;
    }

    private static void addIfPresent(Set<String> target, String path) {
        if (path != null && !path.isBlank()) {
            target.add(path.trim());
        }
    }
}
