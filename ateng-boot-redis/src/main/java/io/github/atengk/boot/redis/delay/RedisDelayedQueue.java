package io.github.atengk.boot.redis.delay;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.redis.delay.model.DeadLetterMessage;
import io.github.atengk.boot.redis.delay.model.DelayedMessageEnvelope;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.redisson.api.RBlockingQueue;
import org.redisson.api.RBucket;
import org.redisson.api.RDelayedQueue;
import org.redisson.api.RList;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 企业级 Redis 轻量延时任务队列编程式门面
 * <p>
 * 基于 Redisson {@link RDelayedQueue} 与 {@link RBlockingQueue} 封装，全链路强制使用 {@link StringCodec}
 * 承载纯净无 {@code @class} JSON 载荷，杜绝多态反序列化漏洞与跨服务类型污染；
 * 提供按 {@code taskId} O(1) 墓碑逻辑取消、事务提交后投递（{@code offerAfterCommit}）、
 * 有界死信队列、单次 {@code LRANGE} 批量检视及带失败补偿的受控重放能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedisDelayedQueue implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisDelayedQueue.class);

    /**
     * 活跃延时队列句柄软告警阈值（防止动态按业务 ID 拼队列名造成 Redisson 后台轮询与 Pub/Sub 泄漏）
     */
    private static final int ACTIVE_QUEUE_WARN_THRESHOLD = 256;

    /**
     * 逻辑取消墓碑键分隔段
     */
    private static final String CANCEL_KEY_SEGMENT = ":cancel:";

    private final RedissonClient redissonClient;
    private final ObjectMapper objectMapper;
    private final RedisProperties redisProperties;
    private final RedisMetricsRecorder metricsRecorder;
    private final Map<String, RDelayedQueue<Object>> delayedQueueMap = new ConcurrentHashMap<>();

    public RedisDelayedQueue(RedissonClient redissonClient, ObjectMapper objectMapper) {
        this(redissonClient, objectMapper, null, RedisMetricsRecorder.NOOP);
    }

    public RedisDelayedQueue(RedissonClient redissonClient, ObjectMapper objectMapper, RedisProperties redisProperties) {
        this(redissonClient, objectMapper, redisProperties, RedisMetricsRecorder.NOOP);
    }

    public RedisDelayedQueue(RedissonClient redissonClient,
                             ObjectMapper objectMapper,
                             RedisProperties redisProperties,
                             RedisMetricsRecorder metricsRecorder) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.redisProperties = redisProperties;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
    }

    // ==================== 1. 投递与逻辑取消 ====================

    /**
     * 将消息加入延时队列
     *
     * @param queueName 队列名称
     * @param message   消息体
     * @param delay     延时时长
     * @param timeUnit  时间单位
     * @param <T>       消息泛型
     */
    public <T> void offer(String queueName, T message, long delay, TimeUnit timeUnit) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.notNull(message, "message must not be null");
        Assert.isTrue(delay >= 0, "delay must be greater than or equal to 0");
        Assert.notNull(timeUnit, "timeUnit must not be null");

        Object toSend = shouldWrapContextEnvelope(message)
                ? DelayedMessageEnvelope.of(null, message, 0, 0, captureContextHeaders())
                : message;
        doOfferRaw(queueName, toSend, delay, timeUnit);
    }

    /**
     * 将消息加入延时队列（基于 Duration）
     *
     * @param queueName 队列名称
     * @param message   消息体
     * @param delay     延时时长对象
     * @param <T>       消息泛型
     */
    public <T> void offer(String queueName, T message, Duration delay) {
        Assert.notNull(delay, "delay must not be null");
        Assert.isTrue(!delay.isNegative(), "delay must not be negative");
        offer(queueName, message, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * 携带业务唯一 taskId 将消息加入延时队列，后续可通过 {@link #cancelByTaskId(String, String)} O(1) 取消执行
     *
     * @param queueName 队列名称
     * @param taskId    业务任务唯一标识（不可为空白）
     * @param message   业务消息载荷
     * @param delay     延时时长
     * @param <T>       消息泛型
     */
    public <T> void offer(String queueName, String taskId, T message, Duration delay) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.hasText(taskId, "taskId must not be blank");
        Assert.notNull(message, "message must not be null");
        Assert.notNull(delay, "delay must not be null");
        Assert.isTrue(!delay.isNegative(), "delay must not be negative");

        Map<String, Object> headers = isContextPropagationEnabled() ? captureContextHeaders() : null;
        DelayedMessageEnvelope envelope = DelayedMessageEnvelope.of(taskId.trim(), message, 0, 0, headers);
        doOfferRaw(queueName, envelope, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * 批量将消息加入延时队列
     *
     * @param queueName 队列名称
     * @param messages  消息集合
     * @param delay     延时时长
     * @param <T>       消息泛型
     * @return 实际投递的消息条数
     */
    public <T> int offerBatch(String queueName, Collection<T> messages, Duration delay) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.notNull(delay, "delay must not be null");
        Assert.isTrue(!delay.isNegative(), "delay must not be negative");
        if (CollectionUtils.isEmpty(messages)) {
            return 0;
        }
        int count = 0;
        for (T msg : messages) {
            if (msg != null) {
                offer(queueName, msg, delay);
                count++;
            }
        }
        return count;
    }

    /**
     * 在数据库物理事务成功提交后投递延时消息（无活跃事务时平滑降级为立即投递）
     *
     * @param queueName 队列名称
     * @param message   消息体
     * @param delay     延时时长
     * @param <T>       消息泛型
     */
    public <T> void offerAfterCommit(String queueName, T message, Duration delay) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.notNull(message, "message must not be null");
        Assert.notNull(delay, "delay must not be null");
        Assert.isTrue(!delay.isNegative(), "delay must not be negative");
        TransactionUtil.executeAfterCommit(() -> offer(queueName, message, delay));
    }

    /**
     * 在数据库物理事务成功提交后投递可取消的带 {@code taskId} 延时消息（无活跃事务时平滑降级为立即投递）
     *
     * @param queueName 队列名称
     * @param taskId    业务任务唯一标识
     * @param message   消息体
     * @param delay     延时时长
     * @param <T>       消息泛型
     */
    public <T> void offerAfterCommit(String queueName, String taskId, T message, Duration delay) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.hasText(taskId, "taskId must not be blank");
        Assert.notNull(message, "message must not be null");
        Assert.notNull(delay, "delay must not be null");
        Assert.isTrue(!delay.isNegative(), "delay must not be negative");
        TransactionUtil.executeAfterCommit(() -> offer(queueName, taskId, message, delay));
    }

    /**
     * 基于 O(1) 墓碑键逻辑取消指定 {@code taskId} 的延时任务
     * <p>
     * 避免直接扫描 Redisson 底层 List/ZSet 引发 O(N) 阻塞；消费者在任务到期弹出时自动检测并丢弃已取消任务，同时清理墓碑键。
     * </p>
     *
     * @param queueName 队列名称
     * @param taskId    业务任务唯一标识
     * @return true 表示成功写入取消墓碑标记
     */
    public boolean cancelByTaskId(String queueName, String taskId) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.hasText(taskId, "taskId must not be blank");
        String cancelKey = buildCancelKey(queueName, taskId);
        Duration tombstoneTtl = resolveCancelTombstoneTtl();
        try {
            RBucket<String> bucket = redissonClient.getBucket(cancelKey, StringCodec.INSTANCE);
            bucket.set("1", tombstoneTtl);
            metricsRecorder.recordDelayQueue("cancelled");
            log.debug("[RedisDelayedQueue] 已登记延时任务逻辑取消墓碑: queue={}, taskId={}, ttl={}",
                    queueName, taskId, tombstoneTtl);
            return true;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("登记延时任务逻辑取消墓碑失败: queueName=" + queueName + ", taskId=" + taskId, ex);
        }
    }

    /**
     * 查询指定 {@code taskId} 是否已被标记逻辑取消（只读探测，不移除墓碑键）
     *
     * @param queueName 队列名称
     * @param taskId    业务任务唯一标识
     * @return true 表示已被标记取消
     */
    public boolean isTaskCancelled(String queueName, String taskId) {
        Assert.hasText(queueName, "queueName must not be blank");
        if (!StringUtils.hasText(taskId)) {
            return false;
        }
        String cancelKey = buildCancelKey(queueName, taskId);
        try {
            RBucket<String> bucket = redissonClient.getBucket(cancelKey, StringCodec.INSTANCE);
            return bucket != null && bucket.isExists();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("查询延时任务取消标记失败: queueName=" + queueName + ", taskId=" + taskId, ex);
        }
    }

    /**
     * 原子检查并消费清除逻辑取消墓碑（供消费者调度器在任务到期弹出时调用）
     *
     * @param queueName 队列名称
     * @param taskId    业务任务唯一标识
     * @return true 表示该任务已取消并已清理墓碑，应跳过业务执行
     */
    public boolean consumeCancelTombstone(String queueName, String taskId) {
        Assert.hasText(queueName, "queueName must not be blank");
        if (!StringUtils.hasText(taskId)) {
            return false;
        }
        String cancelKey = buildCancelKey(queueName, taskId);
        try {
            RBucket<String> bucket = redissonClient.getBucket(cancelKey, StringCodec.INSTANCE);
            return bucket != null && bucket.delete();
        } catch (Exception ex) {
            log.warn("[RedisDelayedQueue] 检测/清理任务取消墓碑失败（默认不误杀继续投递）: queue={}, taskId={}, error={}",
                    queueName, taskId, ex.getMessage());
            return false;
        }
    }

    /**
     * 内部受控信封投递（用于非阻塞退避重试重入队与停机在途回写，不再二次包裹信封）
     *
     * @param queueName 队列名称
     * @param envelope  内部传输信封
     * @param delay     延时时长
     */
    public void offerInternalEnvelope(String queueName, DelayedMessageEnvelope envelope, Duration delay) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.notNull(envelope, "envelope must not be null");
        Assert.notNull(delay, "delay must not be null");
        Assert.isTrue(!delay.isNegative(), "delay must not be negative");
        doOfferRaw(queueName, envelope, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void doOfferRaw(String queueName, Object payload, long delay, TimeUnit timeUnit) {
        try {
            String wirePayload = encodeWireItem(payload);
            RDelayedQueue<Object> delayedQueue = getDelayedQueue(queueName);
            delayedQueue.offer(wirePayload, delay, timeUnit);
            metricsRecorder.recordDelayQueue("offer");
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("投递 Redis 延时消息底层异常: queueName=" + queueName, ex);
        }
    }

    // ==================== 2. 拉取、查看与队列运维 ====================

    /**
     * 非阻塞尝试从就绪队列拉取一条消息（若无到期消息立即返回 null）
     */
    @SuppressWarnings("unchecked")
    public <T> T poll(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        try {
            RBlockingQueue<Object> blockingQueue = getBlockingQueue(queueName);
            return (T) unwrapForGenericPoll(blockingQueue.poll());
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("拉取 Redis 延时消息底层异常: queueName=" + queueName, ex);
        }
    }

    /**
     * 非阻塞尝试从就绪队列拉取一条消息并自动反序列化为目标类型
     */
    public <T> T poll(String queueName, Class<T> clazz) {
        Object raw = pollRaw(queueName);
        return convertValue(raw, clazz);
    }

    /**
     * 阻塞拉取就绪队列消息（指定最长等待超时时长）
     */
    @SuppressWarnings("unchecked")
    public <T> T poll(String queueName, long timeout, TimeUnit timeUnit) throws InterruptedException {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.isTrue(timeout >= 0, "timeout must be greater than or equal to 0");
        Assert.notNull(timeUnit, "timeUnit must not be null");
        try {
            RBlockingQueue<Object> blockingQueue = getBlockingQueue(queueName);
            return (T) unwrapForGenericPoll(blockingQueue.poll(timeout, timeUnit));
        } catch (InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("阻塞拉取 Redis 延时消息底层异常: queueName=" + queueName, ex);
        }
    }

    /**
     * 阻塞拉取就绪队列消息并自动转换为目标类型（指定最长等待超时时长）
     */
    public <T> T poll(String queueName, long timeout, TimeUnit timeUnit, Class<T> clazz) throws InterruptedException {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.isTrue(timeout >= 0, "timeout must be greater than or equal to 0");
        Assert.notNull(timeUnit, "timeUnit must not be null");
        Object raw;
        try {
            raw = getBlockingQueue(queueName).poll(timeout, timeUnit);
        } catch (InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("阻塞拉取 Redis 延时消息底层异常: queueName=" + queueName, ex);
        }
        return convertValue(raw, clazz);
    }

    /**
     * 无限阻塞拉取就绪队列消息（直至有到期消息可取）
     */
    @SuppressWarnings("unchecked")
    public <T> T take(String queueName) throws InterruptedException {
        Assert.hasText(queueName, "queueName must not be blank");
        try {
            RBlockingQueue<Object> blockingQueue = getBlockingQueue(queueName);
            return (T) unwrapForGenericPoll(blockingQueue.take());
        } catch (InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("阻塞获取 Redis 延时消息底层异常: queueName=" + queueName, ex);
        }
    }

    /**
     * 无限阻塞拉取就绪队列消息并自动转换为目标类型
     */
    public <T> T take(String queueName, Class<T> clazz) throws InterruptedException {
        Assert.hasText(queueName, "queueName must not be blank");
        Object raw;
        try {
            raw = getBlockingQueue(queueName).take();
        } catch (InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("阻塞获取 Redis 延时消息底层异常: queueName=" + queueName, ex);
        }
        return convertValue(raw, clazz);
    }

    /**
     * 查看就绪队列队头元素（不移除）
     */
    @SuppressWarnings("unchecked")
    public <T> T peek(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        try {
            RBlockingQueue<Object> blockingQueue = getBlockingQueue(queueName);
            return (T) unwrapForGenericPoll(blockingQueue.peek());
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("查看 Redis 延时队头消息底层异常: queueName=" + queueName, ex);
        }
    }

    /**
     * 查看就绪队列队头元素并转换为目标类型（不移除）
     */
    public <T> T peek(String queueName, Class<T> clazz) {
        Assert.hasText(queueName, "queueName must not be blank");
        Object raw;
        try {
            raw = getBlockingQueue(queueName).peek();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("查看 Redis 延时队头消息底层异常: queueName=" + queueName, ex);
        }
        return convertValue(raw, clazz);
    }

    /**
     * 从队列中移除指定消息（同时尝试从延迟待触发集合与就绪队列中移除）
     * <p>
     * 注意：底层 Redisson {@code remove} 会扫描等待集合（O(N)）；大队列场景请优先使用
     * {@link #offer(String, String, Object, Duration)} + {@link #cancelByTaskId(String, String)}。
     * </p>
     */
    public boolean remove(String queueName, Object message) {
        Assert.hasText(queueName, "queueName must not be blank");
        if (message == null) {
            return false;
        }
        try {
            String wireItem = encodeWireItem(message);
            RDelayedQueue<Object> delayedQueue = getDelayedQueue(queueName);
            boolean removedFromDelay = delayedQueue.remove(wireItem);
            RBlockingQueue<Object> blockingQueue = getBlockingQueue(queueName);
            boolean removedFromBlock = blockingQueue.remove(wireItem);
            return removedFromDelay || removedFromBlock;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("移除 Redis 延时队列消息底层异常: queueName=" + queueName, ex);
        }
    }

    /**
     * 获取就绪待消费队列元素个数
     */
    public int size(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        try {
            return getBlockingQueue(queueName).size();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("查询 Redis 延时就绪队列长度失败: queueName=" + queueName, ex);
        }
    }

    /**
     * 获取就绪待消费队列元素个数（size 兼容别名）
     */
    public int getSize(String queueName) {
        return size(queueName);
    }

    /**
     * 获取延时中未到期触发的元素个数
     */
    public int delayedSize(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        try {
            return getDelayedQueue(queueName).size();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("查询 Redis 延时等待队列长度失败: queueName=" + queueName, ex);
        }
    }

    /**
     * 获取延时中未到期触发的元素个数（delayedSize 兼容别名）
     */
    public int getDelayedSize(String queueName) {
        return delayedSize(queueName);
    }

    /**
     * 清空指定队列（同时清空就绪队列与延时队列）
     */
    public void clear(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        try {
            getBlockingQueue(queueName).clear();
            getDelayedQueue(queueName).clear();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("清空 Redis 延时队列失败: queueName=" + queueName, ex);
        }
    }

    /**
     * 销毁指定延时队列（注销 Redisson 内部轮询调度任务与 Pub/Sub 通道）
     * <p>
     * 严格通过 {@link #resolveQueueName(String)} 对齐键前缀后再移除受管句柄，彻底修复带全局 {@code key-prefix} 时的句柄与监听永久泄漏。
     * </p>
     */
    public void destroy(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        String resolvedName = resolveQueueName(queueName);
        RDelayedQueue<Object> queue = delayedQueueMap.remove(resolvedName);
        if (queue != null) {
            try {
                queue.destroy();
            } catch (Exception ex) {
                log.warn("[RedisDelayedQueue] 销毁延时队列句柄异常: queueName={}, resolved={}, error={}",
                        queueName, resolvedName, ex.getMessage());
            }
        }
    }

    /**
     * 销毁全部受管的延时队列
     */
    public void destroyAll() {
        delayedQueueMap.forEach((name, queue) -> {
            try {
                queue.destroy();
            } catch (Exception ex) {
                log.warn("[RedisDelayedQueue] 停机销毁受管延时队列句柄异常: resolvedName={}, error={}",
                        name, ex.getMessage());
            }
        });
        delayedQueueMap.clear();
    }

    // ==================== 3. 键名解析与死信治理 ====================

    /**
     * 解析最终队列名称（自动附加全局 keyPrefix 隔离）
     */
    public String resolveQueueName(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        return redisProperties != null ? redisProperties.buildKey(queueName) : queueName;
    }

    /**
     * 解析死信队列名称
     */
    public String resolveDeadLetterQueueName(String queueName) {
        String baseName = resolveQueueName(queueName);
        String suffix = (redisProperties != null && redisProperties.getDelayQueue() != null
                && StringUtils.hasText(redisProperties.getDelayQueue().getDeadLetterSuffix()))
                ? redisProperties.getDelayQueue().getDeadLetterSuffix()
                : ":dlq";
        if (baseName.endsWith(suffix)) {
            return baseName;
        }
        return baseName + suffix;
    }

    /**
     * 将死信消息投递至死信队列（零 {@code @class} 纯净 JSON，超 {@code dlqMaxSize} 自动裁剪旧死信防撑爆内存）
     */
    public <T> void sendToDeadLetterQueue(String queueName, DeadLetterMessage<T> deadLetterMessage) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.notNull(deadLetterMessage, "deadLetterMessage must not be null");
        String dlqName = resolveDeadLetterQueueName(queueName);
        try {
            RBlockingQueue<Object> dlq = getDeadLetterBlockingQueue(dlqName);
            dlq.offer(encodeWireItem(deadLetterMessage));
            trimDeadLetterIfNecessary(dlqName);
            metricsRecorder.recordDelayQueue("dlq");
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("投递死信消息至死信队列失败: dlqName=" + dlqName, ex);
        }
    }

    /**
     * 将死信消息投递至死信队列（sendToDeadLetterQueue 简写别名）
     */
    public <T> void sendToDeadLetter(String queueName, DeadLetterMessage<T> deadLetterMessage) {
        sendToDeadLetterQueue(queueName, deadLetterMessage);
    }

    /**
     * 查看死信队列队首消息但不移出队列
     */
    @SuppressWarnings("unchecked")
    public <T> DeadLetterMessage<T> peekDeadLetter(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        String dlqName = resolveDeadLetterQueueName(queueName);
        try {
            Object raw = getDeadLetterBlockingQueue(dlqName).peek();
            return convertValue(raw, DeadLetterMessage.class);
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("查看死信队首消息失败: dlqName=" + dlqName, ex);
        }
    }

    /**
     * 查看死信队列队首消息并转换载荷为目标类型，不移出队列
     */
    public <T> DeadLetterMessage<T> peekDeadLetter(String queueName, Class<T> payloadClass) {
        return convertDeadLetterPayload(peekDeadLetter(queueName), payloadClass);
    }

    /**
     * 批量非破坏性检视死信队列消息（单次 {@code LRANGE 0 limit-1}，彻底消除 N+1 {@code LINDEX} 往返）
     */
    @SuppressWarnings("unchecked")
    public <T> List<DeadLetterMessage<T>> peekDeadLetters(String queueName, int limit) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.isTrue(limit > 0, "limit must be greater than 0");
        String dlqName = resolveDeadLetterQueueName(queueName);
        try {
            RList<Object> dlqList = redissonClient.getList(dlqName, StringCodec.INSTANCE);
            List<Object> rawItems = (dlqList != null) ? dlqList.range(0, limit - 1) : Collections.emptyList();
            if (CollectionUtils.isEmpty(rawItems)) {
                return Collections.emptyList();
            }
            List<DeadLetterMessage<T>> result = new ArrayList<>(rawItems.size());
            for (Object raw : rawItems) {
                DeadLetterMessage<T> msg = convertValue(raw, DeadLetterMessage.class);
                if (msg != null) {
                    result.add(msg);
                }
            }
            return result;
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("批量检视死信队列消息失败: dlqName=" + dlqName, ex);
        }
    }

    /**
     * 批量非破坏性检视死信队列消息并转换载荷为目标类型（不移出队列）
     */
    public <T> List<DeadLetterMessage<T>> peekDeadLetters(String queueName, int limit, Class<T> payloadClass) {
        List<DeadLetterMessage<T>> rawList = peekDeadLetters(queueName, limit);
        if (payloadClass == null || rawList.isEmpty()) {
            return rawList;
        }
        List<DeadLetterMessage<T>> typedList = new ArrayList<>(rawList.size());
        for (DeadLetterMessage<T> msg : rawList) {
            typedList.add(convertDeadLetterPayload(msg, payloadClass));
        }
        return typedList;
    }

    /**
     * 从死信队列拉取一条死信消息
     */
    @SuppressWarnings("unchecked")
    public <T> DeadLetterMessage<T> pollDeadLetter(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        String dlqName = resolveDeadLetterQueueName(queueName);
        try {
            Object raw = getDeadLetterBlockingQueue(dlqName).poll();
            return convertValue(raw, DeadLetterMessage.class);
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("拉取死信消息失败: dlqName=" + dlqName, ex);
        }
    }

    /**
     * 从死信队列拉取一条死信消息并转换载荷为目标类型
     */
    public <T> DeadLetterMessage<T> pollDeadLetter(String queueName, Class<T> payloadClass) {
        return convertDeadLetterPayload(pollDeadLetter(queueName), payloadClass);
    }

    /**
     * 受控重放单条死信消息回原延时队列
     * <p>
     * 弹出死信消息并校验 {@code replayCount < maxReplayAttempts}；若重放入队过程发生底层异常，
     * 自动执行补偿归队写回死信队列，杜绝先弹后写导致的死信静默丢失。
     * </p>
     */
    public boolean replayDeadLetter(String queueName, Duration delay) {
        Assert.hasText(queueName, "queueName must not be blank");
        Duration effectiveDelay = delay != null ? delay : Duration.ZERO;
        Assert.isTrue(!effectiveDelay.isNegative(), "delay must not be negative");

        DeadLetterMessage<Object> deadLetter = pollDeadLetter(queueName);
        if (deadLetter == null) {
            return false;
        }
        int maxAttempts = (redisProperties != null && redisProperties.getDelayQueue() != null)
                ? redisProperties.getDelayQueue().getMaxReplayAttempts()
                : 3;
        if (deadLetter.replayCount() >= maxAttempts) {
            log.warn("[RedisDelayedQueue] 死信消息重放次数已达上限 [replayCount={}, maxReplayAttempts={}]，拒绝重放并补偿归队: queueName={}",
                    deadLetter.replayCount(), maxAttempts, queueName);
            sendToDeadLetterQueue(queueName, deadLetter);
            return false;
        }

        DeadLetterMessage<Object> replayed = deadLetter.incrementReplay();
        String originalQueue = deadLetter.originalQueue();
        String targetQueue = StringUtils.hasText(originalQueue) ? originalQueue : queueName;
        try {
            doOfferRaw(targetQueue, replayed, effectiveDelay.toMillis(), TimeUnit.MILLISECONDS);
            metricsRecorder.recordDelayQueue("replay");
            log.info("[RedisDelayedQueue] 死信受控重放成功: queueName={}, targetQueue={}, replayCount={}, delay={}",
                    queueName, targetQueue, replayed.replayCount(), effectiveDelay);
            return true;
        } catch (Exception ex) {
            // 补偿写回死信队列，防止弹出后重放失败导致死信彻底丢失（不重复 Log-and-Throw 主异常，仅当补偿自身失败时记错告警）
            try {
                sendToDeadLetterQueue(queueName, deadLetter);
            } catch (Exception compEx) {
                log.error("[RedisDelayedQueue] 死信重放失败后补偿归队亦失败，请立即人工核查: queueName={}, targetQueue={}, error={}",
                        queueName, targetQueue, compEx.getMessage(), compEx);
            }
            throw (ex instanceof BusinessException be) ? be
                    : translateException("重放死信消息失败: queueName=" + queueName + ", targetQueue=" + targetQueue, ex);
        }
    }

    /**
     * 受控重放单条死信消息回原延时队列（立即到期投递）
     */
    public boolean replayDeadLetter(String queueName) {
        return replayDeadLetter(queueName, Duration.ZERO);
    }

    /**
     * 批量受控重放死信消息回原延时队列
     */
    public int replayDeadLetters(String queueName, int maxCount, Duration delay) {
        Assert.hasText(queueName, "queueName must not be blank");
        Assert.isTrue(maxCount > 0, "maxCount must be greater than 0");
        if (delay != null) {
            Assert.isTrue(!delay.isNegative(), "delay must not be negative");
        }
        int initialSize = deadLetterSize(queueName);
        if (initialSize <= 0) {
            return 0;
        }
        int attempts = Math.min(maxCount, initialSize);
        int successCount = 0;
        for (int i = 0; i < attempts; i++) {
            if (replayDeadLetter(queueName, delay)) {
                successCount++;
            } else if (deadLetterSize(queueName) == 0) {
                break;
            }
        }
        return successCount;
    }

    /**
     * 批量受控重放死信消息回原延时队列（立即到期投递）
     */
    public int replayDeadLetters(String queueName, int maxCount) {
        return replayDeadLetters(queueName, maxCount, Duration.ZERO);
    }

    /**
     * 获取死信队列积压消息数量
     */
    public int deadLetterSize(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        String dlqName = resolveDeadLetterQueueName(queueName);
        try {
            return getDeadLetterBlockingQueue(dlqName).size();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("查询死信队列积压数失败: dlqName=" + dlqName, ex);
        }
    }

    /**
     * 获取死信队列积压消息数量（deadLetterSize 兼容别名）
     */
    public int getDeadLetterSize(String queueName) {
        return deadLetterSize(queueName);
    }

    /**
     * 清空死信队列
     */
    public void clearDeadLetterQueue(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        String dlqName = resolveDeadLetterQueueName(queueName);
        try {
            getDeadLetterBlockingQueue(dlqName).clear();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("清空死信队列失败: dlqName=" + dlqName, ex);
        }
    }

    /**
     * 清空死信队列（clearDeadLetterQueue 简写别名）
     */
    public void clearDeadLetter(String queueName) {
        clearDeadLetterQueue(queueName);
    }

    // ==================== 4. 底层队列句柄与编解码辅助 ====================

    /**
     * 获取底层 RDelayedQueue 实例（底层就绪队列统一使用 {@link StringCodec} 防 {@code @class} 污染）
     */
    @SuppressWarnings("unchecked")
    public <T> RDelayedQueue<T> getDelayedQueue(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        String resolvedName = resolveQueueName(queueName);
        RDelayedQueue<Object> queue = delayedQueueMap.computeIfAbsent(resolvedName, name -> {
            if (delayedQueueMap.size() >= ACTIVE_QUEUE_WARN_THRESHOLD) {
                log.warn("[RedisDelayedQueue] 当前受管活跃延时队列数已达 {}，请检查是否错误将动态业务 ID 拼入队列名称导致资源泄漏: newQueue={}",
                        delayedQueueMap.size(), name);
            }
            RBlockingQueue<Object> blockingQueue = redissonClient.getBlockingQueue(name, StringCodec.INSTANCE);
            return redissonClient.getDelayedQueue(blockingQueue);
        });
        return (RDelayedQueue<T>) queue;
    }

    /**
     * 获取底层就绪阻塞队列 RBlockingQueue 实例（统一采用 {@link StringCodec}）
     */
    @SuppressWarnings("unchecked")
    public <T> RBlockingQueue<T> getBlockingQueue(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        return (RBlockingQueue<T>) redissonClient.getBlockingQueue(resolveQueueName(queueName), StringCodec.INSTANCE);
    }

    /**
     * 安全类型映射转换（透明兼容纯净 JSON 字符串、内部传输信封、死信重放与历史 Map 载荷）
     */
    @SuppressWarnings("unchecked")
    public <T> T convertValue(Object raw, Class<T> clazz) {
        if (raw == null) {
            return null;
        }
        // 当目标类型不是内部信封时，若原始载荷为内部信封则自动解包提取真实业务载荷
        Object candidate = raw;
        if (clazz != DelayedMessageEnvelope.class) {
            DelayedMessageEnvelope envelope = tryParseEnvelope(raw);
            if (envelope != null) {
                candidate = envelope.getPayload();
                if (candidate == null) {
                    return null;
                }
            }
        }
        if (clazz == null || clazz.isInstance(candidate)) {
            return (T) candidate;
        }
        if (candidate instanceof String jsonStr) {
            if (String.class.equals(clazz)) {
                return (T) jsonStr;
            }
            try {
                return objectMapper.readValue(jsonStr, clazz);
            } catch (JsonProcessingException ex) {
                // 降级尝试 convertValue（兼容标量/日期等字符串转换）
                return objectMapper.convertValue(jsonStr, clazz);
            }
        }
        return objectMapper.convertValue(candidate, clazz);
    }

    /**
     * 尝试探测并解构内部延时信封（不误判普通业务 JSON 字符串）
     */
    public DelayedMessageEnvelope tryParseEnvelope(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof DelayedMessageEnvelope env) {
            return env;
        }
        if (raw instanceof Map<?, ?> map && DelayedMessageEnvelope.isEnvelopeMap(map)) {
            try {
                return objectMapper.convertValue(map, DelayedMessageEnvelope.class);
            } catch (Exception ignored) {
                return null;
            }
        }
        if (raw instanceof String str && str.contains(DelayedMessageEnvelope.ENVELOPE_MARKER_FIELD)) {
            String trimmed = str.trim();
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                try {
                    DelayedMessageEnvelope parsed = objectMapper.readValue(trimmed, DelayedMessageEnvelope.class);
                    if (parsed != null && parsed.isEnvelope()) {
                        return parsed;
                    }
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private Object pollRaw(String queueName) {
        Assert.hasText(queueName, "queueName must not be blank");
        try {
            return getBlockingQueue(queueName).poll();
        } catch (Exception ex) {
            metricsRecorder.recordDelayQueue("error");
            throw translateException("拉取 Redis 延时消息底层异常: queueName=" + queueName, ex);
        }
    }

    private Object unwrapForGenericPoll(Object raw) {
        DelayedMessageEnvelope envelope = tryParseEnvelope(raw);
        return envelope != null ? envelope.getPayload() : raw;
    }

    private String encodeWireItem(Object item) {
        if (item instanceof String s) {
            return s;
        }
        try {
            return objectMapper.writeValueAsString(item);
        } catch (JsonProcessingException ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "延时队列消息 JSON 序列化失败: type=" + item.getClass().getName(), ex);
        }
    }

    private RBlockingQueue<Object> getDeadLetterBlockingQueue(String dlqName) {
        return redissonClient.getBlockingQueue(dlqName, StringCodec.INSTANCE);
    }

    private void trimDeadLetterIfNecessary(String dlqName) {
        int maxSize = (redisProperties != null && redisProperties.getDelayQueue() != null)
                ? redisProperties.getDelayQueue().getDlqMaxSize()
                : 10_000;
        if (maxSize <= 0) {
            return;
        }
        try {
            RList<Object> dlqList = redissonClient.getList(dlqName, StringCodec.INSTANCE);
            if (dlqList == null) {
                return;
            }
            int currentSize = dlqList.size();
            if (currentSize > maxSize) {
                dlqList.trim(currentSize - maxSize, -1);
                log.warn("[RedisDelayedQueue] 死信队列 [{}] 超过容量上限 {}（当前 {}），已自动裁剪最旧死信防止内存膨胀",
                        dlqName, maxSize, currentSize);
            }
        } catch (Exception ex) {
            log.debug("[RedisDelayedQueue] 死信队列容量裁剪跳过: dlqName={}, reason={}", dlqName, ex.getMessage());
        }
    }

    private <T> DeadLetterMessage<T> convertDeadLetterPayload(DeadLetterMessage<?> rawMessage, Class<T> payloadClass) {
        if (rawMessage == null) {
            return null;
        }
        T typedPayload = convertValue(rawMessage.payload(), payloadClass);
        return new DeadLetterMessage<>(
                rawMessage.originalQueue(),
                typedPayload,
                rawMessage.retryTimes(),
                rawMessage.errorMessage(),
                rawMessage.exceptionClass(),
                rawMessage.failedTime(),
                rawMessage.replayCount()
        );
    }

    private boolean shouldWrapContextEnvelope(Object message) {
        return isContextPropagationEnabled()
                && !(message instanceof DelayedMessageEnvelope)
                && !(message instanceof DeadLetterMessage<?>);
    }

    private boolean isContextPropagationEnabled() {
        return redisProperties != null
                && redisProperties.getDelayQueue() != null
                && redisProperties.getDelayQueue().isPropagateContext();
    }

    private Map<String, Object> captureContextHeaders() {
        Map<String, Object> headers = new HashMap<>(8);
        MessageContextPropagator.inject(headers);
        return headers;
    }

    private String buildCancelKey(String queueName, String taskId) {
        return resolveQueueName(queueName) + CANCEL_KEY_SEGMENT + taskId.trim();
    }

    private Duration resolveCancelTombstoneTtl() {
        Duration configured = (redisProperties != null && redisProperties.getDelayQueue() != null)
                ? redisProperties.getDelayQueue().getCancelTombstoneTtl()
                : null;
        return (configured != null && !configured.isZero() && !configured.isNegative())
                ? configured
                : Duration.ofDays(7);
    }

    private BusinessException translateException(String message, Exception cause) {
        if (cause instanceof BusinessException be) {
            return be;
        }
        return new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR, message, cause);
    }

    @Override
    public void destroy() {
        destroyAll();
    }
}
