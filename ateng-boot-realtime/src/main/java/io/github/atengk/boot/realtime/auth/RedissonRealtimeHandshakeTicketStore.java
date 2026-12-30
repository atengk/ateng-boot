package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.cluster.RealtimeRedisKeyResolver;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 基于 Redisson 与单次 Lua 原子脚本的分布式握手短票据存储实现
 * <p>
 * 写入时采用纯净 JSON 序列化并设置键级精确 TTL，核销时通过 {@code GET + DEL} Lua 脚本
 * 在单次 RTT 内原子消费；统一通过 {@link RealtimeRedisKeyResolver} 对齐全局 {@code ateng.boot.redis.key-prefix}；
 * 支持对称删除与单调撤销水位，并在 Redis 底层基础设施故障时抛出 HTTP 503 {@link RealtimeAuthRejectedException}
 * 保留原始因果链，杜绝故障误判为 401 误导客户端清退登录态。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RedissonRealtimeHandshakeTicketStore implements RealtimeHandshakeTicketStore {

    private static final String DEFAULT_KEY_PREFIX = "ateng:realtime:ticket:";
    private static final String REVOCATION_INFIX = "revoked:";

    private static final String CONSUME_LUA =
            "local val = redis.call('GET', KEYS[1]) " +
            "if val then redis.call('DEL', KEYS[1]) end " +
            "return val";

    private static final String MARK_REVOKED_LUA =
            "local cur = tonumber(redis.call('GET', KEYS[1]) or '0') " +
            "local nxt = tonumber(ARGV[1]) " +
            "local ttl = tonumber(ARGV[2]) " +
            "if nxt > cur then cur = nxt end " +
            "redis.call('SET', KEYS[1], tostring(cur), 'PX', ttl) " +
            "return cur";

    private final RedissonClient redissonClient;
    private final RealtimeProperties properties;
    private final RealtimeRedisKeyResolver keyResolver;

    public RedissonRealtimeHandshakeTicketStore(RedissonClient redissonClient, RealtimeProperties properties) {
        this(redissonClient, properties, RealtimeRedisKeyResolver.NOOP);
    }

    public RedissonRealtimeHandshakeTicketStore(RedissonClient redissonClient,
                                                RealtimeProperties properties,
                                                RealtimeRedisKeyResolver keyResolver) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.keyResolver = keyResolver != null ? keyResolver : RealtimeRedisKeyResolver.NOOP;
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
        String json;
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            json = script.eval(
                    RScript.Mode.READ_WRITE,
                    CONSUME_LUA,
                    RScript.ReturnType.VALUE,
                    Collections.singletonList(key)
            );
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            throw new RealtimeAuthRejectedException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Handshake ticket store temporarily unavailable",
                    ex
            );
        }
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            RealtimeHandshakeTicket ticket = JsonUtil.parseObject(json, RealtimeHandshakeTicket.class);
            restoreTypedExtraAttributes(ticket);
            return ticket;
        } catch (Exception ex) {
            log.warn("[Realtime] 反序列化分布式 WS 握手短票据失败: error={}", ex.getMessage());
            return null;
        }
    }

    @Override
    public boolean delete(String ticketId) {
        if (ticketId == null || ticketId.isBlank()) {
            return false;
        }
        String key = buildRedisKey(ticketId);
        try {
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            return bucket != null && bucket.delete();
        } catch (Exception ex) {
            log.warn("[Realtime] 删除分布式 WS 握手短票据异常: error={}", ex.getMessage());
            return false;
        }
    }

    @Override
    public void markRevoked(String revocationKey, long revokedAtMillis, Duration ttl) {
        if (revocationKey == null || revocationKey.isBlank() || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        String key = buildRevocationRedisKey(revocationKey);
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            script.eval(
                    RScript.Mode.READ_WRITE,
                    MARK_REVOKED_LUA,
                    RScript.ReturnType.INTEGER,
                    Collections.singletonList(key),
                    String.valueOf(revokedAtMillis),
                    String.valueOf(Math.max(1000L, ttl.toMillis()))
            );
        } catch (Exception ex) {
            log.warn("[Realtime] 写入分布式短票据撤销水位异常: error={}", ex.getMessage());
        }
    }

    @Override
    public long getRevokedAfter(String revocationKey) {
        if (revocationKey == null || revocationKey.isBlank()) {
            return 0L;
        }
        String key = buildRevocationRedisKey(revocationKey);
        try {
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            String raw = bucket != null ? bucket.get() : null;
            if (raw == null || raw.isBlank()) {
                return 0L;
            }
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            return 0L;
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            throw new RealtimeAuthRejectedException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Handshake ticket revocation store temporarily unavailable",
                    ex
            );
        }
    }

    private void restoreTypedExtraAttributes(RealtimeHandshakeTicket ticket) {
        if (ticket == null || ticket.getExtraAttributes() == null || ticket.getExtraAttributes().isEmpty()) {
            return;
        }
        if (ticket.getExtraAttributes().containsKey("loginUser") && AtengSaTokenSupport.isAvailable()) {
            Map<String, Object> restored = new LinkedHashMap<>(ticket.getExtraAttributes());
            AtengSaTokenSupport.restoreLoginUserInExtraAttributes(restored);
            ticket.setExtraAttributes(restored);
        }
    }

    public String buildRedisKey(String ticketId) {
        return keyResolver.resolveKey(resolveConfiguredPrefix() + ticketId.trim());
    }

    public String buildRevocationRedisKey(String revocationKey) {
        return keyResolver.resolveKey(resolveConfiguredPrefix() + REVOCATION_INFIX + revocationKey.trim());
    }

    private String resolveConfiguredPrefix() {
        String prefix = DEFAULT_KEY_PREFIX;
        if (properties.getAuth() != null && properties.getAuth().getTicket() != null) {
            String configured = properties.getAuth().getTicket().getRedisKeyPrefix();
            if (configured != null && !configured.isBlank()) {
                prefix = configured.trim();
            }
        }
        return prefix;
    }
}
