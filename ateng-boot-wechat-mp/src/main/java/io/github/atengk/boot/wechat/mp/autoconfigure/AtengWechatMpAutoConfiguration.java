package io.github.atengk.boot.wechat.mp.autoconfigure;

import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.support.WechatMpBaseUrlValidator;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClient;

/**
 * 微信小程序协议底座防御性自动装配类
 * 遵循总开关守卫、{@link ConditionalOnMissingBean} 可覆写与 {@code prod} 非 HTTPS 启动期 Fail-Fast 约束
 *
 * @author Ateng
 * @since 2026-12-24
 */
@AutoConfiguration
@ConditionalOnClass({RestClient.class, WechatMpTemplate.class})
@ConditionalOnProperty(prefix = "ateng.boot.wechat.mp", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WechatMpProperties.class)
public class AtengWechatMpAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(WechatMpConfigRegistry.class)
    public WechatMpConfigRegistry wechatMpConfigRegistry(WechatMpProperties properties) {
        return new WechatMpConfigRegistry(properties);
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpHttpClient.class)
    public WechatMpHttpClient wechatMpHttpClient(WechatMpProperties properties, Environment environment) {
        boolean prodProfile = WechatMpBaseUrlValidator.isProdProfile(environment);
        return new WechatMpHttpClient(properties, prodProfile);
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpTemplate.class)
    public WechatMpTemplate wechatMpTemplate(WechatMpConfigRegistry configRegistry, WechatMpHttpClient httpClient) {
        return new WechatMpTemplate(configRegistry, httpClient);
    }
}
