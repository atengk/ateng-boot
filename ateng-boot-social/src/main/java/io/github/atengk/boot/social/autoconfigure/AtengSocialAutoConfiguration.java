package io.github.atengk.boot.social.autoconfigure;

import io.github.atengk.boot.social.controller.SocialAuthController;
import io.github.atengk.boot.social.factory.SocialAppFactory;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.provider.AppleOAuthProvider;
import io.github.atengk.boot.social.provider.DingtalkOAuthProvider;
import io.github.atengk.boot.social.provider.FeishuOAuthProvider;
import io.github.atengk.boot.social.provider.GiteeOAuthProvider;
import io.github.atengk.boot.social.provider.GithubOAuthProvider;
import io.github.atengk.boot.social.provider.InMemoryWecomAccessTokenStore;
import io.github.atengk.boot.social.provider.OidcOAuthProvider;
import io.github.atengk.boot.social.provider.SocialOAuthProvider;
import io.github.atengk.boot.social.provider.SocialProviderRegistry;
import io.github.atengk.boot.social.provider.WechatOpenOAuthProvider;
import io.github.atengk.boot.social.provider.WecomAccessTokenStore;
import io.github.atengk.boot.social.provider.WecomOAuthProvider;
import io.github.atengk.boot.social.provider.oidc.OidcMetadataManager;
import io.github.atengk.boot.social.session.NoopSocialSessionManager;
import io.github.atengk.boot.social.session.SocialSessionManager;
import io.github.atengk.boot.social.spi.SocialAppConfigProvider;
import io.github.atengk.boot.social.spi.SocialUserDetailsService;
import io.github.atengk.boot.social.state.InMemorySocialStateStore;
import io.github.atengk.boot.social.state.SocialStateStore;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import io.github.atengk.boot.social.ticket.BindTicketStore;
import io.github.atengk.boot.social.ticket.InMemoryBindTicketStore;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.RestClient;

