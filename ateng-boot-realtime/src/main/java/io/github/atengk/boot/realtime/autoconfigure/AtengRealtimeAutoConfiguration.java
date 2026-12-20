package io.github.atengk.boot.realtime.autoconfigure;

import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.realtime.auth.AtengHandshakeInterceptor;
import io.github.atengk.boot.realtime.auth.DefaultRealtimeStpLogicResolver;
import io.github.atengk.boot.realtime.auth.DefaultRealtimeTenantResolver;
import io.github.atengk.boot.realtime.auth.DefaultRealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.InMemoryRealtimeHandshakeTicketStore;
import io.github.atengk.boot.realtime.auth.RealtimeAuthHandshakeProvider;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketAuthProvider;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketService;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketStore;
import io.github.atengk.boot.realtime.auth.RealtimeStpLogicResolver;
import io.github.atengk.boot.realtime.auth.RealtimeTenantResolver;
import io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RedissonRealtimeHandshakeTicketStore;
import io.github.atengk.boot.realtime.auth.SaTokenRealtimeAuthProvider;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.RedissonClusterMetricsReporter;
import io.github.atengk.boot.realtime.cluster.RedissonRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.StandaloneClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.StandaloneRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.dispatcher.RealtimeActionInterceptor;
import io.github.atengk.boot.realtime.dispatcher.RealtimeBinaryMessageListener;
import io.github.atengk.boot.realtime.dispatcher.RealtimeMessageDispatcher;
import io.github.atengk.boot.realtime.dispatcher.RealtimeMessageListener;
import io.github.atengk.boot.realtime.enums.ClusterMode;
import io.github.atengk.boot.realtime.event.RealtimeSessionEventPublisher;
import io.github.atengk.boot.realtime.group.RealtimeGroupAuthProvider;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.heartbeat.GhostConnectionDetector;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.satoken.RealtimeClusterSecuritySyncListener;
import io.github.atengk.boot.realtime.satoken.RealtimeSaTokenListener;
import io.github.atengk.boot.realtime.session.RealtimeSessionListener;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.realtime.spi.InMemoryRealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.spi.NoOpRealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.sse.AtengSseController;
import io.github.atengk.boot.realtime.template.RealtimeCoalescer;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketConfigurer;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.github.atengk.boot.realtime.websocket.RealtimeWebSocketEndpointSupport;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

/**
 * 实时通信底座主自动装配类
 *
 * @author Ateng
 * @since 2026-10-21
 */
