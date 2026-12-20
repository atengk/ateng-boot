package io.github.atengk.boot.notification.alert;

import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.notification.properties.NotificationAlertProperties;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

/**
 * 基于 Spring Data Redis 与原子 Lua 脚本的分布式防告警风暴窗口协同器
 * <p>
 * 采用 Redis Cluster Hash Tag {@code {fingerprint}} 将活动窗口锁键（{@code :active}）与窗口计数哈希键（{@code :counts}）
 * 绑定至同一槽位：Leader Pod 抢窗后持有 {@code windowId}，其余 Pod 原子累加 {@code counts[windowId]}；
 * 计数键额外附加 60 秒宽限 TTL 以防范 Leader 调度微延迟丢数及单 Pod 宕机造成的泄漏。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-10
 */
@Slf4j
public class RedisAlertStormWindowStore implements AlertStormWindowStore {

    public static final String DEFAULT_KEY_PREFIX = "ateng:notification:alert:storm:";
    private static final long DEFAULT_COUNTER_GRACE_MS = 60_000L;

    private static final String ACQUIRE_OR_INCREMENT_LUA = """
            local active_key = KEYS[1]
            local counts_key = KEYS[2]
            local new_window_id = ARGV[1]
            local window_ms = tonumber(ARGV[2])
            local grace_ms = tonumber(ARGV[3])

            if not window_ms or window_ms <= 0 then
                return 1
            end

            local existing = redis.call('GET', active_key)
            if not existing then
                redis.call('SET', active_key, new_window_id, 'PX', window_ms)
                redis.call('HSET', counts_key, new_window_id, 0)
                redis.call('PEXPIRE', counts_key, window_ms + grace_ms)
                return 1
            end

            redis.call('HINCRBY', counts_key, existing, 1)
            redis.call('PEXPIRE', counts_key, window_ms + grace_ms)
            return 0
            """;

    private static final String DRAIN_WINDOW_LUA = """
            local active_key = KEYS[1]
            local counts_key = KEYS[2]
            local window_id = ARGV[1]

            local raw = redis.call('HGET', counts_key, window_id)
            local count = tonumber(raw) or 0
            redis.call('HDEL', counts_key, window_id)
            if redis.call('GET', active_key) == window_id then
                redis.call('DEL', active_key)
            end
            return count
            """;

    private final StringRedisTemplate redisTemplate;
    private final RedisScript<Long> acquireScript;
    private final RedisScript<Long> drainScript;
    @Getter
    private final String keyPrefix;

    public RedisAlertStormWindowStore(StringRedisTemplate redisTemplate, NotificationAlertProperties properties) {
        BusinessAssert.notNull(redisTemplate, "StringRedisTemplate 不能为空");
        this.redisTemplate = redisTemplate;
        this.acquireScript = new DefaultRedisScript<>(ACQUIRE_OR_INCREMENT_LUA, Long.class);
        this.drainScript = new DefaultRedisScript<>(DRAIN_WINDOW_LUA, Long.class);
        String rawPrefix = properties != null ? properties.getRedisKeyPrefix() : null;
        this.keyPrefix = normalizePrefix(rawPrefix);
    }

    @Override
    public boolean tryAcquireOrIncrement(String fingerprint, String windowId, Duration windowDuration) {
        String safeFingerprint = requireValidSegment(fingerprint, "异常指纹");
        String safeWindowId = requireValidSegment(windowId, "窗口标识");
        long windowMs = (windowDuration != null && !windowDuration.isNegative() && !windowDuration.isZero())
                ? windowDuration.toMillis()
                : 60_000L;

        List<String> keys = List.of(buildActiveKey(safeFingerprint), buildCountsKey(safeFingerprint));
        Long result = redisTemplate.execute(
                acquireScript,
                keys,
                safeWindowId,
                String.valueOf(windowMs),
                String.valueOf(DEFAULT_COUNTER_GRACE_MS)
        );
        return result != null && result == 1L;
    }

    @Override
    public int drainWindowCount(String fingerprint, String windowId) {
        if (fingerprint == null || fingerprint.isBlank() || windowId == null || windowId.isBlank()) {
            return 0;
        }
        String safeFingerprint = fingerprint.trim();
        String safeWindowId = windowId.trim();
        List<String> keys = List.of(buildActiveKey(safeFingerprint), buildCountsKey(safeFingerprint));
        Long count = redisTemplate.execute(drainScript, keys, safeWindowId);
        if (count == null || count <= 0L) {
            return 0;
        }
        return count > Integer.MAX_VALUE ? Integer.MAX_VALUE : count.intValue();
    }

    @Override
    public void releaseWindow(String fingerprint, String windowId) {
        try {
            drainWindowCount(fingerprint, windowId);
        } catch (Exception ex) {
            log.warn("释放分布式防风暴 Redis 窗口异常 [fingerprint={}, windowId={}]: {}",
                    fingerprint, windowId, ex.getMessage());
        }
    }

    /**
     * 构建活动窗口锁 Redis 键（使用 Cluster Hash Tag 绑定指纹槽位）
     *
     * @param fingerprint 异常指纹
     * @return Redis 键名
     */
    public String buildActiveKey(String fingerprint) {
        return keyPrefix + "{" + fingerprint + "}:active";
    }

    /**
     * 构建窗口抑制计数哈希 Redis 键（使用 Cluster Hash Tag 绑定指纹槽位）
     *
     * @param fingerprint 异常指纹
     * @return Redis 键名
     */
    public String buildCountsKey(String fingerprint) {
        return keyPrefix + "{" + fingerprint + "}:counts";
    }

    private static String normalizePrefix(String rawPrefix) {
        if (rawPrefix == null || rawPrefix.isBlank()) {
            return DEFAULT_KEY_PREFIX;
        }
        String trimmed = rawPrefix.trim();
        return trimmed.endsWith(":") ? trimmed : trimmed + ":";
    }

    private static String requireValidSegment(String value, String label) {
        BusinessAssert.isTrue(value != null && !value.isBlank(), label + "不能为空");
        return value.trim();
    }
}
