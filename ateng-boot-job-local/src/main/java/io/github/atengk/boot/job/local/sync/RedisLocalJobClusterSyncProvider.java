package io.github.atengk.boot.job.local.sync;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import io.github.atengk.boot.job.local.event.JobClusterSyncEvent;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.Assert;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 基于 Spring 原生 {@link StringRedisTemplate} Pub/Sub 的轻量集群动态同步提供者
 * <p>
 * 坚持零 Redisson 依赖哲学，通过 {@code convertAndSend} 与 {@code RedisMessageListenerContainer} 广播同步事件；
 * 内置 {@code sourceNodeId} 自过滤防回环与异常隔离防线。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class RedisLocalJobClusterSyncProvider
        implements LocalJobClusterSyncProvider, MessageListener, ApplicationEventPublisherAware {

    private static final Logger log = LoggerFactory.getLogger(RedisLocalJobClusterSyncProvider.class);
    public static final int DEFAULT_MAX_MESSAGE_BYTES = 64 * 1024;

    private final StringRedisTemplate redisTemplate;
    private final String topic;
    private final String nodeId;
    private final int maxMessageBytes;
    private final List<Consumer<LocalJobSyncMessage>> listeners = new CopyOnWriteArrayList<>();
    private volatile ApplicationEventPublisher eventPublisher;

    public RedisLocalJobClusterSyncProvider(StringRedisTemplate redisTemplate,
                                            JobLocalProperties.ClusterSyncProperties properties) {
        this(redisTemplate, properties, null);
    }

    public RedisLocalJobClusterSyncProvider(StringRedisTemplate redisTemplate,
                                            JobLocalProperties.ClusterSyncProperties properties,
                                            ApplicationEventPublisher eventPublisher) {
        this(redisTemplate, properties, eventPublisher, null, null);
    }

    public RedisLocalJobClusterSyncProvider(StringRedisTemplate redisTemplate,
                                            JobLocalProperties.ClusterSyncProperties properties,
                                            ApplicationEventPublisher eventPublisher,
                                            String resolvedTopic,
                                            String resolvedNodeId) {
        Assert.notNull(redisTemplate, "StringRedisTemplate must not be null");
        this.redisTemplate = redisTemplate;
        this.topic = (resolvedTopic != null && !resolvedTopic.isBlank())
                ? resolvedTopic.trim()
                : ClusterSyncNodeIdSupport.resolveTopic(properties != null ? properties.getTopic() : null);
        this.nodeId = (resolvedNodeId != null && !resolvedNodeId.isBlank())
                ? resolvedNodeId.trim()
                : ClusterSyncNodeIdSupport.resolveNodeId(properties != null ? properties.getNodeId() : null);
        long configuredBytes = (properties != null && properties.getMaxMessageBytes() != null)
                ? properties.getMaxMessageBytes().toBytes()
                : DEFAULT_MAX_MESSAGE_BYTES;
        this.maxMessageBytes = (configuredBytes >= 256 && configuredBytes <= Integer.MAX_VALUE)
                ? (int) configuredBytes
                : DEFAULT_MAX_MESSAGE_BYTES;
        this.eventPublisher = eventPublisher;
        log.info("Initialized RedisLocalJobClusterSyncProvider (nodeId={}, topic={}, maxMessageBytes={})",
                this.nodeId, this.topic, this.maxMessageBytes);
    }

    @Override
    public void publish(LocalJobSyncMessage message) {
        Assert.notNull(message, "LocalJobSyncMessage must not be null");
        Assert.hasText(message.getJobName(), "jobName must not be empty");
        Assert.notNull(message.getEventType(), "eventType must not be null");

        if (message.getSourceNodeId() == null || message.getSourceNodeId().isBlank()) {
            message.setSourceNodeId(nodeId);
        }
        if (message.getEventTimestamp() <= 0) {
            message.setEventTimestamp(System.currentTimeMillis());
        }

        try {
            String payload = JsonUtil.toJsonString(message);
            redisTemplate.convertAndSend(topic, payload);
            log.debug("Published cluster sync event [{}] for job [{}] to topic [{}] (nodeId={})",
                    message.getEventType(), message.getJobName(), topic, nodeId);
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "发布定时任务集群同步事件失败 [" + message.getEventType() + ":" + message.getJobName() + "]: " + ex.getMessage(),
                    ex);
        }
    }

    @Override
    public void subscribe(Consumer<LocalJobSyncMessage> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null) {
            return;
        }
        try {
            byte[] body = message.getBody();
            if (body == null || body.length == 0) {
                return;
            }
            if (body.length > maxMessageBytes) {
                log.warn("Rejected oversized cluster sync message on topic [{}]: {} bytes exceeds limit {}",
                        topic, body.length, maxMessageBytes);
                publishSyncEvent("RECEIVE", null, "FAILED", null, null,
                        "Sync payload exceeds max size limit (" + maxMessageBytes + " bytes)");
                return;
            }
            String json = new String(body, StandardCharsets.UTF_8);
            LocalJobSyncMessage syncMessage = JsonUtil.parseObject(json, LocalJobSyncMessage.class);
            if (syncMessage == null || syncMessage.getEventType() == null
                    || syncMessage.getJobName() == null || syncMessage.getJobName().isBlank()) {
                log.warn("Ignored malformed cluster sync payload on topic [{}]: {}", topic, json);
                publishSyncEvent("RECEIVE", syncMessage != null ? syncMessage.getEventType() : null, "FAILED",
                        syncMessage != null ? syncMessage.getJobName() : null,
                        syncMessage != null ? syncMessage.getSourceNodeId() : null,
                        "Malformed sync payload");
                return;
            }

            if (nodeId.equals(syncMessage.getSourceNodeId())) {
                publishSyncEvent("RECEIVE", syncMessage.getEventType(), "IGNORED",
                        syncMessage.getJobName(), syncMessage.getSourceNodeId(),
                        "Filtered self-originated message");
                return;
            }

            for (Consumer<LocalJobSyncMessage> listener : listeners) {
                try {
                    listener.accept(syncMessage);
                } catch (Throwable callbackEx) {
                    if (callbackEx instanceof VirtualMachineError || callbackEx instanceof LinkageError) {
                        throw (Error) callbackEx;
                    }
                    log.error("Cluster sync listener threw exception for [{}] job [{}]: {}",
                            syncMessage.getEventType(), syncMessage.getJobName(), callbackEx.getMessage(), callbackEx);
                    publishSyncEvent("RECEIVE", syncMessage.getEventType(), "FAILED",
                            syncMessage.getJobName(), syncMessage.getSourceNodeId(),
                            callbackEx.getMessage());
                }
            }
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.error("Failed to decode cluster sync message on topic [{}]: {}", topic, ex.getMessage(), ex);
            publishSyncEvent("RECEIVE", null, "FAILED", null, null, ex.getMessage());
        }
    }

    @Override
    public String getNodeId() {
        return nodeId;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public String getProviderName() {
        return "REDIS";
    }

    @Override
    public String getTopic() {
        return topic;
    }

    @Override
    public boolean checkHealth() {
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) connection -> connection.ping());
            return pong != null && !pong.isBlank();
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.debug("Redis cluster sync health probe failed: {}", ex.getMessage());
            return false;
        }
    }

    public int getMaxMessageBytes() {
        return maxMessageBytes;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.eventPublisher = applicationEventPublisher;
    }

    private void publishSyncEvent(String direction, LocalJobSyncEventType eventType, String outcome,
                                  String jobName, String sourceNodeId, String detail) {
        ApplicationEventPublisher publisher = this.eventPublisher;
        if (publisher == null) {
            return;
        }
        try {
            publisher.publishEvent(new JobClusterSyncEvent(
                    this, direction, eventType, outcome, jobName, sourceNodeId, detail));
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.warn("Failed to publish JobClusterSyncEvent: {}", ex.getMessage());
        }
    }
}
