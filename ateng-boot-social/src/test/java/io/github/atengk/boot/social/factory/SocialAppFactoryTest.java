package io.github.atengk.boot.social.factory;

import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAppNotFoundException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialProxyConfig;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.properties.SocialAppItemProperties;
import io.github.atengk.boot.social.spi.SocialAppConfigProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.net.Proxy;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SocialAppFactory 应用路由与专有 HTTP 客户端指纹热更新单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class SocialAppFactoryTest {

    private AtengSocialProperties properties;
    private ObjectProvider<SocialAppConfigProvider> configProviderProvider;
    private SocialHttpClient httpClient;
    private SocialAppFactory factory;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        properties = new AtengSocialProperties();
        configProviderProvider = mock(ObjectProvider.class);
        httpClient = mock(SocialHttpClient.class);

        SocialAppItemProperties githubProps = new SocialAppItemProperties();
        githubProps.setProvider("GITHUB");
        githubProps.setClientId("mock-github-client-id");
        githubProps.setClientSecret("mock-github-secret");
        githubProps.setRedirectUri("https://example.com/oauth/github/callback");
        githubProps.setLoginType("member");
        SocialProxyConfig proxyConfig = new SocialProxyConfig();
        proxyConfig.setType(Proxy.Type.HTTP);
        proxyConfig.setHost("127.0.0.1");
        proxyConfig.setPort(7890);
        githubProps.setProxy(proxyConfig);
        properties.getApps().put("github-main", githubProps);

        factory = new SocialAppFactory(properties, configProviderProvider, httpClient);
    }

    @Test
    @DisplayName("解析静态配置、动态切源 SPI 优先级与缺失应用 7001 异常")
    void testGetAppConfigAndDynamicPrecedence() {
        SocialAppConfig staticConfig = factory.getAppConfig("github-main");
        assertThat(staticConfig.getProvider()).isEqualTo("GITHUB");
        assertThat(staticConfig.getLoginType()).isEqualTo("member");
        assertThat(staticConfig.getProxy()).isNotNull();

        SocialAppConfigProvider dynamicProvider = mock(SocialAppConfigProvider.class);
        when(configProviderProvider.getIfAvailable()).thenReturn(dynamicProvider);
        when(dynamicProvider.getAppConfig("github-main")).thenReturn(SocialAppConfig.builder()
                .provider("GITHUB")
                .clientId("dynamic_cid")
                .clientSecret("dynamic_sec")
                .build());

        SocialAppConfig dynamicConfig = factory.getAppConfig("github-main");
        assertThat(dynamicConfig.getAppKey()).isEqualTo("github-main");
        assertThat(dynamicConfig.getClientId()).isEqualTo("dynamic_cid");

        assertThatThrownBy(() -> factory.getAppConfig("unknown_app"))
                .isInstanceOf(SocialAppNotFoundException.class);
    }

    @Test
    @DisplayName("专有代理与超时指纹幂等注册、热更新及撤除回退")
    void testFingerprintHotReloadAndUnregister() {
        SocialAppConfig cfg1 = SocialAppConfig.builder()
                .appKey("app1")
                .provider("GITHUB")
                .connectTimeout(Duration.ofSeconds(3))
                .readTimeout(Duration.ofSeconds(5))
                .build();

        factory.ensureAppClientConfigured("app1", cfg1);
        factory.ensureAppClientConfigured("app1", cfg1);
        verify(httpClient, times(1)).registerAppRestClient(
                eq("app1"), eq(Duration.ofSeconds(3)), eq(Duration.ofSeconds(5)), any());

        SocialAppConfig cfg2 = SocialAppConfig.builder()
                .appKey("app1")
                .provider("GITHUB")
                .connectTimeout(Duration.ofSeconds(8))
                .readTimeout(Duration.ofSeconds(10))
                .build();
        factory.ensureAppClientConfigured("app1", cfg2);
        verify(httpClient, times(1)).registerAppRestClient(
                eq("app1"), eq(Duration.ofSeconds(8)), eq(Duration.ofSeconds(10)), any());

        SocialAppConfig cfgNoOverride = SocialAppConfig.builder()
                .appKey("app1")
                .provider("GITHUB")
                .build();
        factory.ensureAppClientConfigured("app1", cfgNoOverride);
        verify(httpClient, times(1)).unregisterAppRestClient("app1");
    }
}
