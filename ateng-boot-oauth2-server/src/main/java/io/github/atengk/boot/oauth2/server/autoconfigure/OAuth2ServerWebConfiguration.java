package io.github.atengk.boot.oauth2.server.autoconfigure;

import io.github.atengk.boot.oauth2.server.endpoint.OAuth2AuthorizeEndpoint;
import io.github.atengk.boot.oauth2.server.endpoint.OAuth2DiscoveryEndpoint;
import io.github.atengk.boot.oauth2.server.endpoint.OAuth2LogoutEndpoint;
import io.github.atengk.boot.oauth2.server.endpoint.OAuth2ProtocolExceptionHandler;
import io.github.atengk.boot.oauth2.server.endpoint.OAuth2RevokeEndpoint;
import io.github.atengk.boot.oauth2.server.endpoint.OAuth2TokenEndpoint;
import io.github.atengk.boot.oauth2.server.endpoint.OAuth2UserInfoEndpoint;
import io.github.atengk.boot.oauth2.server.client.OAuth2ClientAuthenticator;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.DispatcherServlet;

/**
 * OAuth 2.0 / OIDC 标准 Servlet 协议端点与专属异常处理配置类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({DispatcherServlet.class, HttpServletRequest.class})
@ConditionalOnProperty(
        prefix = "ateng.boot.oauth2.server.endpoints",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class OAuth2ServerWebConfiguration {

    @Bean
    @ConditionalOnMissingBean(OAuth2ProtocolExceptionHandler.class)
    public OAuth2ProtocolExceptionHandler oauth2ProtocolExceptionHandler() {
        return new OAuth2ProtocolExceptionHandler();
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2DiscoveryEndpoint.class)
    public OAuth2DiscoveryEndpoint oauth2DiscoveryEndpoint(OAuth2ServerTemplate serverTemplate,
                                                           OAuth2ServerProperties properties) {
        return new OAuth2DiscoveryEndpoint(serverTemplate, properties);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2AuthorizeEndpoint.class)
    public OAuth2AuthorizeEndpoint oauth2AuthorizeEndpoint(OAuth2ServerTemplate serverTemplate) {
        return new OAuth2AuthorizeEndpoint(serverTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2TokenEndpoint.class)
    public OAuth2TokenEndpoint oauth2TokenEndpoint(OAuth2ClientAuthenticator clientAuthenticator,
                                                   OAuth2ServerTemplate serverTemplate) {
        return new OAuth2TokenEndpoint(clientAuthenticator, serverTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2UserInfoEndpoint.class)
    public OAuth2UserInfoEndpoint oauth2UserInfoEndpoint(OAuth2ServerTemplate serverTemplate) {
        return new OAuth2UserInfoEndpoint(serverTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2RevokeEndpoint.class)
    public OAuth2RevokeEndpoint oauth2RevokeEndpoint(OAuth2ClientAuthenticator clientAuthenticator,
                                                     OAuth2ServerTemplate serverTemplate) {
        return new OAuth2RevokeEndpoint(clientAuthenticator, serverTemplate);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2LogoutEndpoint.class)
    public OAuth2LogoutEndpoint oauth2LogoutEndpoint(OAuth2ServerTemplate serverTemplate) {
        return new OAuth2LogoutEndpoint(serverTemplate);
    }
}
