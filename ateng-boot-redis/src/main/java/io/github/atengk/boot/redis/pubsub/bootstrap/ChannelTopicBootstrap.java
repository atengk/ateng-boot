package io.github.atengk.boot.redis.pubsub.bootstrap;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.pubsub.RedisMessagePublisher;
import io.github.atengk.boot.redis.pubsub.annotation.ChannelTopicListener;
import io.github.atengk.boot.redis.pubsub.spi.LoggingPubSubFailureHandler;
import io.github.atengk.boot.redis.pubsub.spi.PubSubFailureHandler;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import io.github.atengk.boot.redis.util.RedisConsumptionContext;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.EmbeddedValueResolverAware;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.util.StringValueResolver;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 声明式 Redis Pub/Sub 广播主题生命周期调度器
 * <p>
 * 严格遵循 Spring {@link SmartInitializingSingleton} + {@link SmartLifecycle} 两阶段分离契约：
 * 单例初始化阶段仅扫描、校验并收集 {@link ChannelTopicListener} 监听端点（绝不提前触发 {@code @Lazy} 监听容器初始化）；
 * {@link #start()} 时统一向 {@link RedisMessageListenerContainer} 注册订阅（支持 {@link #stop()} 后重启）；
 * 停机销毁时若未注册任何监听，绝不反向唤醒懒加载容器。支持全局 {@code key-prefix} 隔离与 {@code rawTopic} 豁免、
 * {@code String} 引号对称解码、{@code ignoreSelf} 本节点自回环忽略与 {@link PubSubFailureHandler} SPI 故障路由。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Slf4j
public class ChannelTopicBootstrap implements SmartInitializingSingleton, SmartLifecycle, DisposableBean,
        EmbeddedValueResolverAware, ApplicationContextAware {

    public static final String MDC_TRACE_ID_KEY = "traceId";

    private final RedisMessageListenerContainer listenerContainer;
    private final ObjectProvider<RedisMessageListenerContainer> containerProvider;
    private final ObjectMapper objectMapper;
    private final RedisProperties redisProperties;
    private final PubSubFailureHandler failureHandler;
    private final RedisMetricsRecorder metricsRecorder;
    private final String instanceId;

    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private final List<ListenerEndpoint> endpoints = new CopyOnWriteArrayList<>();
    private final Map<MessageListener, List<Topic>> registeredListeners = new ConcurrentHashMap<>();
    private final List<ThreadPoolTaskExecutor> executors = new CopyOnWriteArrayList<>();

    private volatile RedisMessageListenerContainer resolvedContainer;
    private ApplicationContext applicationContext;
    private StringValueResolver embeddedValueResolver;
    private volatile boolean running = false;

    public ChannelTopicBootstrap(RedisMessageListenerContainer listenerContainer) {
        this(listenerContainer, null, null, null, RedisMetricsRecorder.NOOP, IdUtil.fastSimpleUUID());
    }

    public ChannelTopicBootstrap(RedisMessageListenerContainer listenerContainer,
                                 ObjectMapper objectMapper) {
        this(listenerContainer, objectMapper, null, null, RedisMetricsRecorder.NOOP, IdUtil.fastSimpleUUID());
    }

    public ChannelTopicBootstrap(RedisMessageListenerContainer listenerContainer,
                                 ObjectMapper objectMapper,
                                 RedisProperties redisProperties) {
        this(listenerContainer, objectMapper, redisProperties, null, RedisMetricsRecorder.NOOP, IdUtil.fastSimpleUUID());
    }

    public ChannelTopicBootstrap(RedisMessageListenerContainer listenerContainer,
                                 ObjectMapper objectMapper,
                                 RedisProperties redisProperties,
                                 PubSubFailureHandler failureHandler,
                                 RedisMetricsRecorder metricsRecorder,
                                 String instanceId) {
        this.listenerContainer = listenerContainer;
        this.containerProvider = null;
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.redisProperties = redisProperties;
        this.failureHandler = failureHandler != null ? failureHandler : new LoggingPubSubFailureHandler();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        this.instanceId = StringUtils.hasText(instanceId) ? instanceId.trim() : IdUtil.fastSimpleUUID();
    }

    public ChannelTopicBootstrap(ObjectProvider<RedisMessageListenerContainer> containerProvider,
                                 ObjectMapper objectMapper,
                                 RedisProperties redisProperties) {
        this(containerProvider, objectMapper, redisProperties, null, RedisMetricsRecorder.NOOP, IdUtil.fastSimpleUUID());
    }

    public ChannelTopicBootstrap(ObjectProvider<RedisMessageListenerContainer> containerProvider,
                                 ObjectMapper objectMapper,
                                 RedisProperties redisProperties,
                                 PubSubFailureHandler failureHandler,
                                 RedisMetricsRecorder metricsRecorder,
                                 String instanceId) {
        this.listenerContainer = null;
        this.containerProvider = containerProvider;
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.redisProperties = redisProperties;
        this.failureHandler = failureHandler != null ? failureHandler : new LoggingPubSubFailureHandler();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        this.instanceId = StringUtils.hasText(instanceId) ? instanceId.trim() : IdUtil.fastSimpleUUID();
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public void setEmbeddedValueResolver(StringValueResolver resolver) {
        this.embeddedValueResolver = resolver;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (applicationContext == null) {
            return;
        }
        if (redisProperties != null && redisProperties.getPubSub() != null
                && !redisProperties.getPubSub().isEnabled()) {
            log.info("[ChannelTopicBootstrap] Pub/Sub 声明式广播调度器已通过配置显式禁用，跳过扫描注册");
            return;
        }

        // 不触发懒加载与非单例 Bean 提前实例化
        String[] beanNames = applicationContext.getBeanNamesForType(Object.class, false, false);
        ConfigurableListableBeanFactory beanFactory = (applicationContext instanceof ConfigurableApplicationContext cac)
                ? cac.getBeanFactory() : null;

        for (String beanName : beanNames) {
            if (ScopedProxyUtils.isScopedTarget(beanName)) {
                continue;
            }

            Class<?> beanType;
            try {
                if (beanFactory != null) {
                    beanType = AutoProxyUtils.determineTargetClass(beanFactory, beanName);
                } else {
                    beanType = applicationContext.getType(beanName);
                }
            } catch (Throwable ex) {
                beanType = applicationContext.getType(beanName);
            }

            if (beanType == null) {
                continue;
            }

            Map<Method, ChannelTopicListener> annotatedMethods = MethodIntrospector.selectMethods(
                    beanType,
                    (MethodIntrospector.MetadataLookup<ChannelTopicListener>) method ->
                            AnnotatedElementUtils.findMergedAnnotation(method, ChannelTopicListener.class)
            );

            if (CollectionUtils.isEmpty(annotatedMethods)) {
                continue;
            }

            Object bean = applicationContext.getBean(beanName);
            annotatedMethods.forEach((method, listener) -> {
                Method invocableMethod = AopUtils.selectInvocableMethod(method, bean.getClass());
                registerListener(bean, invocableMethod, listener);
            });
        }
    }

    /**
     * 校验并登记单个声明式广播监听方法（订阅挂载由 {@link #start()} 统一执行）
     */
    protected void registerListener(Object bean, Method method, ChannelTopicListener listener) {
        int parameterCount = method.getParameterCount();
        if (parameterCount > 3) {
            throw new IllegalArgumentException(
                    "@ChannelTopicListener 标注的方法最多支持 3 个参数 (payload, channel, pattern)，异常方法: " + method);
        }

        Parameter[] parameters = method.getParameters();
        if (parameterCount >= 2 && !String.class.equals(parameters[1].getType())) {
            throw new IllegalArgumentException(
                    "@ChannelTopicListener 第 2 个参数 (channel) 必须为 String 类型，异常方法: " + method);
        }
        if (parameterCount >= 3 && !String.class.equals(parameters[2].getType())) {
            throw new IllegalArgumentException(
                    "@ChannelTopicListener 第 3 个参数 (pattern) 必须为 String 类型，异常方法: " + method);
        }

        int concurrency = listener.concurrency();
        Assert.isTrue(concurrency > 0, "@ChannelTopicListener concurrency 必须大于 0，异常方法: " + method);

        List<Topic> topics = resolveTopics(listener);
        Assert.notEmpty(topics, "@ChannelTopicListener 必须至少指定一个有效的 topic 或 pattern，异常方法: " + method);

        ReflectionUtils.makeAccessible(method);

        JavaType javaType = null;
        Class<?> param0Type = null;
        if (parameterCount > 0) {
            param0Type = parameters[0].getType();
            Type genericType = method.getGenericParameterTypes()[0];
            javaType = objectMapper.getTypeFactory().constructType(genericType);
        }

        boolean ignoreSelf = listener.ignoreSelf()
                || (redisProperties != null && redisProperties.getPubSub() != null
                && redisProperties.getPubSub().isIgnoreSelf());

        ListenerEndpoint endpoint = new ListenerEndpoint(
                bean, method, parameters, parameterCount, param0Type, javaType, topics, concurrency, ignoreSelf);
        endpoints.add(endpoint);

        // 若生命周期已处于运行态，即时挂载
        if (running) {
            lifecycleLock.lock();
            try {
                if (running) {
                    mountEndpoint(endpoint);
                }
            } finally {
                if (lifecycleLock.isHeldByCurrentThread()) {
                    lifecycleLock.unlock();
                }
            }
        }
    }

    @Override
    public void start() {
        lifecycleLock.lock();
        try {
            if (running) {
                return;
            }
            running = true;
            if (endpoints.isEmpty()) {
                return;
            }
            for (ListenerEndpoint endpoint : endpoints) {
                mountEndpoint(endpoint);
            }
        } finally {
            if (lifecycleLock.isHeldByCurrentThread()) {
                lifecycleLock.unlock();
            }
        }
    }

    private void mountEndpoint(ListenerEndpoint endpoint) {
        RedisMessageListenerContainer container = obtainListenerContainer();
        if (container == null) {
            log.warn("RedisMessageListenerContainer 未注入或不可用，忽略 @ChannelTopicListener 注册: method={}#{}",
                    endpoint.bean().getClass().getSimpleName(), endpoint.method().getName());
            return;
        }

        int concurrency = endpoint.concurrency();
        int awaitSeconds = resolveShutdownTimeoutSeconds();
        String cleanTopicName = sanitizeTopicName(endpoint.topics().get(0).getTopic());

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("redis-pubsub-" + cleanTopicName + "-");
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(Math.max(32, concurrency * 32));
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setDaemon(true);
        executor.setTaskDecorator(new ContextCopyingTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(awaitSeconds);
        executor.initialize();
        executors.add(executor);

        MessageListener messageListener = (message, pattern) -> executor.submit(() -> dispatchMessage(endpoint, message, pattern));

        container.addMessageListener(messageListener, endpoint.topics());
        registeredListeners.put(messageListener, endpoint.topics());

        log.info("已成功注册 Redis Pub/Sub 广播监听器 [topics={}, concurrency={}, ignoreSelf={}, method={}#{}]",
                endpoint.topics(), concurrency, endpoint.ignoreSelf(),
                endpoint.bean().getClass().getSimpleName(), endpoint.method().getName());
    }

    private void dispatchMessage(ListenerEndpoint endpoint, Message message, byte[] pattern) {
        // 清理 Dispatcher 可能经 TaskDecorator 复制过来的全部历史上下文，并为单次广播消费生成独立 traceId
        RedisConsumptionContext.clearAll();
        MDC.put(MDC_TRACE_ID_KEY, IdUtil.fastSimpleUUID());
        try {
            boolean invoked = invokeListenerMethod(endpoint, message, pattern);
            if (invoked) {
                metricsRecorder.recordPubSub("receive");
            }
        } catch (Throwable ex) {
            Throwable cause = (ex instanceof InvocationTargetException ite && ite.getTargetException() != null)
                    ? ite.getTargetException() : ex;
            if (cause instanceof VirtualMachineError) {
                throw (Error) cause;
            }
            metricsRecorder.recordPubSub("error");
            String ch = (message != null && message.getChannel() != null)
                    ? new String(message.getChannel(), StandardCharsets.UTF_8) : "unknown";
            String pat = (pattern != null) ? new String(pattern, StandardCharsets.UTF_8) : null;
            byte[] body = (message != null) ? message.getBody() : null;
            try {
                failureHandler.onFailure(ch, pat, body, cause);
            } catch (Exception handlerEx) {
                log.error("Redis Pub/Sub PubSubFailureHandler 回调自身异常: channel={}, error={}",
                        ch, handlerEx.getMessage(), handlerEx);
            }
        } finally {
            RedisConsumptionContext.clearAll();
        }
    }

    private boolean invokeListenerMethod(ListenerEndpoint endpoint,
                                         Message message,
                                         byte[] pattern) throws Exception {
        byte[] body = (message != null) ? message.getBody() : null;
        Object unwrappedEnvelopePayload = null;
        boolean envelopeDetected = false;

        // 探测是否携带自回环识别信封
        if (body != null && body.length > 0 && !Message.class.isAssignableFrom(
                endpoint.param0Type() != null ? endpoint.param0Type() : Object.class)
                && !byte[].class.equals(endpoint.param0Type())) {
            String rawText = new String(body, StandardCharsets.UTF_8).trim();
            if (rawText.startsWith("{") && rawText.contains(RedisMessagePublisher.ENVELOPE_MARKER_FIELD)) {
                try {
                    Map<?, ?> map = objectMapper.readValue(rawText, Map.class);
                    if (Boolean.TRUE.equals(map.get(RedisMessagePublisher.ENVELOPE_MARKER_FIELD))) {
                        envelopeDetected = true;
                        Object origin = map.get(RedisMessagePublisher.ENVELOPE_ORIGIN_FIELD);
                        if (endpoint.ignoreSelf() && origin != null && instanceId.equals(String.valueOf(origin))) {
                            metricsRecorder.recordPubSub("self_ignored");
                            log.debug("Redis Pub/Sub 忽略本实例自回环广播: instanceId={}, method={}#{}",
                                    instanceId, endpoint.bean().getClass().getSimpleName(), endpoint.method().getName());
                            return false;
                        }
                        unwrappedEnvelopePayload = map.get(RedisMessagePublisher.ENVELOPE_PAYLOAD_FIELD);
                    }
                } catch (Exception ignored) {
                    // 非受管信封 JSON，按普通载荷反序列化
                }
            }
        }

        int parameterCount = endpoint.parameterCount();
        if (parameterCount == 0) {
            endpoint.method().invoke(endpoint.bean());
            return true;
        }

        Object[] args = new Object[parameterCount];
        Class<?> param0Type = endpoint.param0Type();
        JavaType javaType = endpoint.javaType();

        // 解析参数 0 (Payload)
        if (Message.class.isAssignableFrom(param0Type)) {
            args[0] = message;
        } else if (envelopeDetected) {
            args[0] = convertEnvelopePayload(unwrappedEnvelopePayload, param0Type, javaType);
        } else if (body == null || body.length == 0) {
            if (byte[].class.equals(param0Type)) {
                args[0] = new byte[0];
            } else if (String.class.equals(param0Type)) {
                args[0] = "";
            } else {
                args[0] = null;
            }
        } else if (byte[].class.equals(param0Type)) {
            args[0] = body;
        } else if (String.class.equals(param0Type)) {
            args[0] = unquoteStringBody(body);
        } else {
            args[0] = objectMapper.readValue(body, javaType);
        }

        // 解析参数 1 (Channel)
        if (parameterCount >= 2) {
            args[1] = (message != null && message.getChannel() != null)
                    ? new String(message.getChannel(), StandardCharsets.UTF_8) : null;
        }

        // 解析参数 2 (Pattern)
        if (parameterCount >= 3) {
            args[2] = (pattern != null) ? new String(pattern, StandardCharsets.UTF_8) : null;
        }

        endpoint.method().invoke(endpoint.bean(), args);
        return true;
    }

    private Object convertEnvelopePayload(Object payload, Class<?> param0Type, JavaType javaType) throws Exception {
        if (payload == null) {
            return String.class.equals(param0Type) ? "" : null;
        }
        if (String.class.equals(param0Type)) {
            return (payload instanceof String s) ? s : objectMapper.writeValueAsString(payload);
        }
        if (param0Type.isInstance(payload)) {
            return payload;
        }
        return objectMapper.convertValue(payload, javaType);
    }

    private String unquoteStringBody(byte[] body) {
        String raw = new String(body, StandardCharsets.UTF_8);
        String trimmed = raw.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            try {
                return objectMapper.readValue(trimmed, String.class);
            } catch (Exception ignored) {
                return raw;
            }
        }
        return raw;
    }

    private List<Topic> resolveTopics(ChannelTopicListener listener) {
        Set<String> channelNames = new LinkedHashSet<>();
        Set<String> patternNames = new LinkedHashSet<>();

        boolean applyPrefix = !listener.rawTopic() && isApplyKeyPrefixEnabled();

        // 1. 解析精确主题 (topics / value)
        String[] directTopics = listener.topics().length > 0 ? listener.topics() : listener.value();
        addResolvedTopics(directTopics, channelNames, applyPrefix, true);

        // 2. 解析单个主题别名 (topic)
        if (StringUtils.hasText(listener.topic())) {
            addResolvedTopic(listener.topic(), channelNames, applyPrefix, true);
        }

        // 3. 解析通配模式 (patterns)
        addResolvedTopics(listener.patterns(), patternNames, applyPrefix, false);

        List<Topic> topics = new ArrayList<>(channelNames.size() + patternNames.size());
        for (String ch : channelNames) {
            topics.add(new ChannelTopic(ch));
        }
        for (String pt : patternNames) {
            topics.add(new PatternTopic(pt));
        }
        return topics;
    }

    private void addResolvedTopics(String[] rawTopics, Set<String> targetSet, boolean applyPrefix, boolean warnOnWildcard) {
        if (rawTopics != null) {
            for (String raw : rawTopics) {
                addResolvedTopic(raw, targetSet, applyPrefix, warnOnWildcard);
            }
        }
    }

    private void addResolvedTopic(String rawTopic, Set<String> targetSet, boolean applyPrefix, boolean warnOnWildcard) {
        if (StringUtils.hasText(rawTopic)) {
            String resolved = resolveString(rawTopic);
            if (StringUtils.hasText(resolved)) {
                String trimmed = resolved.trim();
                if (warnOnWildcard && (trimmed.contains("*") || trimmed.contains("?"))) {
                    log.warn("@ChannelTopicListener 精确频道 topics 包含通配符 [{}]，Redis SUBSCRIBE 不会按通配匹配，建议改配 patterns 属性",
                            trimmed);
                }
                String effective = applyPrefix ? redisProperties.buildKey(trimmed) : trimmed;
                targetSet.add(effective);
            }
        }
    }

    private boolean isApplyKeyPrefixEnabled() {
        return redisProperties != null
                && redisProperties.getPubSub() != null
                && redisProperties.getPubSub().isApplyKeyPrefix()
                && StringUtils.hasText(redisProperties.getKeyPrefix());
    }

    private String resolveString(String value) {
        if (embeddedValueResolver != null && StringUtils.hasText(value)) {
            return embeddedValueResolver.resolveStringValue(value);
        }
        return value;
    }

    private String sanitizeTopicName(String topic) {
        if (!StringUtils.hasText(topic)) {
            return "topic";
        }
        return topic.replaceAll("[^a-zA-Z0-9.-]", "_");
    }

    private int resolveShutdownTimeoutSeconds() {
        Duration d = (redisProperties != null && redisProperties.getPubSub() != null)
                ? redisProperties.getPubSub().getShutdownTimeout() : null;
        if (d == null || d.isNegative()) {
            return 15;
        }
        return (int) Math.min(Integer.MAX_VALUE, d.toSeconds());
    }

    private RedisMessageListenerContainer obtainListenerContainer() {
        if (listenerContainer != null) {
            return listenerContainer;
        }
        if (resolvedContainer != null) {
            return resolvedContainer;
        }
        if (containerProvider != null) {
            try {
                resolvedContainer = containerProvider.getIfUnique(
                        () -> containerProvider.orderedStream().findFirst().orElse(null));
            } catch (Throwable ex) {
                log.warn("通过 ObjectProvider 获取 RedisMessageListenerContainer 失败: {}", ex.getMessage());
            }
        }
        return resolvedContainer;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public void stop() {
        lifecycleLock.lock();
        try {
            running = false;
            unregisterListenersAndShutdownExecutors();
        } finally {
            if (lifecycleLock.isHeldByCurrentThread()) {
                lifecycleLock.unlock();
            }
        }
    }

    @Override
    public void stop(Runnable callback) {
        stop();
        if (callback != null) {
            callback.run();
        }
    }

    @Override
    public boolean isRunning() {
        return this.running;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 1000;
    }

    @Override
    public void destroy() {
        stop();
    }

    private void unregisterListenersAndShutdownExecutors() {
        // 关键防卫：无已注册监听时绝不调用 obtainListenerContainer() 反向激活 @Lazy 容器
        if (!registeredListeners.isEmpty()) {
            RedisMessageListenerContainer container = (listenerContainer != null) ? listenerContainer : resolvedContainer;
            if (container != null) {
                registeredListeners.forEach((listener, topics) -> {
                    try {
                        container.removeMessageListener(listener, topics);
                    } catch (Throwable ex) {
                        log.warn("注销 Redis Pub/Sub 广播监听器异常: topics={}", topics, ex);
                    }
                });
            }
            registeredListeners.clear();
        }

        if (!executors.isEmpty()) {
            for (ThreadPoolTaskExecutor executor : executors) {
                try {
                    executor.shutdown();
                } catch (Throwable ex) {
                    log.warn("关闭 Pub/Sub 消费线程池异常: {}", ex.getMessage());
                }
            }
            executors.clear();
            log.info("ChannelTopicBootstrap 已成功注销所有广播监听器并安全释放线程池资源");
        }
    }

    private record ListenerEndpoint(
            Object bean,
            Method method,
            Parameter[] parameters,
            int parameterCount,
            Class<?> param0Type,
            JavaType javaType,
            List<Topic> topics,
            int concurrency,
            boolean ignoreSelf
    ) {
    }
}
