package io.github.atengk.boot.oauth2.server.store;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.oauth2.server.model.OAuth2ConsentRecord;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

/**
 * 基于 {@link StringRedisTemplate} 的多租户隔离授权同意记录分布式存储实现
 * 以 {@code {prefix}consent:{tenantSeg}:{encodedSubject}:{encodedClient}} 精确寻址，绝不使用 {@code KEYS *}
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class RedisOAuth2ConsentStore implements OAuth2ConsentStore {

    private static final String DEFAULT_TENANT_SEGMENT = "_default_";

    private final StringRedisTemplate redisTemplate;
    private final String prefix;
    private final Clock clock;

    public RedisOAuth2ConsentStore(StringRedisTemplate redisTemplate, String keyPrefix, Clock clock) {
        if (redisTemplate == null) {
            throw new IllegalArgumentException("RedisOAuth2ConsentStore StringRedisTemplate 不能为 null");
        }
        this.redisTemplate = redisTemplate;
        String base = (keyPrefix != null && !keyPrefix.isBlank()) ? keyPrefix.trim() : "ateng:oauth2:";
        this.prefix = base.endsWith(":") ? base : (base + ":");
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public void saveConsent(OAuth2ConsentRecord consent) {
        if (consent == null) {
            return;
        }
        String key = buildKey(consent.getSubjectId(), consent.getTenantId(), consent.getClientId());
        String json = OAuth2RedisJsonCodec.encodeConsentRecord(consent);
        if (consent.getExpiresAt() != null) {
            Duration ttl = Duration.between(clock.instant(), consent.getExpiresAt());
            if (ttl.isNegative() || ttl.isZero()) {
                redisTemplate.delete(key);
                return;
            }
            redisTemplate.opsForValue().set(key, json, ttl);
        } else {
            redisTemplate.opsForValue().set(key, json);
        }
    }

    @Override
    public OAuth2ConsentRecord findConsent(String subjectId, String tenantId, String clientId) {
        if (subjectId == null || subjectId.isBlank() || clientId == null || clientId.isBlank()) {
            return null;
        }
        String key = buildKey(subjectId.trim(), tenantId, clientId.trim());
        String json = redisTemplate.opsForValue().get(key);
        if (json == null || json.isBlank()) {
            return null;
        }
        OAuth2ConsentRecord record = OAuth2RedisJsonCodec.decodeConsentRecord(json);
        if (record.isExpired(clock.instant())) {
            redisTemplate.delete(key);
            return null;
        }
        return record;
    }

    @Override
    public void revokeConsent(String subjectId, String tenantId, String clientId) {
        if (subjectId == null || subjectId.isBlank() || clientId == null || clientId.isBlank()) {
            return;
        }
        redisTemplate.delete(buildKey(subjectId.trim(), tenantId, clientId.trim()));
    }

    private String buildKey(String subjectId, String tenantId, String clientId) {
        String tenantSeg = (tenantId != null && !tenantId.isBlank())
                ? encodeSegment(tenantId.trim()) : DEFAULT_TENANT_SEGMENT;
        return prefix + "consent:" + tenantSeg + ":" + encodeSegment(subjectId) + ":" + encodeSegment(clientId);
    }

    private static String encodeSegment(String raw) {
        return CryptoUtil.encodeBase64Url(raw.getBytes(StandardCharsets.UTF_8));
    }
}
