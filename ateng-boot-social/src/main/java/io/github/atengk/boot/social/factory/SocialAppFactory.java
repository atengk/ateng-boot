package io.github.atengk.boot.social.factory;

import io.github.atengk.boot.social.config.AppleAppConfig;
import io.github.atengk.boot.social.config.DingtalkAppConfig;
import io.github.atengk.boot.social.config.GiteeAppConfig;
import io.github.atengk.boot.social.config.GithubAppConfig;
import io.github.atengk.boot.social.config.OidcAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.config.WecomAppConfig;
import io.github.atengk.boot.social.exception.SocialAppNotFoundException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialProxyConfig;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.properties.SocialAppItemProperties;
import io.github.atengk.boot.social.spi.SocialAppConfigProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;

import java.net.Proxy;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 社交应用配置路由与专有 HTTP 客户端热更新工厂
 * <p>
 * 统一管理第三方平台应用配置，优先通过 {@link SocialAppConfigProvider} 实现动态多租户切源，
 * 未匹配时平滑回退本地 YAML 静态配置；并根据代理与超时配置指纹按 {@code appKey} 热更新或对称注销专有客户端。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
public class SocialAppFactory {

    private final AtengSocialProperties properties;
    private final ObjectProvider<SocialAppConfigProvider> configProviderObjectProvider;
    private final SocialHttpClient httpClient;
    private final Map<String, AppClientFingerprint> appClientFingerprints = new ConcurrentHashMap<>();

    public SocialAppFactory(AtengSocialProperties properties,
                            ObjectProvider<SocialAppConfigProvider> configProviderObjectProvider,
                            SocialHttpClient httpClient) {
        this.properties = properties != null ? properties : new AtengSocialProperties();
        this.configProviderObjectProvider = configProviderObjectProvider;
        this.httpClient = httpClient;
    }

    /**
     * 获取指定社交应用的标准化配置
     *
     * @param appKey 社交应用唯一标识
     * @return 社交应用标准配置
     * @throws SocialAppNotFoundException 当配置不存在时抛出
     */
    public SocialAppConfig getAppConfig(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            throw new SocialAppNotFoundException("应用标识 [appKey] 不能为空");
        }

        if (configProviderObjectProvider != null) {
            // 按 @Order 顺序链式解析，仅返回 null 表示继续向后查找；异常直接向上 Fail-Fast 传播防串源
            Iterable<SocialAppConfigProvider> orderedProviders =
                    configProviderObjectProvider.orderedStream()::iterator;
            for (SocialAppConfigProvider provider : orderedProviders) {
                if (provider == null) {
                    continue;
                }
                SocialAppConfig dynamicConfig = provider.getAppConfig(appKey);
                if (dynamicConfig != null) {
                    if (dynamicConfig.getAppKey() == null || dynamicConfig.getAppKey().isBlank()) {
                        dynamicConfig.setAppKey(appKey);
                    }
                    return dynamicConfig;
                }
            }
        }

        SocialAppItemProperties itemProps = properties.getApps().get(appKey);
        if (itemProps != null) {
            return convertToAppConfig(appKey, itemProps);
        }

        throw new SocialAppNotFoundException(appKey);
    }

    /**
     * 依据应用配置指纹原子确保专有代理或超时客户端注册、热更新或对称撤回
     *
     * @param appKey    社交应用唯一标识
     * @param appConfig 应用配置
     */
    public void ensureAppClientConfigured(String appKey, SocialAppConfig appConfig) {
        if (httpClient == null || appKey == null || appKey.isBlank() || appConfig == null) {
            return;
        }

        SocialProxyConfig proxyConfig = appConfig.getProxy();
        Proxy proxy = proxyConfig != null ? proxyConfig.toProxy() : null;
        Duration connectTimeout = appConfig.getConnectTimeout();
        Duration readTimeout = appConfig.getReadTimeout();

        appClientFingerprints.compute(appKey, (key, previousFingerprint) -> {
            if (proxy != null || connectTimeout != null || readTimeout != null) {
                Duration effectiveConnect = connectTimeout != null ? connectTimeout : properties.getConnectTimeout();
                Duration effectiveRead = readTimeout != null ? readTimeout : properties.getReadTimeout();
                AppClientFingerprint currentFingerprint = new AppClientFingerprint(effectiveConnect, effectiveRead, proxy);
                if (!currentFingerprint.equals(previousFingerprint)) {
                    httpClient.registerAppRestClient(key, effectiveConnect, effectiveRead, proxy);
                    log.info("Registered or updated dedicated SocialHttpClient for appKey: [{}], proxy: [{}], timeout: [{}, {}]",
                            key, proxy != null ? proxy.type() : "DIRECT", effectiveConnect, effectiveRead);
                    return currentFingerprint;
                }
                return previousFingerprint;
            }
            if (previousFingerprint != null) {
                httpClient.unregisterAppRestClient(key);
                log.info("Evicted dedicated SocialHttpClient for appKey: [{}], reverted to default client", key);
            }
            return null;
        });
    }

    /**
     * 对称注销指定应用的专属 HTTP 客户端缓存
     *
     * @param appKey 社交应用唯一标识
     */
    public void unregisterAppRestClient(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return;
        }
        appClientFingerprints.compute(appKey, (key, previous) -> {
            if (httpClient != null) {
                httpClient.unregisterAppRestClient(key);
            }
            return null;
        });
    }

    /**
     * 清空全部应用级专属 HTTP 客户端缓存
     */
    public void clearAppRestClients() {
        for (String appKey : appClientFingerprints.keySet()) {
            unregisterAppRestClient(appKey);
        }
        if (httpClient != null) {
            httpClient.clearAppRestClients();
        }
    }

    /**
     * 获取当前所有已注册的静态应用标识列表
     *
     * @return 应用标识集合（保底返回空集合）
     */
    public Collection<String> getRegisteredAppKeys() {
        if (properties.getApps() == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableSet(properties.getApps().keySet());
    }

    private SocialAppConfig convertToAppConfig(String appKey, SocialAppItemProperties props) {
        return SocialAppConfig.builder()
                .appKey(appKey)
                .provider(props.getProvider())
                .clientId(props.getClientId())
                .clientSecret(props.getClientSecret())
                .redirectUri(props.getRedirectUri())
                .scopes(props.getScopes() != null ? props.getScopes() : Collections.emptyList())
                .pkce(props.getPkce())
                .ignoreCheckState(props.isIgnoreCheckState())
                .ignoreCheckRedirectUri(props.isIgnoreCheckRedirectUri())
                .loginType(props.getLoginType())
                .autoSignUp(props.getAutoSignUp())
                .rejectSnapshotUser(props.getRejectSnapshotUser())
                .proxy(props.getProxy())
                .connectTimeout(props.getConnectTimeout())
                .readTimeout(props.getReadTimeout())
                .wecom(props.getWecom() != null ? props.getWecom() : new WecomAppConfig())
                .dingtalk(props.getDingtalk() != null ? props.getDingtalk() : new DingtalkAppConfig())
                .github(props.getGithub() != null ? props.getGithub() : new GithubAppConfig())
                .gitee(props.getGitee() != null ? props.getGitee() : new GiteeAppConfig())
                .oidc(props.getOidc() != null ? props.getOidc() : new OidcAppConfig())
                .apple(props.getApple() != null ? props.getApple() : new AppleAppConfig())
                .extra(props.getExtra() != null ? new LinkedHashMap<>(props.getExtra()) : new LinkedHashMap<>())
                .build();
    }

    private record AppClientFingerprint(Duration connectTimeout, Duration readTimeout, Proxy proxy) {
    }
}