@AutoConfiguration
@AutoConfigureAfter(name = {
        "io.github.atengk.boot.redis.autoconfigure.AtengRedisAutoConfiguration",
        "org.redisson.spring.starter.RedissonAutoConfiguration",
        "io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration"
})
@EnableConfigurationProperties(RealtimeProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.realtime", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AtengRealtimeAutoConfiguration {

    /**
     * 启动期校验 WebSocket/SSE 跨域安全策略（Fail-Fast 拦截 allow-credentials + 无边界通配符组合）
     */
    @Bean
    @ConditionalOnMissingBean(name = "realtimeCorsValidator")
    public InitializingBean realtimeCorsValidator(RealtimeProperties properties) {
        return () -> RealtimeCorsSupport.validate(properties.getCors());
    }

    /**
     * 启动期校验多 WebSocket 端点路径唯一性与配置合法性（Fail-Fast 拦截重复/空白路径）
     */
    @Bean
    @ConditionalOnMissingBean(name = "realtimeWebSocketEndpointValidator")
    public InitializingBean realtimeWebSocketEndpointValidator(RealtimeProperties properties) {
        return () -> RealtimeWebSocketEndpointSupport.validate(properties);
    }

    /**
     * 注册受管核心会话中心
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeSessionManager.class)
    public RealtimeSessionManager realtimeSessionManager(RealtimeProperties properties,
                                                         ObjectProvider<RealtimeSessionListener> sessionListeners) {
        return new RealtimeSessionManager(properties, sessionListeners);
    }

    /**
     * 桥接延迟或接口返回类型的集群广播器实现至会话生命周期监听器集合，防漏注
     */
    @Bean
    @ConditionalOnMissingBean(name = "realtimeClusterSessionListenerConfigurer")
    public SmartInitializingSingleton realtimeClusterSessionListenerConfigurer(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider) {
        return () -> {
            RealtimeSessionManager sessionManager = sessionManagerProvider.getIfAvailable();
            RealtimeClusterBroadcaster broadcaster = clusterBroadcasterProvider.getIfAvailable();
            if (sessionManager != null && broadcaster instanceof RealtimeSessionListener listener) {
                sessionManager.addListener(listener);
            }
        };
    }

    /**
     * 注册 Spring 原生应用事件发布监听器
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeSessionEventPublisher.class)
    public RealtimeSessionEventPublisher realtimeSessionEventPublisher(ApplicationEventPublisher eventPublisher) {
        return new RealtimeSessionEventPublisher(eventPublisher);
    }

    /**
     * 注册统一三阶凭据提取组件（显式 token-name 优先，未显式配置且引入 Sa-Token 时自动探测目标 StpLogic.getTokenName()）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeTokenExtractor.class)
    public RealtimeTokenExtractor realtimeTokenExtractor(
            RealtimeProperties properties,
            ObjectProvider<RealtimeDynamicTokenNameProvider> dynamicTokenNameProvider) {
        return new RealtimeTokenExtractor(properties, () -> {
            RealtimeDynamicTokenNameProvider provider = dynamicTokenNameProvider.getIfAvailable();
            return provider != null ? provider.getTokenName() : null;
        });
    }

    /**
     * 注册默认 WebSocket 握手拦截器
     */
    @Bean
    @ConditionalOnMissingBean(AtengHandshakeInterceptor.class)
    public AtengHandshakeInterceptor atengHandshakeInterceptor(
            RealtimeProperties properties,
            ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
            ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
            ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider) {
        return new AtengHandshakeInterceptor(properties, authProvider, shutdownHandlerProvider, tokenExtractorProvider);
    }

    /**
     * 注册客户端上行消息分发调度引擎
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeMessageDispatcher.class)
    public RealtimeMessageDispatcher realtimeMessageDispatcher(
            ObjectProvider<RealtimeMessageListener> messageListeners,
            ObjectProvider<RealtimeActionInterceptor> actionInterceptors,
            RealtimeProperties properties,
            ObjectProvider<RealtimeGroupManager> groupManagerProvider,
            ObjectProvider<RealtimeGroupAuthProvider> groupAuthProvider) {
        return new RealtimeMessageDispatcher(
                messageListeners, actionInterceptors, properties, groupManagerProvider, groupAuthProvider);
    }

    /**
     * 注册幽灵死链检测与心跳探针任务
     */
    @Bean
    @ConditionalOnMissingBean(GhostConnectionDetector.class)
    public GhostConnectionDetector ghostConnectionDetector(RealtimeProperties properties,
                                                          RealtimeSessionManager sessionManager) {
        return new GhostConnectionDetector(properties, sessionManager);
    }

    /**
     * 注册高频群组推流有界窗口合流器
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeCoalescer.class)
    public RealtimeCoalescer realtimeCoalescer(RealtimeProperties properties,
                                               ObjectProvider<RealtimeTemplate> templateProvider,
                                               ObjectProvider<TaskScheduler> taskSchedulerProvider) {
        return new RealtimeCoalescer(properties, templateProvider, taskSchedulerProvider);
    }

    /**
     * 注册统一实时通信门面
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeTemplate.class)
    public RealtimeTemplate realtimeTemplate(RealtimeSessionManager sessionManager,
                                             RealtimeGroupManager groupManager,
                                             RealtimeProperties properties,
                                             ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                             ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
                                             ObjectProvider<RealtimeClusterMetricsProvider> clusterMetricsProvider,
                                             ObjectProvider<RealtimeCoalescer> coalescerProvider) {
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, groupManager, properties,
                clusterBroadcasterProvider.getIfAvailable(),
                offlineMessageProvider.getIfAvailable(),
                clusterMetricsProvider.getIfAvailable());
        template.setCoalescer(coalescerProvider.getIfAvailable());
        return template;
    }

    /**
     * 注册云原生优雅停机排空生命周期管理器
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeGracefulShutdownHandler.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.shutdown", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RealtimeGracefulShutdownHandler realtimeGracefulShutdownHandler(
            RealtimeProperties properties,
            RealtimeSessionManager sessionManager,
            ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
            ObjectProvider<RealtimeClusterMetricsProvider> clusterMetricsProvider,
            ObjectProvider<RealtimeGroupManager> groupManagerProvider,
            ObjectProvider<RealtimeCoalescer> coalescerProvider) {
        return new RealtimeGracefulShutdownHandler(properties, sessionManager,
                clusterBroadcasterProvider, clusterMetricsProvider, groupManagerProvider, coalescerProvider);
    }

    @Bean
    @ConditionalOnMissingBean(RealtimeTenantResolver.class)
    public RealtimeTenantResolver realtimeTenantResolver(
            RealtimeProperties properties,
            ApplicationContext applicationContext) {
        return new DefaultRealtimeTenantResolver(properties, applicationContext);
    }

    /**
     * Sa-Token 握手鉴权集成与安全下线切断自动装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StpUtil.class)
    public static class SaTokenRealtimeAuthConfiguration {

        @Bean
        @ConditionalOnMissingBean(RealtimeStpLogicResolver.class)
        public RealtimeStpLogicResolver realtimeStpLogicResolver(ObjectProvider<StpLogic> stpLogicBeans) {
            return new DefaultRealtimeStpLogicResolver(stpLogicBeans);
        }

        @Bean
        @ConditionalOnMissingBean(RealtimeUserIdResolver.class)
        public RealtimeUserIdResolver realtimeUserIdResolver() {
            return new DefaultRealtimeUserIdResolver();
        }

        @Bean
        @ConditionalOnMissingBean(RealtimeDynamicTokenNameProvider.class)
        public RealtimeDynamicTokenNameProvider realtimeDynamicTokenNameProvider(
                RealtimeProperties properties,
                RealtimeStpLogicResolver stpLogicResolver) {
            return () -> {
                String loginType = (properties.getAuth() != null
                        && properties.getAuth().getLoginType() != null
                        && !properties.getAuth().getLoginType().isBlank())
                        ? properties.getAuth().getLoginType().trim()
                        : StpUtil.TYPE;
                StpLogic logic = stpLogicResolver.resolve(loginType);
                return logic != null ? logic.getTokenName() : null;
            };
        }

        @Bean
        @ConditionalOnMissingBean(SaTokenRealtimeAuthProvider.class)
        public SaTokenRealtimeAuthProvider saTokenRealtimeAuthProvider(
                RealtimeProperties properties,
                RealtimeStpLogicResolver stpLogicResolver,
                RealtimeUserIdResolver userIdResolver,
                ObjectProvider<RealtimeTenantResolver> tenantResolverProvider) {
            return new SaTokenRealtimeAuthProvider(
                    properties, stpLogicResolver, userIdResolver, tenantResolverProvider.getIfAvailable());
        }

        @Bean
        @ConditionalOnMissingBean(RealtimeSaTokenListener.class)
        public RealtimeSaTokenListener realtimeSaTokenListener(
                RealtimeTemplate realtimeTemplate,
                RealtimeProperties properties,
                RealtimeUserIdResolver userIdResolver) {
            return new RealtimeSaTokenListener(realtimeTemplate, properties, userIdResolver);
        }

        /**
         * 跨服务 Sa-Token 集群安全下线广播桥接配置（按类路径条件探测新事件类型以保持向下兼容）
         */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(name = "io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent")
        public static class ClusterSecuritySyncConfiguration {

            @Bean
            @ConditionalOnMissingBean(RealtimeClusterSecuritySyncListener.class)
            public RealtimeClusterSecuritySyncListener realtimeClusterSecuritySyncListener(
                    RealtimeTemplate realtimeTemplate,
                    RealtimeProperties properties,
                    RealtimeUserIdResolver userIdResolver) {
                return new RealtimeClusterSecuritySyncListener(realtimeTemplate, properties, userIdResolver);
            }
        }
    }

    /**
     * Redisson 集群广播与在线度量自动装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RedissonClient.class)
    public static class RedissonClusterConfiguration {

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeClusterBroadcaster.class)
        public RealtimeClusterBroadcaster redissonRealtimeClusterBroadcaster(
                RedissonClient redissonClient,
                RealtimeProperties properties) {
            if (properties.getClusterMode() == ClusterMode.STANDALONE) {
                return new StandaloneRealtimeClusterBroadcaster();
            }
            return new RedissonRealtimeClusterBroadcaster(redissonClient, properties);
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeClusterMetricsProvider.class)
        public RealtimeClusterMetricsProvider redissonClusterMetricsReporter(
                RedissonClient redissonClient,
                RealtimeProperties properties,
                RealtimeSessionManager sessionManager,
                RealtimeClusterBroadcaster clusterBroadcaster) {
            if (properties.getClusterMode() == ClusterMode.STANDALONE) {
                return new StandaloneClusterMetricsProvider(sessionManager);
            }
            return new RedissonClusterMetricsReporter(redissonClient, properties, sessionManager, clusterBroadcaster);
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeGroupManager.class)
        public RealtimeGroupManager redissonRealtimeGroupManager(
                RedissonClient redissonClient,
                RealtimeProperties properties) {
            if (properties.getClusterMode() == ClusterMode.STANDALONE) {
                return new RealtimeGroupManager();
            }
            return new io.github.atengk.boot.realtime.group.RedissonRealtimeGroupManager(redissonClient, properties);
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeOfflineMessageProvider.class)
        public RealtimeOfflineMessageProvider redissonRealtimeOfflineMessageProvider(
                RedissonClient redissonClient,
                RealtimeProperties properties) {
            if (!properties.getOffline().isEnabled()) {
                return new NoOpRealtimeOfflineMessageProvider();
            }
            if (properties.getClusterMode() == ClusterMode.STANDALONE) {
                return new InMemoryRealtimeOfflineMessageProvider(properties);
            }
            return new io.github.atengk.boot.realtime.spi.RedissonRealtimeOfflineMessageProvider(redissonClient, properties);
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeHandshakeTicketStore.class)
        @ConditionalOnProperty(prefix = "ateng.boot.realtime.auth.ticket", name = "enabled", havingValue = "true", matchIfMissing = true)
        public RealtimeHandshakeTicketStore redissonRealtimeHandshakeTicketStore(
                RedissonClient redissonClient,
                RealtimeProperties properties) {
            if (properties.getClusterMode() == ClusterMode.STANDALONE) {
                int maxEntries = properties.getAuth().getTicket() != null
                        ? properties.getAuth().getTicket().getMaxLocalEntries()
                        : 10_000;
                return new InMemoryRealtimeHandshakeTicketStore(maxEntries);
            }
            return new RedissonRealtimeHandshakeTicketStore(redissonClient, properties);
        }
    }

    /**
     * 注册单机保底广播器（当无 Redisson 或未配置集群时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeClusterBroadcaster.class)
    public RealtimeClusterBroadcaster standaloneRealtimeClusterBroadcaster() {
        return new StandaloneRealtimeClusterBroadcaster();
    }

    /**
     * 注册单机保底度量提供者（当无 Redisson 或未配置集群时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeClusterMetricsProvider.class)
    public RealtimeClusterMetricsProvider standaloneClusterMetricsProvider(RealtimeSessionManager sessionManager) {
        return new StandaloneClusterMetricsProvider(sessionManager);
    }

    /**
     * 注册单机保底会话分组受管管理器（当无 Redisson 或未配置集群时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeGroupManager.class)
    public RealtimeGroupManager standaloneRealtimeGroupManager() {
        return new RealtimeGroupManager();
    }

    /**
     * 注册单机保底离线消息提供者（当无 Redisson 或未配置集群时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeOfflineMessageProvider.class)
    public RealtimeOfflineMessageProvider standaloneRealtimeOfflineMessageProvider(RealtimeProperties properties) {
        if (properties.getOffline().isEnabled()) {
            return new InMemoryRealtimeOfflineMessageProvider(properties);
        }
        return new NoOpRealtimeOfflineMessageProvider();
    }

    /**
     * 注册单机有界内存握手短票据存储（无 Redisson 时保底生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeHandshakeTicketStore.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.auth.ticket", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RealtimeHandshakeTicketStore inMemoryRealtimeHandshakeTicketStore(RealtimeProperties properties) {
        int maxEntries = (properties.getAuth() != null && properties.getAuth().getTicket() != null)
                ? properties.getAuth().getTicket().getMaxLocalEntries()
                : 10_000;
        return new InMemoryRealtimeHandshakeTicketStore(maxEntries);
    }

    /**
     * 注册一次性 WebSocket 握手短票据服务门面
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeHandshakeTicketService.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.auth.ticket", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RealtimeHandshakeTicketService realtimeHandshakeTicketService(
            RealtimeHandshakeTicketStore ticketStore,
            RealtimeProperties properties) {
        return new RealtimeHandshakeTicketService(ticketStore, properties);
    }

    /**
     * 注册高优先级 rtkt_ 一次性握手短票据鉴权提供者
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeHandshakeTicketAuthProvider.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.auth.ticket", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RealtimeHandshakeTicketAuthProvider realtimeHandshakeTicketAuthProvider(
            RealtimeHandshakeTicketService ticketService,
            RealtimeProperties properties) {
        return new RealtimeHandshakeTicketAuthProvider(ticketService, properties);
    }

    /**
     * WebSocket 传输引擎自动装配
     */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSocket
    @ConditionalOnClass(WebSocketConfigurer.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.websocket", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class AtengWebSocketConfiguration {

        /**
         * 注册核心原生 WebSocket 处理器
         */
        @Bean
        @ConditionalOnMissingBean(AtengWebSocketHandler.class)
        public AtengWebSocketHandler atengWebSocketHandler(RealtimeProperties properties,
                                                           ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
                                                           ObjectProvider<RealtimeMessageDispatcher> dispatcherProvider,
                                                           ObjectProvider<RealtimeBinaryMessageListener> binaryListenersProvider,
                                                           ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider) {
            return new AtengWebSocketHandler(
                    sessionManagerProvider.getIfAvailable(),
                    dispatcherProvider.getIfAvailable(),
                    properties,
                    binaryListenersProvider,
                    offlineMessageProvider
            );
        }

        /**
         * 注册 WebSocket 端点配置器
         */
        @Bean
        @ConditionalOnMissingBean(AtengWebSocketConfigurer.class)
        public AtengWebSocketConfigurer atengWebSocketConfigurer(RealtimeProperties properties,
                                                                 AtengWebSocketHandler webSocketHandler,
                                                                 ObjectProvider<HandshakeInterceptor> handshakeInterceptors) {
            return new AtengWebSocketConfigurer(properties, webSocketHandler, handshakeInterceptors);
        }

        /**
         * 自动调优底座容器缓冲区（64KB 文本/二进制缓冲区，10s 异步发送超时）
         * 防御性探测 ServletContext 是否挂载真实 ServerContainer，兼容 MockMvc 测试环境
         */
        @Bean
        @ConditionalOnMissingBean(ServletServerContainerFactoryBean.class)
        @ConditionalOnClass(ServletServerContainerFactoryBean.class)
        @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
        public ServletServerContainerFactoryBean createWebSocketContainer(RealtimeProperties properties) {
            ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean() {
                private jakarta.servlet.ServletContext context;

                @Override
                public void setServletContext(jakarta.servlet.ServletContext servletContext) {
                    this.context = servletContext;
                    super.setServletContext(servletContext);
                }

                @Override
                public void afterPropertiesSet() {
                    if (this.context != null && this.context.getAttribute("jakarta.websocket.server.ServerContainer") == null) {
                        return;
                    }
                    super.afterPropertiesSet();
                }
            };
            container.setMaxTextMessageBufferSize((int) properties.getWebsocket().getMaxTextMessageBufferSize().toBytes());
            container.setMaxBinaryMessageBufferSize((int) properties.getWebsocket().getMaxBinaryMessageBufferSize().toBytes());
            container.setAsyncSendTimeout(properties.getWebsocket().getAsyncSendTimeout().toMillis());
            container.setMaxSessionIdleTimeout(properties.getHeartbeat().getIdleTimeout().toMillis());
            return container;
        }
    }

    /**
     * SSE 传输引擎自动装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(SseEmitter.class)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.sse", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class AtengSseConfiguration {

        /**
         * 注册核心原生 SSE 端点控制器
         */
        @Bean
        @ConditionalOnMissingBean(AtengSseController.class)
        public AtengSseController atengSseController(RealtimeProperties properties,
                                                     RealtimeSessionManager sessionManager,
                                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                                                     ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                                                     ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
                                                     ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider) {
            return new AtengSseController(properties, sessionManager, authProvider, shutdownHandlerProvider,
                    offlineMessageProvider, tokenExtractorProvider);
        }

        /**
         * 统一消费 RealtimeProperties.CorsProperties 装配 SSE 端点跨域映射
         */
        @Bean
        @ConditionalOnMissingBean(name = "realtimeSseCorsWebMvcConfigurer")
        public WebMvcConfigurer realtimeSseCorsWebMvcConfigurer(RealtimeProperties properties) {
            return new WebMvcConfigurer() {
                @Override
                public void addCorsMappings(CorsRegistry registry) {
                    RealtimeProperties.CorsProperties cors = properties.getCors();
                    java.util.List<String> origins = RealtimeCorsSupport.sanitizeOrigins(cors);
                    if (origins.isEmpty()) {
                        return;
                    }
                    String ssePath = (properties.getSse() != null
                            && properties.getSse().getPath() != null
                            && !properties.getSse().getPath().isBlank())
                            ? properties.getSse().getPath().trim()
                            : "/sse/realtime";
                    registry.addMapping(ssePath)
                            .allowedOriginPatterns(origins.toArray(new String[0]))
                            .allowedMethods("GET", "OPTIONS")
                            .allowCredentials(cors != null && cors.isAllowCredentials());
                }
            };
        }
    }
}
