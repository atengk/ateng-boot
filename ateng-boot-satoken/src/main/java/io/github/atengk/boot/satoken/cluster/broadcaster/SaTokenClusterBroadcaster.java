package io.github.atengk.boot.satoken.cluster.broadcaster;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType;
import io.github.atengk.boot.satoken.cluster.model.SaTokenClusterMessage;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Locale;
import java.util.Map;

/**
 * Sa-Token 分布式集群广播器门面
 * 基于 Redis Pub/Sub 实现全网轻量状态同步；内嵌本机节点唯一标识 (instanceId) 防自重入风暴；
 * 支持可选叠加 {@code ateng.boot.redis.key-prefix} 频道隔离前缀，并自适应无 Redis 环境静默降级为单机无害模式
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Slf4j
public class SaTokenClusterBroadcaster {

    /**
     * 当前节点实例不可变唯一标识
     */
    @Getter
    private final String instanceId;

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final SaTokenProperties properties;
    private final Environment environment;
    private final SaTokenMetricsRecorder metricsRecorder;

    public SaTokenClusterBroadcaster(ObjectProvider<StringRedisTemplate> redisTemplateProvider, SaTokenProperties properties) {
        this(IdUtil.fastSimpleUUID(), redisTemplateProvider, properties, null, SaTokenMetricsRecorder.NOOP);
    }

    /**
     * 测试用构造函数，允许注入指定的 instanceId
     */
    public SaTokenClusterBroadcaster(String instanceId, ObjectProvider<StringRedisTemplate> redisTemplateProvider, SaTokenProperties properties) {
        this(instanceId, redisTemplateProvider, properties, null, SaTokenMetricsRecorder.NOOP);
    }

    /**
     * 生产全参构造函数（支持多环境 Redis 键前缀隔离与低基数指标采集）
     */
    public SaTokenClusterBroadcaster(String instanceId,
                                     ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                     SaTokenProperties properties,
                                     Environment environment,
                                     SaTokenMetricsRecorder metricsRecorder) {
        this.instanceId = instanceId != null && !instanceId.isBlank() ? instanceId : IdUtil.fastSimpleUUID();
        this.redisTemplateProvider = redisTemplateProvider;
        this.properties = properties;
        this.environment = environment;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.NOOP;
        log.info("Sa-Token 集群同步广播器初始化完成: instanceId={}", this.instanceId);
    }

    /**
     * 解析最终生效的 Redis Pub/Sub 频道名称（当 {@code cluster-sync.apply-key-prefix=true} 时自动叠加 {@code ateng.boot.redis.key-prefix}）
     *
     * @param properties  Sa-Token 配置属性
     * @param environment Spring 环境配置（可选）
     * @return 最终频道名称
     */
    public static String resolveEffectiveChannel(SaTokenProperties properties, Environment environment) {
        String baseChannel = (properties != null && properties.getClusterSync() != null
                && properties.getClusterSync().getChannel() != null
                && !properties.getClusterSync().getChannel().isBlank())
                ? properties.getClusterSync().getChannel().trim()
                : "ateng:satoken:cluster-sync";
        if (properties == null || properties.getClusterSync() == null || !properties.getClusterSync().isApplyKeyPrefix()) {
            return baseChannel;
        }
        if (environment == null) {
            return baseChannel;
        }
        String keyPrefix = environment.getProperty("ateng.boot.redis.key-prefix");
        if (keyPrefix == null || keyPrefix.isBlank()) {
            return baseChannel;
        }
        String normalizedPrefix = keyPrefix.trim();
        if (!normalizedPrefix.endsWith(":")) {
            normalizedPrefix = normalizedPrefix + ":";
        }
        return baseChannel.startsWith(normalizedPrefix) ? baseChannel : normalizedPrefix + baseChannel;
    }

    /**
     * 获取当前广播器实际发布使用的频道名
     *
     * @return 生效频道名
     */
    public String getEffectiveChannel() {
        return resolveEffectiveChannel(properties, environment);
    }

    /**
     * 广播集群同步事件（极简模式）
     *
     * @param eventType 事件类型
     * @param targetKey 目标业务键
     */
    public void broadcast(SaTokenClusterEventType eventType, String targetKey) {
        broadcast(eventType, null, targetKey, null);
    }

    /**
     * 广播指定账号体系的集群同步事件
     *
     * @param eventType 事件类型
     * @param loginType 账号体系类型标识
     * @param targetKey 目标业务键
     */
    public void broadcast(SaTokenClusterEventType eventType, String loginType, String targetKey) {
        broadcast(eventType, loginType, targetKey, null);
    }

    /**
     * 广播集群同步事件（带扩展参数）
     *
     * @param eventType 事件类型
     * @param targetKey 目标业务键
     * @param extra     扩展参数字典
     */
    public void broadcast(SaTokenClusterEventType eventType, String targetKey, Map<String, Object> extra) {
        broadcast(eventType, null, targetKey, extra);
    }

    /**
     * 广播指定账号体系的集群同步事件（带扩展参数）
     *
     * @param eventType 事件类型
     * @param loginType 账号体系类型标识
     * @param targetKey 目标业务键
     * @param extra     扩展参数字典
     */
    public void broadcast(SaTokenClusterEventType eventType, String loginType, String targetKey, Map<String, Object> extra) {
        broadcast(eventType, loginType, null, targetKey, extra);
    }

    /**
     * 广播带账号体系与租户维度的集群同步事件
     *
     * @param eventType 事件类型
     * @param loginType 账号体系类型标识
     * @param tenantId  租户唯一标识（可选）
     * @param targetKey 目标业务键
     * @param extra     扩展参数字典
     */
    public void broadcast(SaTokenClusterEventType eventType, String loginType, String tenantId, String targetKey, Map<String, Object> extra) {
        if (eventType == null) {
            return;
        }
        if (properties == null || properties.getClusterSync() == null || !properties.getClusterSync().isEnabled()) {
            return;
        }
        StringRedisTemplate redisTemplate = redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;
        if (redisTemplate == null) {
            // 无 Redis 环境下自动静默降级为单机模式
            log.trace("未检测到有效 Redis 基础设施，集群广播自动静默降级: eventType={}, loginType={}, tenantId={}, targetKey={}",
                    eventType, loginType, tenantId, targetKey);
            return;
        }

        try {
            SaTokenClusterMessage message = SaTokenClusterMessage.of(this.instanceId, eventType, loginType, targetKey);
            if (tenantId != null && !tenantId.isBlank()) {
                message.setTenantId(tenantId.trim());
            }
            if (extra != null && !extra.isEmpty()) {
                message.getExtra().putAll(extra);
            }
            String channel = getEffectiveChannel();
            String payload = JsonUtil.toJsonString(message);
            redisTemplate.convertAndSend(channel, payload);
            metricsRecorder.recordClusterSync("publish", eventType.name().toLowerCase(Locale.ROOT));
            log.debug("成功发送 Sa-Token 集群同步广播: channel={}, eventType={}, loginType={}, tenantId={}, targetKey={}",
                    channel, eventType, loginType, tenantId, targetKey);
        } catch (Throwable ex) {
            metricsRecorder.recordClusterSync("error", eventType.name().toLowerCase(Locale.ROOT));
            // 异常隔离防卫，严禁广播异常阻断核心业务主链路
            log.warn("Sa-Token 集群广播消息发送异常（降级忽略）: eventType={}, loginType={}, tenantId={}, targetKey={}, error={}",
                    eventType, loginType, tenantId, targetKey, ex.toString());
        }
    }
}
