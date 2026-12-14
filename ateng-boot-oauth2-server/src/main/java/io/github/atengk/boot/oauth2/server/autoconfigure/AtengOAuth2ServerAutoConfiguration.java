package io.github.atengk.boot.oauth2.server.autoconfigure;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.oauth2.server.client.InMemoryOAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.client.OAuth2ClientAuthenticator;
import io.github.atengk.boot.oauth2.server.crypto.LocalRsaJwsKeyManager;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthenticatedSubject;
import io.github.atengk.boot.oauth2.server.model.OAuth2SigningKey;
import io.github.atengk.boot.oauth2.server.model.OAuth2UserClaims;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwkSetProvider;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwsSigner;
import io.github.atengk.boot.oauth2.server.spi.OAuth2SubjectResolver;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.spi.OAuth2UserClaimsProvider;
import io.github.atengk.boot.oauth2.server.store.InMemoryOAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.store.InMemoryOAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.time.Clock;
import java.util.List;
import java.util.Map;

/**
 * OAuth 2.0 / OIDC 1.0 Core 授权服务器自动装配配置类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@AutoConfiguration
@AutoConfigureBefore(name = {
        "io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration",
        "io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration"
})
@AutoConfigureAfter(name = "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration")
@ConditionalOnProperty(
        prefix = "ateng.boot.oauth2.server",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
@EnableConfigurationProperties(OAuth2ServerProperties.class)
@Import(OAuth2ServerWebConfiguration.class)
@RequiredArgsConstructor
public class AtengOAuth2ServerAutoConfiguration implements InitializingBean {

    private final OAuth2ServerProperties properties;

    @Override
    public void afterPropertiesSet() {
        properties.validate();
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2ClientLoader.class)
    public OAuth2ClientLoader oauth2ClientLoader() {
        return new InMemoryOAuth2ClientLoader(properties);
    }

    /**
     * 当未自定义任何签名或公钥提供者 SPI 时，注册统一可轮换的本地 RSA 密钥管理器 Bean
     */
    @Bean
    @ConditionalOnMissingBean({OAuth2JwsSigner.class, OAuth2JwkSetProvider.class})
    public LocalRsaJwsKeyManager localRsaJwsKeyManager() {
        return new LocalRsaJwsKeyManager(properties.getJwk());
    }

    /**
     * 当用户仅替换了 {@link OAuth2JwkSetProvider} 而未替换 {@link OAuth2JwsSigner} 时的独立签名器回退
     */
    @Bean
    @ConditionalOnMissingBean(OAuth2JwsSigner.class)
    public OAuth2JwsSigner fallbackOAuth2JwsSigner() {
        LocalRsaJwsKeyManager delegate = new LocalRsaJwsKeyManager(properties.getJwk());
        return new OAuth2JwsSigner() {
            @Override
            public String sign(Map<String, Object> header, Map<String, Object> claims) {
                return delegate.sign(header, claims);
            }

            @Override
            public String getActiveKeyId() {
                return delegate.getActiveKeyId();
            }
        };
    }

    /**
     * 当用户仅替换了 {@link OAuth2JwsSigner} 而未替换 {@link OAuth2JwkSetProvider} 时的独立公钥集回退
     */
    @Bean
    @ConditionalOnMissingBean(OAuth2JwkSetProvider.class)
    public OAuth2JwkSetProvider fallbackOAuth2JwkSetProvider() {
        LocalRsaJwsKeyManager delegate = new LocalRsaJwsKeyManager(properties.getJwk());
        return new OAuth2JwkSetProvider() {
            @Override
            public List<Map<String, Object>> getPublicJwks() {
                return delegate.getPublicJwks();
            }

            @Override
            public OAuth2SigningKey findVerificationKey(String kid) {
                return delegate.findVerificationKey(kid);
            }

            @Override
            public List<OAuth2SigningKey> getVerificationKeys() {
                return delegate.getVerificationKeys();
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2TokenStore.class)
    public OAuth2TokenStore oauth2TokenStore(ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return new InMemoryOAuth2TokenStore(properties.getStore().getMaxLocalEntries(), clock);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2ConsentStore.class)
    public OAuth2ConsentStore oauth2ConsentStore(ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return new InMemoryOAuth2ConsentStore(properties.getStore().getMaxLocalEntries(), clock);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2SubjectResolver.class)
    public OAuth2SubjectResolver oauth2SubjectResolver() {
        return request -> {
            String userId = UserContextHolder.getUserId();
            if (userId == null || userId.isBlank()) {
                return null;
            }
            return OAuth2AuthenticatedSubject.builder()
                    .subjectId(userId)
                    .tenantId(TenantContextHolder.getTenantId())
                    .build();
        };
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2UserClaimsProvider.class)
    public OAuth2UserClaimsProvider oauth2UserClaimsProvider() {
        return (subjectId, tenantId, grantedScopes, clientId) ->
                OAuth2UserClaims.builder().subjectId(subjectId).build();
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2ClientAuthenticator.class)
    public OAuth2ClientAuthenticator oauth2ClientAuthenticator(OAuth2ClientLoader clientLoader) {
        return new OAuth2ClientAuthenticator(clientLoader);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2ServerTemplate.class)
    public OAuth2ServerTemplate oauth2ServerTemplate(OAuth2ClientLoader clientLoader,
                                                     OAuth2JwsSigner jwsSigner,
                                                     OAuth2JwkSetProvider jwkSetProvider,
                                                     OAuth2TokenStore tokenStore,
                                                     OAuth2ConsentStore consentStore,
                                                     OAuth2SubjectResolver subjectResolver,
                                                     OAuth2UserClaimsProvider userClaimsProvider,
                                                     ObjectProvider<Clock> clockProvider,
                                                     ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        ApplicationEventPublisher eventPublisher = eventPublisherProvider.getIfAvailable();
        return new OAuth2ServerTemplate(
                properties,
                clientLoader,
                jwsSigner,
                jwkSetProvider,
                tokenStore,
                consentStore,
                subjectResolver,
                userClaimsProvider,
                clock,
                eventPublisher
        );
    }
}
