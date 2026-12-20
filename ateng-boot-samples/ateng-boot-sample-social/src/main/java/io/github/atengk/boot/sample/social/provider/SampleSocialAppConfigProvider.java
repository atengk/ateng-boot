package io.github.atengk.boot.sample.social.provider;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAppNotFoundException;
import io.github.atengk.boot.social.http.SocialProxyConfig;
import io.github.atengk.boot.social.model.SocialProviderType;
import io.github.atengk.boot.social.spi.SocialAppConfigProvider;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 社交应用动态切源、SaaS 多租户配置供给与代理超时热更新样例
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Component
public class SampleSocialAppConfigProvider implements SocialAppConfigProvider {

    private final Map<String, SocialAppConfig> dynamicConfigs = new ConcurrentHashMap<>();

    public SampleSocialAppConfigProvider() {
        initDefaults();
    }

    @Override
    public SocialAppConfig getAppConfig(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return null;
        }
        String tenantId = TenantContextHolder.getTenantId();
        if (tenantId != null && !tenantId.isBlank()) {
            SocialAppConfig tenantScoped = dynamicConfigs.get(tenantId + ":" + appKey);
            if (tenantScoped != null) {
                return tenantScoped;
            }
        }
        return dynamicConfigs.get(appKey);
    }

    /**
     * 运行期热更新动态应用连接超时、读取超时及出站代理配置
     *
     * @param appKey         应用唯一标识
     * @param tenantId       可选租户标识
     * @param connectTimeout 新连接超时
     * @param readTimeout    新读取超时
     * @param proxy          新代理配置
     * @return 更新后的应用配置对象
     */
    public SocialAppConfig updateNetworkConfig(String appKey,
                                               String tenantId,
                                               Duration connectTimeout,
                                               Duration readTimeout,
                                               SocialProxyConfig proxy) {
        String storageKey = (tenantId != null && !tenantId.isBlank()) ? tenantId + ":" + appKey : appKey;
        SocialAppConfig existing = dynamicConfigs.get(storageKey);
        if (existing == null && tenantId != null && !tenantId.isBlank()) {
            existing = dynamicConfigs.get(appKey);
        }
        if (existing == null) {
            throw new SocialAppNotFoundException(appKey);
        }
        SocialAppConfig updated = SocialAppConfig.builder()
                .appKey(existing.getAppKey())
                .provider(existing.getProvider())
                .clientId(existing.getClientId())
                .clientSecret(existing.getClientSecret())
                .redirectUri(existing.getRedirectUri())
                .scopes(existing.getScopes())
                .pkce(existing.getPkce())
                .ignoreCheckState(existing.isIgnoreCheckState())
                .ignoreCheckRedirectUri(existing.isIgnoreCheckRedirectUri())
                .loginType(existing.getLoginType())
                .autoSignUp(existing.getAutoSignUp())
                .rejectSnapshotUser(existing.getRejectSnapshotUser())
                .connectTimeout(connectTimeout != null ? connectTimeout : existing.getConnectTimeout())
                .readTimeout(readTimeout != null ? readTimeout : existing.getReadTimeout())
                .proxy(proxy != null ? proxy : existing.getProxy())
                .wecom(existing.getWecom())
                .dingtalk(existing.getDingtalk())
                .github(existing.getGithub())
                .gitee(existing.getGitee())
                .oidc(existing.getOidc())
                .extra(existing.getExtra())
                .build();
        dynamicConfigs.put(storageKey, updated);
        return updated;
    }

    /**
     * 重置动态应用配置字典（供集成测试生命周期隔离清理）
     */
    public void reset() {
        dynamicConfigs.clear();
        initDefaults();
    }

    private void initDefaults() {
        dynamicConfigs.put("tenant_saas_app", SocialAppConfig.builder()
                .appKey("tenant_saas_app")
                .provider(SocialProviderType.GITHUB.getCode())
                .clientId("dynamic_saas_client_id")
                .clientSecret("dynamic_saas_client_secret")
                .redirectUri("http://localhost:8080/sample/social/exchange/callback/tenant_saas_app")
                .connectTimeout(Duration.ofSeconds(5))
                .readTimeout(Duration.ofSeconds(8))
                .build());

        dynamicConfigs.put("tenant_saas_01:saas_github", SocialAppConfig.builder()
                .appKey("saas_github")
                .provider(SocialProviderType.GITHUB.getCode())
                .clientId("tenant_01_client_id")
                .clientSecret("tenant_01_client_secret")
                .redirectUri("http://localhost:8080/sample/social/exchange/callback/saas_github")
                .connectTimeout(Duration.ofSeconds(5))
                .readTimeout(Duration.ofSeconds(8))
                .build());

        dynamicConfigs.put("enterprise_sso_app", SocialAppConfig.builder()
                .appKey("enterprise_sso_app")
                .provider(SampleEnterpriseSsoProvider.PROVIDER_TYPE)
                .clientId("enterprise_sso_client_id")
                .clientSecret("enterprise_sso_client_secret")
                .redirectUri("http://localhost:8080/sample/social/custom/sso/callback")
                .autoSignUp(true)
                .build());
    }
}
