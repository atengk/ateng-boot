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
import io.github.atengk.boot.realtime.cluster.RealtimeRedisKeyResolver;
import io.github.atengk.boot.realtime.cluster.RedissonClusterMetricsReporter;
import io.github.atengk.boot.realtime.cluster.RedissonRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.StandaloneClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.StandaloneRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.dispatcher.RealtimeActionInterceptor;
import io.github.atengk.boot.realtime.dispatcher.RealtimeBinaryMessageListener;
import io.github.atengk.boot.realtime.dispatcher.RealtimeMessageDispatcher;
import io.github.atengk.boot.realtime.dispatcher.RealtimeMessageListener;
import io.github.atengk.boot.realtime.event.RealtimeSessionEventPublisher;
import io.github.atengk.boot.realtime.group.RealtimeGroupAuthProvider;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.group.RedissonRealtimeGroupManager;
import io.github.atengk.boot.realtime.health.RealtimeHealthIndicator;
import io.github.atengk.boot.realtime.heartbeat.GhostConnectionDetector;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.satoken.RealtimeClusterSecuritySyncListener;
import io.github.atengk.boot.realtime.satoken.RealtimeSaTokenListener;
import io.github.atengk.boot.realtime.session.RealtimeSessionAsyncContextSnapshotProvider;
import io.github.atengk.boot.realtime.session.RealtimeSessionListener;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.realtime.spi.InMemoryRealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.spi.NoOpRealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.spi.RedissonRealtimeOfflineMessageProvider;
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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.health.HealthIndicator;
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
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;

import java.time.Duration;
import java.util.concurrent.Executor;

