package io.github.atengk.boot.social.provider.oidc;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.OidcAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.exception.SocialOidcTokenException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpResponse;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.support.BoundedTtlStore;
import io.github.atengk.boot.social.support.SocialRandomUtil;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * OIDC Discovery 元数据、JWKS 有界缓存与单发行方刷新防 DoS 冷却管理器
 * <p>
 * 全程依托纯 JDK 17 {@link BoundedTtlStore} 与 64 分片 {@link ReentrantLock}（零 {@code synchronized}），
 * 强制执行端点 {@code https://} 传输防卫（仅显式配置 {@code allow-insecure-http=true} 时放行 {@code http://}），
 * 并在未知 {@code kid} 触发 JWKS 强制刷新时按单 {@code issuer} 施加冷却窗口防穿透上游 IdP。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Slf4j
public class OidcMetadataManager {

    private static final int LOCK_STRIPE_COUNT = 64;
    private static final String WELL_KNOWN_SUFFIX = "/.well-known/openid-configuration";

    private final SocialHttpClient httpClient;
    private final AtengSocialProperties.OidcGlobalConfig globalConfig;
    private final Clock clock;
    private final Duration discoveryCacheTtl;
    private final Duration jwksCacheTtl;
    private final Duration jwksRefreshCooldown;
    private final BoundedTtlStore<OidcDiscoveryMetadata> discoveryCache;
    private final BoundedTtlStore<OidcJwkSet> jwksCache;
    private final BoundedTtlStore<Long> jwksRefreshCooldownStore;
    private final ReentrantLock[] lockStripes;

    public OidcMetadataManager(SocialHttpClient httpClient,
                               AtengSocialProperties.OidcGlobalConfig globalConfig,
                               long maxCacheSize,
                               Clock clock) {
        if (httpClient == null) {
            throw new IllegalArgumentException("SocialHttpClient 不能为空");
        }
        this.httpClient = httpClient;
        this.globalConfig = globalConfig != null ? globalConfig : new AtengSocialProperties.OidcGlobalConfig();
        this.clock = clock != null ? clock : Clock.systemUTC();

        long effectiveMaxSize = maxCacheSize > 0 ? maxCacheSize : 10_000L;
        this.discoveryCacheTtl = positiveDurationOrDefault(
                this.globalConfig.getDiscoveryCacheTtl(), Duration.ofHours(1));
        this.jwksCacheTtl = positiveDurationOrDefault(
                this.globalConfig.getJwksCacheTtl(), Duration.ofMinutes(10));
        this.jwksRefreshCooldown = positiveDurationOrDefault(
                this.globalConfig.getJwksRefreshCooldown(), Duration.ofSeconds(30));

        this.discoveryCache = new BoundedTtlStore<>(effectiveMaxSize, this.discoveryCacheTtl, this.clock);
        this.jwksCache = new BoundedTtlStore<>(effectiveMaxSize, this.jwksCacheTtl, this.clock);
        this.jwksRefreshCooldownStore = new BoundedTtlStore<>(effectiveMaxSize, this.jwksRefreshCooldown, this.clock);

        this.lockStripes = new ReentrantLock[LOCK_STRIPE_COUNT];
        for (int i = 0; i < LOCK_STRIPE_COUNT; i++) {
            this.lockStripes[i] = new ReentrantLock();
        }
    }

    /**
     * 解析授权跳转端点 URL（优先静态 {@code authorizationUri} 以避免无谓 Discovery 网络往返）
     *
     * @param config 应用配置
     * @return 通过 HTTPS 安全防卫校验的授权端点 URL
     */
    public String resolveAuthorizationEndpoint(SocialAppConfig config) {
        OidcAppConfig oidc = requireOidcConfig(config);
        boolean allowInsecureHttp = isAllowInsecureHttp(config);
        if (hasText(oidc.getAuthorizationUri())) {
            String authUri = oidc.getAuthorizationUri().trim();
            validateEndpointUrl(authUri, allowInsecureHttp, "authorizationUri");
            return authUri;
        }
        OidcDiscoveryMetadata metadata = resolveMetadata(config);
        String endpoint = metadata.getAuthorizationEndpoint();
        if (!hasText(endpoint)) {
            throw new SocialAuthException("OIDC 应用 [" + config.getAppKey() + "] 缺少 authorization_endpoint 配置");
        }
        return endpoint;
    }

    /**
     * 解析并校对 OIDC 元数据与全量端点集合
     * <p>
     * 当静态配置已完整提供 {@code authorizationUri}、{@code tokenUri} 与 {@code jwksUri} 时直接组装并跳过 Discovery 网络请求；
     * 否则拉取并缓存 {@code issuerUri/.well-known/openid-configuration}，再用非空静态配置项逐一覆盖。
     * </p>
     *
     * @param config 应用配置
     * @return 通过 HTTPS 安全防卫校验的 {@link OidcDiscoveryMetadata}
     */
    public OidcDiscoveryMetadata resolveMetadata(SocialAppConfig config) {
        OidcAppConfig oidc = requireOidcConfig(config);
        boolean allowInsecureHttp = isAllowInsecureHttp(config);
        String configuredIssuer = trimToNull(oidc.getIssuerUri());

        boolean hasAllCoreStaticEndpoints = hasText(oidc.getAuthorizationUri())
                && hasText(oidc.getTokenUri())
                && hasText(oidc.getJwksUri());

        OidcDiscoveryMetadata baseMetadata;
        if (hasAllCoreStaticEndpoints) {
            baseMetadata = OidcDiscoveryMetadata.builder()
                    .issuer(configuredIssuer)
                    .authorizationEndpoint(trimToNull(oidc.getAuthorizationUri()))
                    .tokenEndpoint(trimToNull(oidc.getTokenUri()))
                    .userInfoEndpoint(trimToNull(oidc.getUserInfoUri()))
                    .jwksUri(trimToNull(oidc.getJwksUri()))
                    .revocationEndpoint(trimToNull(oidc.getRevocationUri()))
                    .build();
        } else {
            if (!hasText(configuredIssuer)) {
                throw new SocialAuthException("OIDC 应用 [" + config.getAppKey()
                        + "] 缺少 issuerUri，无法执行 Discovery 自动发现");
            }
            OidcDiscoveryMetadata discovered = fetchOrGetDiscovery(config, configuredIssuer, allowInsecureHttp);
            baseMetadata = OidcDiscoveryMetadata.builder()
                    .issuer(firstNonBlank(discovered.getIssuer(), configuredIssuer))
                    .authorizationEndpoint(firstNonBlank(trimToNull(oidc.getAuthorizationUri()), discovered.getAuthorizationEndpoint()))
                    .tokenEndpoint(firstNonBlank(trimToNull(oidc.getTokenUri()), discovered.getTokenEndpoint()))
                    .userInfoEndpoint(firstNonBlank(trimToNull(oidc.getUserInfoUri()), discovered.getUserInfoEndpoint()))
                    .jwksUri(firstNonBlank(trimToNull(oidc.getJwksUri()), discovered.getJwksUri()))
                    .revocationEndpoint(firstNonBlank(trimToNull(oidc.getRevocationUri()), discovered.getRevocationEndpoint()))
                    .build();
        }

        validateMetadataEndpoints(baseMetadata, allowInsecureHttp);
        return baseMetadata;
    }

    /**
     * 读取或单飞加载 JWKS 公钥集（首次缓存未命中正常拉取，不消耗强制刷新冷却额度）
     *
     * @param config   应用配置
     * @param metadata 已解析元数据
     * @return {@link OidcJwkSet} 公钥集
     */
    public OidcJwkSet getJwkSet(SocialAppConfig config, OidcDiscoveryMetadata metadata) {
        return getJwkSet(config, metadata, null);
    }

    /**
     * 读取或单飞加载 JWKS 公钥集（支持按调用方实例覆写 {@code allowInsecureHttp}，供 Apple 等非 {@code OidcAppConfig} 适配器复用）
     *
     * @param config                    应用配置
     * @param metadata                  已解析元数据
     * @param allowInsecureHttpOverride 是否允许明文 http:// 覆写（为空时回退 {@code config.oidc} 或全局配置）
     * @return {@link OidcJwkSet} 公钥集
     */
    public OidcJwkSet getJwkSet(SocialAppConfig config,
                                OidcDiscoveryMetadata metadata,
                                Boolean allowInsecureHttpOverride) {
        String jwksUri = metadata != null ? metadata.getJwksUri() : null;
        if (!hasText(jwksUri)) {
            throw new SocialOidcTokenException("OIDC 缺少有效的 jwks_uri 端点");
        }
        validateEndpointUrl(jwksUri, resolveAllowInsecureHttp(config, allowInsecureHttpOverride), "jwks_uri");

        OidcJwkSet cached = jwksCache.get(jwksUri);
        if (cached != null) {
            return cached;
        }

        ReentrantLock lock = stripeLock(jwksUri);
        lock.lock();
        try {
            OidcJwkSet secondCheck = jwksCache.get(jwksUri);
            if (secondCheck != null) {
                return secondCheck;
            }
            OidcJwkSet fetched = fetchJwkSet(config, jwksUri);
            jwksCache.put(jwksUri, fetched, jwksCacheTtl);
            return fetched;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 遇到未知 {@code kid} 时在单 {@code issuer} 冷却窗口保护下强制刷新 JWKS
     *
     * @param config     应用配置
     * @param metadata   已解析元数据
     * @param missingKid 待查找的未知密钥标识
     * @return 允许刷新时返回最新 {@link OidcJwkSet}；处于冷却窗口内时返回 {@code null} 阻止穿透上游
     */
    public OidcJwkSet forceRefreshJwkSetIfAllowed(SocialAppConfig config,
                                                  OidcDiscoveryMetadata metadata,
                                                  String missingKid) {
        return forceRefreshJwkSetIfAllowed(config, metadata, missingKid, null);
    }

    /**
     * 遇到未知 {@code kid} 时在单 {@code issuer} 冷却窗口保护下强制刷新 JWKS（支持覆写 {@code allowInsecureHttp}）
     *
     * @param config                    应用配置
     * @param metadata                  已解析元数据
     * @param missingKid                待查找的未知密钥标识
     * @param allowInsecureHttpOverride 是否允许明文 http:// 覆写（为空时回退 {@code config.oidc} 或全局配置）
     * @return 允许刷新时返回最新 {@link OidcJwkSet}；处于冷却窗口内时返回 {@code null} 阻止穿透上游
     */
    public OidcJwkSet forceRefreshJwkSetIfAllowed(SocialAppConfig config,
                                                  OidcDiscoveryMetadata metadata,
                                                  String missingKid,
                                                  Boolean allowInsecureHttpOverride) {
        String jwksUri = metadata != null ? metadata.getJwksUri() : null;
        if (!hasText(jwksUri)) {
            throw new SocialOidcTokenException("OIDC 缺少有效的 jwks_uri 端点");
        }
        validateEndpointUrl(jwksUri, resolveAllowInsecureHttp(config, allowInsecureHttpOverride), "jwks_uri");

        String cooldownKey = firstNonBlank(trimToNull(metadata.getIssuer()), jwksUri);
        ReentrantLock lock = stripeLock(cooldownKey);
        lock.lock();
        try {
            // 若并发请求已先完成刷新并包含该 kid，直接命中返回无需二次穿透
            OidcJwkSet current = jwksCache.get(jwksUri);
            if (current != null && hasText(missingKid) && current.containsKid(missingKid)) {
                return current;
            }
            if (jwksRefreshCooldownStore.contains(cooldownKey)) {
                log.warn("OIDC JWKS 强制刷新处于冷却窗口内，已拦截上游请求防 DoS: issuer=[{}], kid=[{}]",
                        cooldownKey, missingKid);
                return null;
            }
            jwksRefreshCooldownStore.put(cooldownKey, clock.millis(), jwksRefreshCooldown);
            OidcJwkSet refreshed = fetchJwkSet(config, jwksUri);
            jwksCache.put(jwksUri, refreshed, jwksCacheTtl);
            return refreshed;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 强制检验 OIDC 端点是否满足 HTTPS 安全传输约束
     *
     * @param url               目标端点 URL
     * @param allowInsecureHttp 是否显式允许明文 http://
     * @param endpointName      端点语义名称
     */
    public void validateEndpointUrl(String url, boolean allowInsecureHttp, String endpointName) {
        if (!hasText(url)) {
            throw new SocialOidcTokenException("OIDC 端点 [" + endpointName + "] 不能为空");
        }
        final URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (Exception ex) {
            throw new SocialOidcTokenException("OIDC 端点 [" + endpointName + "] URL 格式非法: "
                    + SocialRandomUtil.maskSensitive(url), ex);
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (!hasText(host)) {
            throw new SocialOidcTokenException("OIDC 端点 [" + endpointName + "] 缺少有效主机名: "
                    + SocialRandomUtil.maskSensitive(url));
        }
        if ("https".equalsIgnoreCase(scheme)) {
            return;
        }
        if (allowInsecureHttp && "http".equalsIgnoreCase(scheme)) {
            return;
        }
        throw new SocialOidcTokenException("OIDC 端点 [" + endpointName
                + "] 强制要求 https:// 安全传输协议: " + SocialRandomUtil.maskSensitive(url));
    }

    private OidcDiscoveryMetadata fetchOrGetDiscovery(SocialAppConfig config,
                                                      String configuredIssuer,
                                                      boolean allowInsecureHttp) {
        String discoveryUrl = buildDiscoveryUrl(configuredIssuer);
        validateEndpointUrl(discoveryUrl, allowInsecureHttp, "discovery");

        OidcDiscoveryMetadata cached = discoveryCache.get(discoveryUrl);
        if (cached != null) {
            return cached;
        }

        ReentrantLock lock = stripeLock(discoveryUrl);
        lock.lock();
        try {
            OidcDiscoveryMetadata secondCheck = discoveryCache.get(discoveryUrl);
            if (secondCheck != null) {
                return secondCheck;
            }
            SocialHttpResponse response = httpClient.get(
                    config.getAppKey(),
                    discoveryUrl,
                    null,
                    Map.of("Accept", "application/json")
            );
            Map<String, Object> doc = parseJsonMap(config, response, "拉取 OIDC Discovery 文档");
            String discoveredIssuer = trimToNull(getString(doc, "issuer"));
            if (!hasText(discoveredIssuer) || !configuredIssuer.equals(discoveredIssuer)) {
                throw new SocialOidcTokenException("OIDC Discovery 响应 issuer 不匹配: expected=["
                        + configuredIssuer + "], actual=[" + discoveredIssuer + "]");
            }

            OidcDiscoveryMetadata metadata = OidcDiscoveryMetadata.builder()
                    .issuer(discoveredIssuer)
                    .authorizationEndpoint(trimToNull(getString(doc, "authorization_endpoint")))
                    .tokenEndpoint(trimToNull(getString(doc, "token_endpoint")))
                    .userInfoEndpoint(trimToNull(getString(doc, "userinfo_endpoint")))
                    .jwksUri(trimToNull(getString(doc, "jwks_uri")))
                    .revocationEndpoint(trimToNull(getString(doc, "revocation_endpoint")))
                    .build();
            discoveryCache.put(discoveryUrl, metadata, discoveryCacheTtl);
            return metadata;
        } finally {
            lock.unlock();
        }
    }

    private OidcJwkSet fetchJwkSet(SocialAppConfig config, String jwksUri) {
        SocialHttpResponse response = httpClient.get(
                config.getAppKey(),
                jwksUri,
                null,
                Map.of("Accept", "application/json")
        );
        Map<String, Object> jwksMap = parseJsonMap(config, response, "拉取 OIDC JWKS 公钥集");
        return OidcJwkSet.parse(jwksMap);
    }

    private void validateMetadataEndpoints(OidcDiscoveryMetadata metadata, boolean allowInsecureHttp) {
        if (hasText(metadata.getAuthorizationEndpoint())) {
            validateEndpointUrl(metadata.getAuthorizationEndpoint(), allowInsecureHttp, "authorization_endpoint");
        }
        if (hasText(metadata.getTokenEndpoint())) {
            validateEndpointUrl(metadata.getTokenEndpoint(), allowInsecureHttp, "token_endpoint");
        }
        if (hasText(metadata.getUserInfoEndpoint())) {
            validateEndpointUrl(metadata.getUserInfoEndpoint(), allowInsecureHttp, "userinfo_endpoint");
        }
        if (hasText(metadata.getJwksUri())) {
            validateEndpointUrl(metadata.getJwksUri(), allowInsecureHttp, "jwks_uri");
        }
        if (hasText(metadata.getRevocationEndpoint())) {
            validateEndpointUrl(metadata.getRevocationEndpoint(), allowInsecureHttp, "revocation_endpoint");
        }
    }

    private boolean resolveAllowInsecureHttp(SocialAppConfig config, Boolean allowInsecureHttpOverride) {
        if (allowInsecureHttpOverride != null) {
            return allowInsecureHttpOverride;
        }
        return isAllowInsecureHttp(config);
    }

    private boolean isAllowInsecureHttp(SocialAppConfig config) {
        if (config != null && config.getOidc() != null && config.getOidc().getAllowInsecureHttp() != null) {
            return config.getOidc().getAllowInsecureHttp();
        }
        return globalConfig.isAllowInsecureHttp();
    }

    private static OidcAppConfig requireOidcConfig(SocialAppConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("社交应用配置 [SocialAppConfig] 不能为空");
        }
        return config.getOidc() != null ? config.getOidc() : new OidcAppConfig();
    }

    private Map<String, Object> parseJsonMap(SocialAppConfig config, SocialHttpResponse response, String sceneDesc) {
        String secret = config != null ? config.getClientSecret() : null;
        if (response == null) {
            throw new SocialHttpException("OIDC " + sceneDesc + " 未返回响应");
        }
        if (!response.isSuccess()) {
            String safeBody = SocialRandomUtil.maskSensitive(response.getBody(), secret);
            throw new SocialHttpException("OIDC " + sceneDesc + " HTTP 状态异常: status=" + response.getStatusCode()
                    + (hasText(safeBody) ? ", body=" + safeBody : ""));
        }
        if (!hasText(response.getBody())) {
            throw new SocialOidcTokenException("OIDC " + sceneDesc + " 响应体为空");
        }
        try {
            Map<String, Object> parsed = JsonUtil.parseMap(response.getBody());
            if (parsed == null) {
                throw new SocialOidcTokenException("OIDC " + sceneDesc + " 响应非合法 JSON 对象");
            }
            return parsed;
        } catch (SocialOidcTokenException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SocialHttpException("OIDC " + sceneDesc + " 响应 JSON 解析失败", ex);
        }
    }

    private ReentrantLock stripeLock(String key) {
        int idx = Math.floorMod(key != null ? key.hashCode() : 0, LOCK_STRIPE_COUNT);
        return lockStripes[idx];
    }

    private static String buildDiscoveryUrl(String issuerUri) {
        String base = issuerUri.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith(WELL_KNOWN_SUFFIX)) {
            return base;
        }
        return base + WELL_KNOWN_SUFFIX;
    }

    private static Duration positiveDurationOrDefault(Duration candidate, Duration fallback) {
        if (candidate != null && !candidate.isNegative() && !candidate.isZero()) {
            return candidate;
        }
        return fallback;
    }

    private static String getString(Map<String, Object> map, String key) {
        Object val = map != null && key != null ? map.get(key) : null;
        return val != null ? String.valueOf(val) : null;
    }

    private static String trimToNull(String val) {
        return val != null && !val.isBlank() ? val.trim() : null;
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String val : values) {
            if (hasText(val)) {
                return val.trim();
            }
        }
        return null;
    }

    private static boolean hasText(String str) {
        return str != null && !str.isBlank();
    }
}
