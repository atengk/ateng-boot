package io.github.atengk.boot.redis.delay.bootstrap;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.delay.RedisDelayedQueue;
import io.github.atengk.boot.redis.delay.annotation.DelayedQueueListener;
import io.github.atengk.boot.redis.delay.model.DeadLetterMessage;
import io.github.atengk.boot.redis.delay.model.DelayedMessageEnvelope;
import io.github.atengk.boot.redis.delay.spi.DelayedQueueFailureHandler;
import io.github.atengk.boot.redis.delay.spi.LoggingDelayedQueueFailureHandler;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import io.github.atengk.boot.redis.util.RedisConsumptionContext;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBlockingQueue;
import org.slf4j.MDC;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.EmbeddedValueResolverAware;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.util.StringUtils;
import org.springframework.util.StringValueResolver;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Redis 延时队列生命周期容器调度器
 * <p>
 * 严格遵循 Spring {@link SmartInitializingSingleton} + {@link SmartLifecycle} 两阶段分离契约：
 * 单例初始化完成后仅扫描、校验并收集 {@link DelayedQueueListener} 监听端点（支持 JDK 动态代理与占位符解析）；
 * 容器调用 {@link #start()} 时再拉起受管守护线程池消费，{@link #stop()} 后支持干净重启动；
 * 消费失败默认采用非阻塞重入队指数退避（消除队头阻塞与停机丢消息），停机中断时自动将未完成在途消息补偿回队列，
 * 并原生支持按 {@code taskId} O(1) 逻辑取消、可选 Fail-Closed 上下文透传与断连指数退避防日志风暴。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Slf4j
public class DelayedQueueBootstrap implements SmartInitializingSingleton, SmartLifecycle, DisposableBean,
        EmbeddedValueResolverAware, ApplicationContextAware {

    public static final String MDC_TRACE_ID_KEY = "traceId";

    private static final long INITIAL_POLL_ERROR_BACKOFF_MS = 500L;
    private static final long MAX_POLL_ERROR_BACKOFF_MS = 30_000L;

    private final RedisDelayedQueue redisDelayedQueue;
    private final ObjectMapper objectMapper;
    private final RedisProperties redisProperties;
    private final DelayedQueueFailureHandler failureHandler;
    private final RedisMetricsRecorder metricsRecorder;

    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private final List<ListenerEndpoint> endpoints = new CopyOnWriteArrayList<>();
    private final List<ThreadPoolTaskExecutor> executors = new CopyOnWriteArrayList<>();

    private ApplicationContext applicationContext;
    private StringValueResolver embeddedValueResolver;
    private volatile boolean running = false;

    public DelayedQueueBootstrap(RedisDelayedQueue redisDelayedQueue,
                                 ObjectMapper objectMapper) {
        this(redisDelayedQueue, objectMapper, null, null, RedisMetricsRecorder.NOOP);
    }

    public DelayedQueueBootstrap(RedisDelayedQueue redisDelayedQueue,
                                 ObjectMapper objectMapper,
                                 RedisProperties redisProperties) {
        this(redisDelayedQueue, objectMapper, redisProperties, null, RedisMetricsRecorder.NOOP);
    }

    public DelayedQueueBootstrap(RedisDelayedQueue redisDelayedQueue,
                                 ObjectMapper objectMapper,
                                 RedisProperties redisProperties,
                                 DelayedQueueFailureHandler failureHandler) {
        this(redisDelayedQueue, objectMapper, redisProperties, failureHandler, RedisMetricsRecorder.NOOP);
    }

    public DelayedQueueBootstrap(RedisDelayedQueue redisDelayedQueue,
                                 ObjectMapper objectMapper,
                                 RedisProperties redisProperties,
                                 DelayedQueueFailureHandler failureHandler,
                                 RedisMetricsRecorder metricsRecorder) {
        this.redisDelayedQueue = Objects.requireNonNull(redisDelayedQueue, "redisDelayedQueue must not be null");
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.redisProperties = redisProperties;
        this.failureHandler = failureHandler != null ? failureHandler : new LoggingDelayedQueueFailureHandler();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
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
        if (redisProperties != null && redisProperties.getDelayQueue() != null
                && !redisProperties.getDelayQueue().isEnabled()) {
            log.info("[DelayedQueueBootstrap] 延时队列监听调度器已通过配置显式禁用，跳过扫描注册");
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

            Map<Method, DelayedQueueListener> annotatedMethods = MethodIntrospector.selectMethods(
                    beanType,
                    (MethodIntrospector.MetadataLookup<DelayedQueueListener>) method ->
                            AnnotatedElementUtils.findMergedAnnotation(method, DelayedQueueListener.class)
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
     * 校验并登记单个延时队列监听端点（运行期线程由 {@link #start()} 统一拉起）
     */
    protected void registerListener(Object bean, Method method, DelayedQueueListener listener) {
        String queueName = StringUtils.hasText(listener.queue()) ? listener.queue() : listener.value();
        if (embeddedValueResolver != null && StringUtils.hasText(queueName)) {
            queueName = embeddedValueResolver.resolveStringValue(queueName);
        }

        Assert.hasText(queueName, "@DelayedQueueListener 标注的方法必须指定有效的 queue/value 属性");
        int concurrency = listener.concurrency();
        Assert.isTrue(concurrency > 0, "@DelayedQueueListener concurrency 必须大于 0，异常方法: " + method);

        int parameterCount = method.getParameterCount();
        if (parameterCount > 2) {
            throw new IllegalArgumentException(
                    "@DelayedQueueListener 标注的方法最多支持 2 个参数 (payload, queueName)，异常方法: " + method);
        }

        ReflectionUtils.makeAccessible(method);
        Parameter[] parameters = method.getParameters();
        JavaType[] paramTypes = new JavaType[parameterCount];
        for (int i = 0; i < parameterCount; i++) {
            paramTypes[i] = objectMapper.constructType(parameters[i].getParameterizedType());
        }

        ListenerEndpoint endpoint = new ListenerEndpoint(
                bean, method, queueName.trim(), concurrency, parameters, paramTypes);
        endpoints.add(endpoint);

        // 若容器已经处于运行态（如动态补充调用 registerListener），立即拉起该端点
        if (running) {
            lifecycleLock.lock();
            try {
                if (running) {
                    startEndpoint(endpoint);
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
            for (ListenerEndpoint endpoint : endpoints) {
                startEndpoint(endpoint);
            }
        } finally {
            if (lifecycleLock.isHeldByCurrentThread()) {
                lifecycleLock.unlock();
            }
        }
    }

    private void startEndpoint(ListenerEndpoint endpoint) {
        // 预激活 Redisson 内部延迟轮询迁移任务
        redisDelayedQueue.getDelayedQueue(endpoint.queueName());
        RBlockingQueue<Object> blockingQueue = redisDelayedQueue.getBlockingQueue(endpoint.queueName());

        int awaitSeconds = resolveShutdownTimeoutSeconds();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("redis-delay-queue-" + sanitizeThreadSegment(endpoint.queueName()) + "-");
        executor.setCorePoolSize(endpoint.concurrency());
        executor.setMaxPoolSize(endpoint.concurrency());
        executor.setQueueCapacity(0);
        executor.setDaemon(true);
        executor.setTaskDecorator(new ContextCopyingTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(awaitSeconds);
        executor.initialize();
        executors.add(executor);

        for (int i = 0; i < endpoint.concurrency(); i++) {
            executor.submit(() -> consumeLoop(endpoint, blockingQueue));
        }

        log.info("已成功启动 Redis 延时队列消费者 [queue={}, concurrency={}, method={}#{}]",
                endpoint.queueName(), endpoint.concurrency(),
                endpoint.bean().getClass().getSimpleName(), endpoint.method().getName());
    }

    /**
     * 消费者主循环逻辑（含 Redis 断连指数退避与优雅停机退出）
     */
    private void consumeLoop(ListenerEndpoint endpoint, RBlockingQueue<Object> blockingQueue) {
        // 清理线程池启动瞬间从主线程复制的初始上下文，避免长轮询后台线程携带启动期污染
        RedisConsumptionContext.clearAll();
        long errorBackoffMs = INITIAL_POLL_ERROR_BACKOFF_MS;
        String queueName = endpoint.queueName();

        try {
            while (running && !Thread.currentThread().isInterrupted()) {
                try {
                    // 采用 1 秒超时轮询，保障优雅停机时迅速响应
                    Object rawMessage = blockingQueue.poll(1, TimeUnit.SECONDS);
                    errorBackoffMs = INITIAL_POLL_ERROR_BACKOFF_MS;
                    if (rawMessage != null) {
                        handleSingleDelivery(endpoint, rawMessage);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Throwable e) {
                    if (e instanceof VirtualMachineError) {
                        throw (Error) e;
                    }
                    if (!running) {
                        break;
                    }
                    metricsRecorder.recordDelayQueue("error");
                    log.error("Redis 延时队列 [{}] 拉取轮询发生异常（{}ms 后指数退避重试）: {}",
                            queueName, errorBackoffMs, e.getMessage(), e);
                    try {
                        TimeUnit.MILLISECONDS.sleep(errorBackoffMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    errorBackoffMs = Math.min(MAX_POLL_ERROR_BACKOFF_MS, errorBackoffMs * 2L);
                }
            }
        } finally {
            RedisConsumptionContext.clearAll();
        }
        log.debug("Redis 延时队列消费者正常退出 [queue={}, thread={}]", queueName, Thread.currentThread().getName());
    }

    /**
     * 处理单条到期消息：解包信封/死信重放 -> 逻辑取消墓碑拦截 -> 激活上下文 -> 消费与非阻塞/本地退避重试
     */
    private void handleSingleDelivery(ListenerEndpoint endpoint, Object rawMessage) {
        String queueName = endpoint.queueName();
        ParsedDelivery delivery = parseDelivery(rawMessage);

        // 1. 逻辑取消墓碑 O(1) 拦截
        if (StringUtils.hasText(delivery.taskId())
                && redisDelayedQueue.consumeCancelTombstone(queueName, delivery.taskId())) {
            metricsRecorder.recordDelayQueue("cancelled");
            log.info("[DelayedQueueBootstrap] 延时任务已逻辑取消并跳过执行: queue={}, taskId={}",
                    queueName, delivery.taskId());
            return;
        }

        // 2. 按需启用 Fail-Closed 上下文透传或强制独立隔离新 traceId
        if (isPropagateContextEnabled() && !CollectionUtils.isEmpty(delivery.headers())) {
            try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(delivery.headers())) {
                executeWithRetryPolicy(endpoint, delivery);
            } finally {
                RedisConsumptionContext.clearAll();
            }
        } else {
            RedisConsumptionContext.clearAll();
            MDC.put(MDC_TRACE_ID_KEY, IdUtil.fastSimpleUUID());
            try {
                executeWithRetryPolicy(endpoint, delivery);
            } finally {
                RedisConsumptionContext.clearAll();
            }
        }
    }

    /**
     * 执行消费与失败重试策略（默认非阻塞重入队指数退避，可选兼容本地线程休眠模式）
     */
    private void executeWithRetryPolicy(ListenerEndpoint endpoint, ParsedDelivery delivery) {
        String queueName = endpoint.queueName();
        int maxRetries = resolveMaxRetries();
        Duration baseRetryDelay = resolveRetryDelay();
        Duration maxRetryDelay = resolveMaxRetryDelay();
        boolean requeueOnRetry = isRequeueOnRetryEnabled();

        if (requeueOnRetry) {
            try {
                invokeListener(endpoint, delivery.payload());
                metricsRecorder.recordDelayQueue("consume_success");
            } catch (Throwable ex) {
                Throwable cause = unwrapInvocationError(ex);
                if (cause instanceof VirtualMachineError) {
                    throw (Error) cause;
                }
                // 停机或线程被中断：补偿将当前在途消息立即重放回队列，杜绝停机丢任务
                if (!running || Thread.currentThread().isInterrupted()) {
                    reofferOnShutdown(queueName, delivery);
                    return;
                }
                int currentRetry = delivery.retryCount();
                if (currentRetry < maxRetries) {
                    int nextRetry = currentRetry + 1;
                    Duration nextDelay = computeExponentialBackoff(baseRetryDelay, maxRetryDelay, currentRetry);
                    DelayedMessageEnvelope nextEnvelope = DelayedMessageEnvelope.of(
                            delivery.taskId(), delivery.payload(), nextRetry, delivery.replayCount(), delivery.headers());
                    log.warn("Redis 延时队列 [{}] 消费异常，执行非阻塞重入队第 {}/{} 次指数退避重试 (delay={}): {}",
                            queueName, nextRetry, maxRetries, nextDelay, cause.getMessage());
                    try {
                        redisDelayedQueue.offerInternalEnvelope(queueName, nextEnvelope, nextDelay);
                        metricsRecorder.recordDelayQueue("retry");
                    } catch (Exception requeueEx) {
                        log.error("Redis 延时队列 [{}] 非阻塞重入队失败，降级直转死信: error={}",
                                queueName, requeueEx.getMessage(), requeueEx);
                        handleDeadLetter(delivery, queueName, currentRetry, cause);
                    }
                } else {
                    handleDeadLetter(delivery, queueName, currentRetry, cause);
                }
            }
            return;
        }

        // 兼容模式（requeueOnRetry = false）：本地线程指数退避重试 + 停机中断补偿重放
        int attempt = delivery.retryCount();
        while (true) {
            try {
                invokeListener(endpoint, delivery.payload());
                metricsRecorder.recordDelayQueue("consume_success");
                return;
            } catch (Throwable ex) {
                Throwable cause = unwrapInvocationError(ex);
                if (cause instanceof VirtualMachineError) {
                    throw (Error) cause;
                }
                if (!running || Thread.currentThread().isInterrupted()) {
                    reofferOnShutdown(queueName, delivery.withRetryCount(attempt));
                    return;
                }
                if (attempt < maxRetries) {
                    Duration sleepDelay = computeExponentialBackoff(baseRetryDelay, maxRetryDelay, attempt);
                    attempt++;
                    metricsRecorder.recordDelayQueue("retry");
                    log.warn("Redis 延时队列 [{}] 消费异常，本地退避准备执行第 {}/{} 次重试 (delay={}): {}",
                            queueName, attempt, maxRetries, sleepDelay, cause.getMessage());
                    try {
                        TimeUnit.MILLISECONDS.sleep(sleepDelay.toMillis());
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        reofferOnShutdown(queueName, delivery.withRetryCount(attempt));
                        return;
                    }
                } else {
                    handleDeadLetter(delivery, queueName, attempt, cause);
                    return;
                }
            }
        }
    }

    private void reofferOnShutdown(String queueName, ParsedDelivery delivery) {
        try {
            DelayedMessageEnvelope envelope = DelayedMessageEnvelope.of(
                    delivery.taskId(), delivery.payload(), delivery.retryCount(), delivery.replayCount(), delivery.headers());
            redisDelayedQueue.offerInternalEnvelope(queueName, envelope, Duration.ZERO);
            log.warn("Redis 延时队列 [{}] 停机中断在途消费，已将在途消息补偿重入队防丢失: taskId={}, retryCount={}",
                    queueName, delivery.taskId(), delivery.retryCount());
        } catch (Exception ex) {
            log.error("Redis 延时队列 [{}] 停机补偿重入队失败: error={}", queueName, ex.getMessage(), ex);
        }
    }

    /**
     * 重试耗尽处理死信流转与 SPI 回调
     */
    private void handleDeadLetter(ParsedDelivery delivery, String queueName, int retryCount, Throwable cause) {
        DeadLetterMessage<Object> deadLetter = new DeadLetterMessage<>(
                queueName,
                delivery.payload(),
                retryCount,
                cause != null ? cause.getMessage() : "Unknown error",
                cause != null ? cause.getClass().getName() : "UnknownException",
                LocalDateTime.now(),
                delivery.replayCount()
        );

        boolean dlqEnabled = (redisProperties == null || redisProperties.getDelayQueue() == null)
                || redisProperties.getDelayQueue().isDeadLetterEnabled();
        if (dlqEnabled) {
            try {
                redisDelayedQueue.sendToDeadLetterQueue(queueName, deadLetter);
                log.info("Redis 延时队列 [{}] 消费失败且重试耗尽，已转入死信队列 [{}]",
                        queueName, redisDelayedQueue.resolveDeadLetterQueueName(queueName));
            } catch (Exception e) {
                log.error("Redis 延时队列 [{}] 消息转入死信队列异常: {}", queueName, e.getMessage(), e);
            }
        }

        if (failureHandler != null) {
            try {
                failureHandler.onFailed(deadLetter, cause);
            } catch (Exception e) {
                log.error("Redis 延时队列 [{}] 执行 DelayedQueueFailureHandler 异常: {}", queueName, e.getMessage(), e);
            }
        }
    }

    /**
     * 反射调用监听器方法并完成参数智能映射（使用启动期缓存的方法签名与泛型元数据）
     */
    private void invokeListener(ListenerEndpoint endpoint, Object payload) throws Exception {
        Parameter[] parameters = endpoint.parameters();
        int parameterCount = parameters.length;
        if (parameterCount == 0) {
            endpoint.method().invoke(endpoint.bean());
            return;
        }

        Object[] args = new Object[parameterCount];
        if (parameterCount == 1) {
            args[0] = convertArgument(payload, parameters[0], endpoint.paramTypes()[0]);
        } else {
            Parameter p0 = parameters[0];
            Parameter p1 = parameters[1];
            if (p0.getType().equals(String.class) && !p1.getType().equals(String.class)) {
                args[0] = endpoint.queueName();
                args[1] = convertArgument(payload, p1, endpoint.paramTypes()[1]);
            } else {
                args[0] = convertArgument(payload, p0, endpoint.paramTypes()[0]);
                args[1] = endpoint.queueName();
            }
        }

        endpoint.method().invoke(endpoint.bean(), args);
    }

    /**
     * 将解包后的业务载荷自适应转换为监听器期望的入参类型
     */
    private Object convertArgument(Object payload, Parameter parameter, JavaType javaType) {
        if (payload == null) {
            return null;
        }
        Class<?> targetType = parameter.getType();
        if (targetType.isInstance(payload)) {
            return payload;
        }
        if (payload instanceof String jsonStr && targetType != String.class) {
            try {
                return objectMapper.readValue(jsonStr, javaType);
            } catch (Exception ignored) {
                // 降级通过 convertValue 尝试标量转换
            }
        }
        return objectMapper.convertValue(payload, javaType);
    }

    /**
     * 统一解析原始消息（支持内部信封、重放的死信 JSON/实体、以及裸载荷）
     */
    private ParsedDelivery parseDelivery(Object rawMessage) {
        DelayedMessageEnvelope envelope = redisDelayedQueue.tryParseEnvelope(rawMessage);
        if (envelope != null) {
            return new ParsedDelivery(
                    envelope.getPayload(),
                    envelope.getTaskId(),
                    envelope.getRetryCount(),
                    envelope.getReplayCount(),
                    envelope.getHeaders()
            );
        }
        DeadLetterMessage<?> dlm = tryParseDeadLetter(rawMessage);
        if (dlm != null) {
            return new ParsedDelivery(dlm.payload(), null, 0, dlm.replayCount(), null);
        }
        return new ParsedDelivery(rawMessage, null, 0, 0, null);
    }

    private DeadLetterMessage<?> tryParseDeadLetter(Object rawMessage) {
        if (rawMessage instanceof DeadLetterMessage<?> dlm) {
            return dlm;
        }
        if (rawMessage instanceof Map<?, ?> map
                && map.containsKey("originalQueue") && map.containsKey("payload") && map.containsKey("replayCount")) {
            try {
                return objectMapper.convertValue(rawMessage, DeadLetterMessage.class);
            } catch (Exception ignored) {
                return null;
            }
        }
        if (rawMessage instanceof String str
                && str.contains("\"originalQueue\"") && str.contains("\"replayCount\"")) {
            String trimmed = str.trim();
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                try {
                    return objectMapper.readValue(trimmed, DeadLetterMessage.class);
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static Duration computeExponentialBackoff(Duration baseDelay, Duration maxDelay, int exponent) {
        long baseMs = baseDelay != null ? Math.max(0L, baseDelay.toMillis()) : 3000L;
        if (baseMs == 0L) {
            return Duration.ZERO;
        }
        long maxMs = maxDelay != null && !maxDelay.isNegative() ? maxDelay.toMillis() : 300_000L;
        long shift = Math.min(Math.max(0, exponent), 30);
        long multiplier = 1L << shift;
        long computed;
        try {
            computed = Math.multiplyExact(baseMs, multiplier);
        } catch (ArithmeticException overflow) {
            computed = maxMs;
        }
        return Duration.ofMillis(Math.min(computed, Math.max(baseMs, maxMs)));
    }

    private static Throwable unwrapInvocationError(Throwable ex) {
        return (ex instanceof InvocationTargetException ite && ite.getTargetException() != null)
                ? ite.getTargetException() : ex;
    }

    private int resolveMaxRetries() {
        return (redisProperties != null && redisProperties.getDelayQueue() != null)
                ? redisProperties.getDelayQueue().getRetryTimes() : 3;
    }

    private Duration resolveRetryDelay() {
        Duration d = (redisProperties != null && redisProperties.getDelayQueue() != null)
                ? redisProperties.getDelayQueue().getRetryDelay() : null;
        return d != null ? d : Duration.ofSeconds(3);
    }

    private Duration resolveMaxRetryDelay() {
        Duration d = (redisProperties != null && redisProperties.getDelayQueue() != null)
                ? redisProperties.getDelayQueue().getMaxRetryDelay() : null;
        return d != null ? d : Duration.ofMinutes(5);
    }

    private boolean isRequeueOnRetryEnabled() {
        return redisProperties == null
                || redisProperties.getDelayQueue() == null
                || redisProperties.getDelayQueue().isRequeueOnRetry();
    }

    private boolean isPropagateContextEnabled() {
        return redisProperties != null
                && redisProperties.getDelayQueue() != null
                && redisProperties.getDelayQueue().isPropagateContext();
    }

    private int resolveShutdownTimeoutSeconds() {
        Duration d = (redisProperties != null && redisProperties.getDelayQueue() != null)
                ? redisProperties.getDelayQueue().getShutdownTimeout() : null;
        if (d == null || d.isNegative()) {
            return 15;
        }
        return (int) Math.min(Integer.MAX_VALUE, d.toSeconds());
    }

    private static String sanitizeThreadSegment(String text) {
        if (!StringUtils.hasText(text)) {
            return "delay";
        }
        return text.replaceAll("[^a-zA-Z0-9.-]", "_");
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
            shutdownExecutors();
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

    private void shutdownExecutors() {
        for (ThreadPoolTaskExecutor executor : executors) {
            try {
                executor.shutdown();
            } catch (Exception e) {
                log.warn("销毁 Redis 延时队列线程池异常: {}", e.getMessage());
            }
        }
        executors.clear();
    }

    private record ListenerEndpoint(
            Object bean,
            Method method,
            String queueName,
            int concurrency,
            Parameter[] parameters,
            JavaType[] paramTypes
    ) {
    }

    private record ParsedDelivery(
            Object payload,
            String taskId,
            int retryCount,
            int replayCount,
            Map<String, Object> headers
    ) {
        ParsedDelivery withRetryCount(int newRetryCount) {
            return new ParsedDelivery(payload, taskId, newRetryCount, replayCount, headers);
        }
    }
}
