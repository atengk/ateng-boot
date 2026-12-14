package io.github.atengk.boot.oauth2.server.autoconfigure;

import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;

/**
 * OAuth 2.0 / OIDC 1.0 Core 授权服务器自动装配配置类
 * 按优先级顺序依次装配 Redis Lua 双模存储、Sa-Token 自动桥接、默认兜底核心 Bean 与 Servlet 协议端点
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
@Import({
        OAuth2ServerRedisConfiguration.class,
        OAuth2ServerSaTokenConfiguration.class,
        OAuth2ServerDefaultBeanConfiguration.class,
        OAuth2ServerWebConfiguration.class
})
@RequiredArgsConstructor
public class AtengOAuth2ServerAutoConfiguration implements InitializingBean {

    private final OAuth2ServerProperties properties;

    @Override
    public void afterPropertiesSet() {
        properties.validate();
    }
}
