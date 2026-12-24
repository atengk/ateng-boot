package io.github.atengk.boot.sample.wechat.mp.config;

import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * {@code !local} 离线自洽模式配置
 * 启动随机空闲端口的本地微信协议模拟服务，并将 {@link WechatMpHttpClient} 指向该模拟地址，
 * 确保 CI 与本地默认启动无需外网或真实小程序密钥即可闭环运行
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Configuration(proxyBeanMethods = false)
@Profile("!local")
public class OfflineMockWechatMpConfiguration {

    @Bean(destroyMethod = "close")
    public OfflineMockWechatMpServer offlineMockWechatMpServer() {
        return new OfflineMockWechatMpServer();
    }

    @Bean
    public WechatMpHttpClient wechatMpHttpClient(WechatMpProperties properties,
                                                 OfflineMockWechatMpServer mockServer) {
        properties.setApiBaseUrl(mockServer.getBaseUrl());
        return new WechatMpHttpClient(properties, false);
    }
}
