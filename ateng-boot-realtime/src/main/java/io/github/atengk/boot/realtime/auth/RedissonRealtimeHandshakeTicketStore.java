package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.Collections;
import java.util.Objects;

/**
 * 基于 Redisson 与单次 Lua 原子脚本的分布式握手短票据存储实现
 * <p>
 * 写入时采用纯净 JSON 序列化并设置键级精确 TTL，核销时通过 {@code GET + DEL} Lua 脚本
 * 在单次 RTT 内原子消费，彻底杜绝并发握手重放与跨版本 Redis {@code GETDEL} 兼容性问题。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RedissonRealtimeHandshakeTicketStore implements RealtimeHandshakeTicketStore {

    private static final String DEFAULT_KEY_PREFIX = "ateng:realtime:ticket:";

    private static final String CONSUME_LUA =
            "local val = redis.call('GET', KEYS[1]) " +
            "if val then redis.call('DEL', KEYS[1]) end " +
            "return val";

    private final RedissonClient redissonClient;
    private final RealtimeProperties properties;

    public RedissonRealtimeHandshakeTicketStore(RedissonClient redissonClient, RealtimeProperties properties) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.properties = properties != null ? properties : new RealtimeProperties();
    }

    @Override
    public void save(String ticketId, RealtimeHandshakeTicket ticket, Duration ttl) {
        if (ticketId == null || ticketId.isBlank() || ticket == null || ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Invalid handshake ticket save arguments");
        }
        String key = buildRedisKey(ticketId);
        try {
            String json = JsonUtil.toJsonString(ticket);
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            bucket.set(json, ttl);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "保存分布式 WS 握手短票据失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public RealtimeHandshakeTicket consume(String ticketId) {
        if (ticketId == null || ticketId.isBlank()) {
            return null;
        }
        String key = buildRedisKey(ticketId);
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            String json = script.eval(
                    RScript.Mode.READ_WRITE,
                    CONSUME_LUA,
                    RScript.ReturnType.VALUE,
                    Collections.singletonList(key)
            );
            if (json == null || json.isBlank()) {
                return null;
            }
            return JsonUtil.parseObject(json, RealtimeHandshakeTicket.class);
        } catch (Exception ex) {
            log.warn("[Realtime] 核销分布式 WS 握手短票据异常: error={}", ex.getMessage());
            return null;
        }
    }

    private String buildRedisKey(String ticketId) {
        String prefix = DEFAULT_KEY_PREFIX;
        if (properties.getAuth() != null && properties.getAuth().getTicket() != null) {
            String configured = properties.getAuth().getTicket().getRedisKeyPrefix();
            if (configured != null && !configured.isBlank()) {
                prefix = configured.trim();
            }
        }
        return prefix + ticketId.trim();
    }
}