/**
 * 实时通信底座主自动装配类
 * <p>
 * 严格遵循防御性自动装配四铁律：
 * 显式声明上游组件（Core 异步池、TaskScheduler、Web、Redis/Redisson V1 与 V2、Sa-Token、指标配置）的装配顺序，
 * 隔离所有可选第三方类至专属 {@code @ConditionalOnClass} 静态配置类，
 * 全量贯通 {@link RealtimeMetricsRecorder}、{@link RealtimeRedisKeyResolver}、
 * {@link RealtimeSessionAsyncContextSnapshotProvider}、Sa-Token 白名单自动豁免与独立 Actuator 健康探针。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@AutoConfiguration
@AutoConfigureAfter(name = {
        "io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration",
        "org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration",
        "io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration",
        "io.github.atengk.boot.redis.autoconfigure.AtengRedisAutoConfiguration",
        "org.redisson.spring.starter.RedissonAutoConfiguration",
        "org.redisson.spring.starter.RedissonAutoConfigurationV2",
        "cn.dev33.satoken.spring.SaBeanRegister",
        "cn.dev33.satoken.spring.SaBeanInject",
        "io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration",
        "io.github.atengk.boot.realtime.autoconfigure.RealtimeMetricsConfiguration"
})
@EnableConfigurationProperties(RealtimeProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.realtime", name = "enabled", havingValue = "true", matchIfMissing = true)
@Import(RealtimeSaTokenWhitelistConfiguration.class)
public class AtengRealtimeAutoConfiguration {

    private static final long CONTAINER_IDLE_SAFETY_BUFFER_MILLIS = 15_000L;

    /**
     * 启动期校验 WebSocket/SSE 跨域安全策略（Fail-Fast 拦截 allow-credentials + 结构化无边界通配符，并对 Cookie + 通配符输出 CSWSH 告警）
     */
    @Bean
    @ConditionalOnMissingBean(name = "realtimeCorsValidator")
    public InitializingBean realtimeCorsValidator(RealtimeProperties properties) {
        boolean allowCookieAuth = properties.getAuth() == null || properties.getAuth().isAllowCookieAuth();
        return () -> RealtimeCorsSupport.validate(properties.getCors(), allowCookieAuth);
    }

    /**
     * 启动期校验多 WebSocket 端点路径唯一性与配置合法性（Fail-Fast 拦截重复/空白/保留端点与非正配额）
     */
    @Bean
    @ConditionalOnMissingBean(name = "realtimeWebSocketEndpointValidator")
    public InitializingBean realtimeWebSocketEndpointValidator(RealtimeProperties properties) {
        return () -> RealtimeWebSocketEndpointSupport.validate(properties);
    }

    /**
     * 注册统一 Redis 键与频道名全局前缀解析器（零强依赖对齐 {@code ateng.boot.redis.key-prefix}）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeRedisKeyResolver.class)
    public RealtimeRedisKeyResolver realtimeRedisKeyResolver(RealtimeProperties properties, Environment environment) {
        return new RealtimeRedisKeyResolver(properties, environment);
    }

    /**
     * 注册实时会话 ThreadLocal 上下文跨线程异步透传快照提供者（自动接入 Core {@code AsyncContext} 体系）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeSessionAsyncContextSnapshotProvider.class)
    public RealtimeSessionAsyncContextSnapshotProvider realtimeSessionAsyncContextSnapshotProvider() {
        return new RealtimeSessionAsyncContextSnapshotProvider();
    }

    /**
     * 注册受管核心会话中心
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeSessionManager.class)
    public RealtimeSessionManager realtimeSessionManager(
            RealtimeProperties properties,
            ObjectProvider<RealtimeSessionListener> sessionListeners,
            ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
        return new RealtimeSessionManager(
                properties,
                sessionListeners,
                metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
        );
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
     * 注册统一三阶凭据提取组件（显式 token-name 优先，未显式配置且引入 Sa-Token 时按端点 loginType 动态探测目标 StpLogic.getTokenName()）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeTokenExtractor.class)
    public RealtimeTokenExtractor realtimeTokenExtractor(
            RealtimeProperties properties,
            ObjectProvider<RealtimeDynamicTokenNameProvider> dynamicTokenNameProvider) {
        return new RealtimeTokenExtractor(properties, loginType -> {
            RealtimeDynamicTokenNameProvider provider = dynamicTokenNameProvider.getIfAvailable();
            if (provider == null) {
                return null;
            }
            return (loginType != null && !loginType.isBlank())
                    ? provider.getTokenName(loginType)
                    : provider.getTokenName();
        });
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
            ObjectProvider<RealtimeGroupAuthProvider> groupAuthProvider,
            @Qualifier("taskExecutor") ObjectProvider<Executor> taskExecutorProvider,
            @Qualifier("applicationTaskExecutor") ObjectProvider<Executor> appTaskExecutorProvider,
            ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
        return new RealtimeMessageDispatcher(
                messageListeners,
                actionInterceptors,
                properties,
                groupManagerProvider,
                groupAuthProvider,
                resolveManagedExecutor(taskExecutorProvider, appTaskExecutorProvider),
                metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
        );
    }

    /**
     * 注册幽灵死链检测与心跳探针任务
     */
    @Bean
    @ConditionalOnMissingBean(GhostConnectionDetector.class)
    public GhostConnectionDetector ghostConnectionDetector(
            RealtimeProperties properties,
            RealtimeSessionManager sessionManager,
            ObjectProvider<TaskScheduler> taskSchedulerProvider) {
        return new GhostConnectionDetector(properties, sessionManager, taskSchedulerProvider);
    }

    /**
     * 注册高频群组推流有界窗口合流器
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeCoalescer.class)
    public RealtimeCoalescer realtimeCoalescer(
            RealtimeProperties properties,
            ObjectProvider<RealtimeTemplate> templateProvider,
            ObjectProvider<TaskScheduler> taskSchedulerProvider,
            ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
        return new RealtimeCoalescer(
                properties,
                templateProvider,
                taskSchedulerProvider,
                metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
        );
    }

    /**
     * 注册统一实时通信门面
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeTemplate.class)
    public RealtimeTemplate realtimeTemplate(
            RealtimeSessionManager sessionManager,
            RealtimeGroupManager groupManager,
            RealtimeProperties properties,
            ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
            ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
            ObjectProvider<RealtimeClusterMetricsProvider> clusterMetricsProvider,
            ObjectProvider<RealtimeCoalescer> coalescerProvider,
            ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
        RealtimeTemplate template = new RealtimeTemplate(
                sessionManager,
                groupManager,
                properties,
                clusterBroadcasterProvider.getIfAvailable(),
                offlineMessageProvider.getIfAvailable(),
                clusterMetricsProvider.getIfAvailable(),
                metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
        );
        template.setCoalescer(coalescerProvider.getIfAvailable());
        return template;
    }

    /**
     * 注册云原生就绪态联动优雅停机排空生命周期管理器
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
            ObjectProvider<RealtimeCoalescer> coalescerProvider,
            ObjectProvider<GhostConnectionDetector> ghostDetectorProvider) {
        return new RealtimeGracefulShutdownHandler(
                properties,
                sessionManager,
                clusterBroadcasterProvider,
                clusterMetricsProvider,
                groupManagerProvider,
                coalescerProvider,
                ghostDetectorProvider
        );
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
            return new RealtimeDynamicTokenNameProvider() {
                @Override
                public String getTokenName() {
                    String defaultLoginType = (properties.getAuth() != null
                            && properties.getAuth().getLoginType() != null
                            && !properties.getAuth().getLoginType().isBlank())
                            ? properties.getAuth().getLoginType().trim()
                            : StpUtil.TYPE;
                    return getTokenName(defaultLoginType);
                }

                @Override
                public String getTokenName(String loginType) {
                    String effectiveType = (loginType != null && !loginType.isBlank())
                            ? loginType.trim()
                            : StpUtil.TYPE;
                    StpLogic logic = stpLogicResolver.resolve(effectiveType);
                    return logic != null ? logic.getTokenName() : null;
                }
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
                ObjectProvider<RealtimeTemplate> realtimeTemplateProvider,
                RealtimeProperties properties,
                RealtimeUserIdResolver userIdResolver,
                ObjectProvider<RealtimeHandshakeTicketService> ticketServiceProvider) {
            return new RealtimeSaTokenListener(
                    realtimeTemplateProvider, properties, userIdResolver, ticketServiceProvider);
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
                    ObjectProvider<RealtimeTemplate> realtimeTemplateProvider,
                    RealtimeProperties properties,
                    RealtimeUserIdResolver userIdResolver,
                    ObjectProvider<RealtimeHandshakeTicketService> ticketServiceProvider) {
                return new RealtimeClusterSecuritySyncListener(
                        realtimeTemplateProvider, properties, userIdResolver, ticketServiceProvider);
            }
        }
    }

    /**
     * Redisson 集群广播、在线度量、分布式群组、离线消息与短票据自动装配（仅 cluster-mode=auto 时生效）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RedissonClient.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime", name = "cluster-mode", havingValue = "auto", matchIfMissing = true)
    public static class RedissonClusterConfiguration {

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeClusterBroadcaster.class)
        public RealtimeClusterBroadcaster redissonRealtimeClusterBroadcaster(
                RedissonClient redissonClient,
                RealtimeProperties properties,
                RealtimeRedisKeyResolver keyResolver,
                @Qualifier("taskExecutor") ObjectProvider<Executor> taskExecutorProvider,
                @Qualifier("applicationTaskExecutor") ObjectProvider<Executor> appTaskExecutorProvider,
                ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
            return new RedissonRealtimeClusterBroadcaster(
                    redissonClient,
                    properties,
                    keyResolver,
                    resolveManagedExecutor(taskExecutorProvider, appTaskExecutorProvider),
                    metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
            );
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeGroupManager.class)
        public RealtimeGroupManager redissonRealtimeGroupManager(
                RedissonClient redissonClient,
                RealtimeProperties properties,
                RealtimeRedisKeyResolver keyResolver,
                ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider) {
            RealtimeClusterBroadcaster broadcaster = clusterBroadcasterProvider.getIfAvailable();
            String nodeId = broadcaster != null ? broadcaster.getNodeId() : null;
            return new RedissonRealtimeGroupManager(redissonClient, properties, keyResolver, nodeId);
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeClusterMetricsProvider.class)
        public RealtimeClusterMetricsProvider redissonClusterMetricsReporter(
                RedissonClient redissonClient,
                RealtimeProperties properties,
                RealtimeSessionManager sessionManager,
                RealtimeClusterBroadcaster clusterBroadcaster,
                RealtimeRedisKeyResolver keyResolver,
                ObjectProvider<TaskScheduler> taskSchedulerProvider,
                ObjectProvider<RealtimeGroupManager> groupManagerProvider) {
            return new RedissonClusterMetricsReporter(
                    redissonClient,
                    properties,
                    sessionManager,
                    clusterBroadcaster,
                    keyResolver,
                    taskSchedulerProvider,
                    deadNodeId -> {
                        RealtimeGroupManager gm = groupManagerProvider.getIfAvailable();
                        if (gm instanceof RedissonRealtimeGroupManager redissonGm) {
                            redissonGm.cleanupDeadNodeGroups(deadNodeId);
                        }
                    }
            );
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeOfflineMessageProvider.class)
        @ConditionalOnProperty(prefix = "ateng.boot.realtime.offline", name = "enabled", havingValue = "true")
        public RealtimeOfflineMessageProvider redissonRealtimeOfflineMessageProvider(
                RedissonClient redissonClient,
                RealtimeProperties properties,
                RealtimeRedisKeyResolver keyResolver,
                ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
            return new RedissonRealtimeOfflineMessageProvider(
                    redissonClient,
                    properties,
                    keyResolver,
                    metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
            );
        }

        @Bean
        @ConditionalOnBean(RedissonClient.class)
        @ConditionalOnMissingBean(RealtimeHandshakeTicketStore.class)
        @ConditionalOnProperty(prefix = "ateng.boot.realtime.auth.ticket", name = "enabled", havingValue = "true", matchIfMissing = true)
        public RealtimeHandshakeTicketStore redissonRealtimeHandshakeTicketStore(
                RedissonClient redissonClient,
                RealtimeProperties properties,
                RealtimeRedisKeyResolver keyResolver) {
            return new RedissonRealtimeHandshakeTicketStore(redissonClient, properties, keyResolver);
        }
    }

    /**
     * 注册单机保底广播器（当无 Redisson 或显式配置 cluster-mode=standalone 时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeClusterBroadcaster.class)
    public RealtimeClusterBroadcaster standaloneRealtimeClusterBroadcaster() {
        return new StandaloneRealtimeClusterBroadcaster();
    }

    /**
     * 注册单机保底度量提供者（当无 Redisson 或显式配置 cluster-mode=standalone 时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeClusterMetricsProvider.class)
    public RealtimeClusterMetricsProvider standaloneClusterMetricsProvider(RealtimeSessionManager sessionManager) {
        return new StandaloneClusterMetricsProvider(sessionManager);
    }

    /**
     * 注册单机保底会话分组受管管理器（当无 Redisson 或显式配置 cluster-mode=standalone 时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeGroupManager.class)
    public RealtimeGroupManager standaloneRealtimeGroupManager() {
        return new RealtimeGroupManager();
    }

    /**
     * 注册单机保底离线消息提供者（当无 Redisson 或显式配置 cluster-mode=standalone 或 offline 未开启时生效）
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeOfflineMessageProvider.class)
    public RealtimeOfflineMessageProvider standaloneRealtimeOfflineMessageProvider(
            RealtimeProperties properties,
            ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
        if (properties.getOffline() != null && properties.getOffline().isEnabled()) {
            return new InMemoryRealtimeOfflineMessageProvider(
                    properties,
                    metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
            );
        }
        return new NoOpRealtimeOfflineMessageProvider();
    }

    /**
     * 注册单机有界内存握手短票据存储（无 Redisson 或 standalone 模式时保底生效）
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
     * 注册一次性 WebSocket / SSE 握手短票据服务门面
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeHandshakeTicketService.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.auth.ticket", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RealtimeHandshakeTicketService realtimeHandshakeTicketService(
            RealtimeHandshakeTicketStore ticketStore,
            RealtimeProperties properties,
            ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
        return new RealtimeHandshakeTicketService(
                ticketStore,
                properties,
                metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
        );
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
     * WebSocket 传输引擎自动装配（仅在 Servlet Web 环境下激活，隔离 spring-websocket 依赖）
     */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSocket
    @ConditionalOnClass(WebSocketConfigurer.class)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.websocket", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class AtengWebSocketConfiguration {

        /**
         * 注册默认 WebSocket 握手拦截器
         */
        @Bean
        @ConditionalOnMissingBean(AtengHandshakeInterceptor.class)
        public AtengHandshakeInterceptor atengHandshakeInterceptor(
                RealtimeProperties properties,
                ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider,
                ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
            return new AtengHandshakeInterceptor(
                    properties,
                    authProvider,
                    shutdownHandlerProvider,
                    tokenExtractorProvider,
                    metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
            );
        }

        /**
         * 注册核心原生 WebSocket 处理器
         */
        @Bean
        @ConditionalOnMissingBean(AtengWebSocketHandler.class)
        public AtengWebSocketHandler atengWebSocketHandler(
                RealtimeProperties properties,
                ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
                ObjectProvider<RealtimeMessageDispatcher> dispatcherProvider,
                ObjectProvider<RealtimeBinaryMessageListener> binaryListenersProvider,
                ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
                @Qualifier("taskExecutor") ObjectProvider<Executor> taskExecutorProvider,
                @Qualifier("applicationTaskExecutor") ObjectProvider<Executor> appTaskExecutorProvider,
                ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
            return new AtengWebSocketHandler(
                    sessionManagerProvider.getIfAvailable(),
                    dispatcherProvider.getIfAvailable(),
                    properties,
                    binaryListenersProvider,
                    offlineMessageProvider,
                    resolveManagedExecutor(taskExecutorProvider, appTaskExecutorProvider),
                    metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
            );
        }

        /**
         * 注册 WebSocket 端点配置器
         */
        @Bean
        @ConditionalOnMissingBean(AtengWebSocketConfigurer.class)
        public AtengWebSocketConfigurer atengWebSocketConfigurer(
                RealtimeProperties properties,
                AtengWebSocketHandler webSocketHandler,
                ObjectProvider<HandshakeInterceptor> handshakeInterceptors,
                ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
            return new AtengWebSocketConfigurer(
                    properties,
                    webSocketHandler,
                    handshakeInterceptors,
                    metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
            );
        }

        /**
         * 自动调优底座容器缓冲区（64KB 文本/二进制缓冲区，10s 异步发送超时）
         * 容器空闲超时较 GhostConnectionDetector 预留 (interval + 15s) 缓冲，确保业务层优先以 4004 精准关闭而非被容器 1001 抢断；
         * 防御性探测 ServletContext 是否挂载真实 ServerContainer，兼容 MockMvc 测试环境。
         */
        @Bean
        @ConditionalOnMissingBean(ServletServerContainerFactoryBean.class)
        @ConditionalOnClass(ServletServerContainerFactoryBean.class)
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
            long idleMillis = properties.getHeartbeat().getIdleTimeout().toMillis();
            long intervalMillis = properties.getHeartbeat().getInterval().toMillis();
            long bufferMillis = Math.max(0L, intervalMillis) + CONTAINER_IDLE_SAFETY_BUFFER_MILLIS;
            long containerIdleMillis = idleMillis > 0L
                    ? (idleMillis > Long.MAX_VALUE - bufferMillis ? Long.MAX_VALUE : idleMillis + bufferMillis)
                    : 0L;
            container.setMaxSessionIdleTimeout(containerIdleMillis);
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
        public AtengSseController atengSseController(
                RealtimeProperties properties,
                RealtimeSessionManager sessionManager,
                ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
                ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider,
                ObjectProvider<RealtimeMetricsRecorder> metricsRecorderProvider) {
            return new AtengSseController(
                    properties,
                    sessionManager,
                    authProvider,
                    shutdownHandlerProvider,
                    offlineMessageProvider,
                    tokenExtractorProvider,
                    metricsRecorderProvider.getIfAvailable(() -> RealtimeMetricsRecorder.NOOP)
            );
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

    /**
     * Spring Boot Actuator 独立实时通信健康探针自动装配（当已引入 ateng-boot-observability 时自动让位于增强探针）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HealthIndicator.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.health", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class RealtimeHealthIndicatorConfiguration {

        @Bean(name = "realtimeHealthIndicator")
        @ConditionalOnMissingBean(name = "realtimeHealthIndicator")
        public RealtimeHealthIndicator realtimeHealthIndicator(
                ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
                ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
                ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                RealtimeProperties properties) {
            Duration cacheTtl = properties.getHealth() != null ? properties.getHealth().getCacheTtl() : Duration.ZERO;
            return new RealtimeHealthIndicator(
                    sessionManagerProvider,
                    broadcasterProvider,
                    shutdownHandlerProvider,
                    cacheTtl
            );
        }
    }

    private static Executor resolveManagedExecutor(ObjectProvider<Executor> taskExecutorProvider,
                                                   ObjectProvider<Executor> appTaskExecutorProvider) {
        Executor executor = taskExecutorProvider != null ? taskExecutorProvider.getIfAvailable() : null;
        if (executor != null) {
            return executor;
        }
        return appTaskExecutorProvider != null ? appTaskExecutorProvider.getIfAvailable() : null;
    }
}
