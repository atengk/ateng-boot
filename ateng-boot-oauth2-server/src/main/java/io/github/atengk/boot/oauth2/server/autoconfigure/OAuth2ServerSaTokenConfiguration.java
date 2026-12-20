package io.github.atengk.boot.oauth2.server.autoconfigure;

import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.satoken.OAuth2SaTokenExceptionExclusionMatcher;
import io.github.atengk.boot.oauth2.server.satoken.OAuth2SaTokenWhitelistProvider;
import io.github.atengk.boot.oauth2.server.satoken.SaTokenOAuth2SubjectResolver;
import io.github.atengk.boot.oauth2.server.spi.OAuth2SubjectResolver;
import io.github.atengk.boot.satoken.spi.SaTokenExceptionExclusionMatcher;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import io.github.atengk.boot.satoken.util.LoginHelper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * {@code ateng-boot-satoken} 与 {@code ateng-boot-oauth2-server} 默认全栈共存自动桥接配置类
 * <p>
 * 仅在类路径存在 {@link LoginHelper} 等核心 Sa-Token 组件时加载，支持总开关及三项桥接组件的独立开关关闭。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass({LoginHelper.class, SaTokenWhitelistProvider.class, SaTokenExceptionExclusionMatcher.class})
@ConditionalOnProperty(
        prefix = "ateng.boot.oauth2.server.satoken",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class OAuth2ServerSaTokenConfiguration {

    @Bean
    @ConditionalOnMissingBean(OAuth2SaTokenWhitelistProvider.class)
    @ConditionalOnProperty(
            prefix = "ateng.boot.oauth2.server.satoken",
            name = "whitelist-enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    public OAuth2SaTokenWhitelistProvider oauth2SaTokenWhitelistProvider(OAuth2ServerProperties properties) {
        return new OAuth2SaTokenWhitelistProvider(properties);
    }

    @Bean
    @ConditionalOnClass(HttpServletRequest.class)
    @ConditionalOnMissingBean(OAuth2SaTokenExceptionExclusionMatcher.class)
    @ConditionalOnProperty(
            prefix = "ateng.boot.oauth2.server.satoken",
            name = "exception-exclusion-enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    public OAuth2SaTokenExceptionExclusionMatcher oauth2SaTokenExceptionExclusionMatcher(
            OAuth2ServerProperties properties) {
        return new OAuth2SaTokenExceptionExclusionMatcher(properties);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2SubjectResolver.class)
    @ConditionalOnProperty(
            prefix = "ateng.boot.oauth2.server.satoken",
            name = "subject-resolver-enabled",
            havingValue = "true",
            matchIfMissing = true
    )
    public OAuth2SubjectResolver saTokenOAuth2SubjectResolver(OAuth2ServerProperties properties) {
        return new SaTokenOAuth2SubjectResolver(properties.getSatoken().getLoginType());
    }
}
