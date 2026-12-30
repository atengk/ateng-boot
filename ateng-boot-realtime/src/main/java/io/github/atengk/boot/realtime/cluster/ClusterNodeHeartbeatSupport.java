package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.Collections;

/**
 * 集群节点心跳度量编解码、键前缀解析与过期裁决内部工具
 *
 * @author Ateng
 * @since 2026-11-14
 */
public final class ClusterNodeHeartbeatSupport {

    static final String DEFAULT_NODES_HASH_KEY = "ateng:realtime:cluster:nodes";
    private static final long DEFAULT_METRICS_INTERVAL_MILLIS = 5_000L;
    private static final long MIN_NODE_EXPIRE_MILLIS = 15_000L;
    private static final String REDIS_TIME_MILLIS_LUA =
            "local t = redis.call('TIME'); return tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)";

    private ClusterNodeHeartbeatSupport() {
    }

    static String resolveNodesHashKey(RealtimeProperties properties) {
        return resolveNodesHashKey(properties, RealtimeRedisKeyResolver.NOOP);
    }

    static String resolveNodesHashKey(RealtimeProperties properties, RealtimeRedisKeyResolver keyResolver) {
        String raw = DEFAULT_NODES_HASH_KEY;
        if (properties != null && properties.getCluster() != null) {
            String key = properties.getCluster().getNodesHashKey();
            if (key != null && !key.isBlank()) {
                raw = key.trim();
            }
        }
        return (keyResolver != null ? keyResolver : RealtimeRedisKeyResolver.NOOP).resolveKey(raw);
    }

    static String resolveUserPresenceHashKey(RealtimeProperties properties, String userId) {
        return resolveUserPresenceHashKey(properties, userId, RealtimeRedisKeyResolver.NOOP);
    }

    static String resolveUserPresenceHashKey(RealtimeProperties properties,
                                             String userId,
                                             RealtimeRedisKeyResolver keyResolver) {
        return resolveNodesHashKey(properties, keyResolver) + ":users:" + userId;
    }

    static String resolveTenantUserPresenceHashKey(RealtimeProperties properties,
                                                   String userId,
                                                   Long tenantId,
                                                   RealtimeRedisKeyResolver keyResolver) {
        if (tenantId == null) {
            return resolveUserPresenceHashKey(properties, userId, keyResolver);
        }
        return resolveNodesHashKey(properties, keyResolver) + ":users:t:" + tenantId + ":" + userId;
    }

    static String resolveNodeUsersSetKey(RealtimeProperties properties, String nodeId) {
        return resolveNodeUsersSetKey(properties, nodeId, RealtimeRedisKeyResolver.NOOP);
    }

    static String resolveNodeUsersSetKey(RealtimeProperties properties,
                                         String nodeId,
                                         RealtimeRedisKeyResolver keyResolver) {
        return resolveNodesHashKey(properties, keyResolver) + ":node-users:" + nodeId;
    }

    public static String resolveNodeGroupSessionsSetKey(RealtimeProperties properties,
                                                        String nodeId,
                                                        RealtimeRedisKeyResolver keyResolver) {
        return resolveNodesHashKey(properties, keyResolver) + ":node-group-sessions:" + nodeId;
    }

    static long resolveExpirationMillis(RealtimeProperties properties) {
        long intervalMillis = DEFAULT_METRICS_INTERVAL_MILLIS;
        if (properties != null && properties.getCluster() != null) {
            Duration interval = properties.getCluster().getMetricsInterval();
            if (interval != null && !interval.isZero() && !interval.isNegative()) {
                intervalMillis = interval.toMillis();
            }
        }
        return Math.max(intervalMillis * 3L, MIN_NODE_EXPIRE_MILLIS);
    }

    static String formatHeartbeatValue(int count, long timestampMillis) {
        return Math.max(0, count) + ":" + timestampMillis;
    }

    static HeartbeatEntry parseHeartbeatValue(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            return null;
        }
        String trimmed = rawValue.trim();
        int sepIndex = trimmed.indexOf(':');
        if (sepIndex < 0) {
            try {
                int count = Integer.parseInt(trimmed);
                return new HeartbeatEntry(Math.max(0, count), null);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        String countPart = trimmed.substring(0, sepIndex).trim();
        String tsPart = trimmed.substring(sepIndex + 1).trim();
        if (countPart.isEmpty() || tsPart.isEmpty()) {
            return null;
        }
        try {
            int count = Integer.parseInt(countPart);
            long timestampMillis = Long.parseLong(tsPart);
            return new HeartbeatEntry(Math.max(0, count), timestampMillis);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static boolean isExpired(HeartbeatEntry entry, long nowMillis, long expireMillis) {
        if (entry == null) {
            return true;
        }
        return entry.timestampMillis() != null && (nowMillis - entry.timestampMillis()) > expireMillis;
    }

    /**
     * 获取 Redis 服务端权威毫秒时间戳（与心跳 Lua 保持同一时钟基线，消除跨节点时钟偏移误杀；脚本不可用时回退本地时钟）
     */
    static long resolveRedisTimeMillis(RedissonClient redissonClient) {
        if (redissonClient != null) {
            try {
                RScript script = redissonClient.getScript(StringCodec.INSTANCE);
                if (script != null) {
                    Object res = script.eval(
                            RScript.Mode.READ_ONLY,
                            REDIS_TIME_MILLIS_LUA,
                            RScript.ReturnType.INTEGER,
                            Collections.emptyList()
                    );
                    if (res instanceof Number num && num.longValue() > 0L) {
                        return num.longValue();
                    }
                }
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError err) {
                    throw err;
                }
                // 单测桩未配置 RScript 或瞬态异常时平滑回退本地时钟
            }
        }
        return System.currentTimeMillis();
    }

    record HeartbeatEntry(int count, Long timestampMillis) {
    }
}
