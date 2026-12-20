package io.github.atengk.boot.i18n.cache;

import io.github.atengk.boot.i18n.properties.I18nProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 Spring Data Redis Hash 的二级共享词条缓存实现
 * <p>
 * 键格式为 {@code {keyPrefix}{scope}:{localeTag}}，内置空集合哨兵字段 {@link #EMPTY_SENTINEL_FIELD}
 * 与独立较短空值 TTL 防止未知语种击穿；全量/按维清理严禁 {@code KEYS *}，统一使用游标 {@code SCAN} 分批删除；
 * 读写或删除出现通信异常时严格 Fail-Open 并进入可配冷却窗口短路探测，绝不阻塞全站请求。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Slf4j
public class RedisI18nL2CacheStore implements I18nL2CacheStore {

    /**
     * Redis Hash 内空集合哨兵字段名
     */
    public static final String EMPTY_SENTINEL_FIELD = "__ATENG_I18N_EMPTY__";

    /**
     * Redis Hash 内空集合哨兵字段值
     */
    public static final String EMPTY_SENTINEL_VALUE = "1";

    private static final int SCAN_BATCH_SIZE = 200;

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;
    private final Duration l2Ttl;
    private final Duration l2EmptyTtl;
    private final long failureCooldownMillis;
    private final AtomicLong cooldownUntilMillis = new AtomicLong(0L);

    public RedisI18nL2CacheStore(StringRedisTemplate redisTemplate, I18nProperties properties) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        I18nProperties.CacheProperties cacheProps = properties != null ? properties.getCache() : new I18nProperties.CacheProperties();
        String rawPrefix = cacheProps != null ? cacheProps.getRedisKeyPrefix() : "ateng:i18n:";
        this.keyPrefix = StringUtils.hasText(rawPrefix) ? rawPrefix.trim() : "ateng:i18n:";
        this.l2Ttl = (cacheProps != null && cacheProps.getL2Ttl() != null && !cacheProps.getL2Ttl().isNegative())
                ? cacheProps.getL2Ttl()
                : Duration.ofHours(1);
        this.l2EmptyTtl = (cacheProps != null && cacheProps.getL2EmptyTtl() != null && !cacheProps.getL2EmptyTtl().isNegative())
                ? cacheProps.getL2EmptyTtl()
                : Duration.ofMinutes(5);
        Duration cooldown = cacheProps != null ? cacheProps.getL2FailureCooldown() : Duration.ofSeconds(5);
        this.failureCooldownMillis = (cooldown != null && !cooldown.isNegative()) ? cooldown.toMillis() : 5000L;
    }

    @Override
    public L2LookupResult get(String scope, String localeTag) {
        if (isInCooldown() || !StringUtils.hasText(scope) || !StringUtils.hasText(localeTag)) {
            return L2LookupResult.miss();
        }
        String redisKey = buildKey(scope, localeTag);
        try {
            HashOperations<String, String, String> hashOps = redisTemplate.opsForHash();
            Map<String, String> entries = hashOps.entries(redisKey);
            if (entries == null || entries.isEmpty()) {
                return L2LookupResult.miss();
            }
            if (entries.size() == 1 && entries.containsKey(EMPTY_SENTINEL_FIELD)) {
                return L2LookupResult.hit(Collections.emptyMap());
            }
            Map<String, String> filtered = new LinkedHashMap<>(entries.size());
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                if (entry.getKey() != null
                        && entry.getValue() != null
                        && !EMPTY_SENTINEL_FIELD.equals(entry.getKey())) {
                    filtered.put(entry.getKey(), entry.getValue());
                }
            }
            return L2LookupResult.hit(filtered.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(filtered));
        } catch (Exception ex) {
            triggerCooldown("读取 L2 缓存", redisKey, ex);
            return L2LookupResult.miss();
        }
    }

    @Override
    public void put(String scope, String localeTag, Map<String, String> messages) {
        if (isInCooldown() || !StringUtils.hasText(scope) || !StringUtils.hasText(localeTag)) {
            return;
        }
        String redisKey = buildKey(scope, localeTag);
        try {
            HashOperations<String, String, String> hashOps = redisTemplate.opsForHash();
            redisTemplate.delete(redisKey);
            if (messages == null || messages.isEmpty()) {
                hashOps.put(redisKey, EMPTY_SENTINEL_FIELD, EMPTY_SENTINEL_VALUE);
                applyExpireIfPositive(redisKey, l2EmptyTtl);
            } else {
                Map<String, String> payload = new LinkedHashMap<>(messages.size());
                for (Map.Entry<String, String> entry : messages.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        payload.put(entry.getKey(), entry.getValue());
                    }
                }
                if (payload.isEmpty()) {
                    hashOps.put(redisKey, EMPTY_SENTINEL_FIELD, EMPTY_SENTINEL_VALUE);
                    applyExpireIfPositive(redisKey, l2EmptyTtl);
                } else {
                    hashOps.putAll(redisKey, payload);
                    applyExpireIfPositive(redisKey, l2Ttl);
                }
            }
        } catch (Exception ex) {
            triggerCooldown("写入 L2 缓存", redisKey, ex);
        }
    }

    @Override
    public void evict(String scope, String localeTag) {
        if (isInCooldown() || !StringUtils.hasText(scope) || !StringUtils.hasText(localeTag)) {
            return;
        }
        String redisKey = buildKey(scope, localeTag);
        try {
            redisTemplate.delete(redisKey);
        } catch (Exception ex) {
            triggerCooldown("驱逐 L2 缓存", redisKey, ex);
        }
    }

    @Override
    public void evictScope(String scope) {
        if (isInCooldown() || !StringUtils.hasText(scope)) {
            return;
        }
        scanAndDelete(keyPrefix + scope.trim() + ":*");
    }

    @Override
    public void evictLocale(String localeTag) {
        if (isInCooldown() || !StringUtils.hasText(localeTag)) {
            return;
        }
        scanAndDelete(keyPrefix + "*:" + localeTag.trim());
    }

    @Override
    public void evictAll() {
        if (isInCooldown()) {
            return;
        }
        scanAndDelete(keyPrefix + "*");
    }

    /**
     * 判断当前是否处于 Redis 故障 Fail-Open 冷却期
     *
     * @return 处于冷却期返回 true
     */
    public boolean isInCooldown() {
        long until = cooldownUntilMillis.get();
        return until > 0L && System.currentTimeMillis() < until;
    }

    /**
     * 构造 Redis Hash Key
     *
     * @param scope     作用域
     * @param localeTag 规范化语种标签
     * @return 完整 Redis Key
     */
    public String buildKey(String scope, String localeTag) {
        return keyPrefix + scope.trim() + ":" + localeTag.trim();
    }

    private void applyExpireIfPositive(String redisKey, Duration ttl) {
        if (ttl != null && !ttl.isZero() && !ttl.isNegative()) {
            redisTemplate.expire(redisKey, ttl);
        }
    }

    private void scanAndDelete(String pattern) {
        try {
            ScanOptions options = ScanOptions.scanOptions().match(pattern).count(SCAN_BATCH_SIZE).build();
            try (Cursor<String> cursor = redisTemplate.scan(options)) {
                if (cursor == null) {
                    return;
                }
                List<String> batch = new ArrayList<>(SCAN_BATCH_SIZE);
                while (cursor.hasNext()) {
                    batch.add(cursor.next());
                    if (batch.size() >= SCAN_BATCH_SIZE) {
                        redisTemplate.delete(batch);
                        batch.clear();
                    }
                }
                if (!batch.isEmpty()) {
                    redisTemplate.delete(batch);
                }
            }
        } catch (Exception ex) {
            triggerCooldown("游标 SCAN 清理 L2 缓存", pattern, ex);
        }
    }

    private void triggerCooldown(String action, String target, Exception ex) {
        if (failureCooldownMillis > 0L) {
            cooldownUntilMillis.set(System.currentTimeMillis() + failureCooldownMillis);
        }
        log.warn("[RedisI18nL2CacheStore] {}失败并降级为 Fail-Open（冷却 {} ms）-> target={}, error={}",
                action, failureCooldownMillis, target, ex.getMessage());
    }
}
