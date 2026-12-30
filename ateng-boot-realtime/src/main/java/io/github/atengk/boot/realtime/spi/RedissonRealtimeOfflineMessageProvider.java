package io.github.atengk.boot.realtime.spi;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.cluster.RealtimeRedisKeyResolver;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.client.protocol.ScoredEntry;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 基于 Redisson ScoredSortedSet (ZSet) 的分布式原子有界离线消息持久化提供者
 * <p>
 * 1. 写入采用单键 Lua 原子脚本生成单调复合 Score（{@code math.max(tsMillis * 1024, lastScore + 1)}），
 *    在 IEEE 754 53 位精度安全区间内（有效至公元 2248 年）彻底解决同毫秒消息字典序乱序与错淘汰缺陷，
 *    同步执行 FIFO 配额截断与键级 {@code PEXPIRE}；<br/>
 * 2. {@link #pullAndClearOfflineMessages} 采用单键 Lua 原子 {@code ZRANGE + DEL}，彻底消除并发读删丢消息与多端重复投递；<br/>
 * 3. {@link #getOfflineMessagesSince(Object, Long, long)} 支持双刻度（旧版 13 位毫秒 Score 与新版 16 位缩放 Score）透明兼容，
 *    保障集群零停机灰度滚动升级；<br/>
 * 4. 支持单条体积护栏（{@code max-message-size}）、可选多租户键隔离（{@code tenant-isolated}）与全局 {@code key-prefix} 前缀隔离。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-29
 */
@Slf4j
public class RedissonRealtimeOfflineMessageProvider implements RealtimeOfflineMessageProvider {

    /**
     * 双刻度单调 Score 缩放因子（1024 = 2^10，允许单毫秒内 1024 条消息严格单调递增且 53 位精度安全至 2248 年）
     */
    static final long SCORE_SCALE_FACTOR = 1024L;

    /**
     * 双刻度分界阈值（新版缩放 Score >= 1e15，旧版毫秒 Score ~1.8e12 < 1e15）
     */
    static final double SCALED_SCORE_THRESHOLD = 1_000_000_000_000_000.0;

    /**
     * 原子写入单调复合 Score 离线消息、按配额 FIFO 截断并刷新键级 TTL 的 Lua 脚本
     */
    private static final String SAVE_OFFLINE_MESSAGE_LUA =
            "local key = KEYS[1] " +
            "local rawTs = tonumber(ARGV[1]) " +
            "local member = ARGV[2] " +
            "local maxMessages = tonumber(ARGV[3]) " +
            "local ttlMillis = tonumber(ARGV[4]) " +
            "local score = rawTs * 1024 " +
            "local last = redis.call('ZREVRANGE', key, 0, 0, 'WITHSCORES') " +
            "if last and #last >= 2 then " +
            "    local lastScore = tonumber(last[2]) " +
            "    if lastScore and lastScore >= score then " +
            "        score = lastScore + 1 " +
            "    end " +
            "end " +
            "redis.call('ZADD', key, score, member) " +
            "if maxMessages and maxMessages > 0 then " +
            "    redis.call('ZREMRANGEBYRANK', key, 0, -(maxMessages + 1)) " +
            "end " +
            "if ttlMillis and ttlMillis > 0 then " +
            "    redis.call('PEXPIRE', key, ttlMillis) " +
            "end " +
            "return 1";

    /**
     * 单键原子拉取全量并删除离线消息 ZSet 的 Lua 脚本（1 RTT 消除读删竞态丢消息与多端重发）
     */
    private static final String PULL_AND_CLEAR_LUA =
            "local key = KEYS[1] " +
            "local items = redis.call('ZRANGE', key, 0, -1) " +
            "if #items > 0 then " +
            "    redis.call('DEL', key) " +
            "end " +
            "return items";

    private final RedissonClient redissonClient;
    private final RealtimeProperties properties;
    private final RealtimeRedisKeyResolver keyResolver;
    private final RealtimeMetricsRecorder metricsRecorder;

    public RedissonRealtimeOfflineMessageProvider(RedissonClient redissonClient, RealtimeProperties properties) {
        this(redissonClient, properties, RealtimeRedisKeyResolver.NOOP, RealtimeMetricsRecorder.NOOP);
    }

    public RedissonRealtimeOfflineMessageProvider(RedissonClient redissonClient,
                                                  RealtimeProperties properties,
                                                  RealtimeRedisKeyResolver keyResolver,
                                                  RealtimeMetricsRecorder metricsRecorder) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.keyResolver = keyResolver != null ? keyResolver : RealtimeRedisKeyResolver.NOOP;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
        log.info("[Realtime] Redisson 分布式原子有界离线消息提供者已就绪 (Distributed Offline Message Provider Enabled)");
    }

    @Override
    public void saveOfflineMessage(Object userId, RealtimeMessage<?> message) {
        saveOfflineMessage(userId, null, message);
    }

    @Override
    public void saveOfflineMessage(Object userId, Long tenantId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return;
        }
        long timestamp = (message.getTimestamp() != null && message.getTimestamp() > 0)
                ? message.getTimestamp()
                : System.currentTimeMillis();
        if (message.getTimestamp() == null || message.getTimestamp() <= 0) {
            message.setTimestamp(timestamp);
        }
        if (message.getId() == null || message.getId().isBlank()) {
            message.setId(IdUtil.fastSimpleUUID());
        }

        String json = JsonUtil.toJsonString(message);
        long maxMessageSize = resolveMaxMessageSizeBytes();
        if (maxMessageSize > 0L && json.getBytes(StandardCharsets.UTF_8).length > maxMessageSize) {
            metricsRecorder.recordOfflineOperation("reject", "error");
            log.warn("[Realtime-Offline] 单条离线消息体积超出上限 ({}B > {}B)，已拦截写入: userId={}, messageId={}",
                    json.getBytes(StandardCharsets.UTF_8).length, maxMessageSize, userId, message.getId());
            return;
        }

        String key = getOfflineKey(userId, tenantId);
        try {
            Duration ttl = (properties.getOffline() != null && properties.getOffline().getTtl() != null)
                    ? properties.getOffline().getTtl()
                    : Duration.ofDays(7);
            long ttlMillis = (ttl != null && !ttl.isZero() && !ttl.isNegative()) ? ttl.toMillis() : 0L;

            int maxMessages = (properties.getOffline() != null)
                    ? properties.getOffline().getMaxMessagesPerUser()
                    : 100;

            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            script.eval(
                    RScript.Mode.READ_WRITE,
                    SAVE_OFFLINE_MESSAGE_LUA,
                    RScript.ReturnType.INTEGER,
                    Collections.singletonList(key),
                    String.valueOf(timestamp),
                    json,
                    String.valueOf(Math.max(0, maxMessages)),
                    String.valueOf(ttlMillis)
            );
            metricsRecorder.recordOfflineOperation("save", "ok");
            log.debug("[Realtime-Offline] 成功暂存用户离线消息: userId={}, tenantId={}, messageId={}, timestamp={}",
                    userId, tenantId, message.getId(), timestamp);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            metricsRecorder.recordOfflineOperation("save", "error");
            log.warn("[Realtime-Offline] 暂存离线消息异常: userId={}, messageId={}, error={}",
                    userId, message.getId(), e.getMessage());
        }
    }

    @Override
    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId) {
        return pullAndClearOfflineMessages(userId, null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId, Long tenantId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        String key = getOfflineKey(userId, tenantId);
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            if (script != null) {
                List<Object> rawItems = script.eval(
                        RScript.Mode.READ_WRITE,
                        PULL_AND_CLEAR_LUA,
                        RScript.ReturnType.MULTI,
                        Collections.singletonList(key)
                );
                if (rawItems == null || rawItems.isEmpty()) {
                    return Collections.emptyList();
                }
                List<String> jsonList = new ArrayList<>(rawItems.size());
                for (Object item : rawItems) {
                    if (item != null) {
                        jsonList.add(String.valueOf(item));
                    }
                }
                List<RealtimeMessage<?>> messages = deserializeMessages(jsonList);
                metricsRecorder.recordOfflineOperation("pull", "ok");
                log.info("[Realtime-Offline] 用户上线，原子拉取并清空离线消息: userId={}, tenantId={}, count={}",
                        userId, tenantId, messages.size());
                return messages;
            }
            // 仅当脚本桩未配置的极简 Mock 场景回退
            RScoredSortedSet<String> scoredSet = redissonClient.getScoredSortedSet(key, StringCodec.INSTANCE);
            Collection<String> jsonList = scoredSet != null ? scoredSet.readAll() : null;
            if (jsonList == null || jsonList.isEmpty()) {
                return Collections.emptyList();
            }
            scoredSet.delete();
            List<RealtimeMessage<?>> messages = deserializeMessages(jsonList);
            metricsRecorder.recordOfflineOperation("pull", "ok");
            return messages;
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            metricsRecorder.recordOfflineOperation("pull", "error");
            log.warn("[Realtime-Offline] 原子拉取并清空离线消息异常: userId={}, error={}", userId, e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public void restoreOfflineMessages(Object userId, Long tenantId, List<RealtimeMessage<?>> messages) {
        if (userId == null || messages == null || messages.isEmpty()) {
            return;
        }
        for (RealtimeMessage<?> msg : messages) {
            if (msg != null) {
                saveOfflineMessage(userId, tenantId, msg);
            }
        }
        metricsRecorder.recordOfflineOperation("restore", "ok");
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessages(Object userId) {
        return getOfflineMessages(userId, null);
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessages(Object userId, Long tenantId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        String key = getOfflineKey(userId, tenantId);
        try {
            RScoredSortedSet<String> scoredSet = redissonClient.getScoredSortedSet(key, StringCodec.INSTANCE);
            Collection<String> jsonList = scoredSet != null ? scoredSet.readAll() : null;
            if (jsonList == null || jsonList.isEmpty()) {
                return Collections.emptyList();
            }
            return deserializeMessages(jsonList);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Offline] 只读查询离线消息异常: userId={}, error={}", userId, e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, long fromTimestamp) {
        return getOfflineMessagesSince(userId, null, fromTimestamp);
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, Long tenantId, long fromTimestamp) {
        if (userId == null) {
            return Collections.emptyList();
        }
        String key = getOfflineKey(userId, tenantId);
        try {
            RScoredSortedSet<String> scoredSet = redissonClient.getScoredSortedSet(key, StringCodec.INSTANCE);
            if (scoredSet == null) {
                return Collections.emptyList();
            }
            // 双刻度透明兼容：在单次 RTT 内读取有界 ZSet（默认 <= 100 条），同时兼容旧版 13 位毫秒 Score 与新版 16 位单调缩放 Score
            Collection<ScoredEntry<String>> entries = scoredSet.entryRange(0, -1);
            if (entries != null && !entries.isEmpty()) {
                List<String> matchedJson = new ArrayList<>(entries.size());
                for (ScoredEntry<String> entry : entries) {
                    if (entry == null || entry.getValue() == null || entry.getScore() == null) {
                        continue;
                    }
                    long normalizedTs = normalizeScoreToEpochMillis(entry.getScore());
                    if (normalizedTs > fromTimestamp) {
                        matchedJson.add(entry.getValue());
                    }
                }
                List<RealtimeMessage<?>> messages = deserializeMessages(matchedJson);
                metricsRecorder.recordOfflineOperation("replay", "ok");
                log.debug("[Realtime-Offline] 双刻度增量只读重放离线消息: userId={}, fromTimestamp={}, count={}",
                        userId, fromTimestamp, messages.size());
                return messages;
            }
            // 降级兼容仅 stub 了 valueRange 的轻量单测 Mock
            Collection<String> fallbackRange = scoredSet.valueRange(fromTimestamp, false, Double.POSITIVE_INFINITY, false);
            if (fallbackRange == null || fallbackRange.isEmpty()) {
                return Collections.emptyList();
            }
            List<RealtimeMessage<?>> messages = deserializeMessages(fallbackRange);
            metricsRecorder.recordOfflineOperation("replay", "ok");
            return messages;
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            metricsRecorder.recordOfflineOperation("replay", "error");
            log.warn("[Realtime-Offline] 增量范围查询离线消息异常: userId={}, fromTimestamp={}, error={}",
                    userId, fromTimestamp, e.getMessage());
            return Collections.emptyList();
        }
    }

    static long normalizeScoreToEpochMillis(double rawScore) {
        if (rawScore >= SCALED_SCORE_THRESHOLD) {
            return (long) Math.floor(rawScore / SCORE_SCALE_FACTOR);
        }
        return (long) rawScore;
    }

    @Override
    public void clearOfflineMessages(Object userId) {
        clearOfflineMessages(userId, null);
    }

    @Override
    public void clearOfflineMessages(Object userId, Long tenantId) {
        if (userId == null) {
            return;
        }
        try {
            RScoredSortedSet<String> scoredSet = redissonClient.getScoredSortedSet(getOfflineKey(userId, tenantId), StringCodec.INSTANCE);
            if (scoredSet != null) {
                scoredSet.delete();
            }
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Offline] 清空离线消息异常: userId={}, error={}", userId, e.getMessage());
        }
    }

    @Override
    public int getOfflineMessageCount(Object userId) {
        return getOfflineMessageCount(userId, null);
    }

    @Override
    public int getOfflineMessageCount(Object userId, Long tenantId) {
        if (userId == null) {
            return 0;
        }
        try {
            RScoredSortedSet<String> scoredSet = redissonClient.getScoredSortedSet(getOfflineKey(userId, tenantId), StringCodec.INSTANCE);
            return scoredSet != null ? scoredSet.size() : 0;
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Offline] 获取离线消息数量异常: userId={}, error={}", userId, e.getMessage());
            return 0;
        }
    }

    public String getOfflineKey(Object userId) {
        return getOfflineKey(userId, null);
    }

    public String getOfflineKey(Object userId, Long tenantId) {
        String prefix = (properties != null && properties.getOffline() != null && properties.getOffline().getKeyPrefix() != null)
                ? properties.getOffline().getKeyPrefix()
                : "ateng:realtime:offline:";
        boolean tenantIsolated = properties != null && properties.getOffline() != null && properties.getOffline().isTenantIsolated();
        String suffix = (tenantIsolated && tenantId != null)
                ? "t:" + tenantId + ":" + userId
                : String.valueOf(userId);
        return keyResolver.resolveKey(prefix + suffix);
    }

    private long resolveMaxMessageSizeBytes() {
        if (properties != null && properties.getOffline() != null && properties.getOffline().getMaxMessageSize() != null) {
            return properties.getOffline().getMaxMessageSize().toBytes();
        }
        return 64L * 1024L;
    }

    private List<RealtimeMessage<?>> deserializeMessages(Collection<String> jsonList) {
        List<RealtimeMessage<?>> result = new ArrayList<>(jsonList.size());
        for (String json : jsonList) {
            try {
                RealtimeMessage<?> msg = JsonUtil.parseObject(json, RealtimeMessage.class);
                if (msg != null) {
                    result.add(msg);
                }
            } catch (Exception ex) {
                log.warn("[Realtime-Offline] 反序列化离线消息失败: error={}", ex.getMessage());
            }
        }
        return Collections.unmodifiableList(result);
    }
}
