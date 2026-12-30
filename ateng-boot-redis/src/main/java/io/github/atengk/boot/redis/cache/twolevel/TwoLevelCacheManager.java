package io.github.atengk.boot.redis.cache.twolevel;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.cache.spi.TwoLevelCache;
import io.github.atengk.boot.redis.cache.twolevel.l1.L1MemoryCache;
import io.github.atengk.boot.redis.cache.twolevel.l1.L1MemoryCacheFactory;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import io.github.atengk.boot.redis.serializer.SafeCacheEnvelopeSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.cache.Cache;
import org.springframework.cache.support.AbstractCacheManager;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 生产级内存+Redis 两级缓存管理器 ({@code TwoLevelCacheManager})
 * <p>
 * 桥接 Spring Cache 抽象体系，支持直接在业务 Service 声明 {@code @Cacheable} / {@code @CacheEvict}，
 * 全面加固：
 * <ul>
 *     <li>统一注入 {@link SafeCacheEnvelopeSerializer} 彻底消除 {@code @Cacheable} POJO 与泛型集合跨节点 {@code ClassCastException}；</li>
 *     <li>受 {@code maxCaches} 上限护栏约束防动态 {@code cacheName} OOM，并提供 {@link #removeCache(String)} 动态注销回收；</li>
 *     <li>跨节点失效广播消息反序列化优先与 {@code redisTemplate.getValueSerializer()} 对齐，杜绝自定义序列化器错配导致多节点失联；</li>
 *     <li>复用无锁 {@link IdUtil#fastSimpleUUID()} 生成节点实例 ID，容器销毁期同步清理本地与父类缓存引用。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class TwoLevelCacheManager extends AbstractCacheManager implements InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(TwoLevelCacheManager.class);

    private final RedisTemplate<String, Object> redisTemplate;
    private final RedisProperties redisProperties;
    private final RedisMessageListenerContainer listenerContainer;
    private final ObjectMapper objectMapper;
    private final SafeCacheEnvelopeSerializer envelopeSerializer;
    private final RedisMetricsRecorder metricsRecorder;
    private final String instanceId;
    private final String topic;
    private final ConcurrentMap<String, TwoLevelCache> twoLevelCacheMap = new ConcurrentHashMap<>();

    private MessageListener messageListener;

    public TwoLevelCacheManager(RedisTemplate<String, Object> redisTemplate,
                                RedisProperties redisProperties,
                                RedisMessageListenerContainer listenerContainer) {
        this(redisTemplate, redisProperties, listenerContainer,
                new SafeCacheEnvelopeSerializer(), RedisMetricsRecorder.NOOP);
    }

    public TwoLevelCacheManager(RedisTemplate<String, Object> redisTemplate,
                                RedisProperties redisProperties,
                                RedisMessageListenerContainer listenerContainer,
                                SafeCacheEnvelopeSerializer envelopeSerializer,
                                RedisMetricsRecorder metricsRecorder) {
        Assert.notNull(redisTemplate, "redisTemplate 不能为空");
        this.redisTemplate = redisTemplate;
        this.redisProperties = redisProperties != null ? redisProperties : new RedisProperties();
        this.listenerContainer = listenerContainer;
        this.objectMapper = RedisSerializerFactory.sharedSafeObjectMapper();
        this.envelopeSerializer = envelopeSerializer != null ? envelopeSerializer : new SafeCacheEnvelopeSerializer();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        this.instanceId = IdUtil.fastSimpleUUID();

        RedisProperties.TwoLevelCacheProperties twoLevelProps = this.redisProperties.getTwoLevel();
        this.topic = (twoLevelProps != null && StringUtils.hasText(twoLevelProps.getTopic()))
                ? twoLevelProps.getTopic()
                : "ateng:cache:evict:topic";
    }

    @Override
    public void afterPropertiesSet() {
        super.afterPropertiesSet();
        initPubSubListener();
    }

    @Override
    protected Collection<? extends Cache> loadCaches() {
        return Collections.unmodifiableCollection(twoLevelCacheMap.values());
    }

    @Override
    protected Cache getMissingCache(String name) {
        Assert.hasText(name, "cacheName 不能为空");
        return twoLevelCacheMap.computeIfAbsent(name, cacheName -> {
            int maxCaches = resolveMaxCaches();
            if (twoLevelCacheMap.size() >= maxCaches) {
                throw new IllegalStateException(
                        "TwoLevelCacheManager 动态缓存空间数量已达上限 (" + maxCaches + ")，拒绝继续创建: " + cacheName);
            }
            return createTwoLevelCache(cacheName);
        });
    }

    /**
     * 获取强类型两级缓存门面
     *
     * @param name 缓存空间名称
     * @return TwoLevelCache 实例
     */
    public TwoLevelCache getTwoLevelCache(String name) {
        return (TwoLevelCache) getCache(name);
    }

    /**
     * 运维动态注销并回收指定缓存空间的本地 L1 内存与管理器元数据
     *
     * @param name 缓存空间名称
     * @return true 表示空间存在且已成功清理注销
     */
    public boolean removeCache(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        TwoLevelCache removed = twoLevelCacheMap.remove(name);
        if (removed != null) {
            removed.clearLocal();
            // 同步刷新 AbstractCacheManager 内部静态视图
            initializeCaches();
            log.info("已动态注销并回收两级缓存空间 [name={}]", name);
            return true;
        }
        return false;
    }

    private TwoLevelCache createTwoLevelCache(String name) {
        RedisProperties.TwoLevelCacheProperties twoLevelProps = redisProperties.getTwoLevel();
        RedisProperties.TwoLevelCacheProperties.L1Properties l1Props =
                twoLevelProps != null ? twoLevelProps.getL1() : new RedisProperties.TwoLevelCacheProperties.L1Properties();
        RedisProperties.TwoLevelCacheProperties.L2Properties l2Props =
                twoLevelProps != null ? twoLevelProps.getL2() : new RedisProperties.TwoLevelCacheProperties.L2Properties();

        long l1MaxSize = l1Props.getMaxSizes().getOrDefault(name, l1Props.getDefaultMaxSize());
        Duration l1Ttl = l1Props.getTtls().getOrDefault(name, l1Props.getDefaultTtl());
        L1MemoryCache l1Cache = L1MemoryCacheFactory.create(l1MaxSize, l1Ttl);

        Duration l2Ttl = l2Props.getTtls().getOrDefault(name, l2Props.getDefaultTtl());
        if (l2Ttl == null && redisProperties.getCache() != null) {
            l2Ttl = redisProperties.getCache().getDefaultTtl();
        }

        boolean cacheNullValues = l2Props.isCacheNullValues();
        Duration nullTtl = l2Props.getNullTtl();
        if (nullTtl == null && redisProperties.getCache() != null) {
            nullTtl = redisProperties.getCache().getNullTtl();
        }
        String keySeparator = (twoLevelProps != null && StringUtils.hasText(twoLevelProps.getKeySeparator()))
                ? twoLevelProps.getKeySeparator()
                : "::";

        log.info("初始化两级缓存空间 [name={}, separator={}, l1MaxSize={}, l1Ttl={}, l2Ttl={}, instanceId={}]",
                name, keySeparator, l1MaxSize, l1Ttl, l2Ttl, instanceId);

        return new DefaultTwoLevelCache(
                name,
                l1Cache,
                redisTemplate,
                objectMapper,
                envelopeSerializer,
                metricsRecorder,
                instanceId,
                topic,
                redisProperties,
                l2Ttl,
                cacheNullValues,
                nullTtl,
                keySeparator
        );
    }

    private void initPubSubListener() {
        if (listenerContainer == null) {
            log.info("未提供 RedisMessageListenerContainer，两级缓存跨节点失效广播监听处于离线模式");
            return;
        }

        String actualTopic = redisProperties.buildKey(this.topic);
        this.messageListener = (message, pattern) -> {
            try {
                byte[] body = message.getBody();
                if (body == null || body.length == 0) {
                    return;
                }
                CacheEvictMessage evictMessage = deserializeEvictMessage(body);
                handleEvictMessage(evictMessage);
            } catch (Exception ex) {
                log.warn("解析两级缓存广播失效消息异常", ex);
            }
        };

        listenerContainer.addMessageListener(this.messageListener, new ChannelTopic(actualTopic));
        log.info("两级缓存成功订阅跨节点失效广播主题 [topic={}, instanceId={}]", actualTopic, instanceId);
    }

    private CacheEvictMessage deserializeEvictMessage(byte[] body) throws Exception {
        // 优先使用与 convertAndSend 一致的 redisTemplate.getValueSerializer() 解码，防止自定义序列化器格式错配
        RedisSerializer<?> valueSerializer = redisTemplate.getValueSerializer();
        if (valueSerializer != null) {
            try {
                Object raw = valueSerializer.deserialize(body);
                if (raw instanceof CacheEvictMessage msg) {
                    return msg;
                }
                if (raw != null) {
                    return objectMapper.convertValue(raw, CacheEvictMessage.class);
                }
            } catch (Exception ignored) {
                // 回退标准明文 JSON 解析
            }
        }
        return objectMapper.readValue(body, CacheEvictMessage.class);
    }

    /**
     * 处理跨节点失效广播消息
     *
     * @param evictMessage 失效报文载荷
     */
    public void handleEvictMessage(CacheEvictMessage evictMessage) {
        if (evictMessage == null) {
            return;
        }
        if (this.instanceId.equals(evictMessage.getInstanceId())) {
            log.trace("忽略自身发送的两级缓存广播消息 [cacheName={}, key={}]",
                    evictMessage.getCacheName(), evictMessage.getKey());
            return;
        }

        TwoLevelCache cache = twoLevelCacheMap.get(evictMessage.getCacheName());
        if (cache == null) {
            return;
        }

        if (evictMessage.isClearAll()) {
            log.debug("收到跨节点全量清理广播，清除本地 L1 缓存 [cacheName={}, sourceInstanceId={}]",
                    evictMessage.getCacheName(), evictMessage.getInstanceId());
            cache.clearLocal();
        } else {
            log.debug("收到跨节点定向失效广播，淘汰本地 L1 缓存键 [cacheName={}, key={}, sourceInstanceId={}]",
                    evictMessage.getCacheName(), evictMessage.getKey(), evictMessage.getInstanceId());
            cache.evictLocal(evictMessage.getKey());
        }
    }

    @Override
    public void destroy() {
        if (listenerContainer != null && messageListener != null) {
            try {
                String actualTopic = redisProperties.buildKey(this.topic);
                listenerContainer.removeMessageListener(messageListener, new ChannelTopic(actualTopic));
                log.info("两级缓存注销跨节点失效广播主题 [topic={}]", actualTopic);
            } catch (Exception ex) {
                log.warn("注销两级缓存监听器失败", ex);
            }
        }

        for (TwoLevelCache cache : twoLevelCacheMap.values()) {
            cache.clearLocal();
        }
        twoLevelCacheMap.clear();
        initializeCaches();
    }

    private int resolveMaxCaches() {
        if (redisProperties.getTwoLevel() != null && redisProperties.getTwoLevel().getMaxCaches() > 0) {
            return redisProperties.getTwoLevel().getMaxCaches();
        }
        return 256;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public String getTopic() {
        return topic;
    }

    public Map<String, TwoLevelCache> getTwoLevelCacheMap() {
        return Collections.unmodifiableMap(twoLevelCacheMap);
    }
}