/**
 * 社交登录与 OAuth2 / OIDC 自动装配类
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
@AutoConfiguration
@AutoConfigureAfter(name = {
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration"
})
@ConditionalOnClass(RestClient.class)
@ConditionalOnProperty(prefix = "ateng.boot.social", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(AtengSocialProperties.class)
@Import({RedisSocialCacheConfiguration.class, SaTokenSocialSessionConfiguration.class})
@RequiredArgsConstructor
public class AtengSocialAutoConfiguration {

    private final AtengSocialProperties properties;

    /**
     * 自动装配基于 Spring 6 RestClient 的原生 HTTP 客户端
     *
     * @return SocialHttpClient 实例
     */
    @Bean
    @ConditionalOnMissingBean(SocialHttpClient.class)
    public SocialHttpClient socialHttpClient() {
        java.net.Proxy proxy = properties.getProxy() != null ? properties.getProxy().toProxy() : null;
        return new RestClientSocialHttpClient(
                properties.getConnectTimeout(),
                properties.getReadTimeout(),
                proxy
        );
    }

    /**
     * 注册内置 GitHub OAuth Apps 适配器
     *
     * @param httpClient 受管 HTTP 客户端
     * @return GithubOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(GithubOAuthProvider.class)
    public GithubOAuthProvider githubOAuthProvider(SocialHttpClient httpClient) {
        return new GithubOAuthProvider(httpClient);
    }

    /**
     * 注册内置 Gitee OAuth2 (v5) 适配器
     *
     * @param httpClient 受管 HTTP 客户端
     * @return GiteeOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(GiteeOAuthProvider.class)
    public GiteeOAuthProvider giteeOAuthProvider(SocialHttpClient httpClient) {
        return new GiteeOAuthProvider(httpClient);
    }

    /**
     * 单机内存兜底企业微信 access_token 有界缓存
     *
     * @return WecomAccessTokenStore 实例
     */
    @Bean
    @ConditionalOnMissingBean(WecomAccessTokenStore.class)
    public WecomAccessTokenStore inMemoryWecomAccessTokenStore() {
        return new InMemoryWecomAccessTokenStore(properties.getMaxInMemoryCacheSize());
    }

    /**
     * 注册内置企业微信扫码适配器
     *
     * @param httpClient            受管 HTTP 客户端
     * @param wecomAccessTokenStore 企业微信应用令牌缓存
     * @return WecomOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(WecomOAuthProvider.class)
    public WecomOAuthProvider wecomOAuthProvider(SocialHttpClient httpClient,
                                                 WecomAccessTokenStore wecomAccessTokenStore) {
        return new WecomOAuthProvider(httpClient, wecomAccessTokenStore);
    }

    /**
     * 注册内置钉钉新版 OAuth2 适配器
     *
     * @param httpClient 受管 HTTP 客户端
     * @return DingtalkOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(DingtalkOAuthProvider.class)
    public DingtalkOAuthProvider dingtalkOAuthProvider(SocialHttpClient httpClient) {
        return new DingtalkOAuthProvider(httpClient);
    }

    /**
     * 注册内置飞书网页应用适配器
     *
     * @param httpClient 受管 HTTP 客户端
     * @return FeishuOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(FeishuOAuthProvider.class)
    public FeishuOAuthProvider feishuOAuthProvider(SocialHttpClient httpClient) {
        return new FeishuOAuthProvider(httpClient);
    }

    /**
     * 注册内置微信开放平台网站扫码适配器
     *
     * @param httpClient 受管 HTTP 客户端
     * @return WechatOpenOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(WechatOpenOAuthProvider.class)
    public WechatOpenOAuthProvider wechatOpenOAuthProvider(SocialHttpClient httpClient) {
        return new WechatOpenOAuthProvider(httpClient);
    }

    /**
     * 共享 OIDC Discovery 与 JWKS 缓存及冷却防 DoS 管理器（供 OIDC 与 Apple 适配器复用）
     *
     * @param httpClient 受管 HTTP 客户端
     * @return OidcMetadataManager 实例
     */
    @Bean
    @ConditionalOnMissingBean(OidcMetadataManager.class)
    public OidcMetadataManager oidcMetadataManager(SocialHttpClient httpClient) {
        return new OidcMetadataManager(
                httpClient,
                properties.getOidc(),
                properties.getMaxInMemoryCacheSize(),
                java.time.Clock.systemUTC()
        );
    }

    /**
     * 注册内置标准通用 OIDC (OpenID Connect) 适配器
     *
     * @param httpClient      受管 HTTP 客户端
     * @param metadataManager 共享 JWKS 与 Discovery 元数据管理器
     * @return OidcOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(OidcOAuthProvider.class)
    public OidcOAuthProvider oidcOAuthProvider(SocialHttpClient httpClient, OidcMetadataManager metadataManager) {
        return new OidcOAuthProvider(httpClient, properties.getOidc(), metadataManager, java.time.Clock.systemUTC());
    }

    /**
     * 注册内置 Sign in with Apple 原生登录与令牌吊销适配器
     *
     * @param httpClient      受管 HTTP 客户端
     * @param metadataManager 共享 JWKS 元数据管理器
     * @return AppleOAuthProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(AppleOAuthProvider.class)
    public AppleOAuthProvider appleOAuthProvider(SocialHttpClient httpClient, OidcMetadataManager metadataManager) {
        return new AppleOAuthProvider(httpClient, properties.getOidc(), metadataManager, java.time.Clock.systemUTC());
    }

    /**
     * 自动装配平台适配器注册中心（自动聚合内置与宿主自定义 SocialOAuthProvider Bean）
     *
     * @param providerObjectProvider 平台适配器提供者
     * @return SocialProviderRegistry 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public SocialProviderRegistry socialProviderRegistry(ObjectProvider<SocialOAuthProvider> providerObjectProvider) {
        return new SocialProviderRegistry(providerObjectProvider);
    }

    /**
     * 自动装配社交应用配置路由与专有客户端热更新工厂
     *
     * @param configProviderObjectProvider 动态切源 SPI 提供者
     * @param httpClient                   受管 HTTP 客户端
     * @return SocialAppFactory 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public SocialAppFactory socialAppFactory(
            ObjectProvider<SocialAppConfigProvider> configProviderObjectProvider,
            SocialHttpClient httpClient) {
        return new SocialAppFactory(properties, configProviderObjectProvider, httpClient);
    }

    /**
     * 单机内存兜底纯 JDK 有界防伪 State 状态存储
     *
     * @return SocialStateStore 实例
     */
    @Bean
    @ConditionalOnMissingBean(SocialStateStore.class)
    public SocialStateStore inMemorySocialStateStore() {
        return new InMemorySocialStateStore(properties.getMaxInMemoryCacheSize(), properties.getStateTimeout());
    }

    /**
     * 单机内存兜底纯 JDK 有界两阶段绑定票据仓库
     *
     * @return BindTicketStore 实例
     */
    @Bean
    @ConditionalOnMissingBean(BindTicketStore.class)
    public BindTicketStore inMemoryBindTicketStore() {
        return new InMemoryBindTicketStore(properties.getMaxInMemoryCacheSize(), properties.getBindTicketTimeout());
    }

    /**
     * 保底空会话管理器（默认 auto-issue=false 或未引入 Sa-Token 时激活，绝不直签）
     *
     * @return SocialSessionManager 实例
     */
    @Bean
    @ConditionalOnMissingBean(SocialSessionManager.class)
    public SocialSessionManager noopSocialSessionManager() {
        return new NoopSocialSessionManager();
    }

    /**
     * 自动装配社交登录与 OAuth2 / OIDC 双层核心操作门面
     *
     * @param socialAppFactory                 应用工厂
     * @param providerRegistry                 平台注册中心
     * @param stateStore                       防伪状态存储
     * @param bindTicketStore                  绑定票据仓库
     * @param userDetailsServiceObjectProvider 用户持久化 SPI 提供者
     * @param sessionManager                   会话管理器
     * @param eventPublisherObjectProvider     领域事件发布者
     * @return SocialAuthTemplate 门面实例
     */
    @Bean
    @ConditionalOnMissingBean
    public SocialAuthTemplate socialAuthTemplate(
            SocialAppFactory socialAppFactory,
            SocialProviderRegistry providerRegistry,
            SocialStateStore stateStore,
            BindTicketStore bindTicketStore,
            ObjectProvider<SocialUserDetailsService> userDetailsServiceObjectProvider,
            SocialSessionManager sessionManager,
            ObjectProvider<ApplicationEventPublisher> eventPublisherObjectProvider) {
        ApplicationEventPublisher publisher = eventPublisherObjectProvider != null
                ? eventPublisherObjectProvider.getIfAvailable() : null;
        return new SocialAuthTemplate(
                socialAppFactory,
                providerRegistry,
                stateStore,
                bindTicketStore,
                userDetailsServiceObjectProvider,
                sessionManager,
                properties,
                publisher
        );
    }

    /**
     * 按需装配内置社交登录 REST 控制器端点（默认关闭）
     *
     * @param socialAuthTemplate 核心操作门面
     * @return SocialAuthController 控制器实例
     */
    @Bean
    @ConditionalOnMissingBean(SocialAuthController.class)
    @ConditionalOnClass(name = "org.springframework.web.servlet.DispatcherServlet")
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "ateng.boot.social.controller", name = "enabled", havingValue = "true")
    public SocialAuthController socialAuthController(SocialAuthTemplate socialAuthTemplate) {
        log.info("Initialized SocialAuthController REST endpoints under prefix: [{}]", properties.getController().getPrefix());
        return new SocialAuthController(socialAuthTemplate);
    }

    @PostConstruct
    public void init() {
        log.info("ateng-boot-social autoconfiguration activated (autoIssue={})",
                properties.getSession() != null && properties.getSession().isAutoIssue());
    }
}
