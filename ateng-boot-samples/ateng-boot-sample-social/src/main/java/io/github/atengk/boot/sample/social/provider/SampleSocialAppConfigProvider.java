package io.github.atengk.boot.sample.social.provider;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.model.SocialProviderType;
import io.github.atengk.boot.social.spi.SocialAppConfigProvider;
import org.springframework.stereotype.Component;

/**
 * 社交应用动态切源与 SaaS 多租户配置提供者样例
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Component
public class SampleSocialAppConfigProvider implements SocialAppConfigProvider {

    @Override
    public SocialAppConfig getAppConfig(String appKey) {
        String tenantId = TenantContextHolder.getTenantId();
        if ("tenant_saas_app".equals(appKey)) {
            return SocialAppConfig.builder()
                    .appKey(appKey)
                    .provider(SocialProviderType.GITHUB.getCode())
                    .clientId("dynamic_saas_client_id")
                    .clientSecret("dynamic_saas_client_secret")
                    .redirectUri("http://localhost:8080/sample/social/oauth/callback/" + appKey)
                    .build();
        }
        if ("tenant_saas_01".equals(tenantId) && "saas_github".equals(appKey)) {
            return SocialAppConfig.builder()
                    .appKey(appKey)
                    .provider(SocialProviderType.GITHUB.getCode())
                    .clientId("tenant_01_client_id")
                    .clientSecret("tenant_01_client_secret")
                    .redirectUri("http://localhost:8080/sample/social/oauth/callback/" + appKey)
                    .build();
        }
        if ("enterprise_sso_app".equals(appKey)) {
            return SocialAppConfig.builder()
                    .appKey(appKey)
                    .provider(SampleEnterpriseSsoProvider.PROVIDER_TYPE)
                    .clientId("enterprise_sso_client_id")
                    .clientSecret("enterprise_sso_client_secret")
                    .redirectUri("http://localhost:8080/sample/social/oauth/callback/" + appKey)
                    .autoSignUp(true)
                    .build();
        }
        return null;
    }
}
