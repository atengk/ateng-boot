package io.github.atengk.boot.redis.stream.bootstrap;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import io.github.atengk.boot.redis.stream.RedisStreamTemplate;
import io.github.atengk.boot.redis.stream.StreamAcknowledgment;
import io.github.atengk.boot.redis.stream.annotation.RedisStreamListener;
import io.github.atengk.boot.redis.stream.model.StreamDeadLetterMessage;
import io.github.atengk.boot.redis.stream.spi.LoggingStreamFailureHandler;
import io.github.atengk.boot.redis.stream.spi.StreamFailureHandler;
import io.github.atengk.boot.redis.util.RedisConsumptionContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.context.EmbeddedValueResolverAware;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.Record;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Redis 5.0+ Stream 容器生命周期调度器
 * <p>
 * 严格遵循 Spring {@link SmartInitializingSingleton} + {@link SmartLifecycle} 两阶段分离契约：
 * 单例初始化阶段仅扫描、校验并缓存 {@link RedisStreamListener} 监听端点；{@link #start()} 阶段统一建组并拉起受管守护线程池
 * （支持 {@link #stop()} 后重启，并在优雅停机时按 {@code cleanupConsumerOnShutdown} 自动清理无待决消息的临时消费者元数据）。
 * 消费入站强制接入 Core {@link MessageContextPropagator} 实现 Fail-Closed 多租户安全边界与 CRLF/超长清洗；
 * 支持 {@link StreamAcknowledgment} 手动确认、PEL {@code maxDeliveryCount} 毒丸熔断、可配置指数退避重试与死信流转。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Slf4j
public class StreamBootstrap implements SmartLifecycle, SmartInitializingSingleton, DisposableBean,
        EmbeddedValueResolverAware, ApplicationContextAware {

    public static final String MDC_TRACE_ID_KEY = "traceId";

    private static final long INITIAL_POLL_ERROR_BACKOFF_MS = 500L;
    private static final long MAX_POLL_ERROR_BACKOFF_MS = 30_000L;
    private static final long MAX_RETRY_BACKOFF_MS = 30_000L;

    private static final Set<String> PROPAGATOR_SYSTEM_HEADERS = Set.of(
            MessageHeaderConstants.TRACE_ID,
            MessageHeaderConstants.TENANT_ID,
            MessageHeaderConstants.USER_ID,
            MessageHeaderConstants.IGNORE_TENANT,
            MessageHeaderConstants.SEND_TIMESTAMP,
            MessageHeaderConstants.BIZ_KEY,
            MessageHeaderConstants.ACCEPT_LANGUAGE
    );

    private final RedisStreamTemplate redisStreamTemplate;
    private final ObjectMapper objectMapper;
    private final RedisProperties redisProperties;
    private final StreamFailureHandler failureHandler;
    private final RedisMetricsRecorder metricsRecorder;
    private final String instanceId;

    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private final List<StreamListenerEndpoint> endpoints = new CopyOnWriteArrayList<>();
    private final List<ThreadPoolTaskExecutor> executors = new CopyOnWriteArrayList<>();
    private final List<RegisteredConsumer> activeConsumers = new CopyOnWriteArrayList<>();

    private ApplicationContext applicationContext;
    private StringValueResolver embeddedValueResolver;
    private volatile boolean running = false;

    public StreamBootstrap(RedisStreamTemplate redisStreamTemplate, ObjectMapper objectMapper) {
        this(redisStreamTemplate, objectMapper, null, null, RedisMetricsRecorder.NOOP);
    }

    public StreamBootstrap(RedisStreamTemplate redisStreamTemplate,
                           ObjectMapper objectMapper,
                           RedisProperties redisProperties) {
        this(redisStreamTemplate, objectMapper, redisProperties, null, RedisMetricsRecorder.NOOP);
    }

    public StreamBootstrap(RedisStreamTemplate redisStreamTemplate,
                           ObjectMapper objectMapper,
                           RedisProperties redisProperties,
                           StreamFailureHandler failureHandler) {
        this(redisStreamTemplate, objectMapper, redisProperties, failureHandler, RedisMetricsRecorder.NOOP);
    }

    public StreamBootstrap(RedisStreamTemplate redisStreamTemplate,
                           ObjectMapper objectMapper,
                           RedisProperties redisProperties,
                           StreamFailureHandler failureHandler,
                           RedisMetricsRecorder metricsRecorder) {
        this.redisStreamTemplate = Objects.requireNonNull(redisStreamTemplate, "redisStreamTemplate must not be null");
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.redisProperties = redisProperties;
        this.failureHandler = failureHandler != null ? failureHandler : new LoggingStreamFailureHandler();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        this.instanceId = resolveInstanceId(redisProperties);
    }

    private static String resolveInstanceId(RedisProperties props) {
        String configured = (props != null && props.getStream() != null)
                ? props.getStream().getInstanceId()
                : null;
        if (StringUtils.hasText(configured)) {
            return configured.trim();
        }
        String hostname = System.getenv("HOSTNAME");
        if (StringUtils.hasText(hostname)) {
            String cleanHost = hostname.trim().replaceAll("[^a-zA-Z0-9._-]", "_");
            return cleanHost + "-" + IdUtil.fastSimpleUUID().substring(0, 8);
        }
        return IdUtil.fastSimpleUUID();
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
        if (redisProperties != null && redisProperties.getStream() != null && !redisProperties.getStream().isEnabled()) {
            log.info("[RedisStream] StreamBootstrap 已通过配置显式禁用，跳过监听器注册");
            return;
        }

        ConfigurableListableBeanFactory beanFactory = (applicationContext.getAutowireCapableBeanFactory() instanceof ConfigurableListableBeanFactory clbf)
                ? clbf : null;
        String[] beanNames = (beanFactory != null)
                ? beanFactory.getBeanDefinitionNames()
                : applicationContext.getBeanNamesForType(Object.class, false, false);

        for (String beanName : beanNames) {
            if (ScopedProxyUtils.isScopedTarget(beanName)) {
                continue;
            }
            Class<?> targetClass = null;
            try {
                if (beanFactory != null) {
                    targetClass = AutoProxyUtils.determineTargetClass(beanFactory, beanName);
                }
            } catch (Throwable ignored) {
            }
            if (targetClass == null) {
                targetClass = applicationContext.getType(beanName);
            }
            if (targetClass == null && applicationContext.containsBean(beanName)) {
                targetClass = AopUtils.getTargetClass(applicationContext.getBean(beanName));
            }
            if (targetClass == null) {
                continue;
            }

            Map<Method, RedisStreamListener> annotatedMethods = MethodIntrospector.selectMethods(
                    targetClass,
                    (MethodIntrospector.MetadataLookup<RedisStreamListener>) method ->
                            AnnotatedElementUtils.findMergedAnnotation(method, RedisStreamListener.class)
            );

            if (CollectionUtils.isEmpty(annotatedMethods)) {
                continue;
            }

            Object bean = applicationContext.getBean(beanName);
            for (Map.Entry<Method, RedisStreamListener> entry : annotatedMethods.entrySet()) {
                Method method = entry.getKey();
                RedisStreamListener listener = entry.getValue();
                Method invocableMethod = AopUtils.selectInvocableMethod(method, bean.getClass());
                registerStreamListener(bean, invocableMethod, listener);
            }
        }
    }

    /**
     * 校验并登记单个 {@link RedisStreamListener} 监听端点（建组与拉起线程由 {@link #start()} 统一调度）
     */
    private void registerStreamListener(Object bean, Method method, RedisStreamListener listener) {
        String stream = resolveString(listener.stream());
        String group = resolveString(listener.group());

        Assert.hasText(stream, "@RedisStreamListener stream must not be blank");
        Assert.hasText(group, "@RedisStreamListener group must not be blank");
        Assert.isTrue(listener.concurrency() > 0, "@RedisStreamListener concurrency must be > 0: " + method);

        Parameter[] parameters = method.getParameters();
        if (parameters.length > 3) {
            throw new IllegalArgumentException(
                    "@RedisStreamListener 标注的方法最多支持 3 个参数 (payload/Record, RecordId/String/Map/StreamAcknowledgment, StreamAcknowledgment)，异常方法: " + method);
        }

        ReflectionUtils.makeAccessible(method);
        JavaType param0JavaType = parameters.length > 0
                ? objectMapper.getTypeFactory().constructType(parameters[0].getParameterizedType())
                : null;

        StreamListenerEndpoint endpoint = new StreamListenerEndpoint(
                bean, method, parameters, param0JavaType,
                stream.trim(), group.trim(),
                listener.concurrency(), listener.autoAck(),
                listener.batchSize(), listener.retryTimes()
        );
        endpoints.add(endpoint);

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
            for (StreamListenerEndpoint endpoint : endpoints) {
                startEndpoint(endpoint);
            }
        } finally {
            if (lifecycleLock.isHeldByCurrentThread()) {
                lifecycleLock.unlock();
            }
        }
    }

    private void startEndpoint(StreamListenerEndpoint endpoint) {
        // 1. 幂等自愈创建 Stream 与消费组 (MKSTREAM + startOffset)
        redisStreamTemplate.createGroup(endpoint.stream(), endpoint.group(), resolveStartOffset(), true);

        // 2. 创建受管守护线程池，挂载上下文装饰器
        int awaitSeconds = resolveShutdownTimeoutSeconds();
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(endpoint.concurrency());
        executor.setMaxPoolSize(endpoint.concurrency());
        executor.setQueueCapacity(0);
        executor.setDaemon(true);
        executor.setThreadNamePrefix("redis-stream-" + sanitize(endpoint.stream()) + "-" + sanitize(endpoint.group()) + "-");
        executor.setTaskDecorator(new ContextCopyingTaskDecorator());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(awaitSeconds);
        executor.initialize();
        executors.add(executor);

        // 3. 按照 concurrency 并发度拉起工作消费线程
        for (int i = 1; i <= endpoint.concurrency(); i++) {
            final int workerIndex = i;
            String consumerName = instanceId + ":" + workerIndex;
            activeConsumers.add(new RegisteredConsumer(endpoint.stream(), endpoint.group(), consumerName));
            executor.execute(() -> runConsumerLoop(endpoint, consumerName));
        }

        log.info("[RedisStream] 成功装配并启动 Stream 消费组监听器 [stream={}, group={}, concurrency={}, autoAck={}, method={}#{}]",
                endpoint.stream(), endpoint.group(), endpoint.concurrency(), endpoint.autoAck(),
                endpoint.bean().getClass().getSimpleName(), endpoint.method().getName());
    }

    /**
     * 单个工作线程的循环消费主流程（含 PEL 毒丸熔断巡检与 Redis 断连指数退避）
     */
    private void runConsumerLoop(StreamListenerEndpoint endpoint, String consumerName) {
        String stream = endpoint.stream();
        String group = endpoint.group();
        Consumer consumer = Consumer.from(group, consumerName);

        Duration pollTimeout = resolvePollTimeout();
        int effectiveBatchSize = endpoint.batchSize() > 0 ? endpoint.batchSize() : resolveBatchSize();
        int effectiveMaxRetries = endpoint.retryTimes() >= 0 ? endpoint.retryTimes() : resolveRetryTimes();
        String fullStreamKey = redisStreamTemplate.formatStreamKey(stream);

        Duration claimIdleTime = resolveClaimIdleTime();
        long claimIntervalMs = resolveClaimCheckIntervalMs();
        int claimBatchSize = resolveClaimBatchSize();
        int maxDeliveryCount = resolveMaxDeliveryCount();

        long lastClaimNanos = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(claimIntervalMs + 1000L);
        long errorBackoffMs = INITIAL_POLL_ERROR_BACKOFF_MS;

        // 清理启动主线程可能通过 TaskDecorator 复制到长轮询线程的初始上下文
        RedisConsumptionContext.clearAll();
        try {
            while (running && !Thread.currentThread().isInterrupted()) {
                try {
                    // 1. 周期性巡检 PEL 孤儿待决消息并识别毒丸熔断
                    long nowNanos = System.nanoTime();
                    if (claimIdleTime != null && !claimIdleTime.isNegative() && !claimIdleTime.isZero()
                            && TimeUnit.NANOSECONDS.toMillis(nowNanos - lastClaimNanos) >= claimIntervalMs) {
                        lastClaimNanos = nowNanos;
                        recoverPendingOrphans(endpoint, consumerName, claimIdleTime, claimBatchSize, maxDeliveryCount, effectiveMaxRetries);
                    }

                    // 2. 阻塞拉取新消息 (XREADGROUP)
                    StreamReadOptions readOptions = StreamReadOptions.empty()
                            .count(effectiveBatchSize)
                            .block(pollTimeout);
                    StreamOffset<String> streamOffset = StreamOffset.create(fullStreamKey, ReadOffset.lastConsumed());
                    List<MapRecord<String, Object, Object>> records = redisStreamTemplate.read(consumer, readOptions, streamOffset);
                    errorBackoffMs = INITIAL_POLL_ERROR_BACKOFF_MS;

                    if (!CollectionUtils.isEmpty(records)) {
                        for (MapRecord<String, Object, Object> record : records) {
                            if (!running || Thread.currentThread().isInterrupted()) {
                                break;
                            }
                            processRecord(endpoint, consumerName, record, effectiveMaxRetries);
                        }
                    }
                } catch (Throwable ex) {
                    if (ex instanceof VirtualMachineError) {
                        throw (Error) ex;
                    }
                    if (!running) {
                        break;
                    }
                    metricsRecorder.recordStream("error");
                    // 穿透完整原因链检测 NOGROUP，触发消费组幂等自愈重建；自愈成功表明连接健康，复位退避并短暂让步后恢复拉取
                    if (RedisStreamTemplate.containsErrorKeyword(ex, "NOGROUP")) {
                        boolean healed = false;
                        try {
                            redisStreamTemplate.createGroup(stream, group, resolveStartOffset(), true);
                            healed = true;
                            log.info("[RedisStream] 检测到 NOGROUP，已触发消费组幂等自愈重建: stream={}, group={}", stream, group);
                        } catch (Exception healEx) {
                            log.debug("[RedisStream] 消费组自愈建组失败: {}", healEx.getMessage());
                        }
                        if (healed) {
                            errorBackoffMs = INITIAL_POLL_ERROR_BACKOFF_MS;
                            try {
                                TimeUnit.MILLISECONDS.sleep(100L);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                            continue;
                        }
                    }

                    log.warn("[RedisStream] 消费拉取轮询异常（{}ms 后指数退避重试）: stream={}, group={}, consumer={}, error={}",
                            errorBackoffMs, stream, group, consumerName, ex.getMessage());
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
    }

    private void recoverPendingOrphans(StreamListenerEndpoint endpoint,
                                       String consumerName,
                                       Duration claimIdleTime,
                                       int claimBatchSize,
                                       int maxDeliveryCount,
                                       int effectiveMaxRetries) {
        String stream = endpoint.stream();
        String group = endpoint.group();
        try {
            RedisStreamTemplate.PendingClaimResult claimResult = redisStreamTemplate.inspectAndClaimPendingMessages(
                    stream, group, consumerName, claimIdleTime, claimBatchSize, maxDeliveryCount);
            if (claimResult == null) {
                return;
            }
            // A. 超限毒丸消息：直接熔断转入死信并确认原 PEL，严禁无限认领连环炸机
            if (!CollectionUtils.isEmpty(claimResult.poisonRecords())) {
                for (MapRecord<String, Object, Object> poison : claimResult.poisonRecords()) {
                    long deliveries = claimResult.deliveryCounts().getOrDefault(poison.getId().getValue(), (long) maxDeliveryCount);
                    IllegalStateException poisonCause = new IllegalStateException(
                            "PEL 消息投递认领次数达到毒丸熔断上限: deliveryCount=" + deliveries + ", maxDeliveryCount=" + maxDeliveryCount);
                    metricsRecorder.recordStream("poison_dlq");
                    log.error("[RedisStream] 触发 PEL 毒丸熔断直转死信: stream={}, group={}, id={}, deliveryCount={}",
                            stream, group, poison.getId(), deliveries);
                    routeToDeadLetterOrNotify(stream, group, consumerName, poison, (int) Math.min(Integer.MAX_VALUE, deliveries), poisonCause);
                }
            }
            // B. 正常可恢复孤儿消息：正常消费执行
            if (!CollectionUtils.isEmpty(claimResult.recoverableRecords())) {
                log.info("[RedisStream] 成功自动认领 PEL 孤儿消息: stream={}, group={}, consumer={}, count={}",
                        stream, group, consumerName, claimResult.recoverableRecords().size());
                for (MapRecord<String, Object, Object> claimedRecord : claimResult.recoverableRecords()) {
                    if (!running || Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    processRecord(endpoint, consumerName, claimedRecord, effectiveMaxRetries);
                }
            }
        } catch (Exception ex) {
            log.debug("[RedisStream] 自动认领 PEL 孤儿消息跳过: stream={}, group={}, msg={}", stream, group, ex.getMessage());
        }
    }

    /**
     * 单条记录安全处理：经 Core MessageContextPropagator Fail-Closed 激活上下文 -> 指数退避重试 -> ACK / 死信转移
     */
    private void processRecord(StreamListenerEndpoint endpoint,
                               String consumerName,
                               MapRecord<String, Object, Object> record,
                               int maxRetries) {
        String stream = endpoint.stream();
        String group = endpoint.group();
        boolean autoAck = endpoint.autoAck();

        Map<String, Object> inboundHeaders = extractInboundContextHeaders(record);
        StreamAcknowledgment acknowledgment = new StreamAcknowledgment(redisStreamTemplate, stream, group, record.getId());

        int attempt = 0;
        boolean success = false;
        Throwable lastError = null;
        long baseRetryMs = resolveRetryDelayMs();

        try (MessageContextPropagator.ContextScope ignored = MessageContextPropagator.activate(inboundHeaders)) {
            while (attempt <= maxRetries && running && !Thread.currentThread().isInterrupted()) {
                try {
                    invokeListenerMethod(endpoint, record, acknowledgment);
                    success = true;
                    break;
                } catch (Throwable t) {
                    Throwable cause = (t instanceof InvocationTargetException ite && ite.getTargetException() != null)
                            ? ite.getTargetException() : t;
                    if (cause instanceof VirtualMachineError) {
                        throw (Error) cause;
                    }
                    attempt++;
                    lastError = cause;
                    if (attempt <= maxRetries && running) {
                        metricsRecorder.recordStream("retry");
                        long backoffMs = computeRetryBackoffMs(baseRetryMs, attempt - 1);
                        log.warn("[RedisStream] 消费消息异常 (重试 {}/{}, {}ms 后退避): stream={}, group={}, id={}, error={}",
                                attempt, maxRetries, backoffMs, stream, group, record.getId(), lastError.getMessage());
                        if (backoffMs > 0L) {
                            try {
                                TimeUnit.MILLISECONDS.sleep(backoffMs);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    } else {
                        log.warn("[RedisStream] 消费消息异常且已达最大重试上限 ({}): stream={}, group={}, id={}, error={}",
                                maxRetries, stream, group, record.getId(), lastError.getMessage());
                    }
                }
            }

            if (success) {
                metricsRecorder.recordStream("consume_success");
                if (autoAck && !acknowledgment.isAcknowledged()) {
                    acknowledgment.acknowledge();
                }
            } else if (attempt > maxRetries) {
                // 真实重试次数为 attempt - 1（首次执行 + maxRetries 次重试后耗尽）
                int actualRetries = Math.max(0, attempt - 1);
                routeToDeadLetterOrNotify(stream, group, consumerName, record, actualRetries, lastError);
            }
        } finally {
            RedisConsumptionContext.clearAll();
        }
    }

    private void routeToDeadLetterOrNotify(String stream,
                                           String group,
                                           String consumerName,
                                           MapRecord<String, Object, Object> record,
                                           int retryCount,
                                           Throwable lastError) {
        boolean deadLetterEnabled = isDeadLetterEnabled();
        int replayCount = RedisStreamTemplate.extractReplayCount(record.getValue());

        if (deadLetterEnabled) {
            try {
                RecordId dlqRecordId = redisStreamTemplate.transferToDeadLetter(
                        stream, group, consumerName, record, retryCount, lastError);
                log.error("[RedisStream] 消息重试耗尽已转入死信: stream={}, group={}, id={}, dlqId={}",
                        stream, group, record.getId(), dlqRecordId);
                notifyFailureHandler(stream, group, consumerName, record, retryCount, replayCount, lastError);
            } catch (Exception ex) {
                log.error("[RedisStream] 转移死信队列异常，保留原消息在 PEL 中不执行 ACK: stream={}, id={}",
                        stream, record.getId(), ex);
            }
        } else {
            notifyFailureHandler(stream, group, consumerName, record, retryCount, replayCount, lastError);
            try {
                redisStreamTemplate.acknowledge(stream, group, record.getId());
            } catch (Exception ex) {
                log.warn("[RedisStream] deadLetterEnabled=false 时确认失败消息异常: stream={}, id={}",
                        stream, record.getId(), ex);
            }
        }
    }

    private void notifyFailureHandler(String stream,
                                      String group,
                                      String consumerName,
                                      MapRecord<String, Object, Object> record,
                                      int retryCount,
                                      int replayCount,
                                      Throwable lastError) {
        if (failureHandler == null) {
            return;
        }
        try {
            StreamDeadLetterMessage dlm = StreamDeadLetterMessage.builder()
                    .stream(stream)
                    .group(group)
                    .consumer(consumerName)
                    .recordId(record.getId().getValue())
                    .payload(record.getValue())
                    .retryCount(retryCount)
                    .replayCount(replayCount)
                    .failedTime(LocalDateTime.now())
                    .exceptionClass(lastError != null ? lastError.getClass().getName() : "Unknown")
                    .exceptionMessage(lastError != null ? lastError.getMessage() : "Unknown")
                    .build();
            failureHandler.onFailed(dlm, lastError);
        } catch (Exception ex) {
            log.error("[RedisStream] 执行 StreamFailureHandler 回调异常: stream={}, id={}, error={}",
                    stream, record.getId(), ex.getMessage(), ex);
        }
    }

    /**
     * 汇聚入站消息的规范四维上下文头（兼顾 Core 标准头与历史 {@code __ateng_*} / {@code traceId} 字段），
     * 交由 {@link MessageContextPropagator#activate(Map)} 统一执行 Fail-Closed 安全裁决与 CRLF/长度清洗
     */
    private Map<String, Object> extractInboundContextHeaders(MapRecord<String, Object, Object> record) {
        Map<String, Object> headers = new LinkedHashMap<>(8);
        Map<Object, Object> raw = record != null ? record.getValue() : null;
        if (raw == null || raw.isEmpty()) {
            return headers;
        }
        copyHeader(raw, headers, MessageHeaderConstants.TRACE_ID, "traceId");
        copyHeader(raw, headers, MessageHeaderConstants.TENANT_ID, RedisStreamTemplate.META_TENANT_ID);
        copyHeader(raw, headers, MessageHeaderConstants.USER_ID, RedisStreamTemplate.META_USER_CTX);
        copyHeader(raw, headers, MessageHeaderConstants.IGNORE_TENANT, RedisStreamTemplate.META_IGNORE_TENANT);
        copyHeader(raw, headers, MessageHeaderConstants.ACCEPT_LANGUAGE, null);
        return headers;
    }

    private void copyHeader(Map<Object, Object> raw, Map<String, Object> target, String standardKey, String legacyKey) {
        Object val = raw.get(standardKey);
        if (val == null && legacyKey != null) {
            val = raw.get(legacyKey);
        }
        if (val != null) {
            target.put(standardKey, val);
        }
    }

    /**
     * 反射调用监听器方法并适配入参（支持 payload/Record、RecordId/String/Map 与 {@link StreamAcknowledgment} 任意位置注入）
     */
    private void invokeListenerMethod(StreamListenerEndpoint endpoint,
                                      MapRecord<String, Object, Object> record,
                                      StreamAcknowledgment acknowledgment) throws Exception {
        Parameter[] parameters = endpoint.parameters();
        if (parameters == null || parameters.length == 0) {
            endpoint.method().invoke(endpoint.bean());
            return;
        }

        // 过滤内部元数据键（__ateng_* 与 X-* 透传系统头），保留业务键与 traceId
        Map<Object, Object> rawMap = record.getValue();
        Map<Object, Object> cleanMap = new HashMap<>();
        if (rawMap != null) {
            rawMap.forEach((k, v) -> {
                if (k != null) {
                    String keyStr = String.valueOf(k);
                    if (!keyStr.startsWith("__ateng_") && !PROPAGATOR_SYSTEM_HEADERS.contains(keyStr)) {
                        cleanMap.put(k, v);
                    }
                }
            });
        }

        Object[] args = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Class<?> paramType = parameters[i].getType();
            if (StreamAcknowledgment.class.isAssignableFrom(paramType)) {
                args[i] = acknowledgment;
            } else if (i == 0) {
                args[i] = resolvePrimaryArgument(paramType, endpoint.param0JavaType(), record, cleanMap);
            } else if (RecordId.class.isAssignableFrom(paramType)) {
                args[i] = record.getId();
            } else if (String.class.equals(paramType)) {
                args[i] = record.getId().getValue();
            } else if (Record.class.isAssignableFrom(paramType)) {
                args[i] = MapRecord.create(record.getStream(), cleanMap).withId(record.getId());
            } else {
                args[i] = cleanMap;
            }
        }

        endpoint.method().invoke(endpoint.bean(), args);
    }

    private Object resolvePrimaryArgument(Class<?> param0Type,
                                          JavaType param0JavaType,
                                          MapRecord<String, Object, Object> record,
                                          Map<Object, Object> cleanMap) throws Exception {
        if (Record.class.isAssignableFrom(param0Type)) {
            return MapRecord.create(record.getStream(), cleanMap).withId(record.getId());
        }
        Object rawPayload = cleanMap.containsKey("payload") ? cleanMap.get("payload") : cleanMap;
        if (rawPayload == null) {
            return null;
        }
        if (String.class.equals(param0Type)) {
            return (rawPayload instanceof String s) ? s : objectMapper.writeValueAsString(rawPayload);
        }
        try {
            return objectMapper.convertValue(rawPayload, param0JavaType);
        } catch (Exception ex) {
            if (param0Type.isInstance(rawPayload)) {
                return rawPayload;
            }
            String json = (rawPayload instanceof String s) ? s : objectMapper.writeValueAsString(rawPayload);
            return objectMapper.readValue(json, param0JavaType);
        }
    }

    private static long computeRetryBackoffMs(long baseMs, int exponent) {
        if (baseMs <= 0L) {
            return 0L;
        }
        long shift = Math.min(Math.max(0, exponent), 20);
        long computed = baseMs * (1L << shift);
        return Math.min(Math.max(baseMs, MAX_RETRY_BACKOFF_MS), computed);
    }

    private ReadOffset resolveStartOffset() {
        String offset = (redisProperties != null && redisProperties.getStream() != null
                && StringUtils.hasText(redisProperties.getStream().getStartOffset()))
                ? redisProperties.getStream().getStartOffset().trim()
                : "0";
        if ("$".equals(offset)) {
            return ReadOffset.latest();
        }
        return ReadOffset.from(offset);
    }

    private Duration resolvePollTimeout() {
        Duration d = (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getPollTimeout() : null;
        return (d != null && !d.isZero() && !d.isNegative()) ? d : Duration.ofSeconds(2);
    }

    private int resolveBatchSize() {
        return (redisProperties != null && redisProperties.getStream() != null)
                ? Math.max(1, redisProperties.getStream().getBatchSize()) : 10;
    }

    private int resolveRetryTimes() {
        return (redisProperties != null && redisProperties.getStream() != null)
                ? Math.max(0, redisProperties.getStream().getRetryTimes()) : 3;
    }

    private long resolveRetryDelayMs() {
        Duration d = (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getRetryDelay() : null;
        return (d != null && !d.isNegative()) ? d.toMillis() : 500L;
    }

    private boolean isDeadLetterEnabled() {
        return redisProperties == null
                || redisProperties.getStream() == null
                || redisProperties.getStream().isDeadLetterEnabled();
    }

    private Duration resolveClaimIdleTime() {
        return (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getClaimIdleTime() : Duration.ofMinutes(1);
    }

    private long resolveClaimCheckIntervalMs() {
        Duration d = (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getClaimCheckInterval() : null;
        return (d != null && !d.isZero() && !d.isNegative()) ? d.toMillis() : 10_000L;
    }

    private int resolveClaimBatchSize() {
        return (redisProperties != null && redisProperties.getStream() != null)
                ? Math.max(1, redisProperties.getStream().getClaimBatchSize()) : 20;
    }

    private int resolveMaxDeliveryCount() {
        return (redisProperties != null && redisProperties.getStream() != null)
                ? Math.max(1, redisProperties.getStream().getMaxDeliveryCount()) : 5;
    }

    private boolean isCleanupConsumerOnShutdownEnabled() {
        return redisProperties == null
                || redisProperties.getStream() == null
                || redisProperties.getStream().isCleanupConsumerOnShutdown();
    }

    private int resolveShutdownTimeoutSeconds() {
        Duration d = (redisProperties != null && redisProperties.getStream() != null)
                ? redisProperties.getStream().getShutdownTimeout() : null;
        if (d == null || d.isNegative()) {
            return 15;
        }
        return (int) Math.min(Integer.MAX_VALUE, d.toSeconds());
    }

    private String resolveString(String value) {
        if (embeddedValueResolver != null && StringUtils.hasText(value)) {
            return embeddedValueResolver.resolveStringValue(value);
        }
        return value;
    }

    private String sanitize(String text) {
        if (!StringUtils.hasText(text)) {
            return "stream";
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
            shutdownExecutorsAndCleanupConsumers();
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
    public int getPhase() {
        return Integer.MAX_VALUE - 1000;
    }

    @Override
    public void destroy() {
        stop();
    }

    private void shutdownExecutorsAndCleanupConsumers() {
        for (ThreadPoolTaskExecutor executor : executors) {
            try {
                executor.shutdown();
            } catch (Exception ex) {
                log.warn("[RedisStream] 关闭 Stream 线程池异常: {}", ex.getMessage());
            }
        }
        executors.clear();

        if (!activeConsumers.isEmpty() && isCleanupConsumerOnShutdownEnabled()) {
            for (RegisteredConsumer rc : activeConsumers) {
                cleanupIdleConsumerIfSafe(rc);
            }
        }
        activeConsumers.clear();
        log.info("[RedisStream] StreamBootstrap 已安全停止所有监听工作线程");
    }

    private void cleanupIdleConsumerIfSafe(RegisteredConsumer rc) {
        try {
            PendingMessagesSummary summary = redisStreamTemplate.pendingSummary(rc.stream(), rc.group());
            long pendingForConsumer = 0L;
            if (summary != null && summary.getPendingMessagesPerConsumer() != null) {
                pendingForConsumer = summary.getPendingMessagesPerConsumer().getOrDefault(rc.consumerName(), 0L);
            }
            if (pendingForConsumer == 0L) {
                redisStreamTemplate.deleteConsumer(rc.stream(), rc.group(), rc.consumerName());
                log.debug("[RedisStream] 优雅停机清理空载临时消费者完成: stream={}, group={}, consumer={}",
                        rc.stream(), rc.group(), rc.consumerName());
            } else {
                log.debug("[RedisStream] 消费者仍存在 {} 条待决消息，保留元数据等待其他节点认领: consumer={}",
                        pendingForConsumer, rc.consumerName());
            }
        } catch (Exception ex) {
            log.debug("[RedisStream] 停机清理临时消费者跳过: stream={}, group={}, consumer={}, reason={}",
                    rc.stream(), rc.group(), rc.consumerName(), ex.getMessage());
        }
    }

    public List<ThreadPoolTaskExecutor> getExecutors() {
        return executors;
    }

    public String getInstanceId() {
        return instanceId;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private record StreamListenerEndpoint(
            Object bean,
            Method method,
            Parameter[] parameters,
            JavaType param0JavaType,
            String stream,
            String group,
            int concurrency,
            boolean autoAck,
            int batchSize,
            int retryTimes
    ) {
    }

    private record RegisteredConsumer(String stream, String group, String consumerName) {
    }
}
