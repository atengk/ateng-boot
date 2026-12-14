package io.github.atengk.boot.oauth2.server.store;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2CodeConsumeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshRotateResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 基于 {@link StringRedisTemplate} 与 Lua 脚本的分布式原子 OAuth 2.0 令牌存储实现
 * <p>
 * 严禁使用 {@code KEYS *}，所有 {@code authorization_code} 消费重放检查、
 * {@code refresh_token} 零宽限一次一密轮换及 Reuse Detection 家族级联吊销均在单次 Lua 执行内原子完成，
 * 并通过 {@code family:ats} / {@code family:rts} / {@code sub:families} 索引 Set 实现 {@code O(k)} 级联回收。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class RedisOAuth2TokenStore implements OAuth2TokenStore {

    private static final Duration DEFAULT_FAMILY_RETENTION = Duration.ofDays(30);
    private static final String DEFAULT_TENANT_SEGMENT = "_default_";

    private final StringRedisTemplate redisTemplate;
    private final String prefix;
    private final Clock clock;

    public RedisOAuth2TokenStore(StringRedisTemplate redisTemplate, String keyPrefix, Clock clock) {
        if (redisTemplate == null) {
            throw new IllegalArgumentException("RedisOAuth2TokenStore StringRedisTemplate 不能为 null");
        }
        this.redisTemplate = redisTemplate;
        this.prefix = normalizePrefix(keyPrefix);
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public void saveAccessToken(OAuth2AccessToken accessToken, Duration ttl) {
        if (accessToken == null) {
            return;
        }
        Duration effectiveTtl = normalizeTtl(ttl, Duration.ofMinutes(30));
        if (accessToken.getFamilyId() != null && isFamilyRevoked(accessToken.getFamilyId())) {
            return;
        }
        String key = accessTokenKey(accessToken.getTokenHash());
        redisTemplate.opsForValue().set(key, OAuth2RedisJsonCodec.encodeAccessToken(accessToken), effectiveTtl);
        if (accessToken.getFamilyId() != null) {
            String famAtsKey = familyAtsKey(accessToken.getFamilyId());
            redisTemplate.opsForSet().add(famAtsKey, accessToken.getTokenHash());
            redisTemplate.expire(famAtsKey, DEFAULT_FAMILY_RETENTION);
        }
    }

    @Override
    public OAuth2AccessToken findAccessTokenByHash(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return null;
        }
        String json = redisTemplate.opsForValue().get(accessTokenKey(tokenHash.trim()));
        if (json == null || json.isBlank()) {
            return null;
        }
        OAuth2AccessToken token = OAuth2RedisJsonCodec.decodeAccessToken(json);
        if (token.isExpired(clock.instant())) {
            deleteAccessTokenByHash(tokenHash.trim());
            return null;
        }
        if (token.getFamilyId() != null && isFamilyRevoked(token.getFamilyId())) {
            deleteAccessTokenByHash(tokenHash.trim());
            return null;
        }
        return token;
    }

    @Override
    public void deleteAccessTokenByHash(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return;
        }
        String trimmed = tokenHash.trim();
        String key = accessTokenKey(trimmed);
        String json = redisTemplate.opsForValue().get(key);
        redisTemplate.delete(key);
        if (json != null && !json.isBlank()) {
            OAuth2AccessToken token = OAuth2RedisJsonCodec.decodeAccessToken(json);
            if (token.getFamilyId() != null) {
                redisTemplate.opsForSet().remove(familyAtsKey(token.getFamilyId()), trimmed);
            }
        }
    }

    @Override
    public void saveAuthorizationRequest(OAuth2AuthorizationRequest request, Duration ttl) {
        if (request == null) {
            return;
        }
        Duration effectiveTtl = normalizeTtl(ttl, Duration.ofMinutes(5));
        redisTemplate.opsForValue().set(
                authRequestKey(request.getRequestHash()),
                OAuth2RedisJsonCodec.encodeAuthorizationRequest(request),
                effectiveTtl
        );
    }

    @Override
    public OAuth2AuthorizationRequest findAuthorizationRequestByHash(String requestHash) {
        if (requestHash == null || requestHash.isBlank()) {
            return null;
        }
        String key = authRequestKey(requestHash.trim());
        String json = redisTemplate.opsForValue().get(key);
        if (json == null || json.isBlank()) {
            return null;
        }
        OAuth2AuthorizationRequest req = OAuth2RedisJsonCodec.decodeAuthorizationRequest(json);
        if (req.isExpired(clock.instant())) {
            redisTemplate.delete(key);
            return null;
        }
        return req;
    }

    @Override
    public OAuth2AuthorizationRequest consumeAuthorizationRequestByHash(String requestHash) {
        if (requestHash == null || requestHash.isBlank()) {
            return null;
        }
        String key = authRequestKey(requestHash.trim());
        String json = redisTemplate.opsForValue().getAndDelete(key);
        if (json == null || json.isBlank()) {
            return null;
        }
        OAuth2AuthorizationRequest req = OAuth2RedisJsonCodec.decodeAuthorizationRequest(json);
        return req.isExpired(clock.instant()) ? null : req;
    }

    @Override
    public void saveAuthorizationCode(OAuth2AuthorizationCode authorizationCode, Duration ttl) {
        if (authorizationCode == null) {
            return;
        }
        Duration effectiveTtl = normalizeTtl(ttl, Duration.ofMinutes(5));
        String meta = encodePipeField(authorizationCode.getFamilyId()) + "|"
                + encodePipeField(authorizationCode.getClientId()) + "|"
                + encodePipeField(authorizationCode.getSubjectId());
        String payload = meta + "\n" + OAuth2RedisJsonCodec.encodeAuthorizationCode(authorizationCode);
        redisTemplate.opsForValue().set(authCodeKey(authorizationCode.getCodeHash()), payload, effectiveTtl);
    }

    @Override
    public OAuth2CodeConsumeResult consumeAuthorizationCodeByHash(String codeHash, Duration replayMarkerTtl) {
        if (codeHash == null || codeHash.isBlank()) {
            return OAuth2CodeConsumeResult.notFound();
        }
        String trimmed = codeHash.trim();
        Duration markerTtl = normalizeTtl(replayMarkerTtl, Duration.ofMinutes(5));
        String result = redisTemplate.execute(
                OAuth2RedisLuaScripts.CONSUME_CODE_SCRIPT,
                List.of(authCodeKey(trimmed), usedAuthCodeKey(trimmed)),
                String.valueOf(Math.max(1L, markerTtl.getSeconds()))
        );
        if (result == null || "NOT_FOUND".equals(result)) {
            return OAuth2CodeConsumeResult.notFound();
        }
        if (result.startsWith("REPLAYED\n")) {
            String meta = result.substring("REPLAYED\n".length());
            String[] parts = meta.split("\\|", -1);
            String familyId = parts.length > 0 ? decodePipeField(parts[0]) : null;
            String clientId = parts.length > 1 ? decodePipeField(parts[1]) : null;
            String subjectId = parts.length > 2 ? decodePipeField(parts[2]) : null;
            return OAuth2CodeConsumeResult.replayed(familyId, clientId, subjectId);
        }
        if (result.startsWith("VALID\n")) {
            String raw = result.substring("VALID\n".length());
            int nl = raw.indexOf('\n');
            String json = nl >= 0 ? raw.substring(nl + 1) : raw;
            OAuth2AuthorizationCode code = OAuth2RedisJsonCodec.decodeAuthorizationCode(json);
            if (code.isExpired(clock.instant())) {
                return OAuth2CodeConsumeResult.notFound();
            }
            return OAuth2CodeConsumeResult.valid(code);
        }
        return OAuth2CodeConsumeResult.notFound();
    }

    @Override
    public void saveRefreshToken(OAuth2RefreshToken refreshToken, Duration ttl) {
        if (refreshToken == null) {
            return;
        }
        if (isFamilyRevoked(refreshToken.getFamilyId())) {
            return;
        }
        Duration effectiveTtl = normalizeTtl(ttl, Duration.ofDays(7));
        OAuth2TokenFamily family = findTokenFamily(refreshToken.getFamilyId());
        long maxExpiresMs = (family != null && family.getMaxExpiresAt() != null)
                ? family.getMaxExpiresAt().toEpochMilli() : -1L;
        Duration retention = resolveFamilyRetention(family, null);

        redisTemplate.opsForValue().set(
                refreshTokenKey(refreshToken.getTokenHash()),
                OAuth2RedisJsonCodec.encodeRefreshToken(refreshToken),
                effectiveTtl
        );
        redisTemplate.opsForValue().set(
                refreshTokenStateKey(refreshToken.getTokenHash()),
                formatRtState("ACTIVE", refreshToken, maxExpiresMs),
                retention
        );
        String famRtsKey = familyRtsKey(refreshToken.getFamilyId());
        redisTemplate.opsForSet().add(famRtsKey, refreshToken.getTokenHash());
        redisTemplate.expire(famRtsKey, retention);
    }

    @Override
    public OAuth2RefreshToken findRefreshTokenByHash(String tokenHash) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return null;
        }
        String trimmed = tokenHash.trim();
        String json = redisTemplate.opsForValue().get(refreshTokenKey(trimmed));
        if (json == null || json.isBlank()) {
            return null;
        }
        String stateVal = redisTemplate.opsForValue().get(refreshTokenStateKey(trimmed));
        if (stateVal == null || !stateVal.startsWith("ACTIVE|")) {
            redisTemplate.delete(refreshTokenKey(trimmed));
            return null;
        }
        OAuth2RefreshToken token = OAuth2RedisJsonCodec.decodeRefreshToken(json);
        if (token.isRotated() || token.isExpired(clock.instant()) || isFamilyRevoked(token.getFamilyId())) {
            redisTemplate.delete(refreshTokenKey(trimmed));
            return null;
        }
        return token;
    }

    @Override
    public void saveTokenFamily(OAuth2TokenFamily family, Duration ttl) {
        if (family == null) {
            return;
        }
        Duration effectiveTtl = resolveFamilyRetention(family, ttl);
        redisTemplate.opsForValue().set(
                familyKey(family.getFamilyId()),
                OAuth2RedisJsonCodec.encodeTokenFamily(family),
                effectiveTtl
        );
        String subKey = subjectFamiliesKey(family.getSubjectId(), family.getTenantId());
        if (family.isRevoked()) {
            redisTemplate.opsForValue().set(familyRevokedKey(family.getFamilyId()), "1", effectiveTtl);
            redisTemplate.opsForSet().remove(subKey, family.getFamilyId());
        } else {
            redisTemplate.opsForSet().add(subKey, family.getFamilyId());
            redisTemplate.expire(subKey, effectiveTtl);
        }
    }

    @Override
    public OAuth2TokenFamily findTokenFamily(String familyId) {
        if (familyId == null || familyId.isBlank()) {
            return null;
        }
        String trimmed = familyId.trim();
        String json = redisTemplate.opsForValue().get(familyKey(trimmed));
        if (json == null || json.isBlank()) {
            return null;
        }
        OAuth2TokenFamily family = OAuth2RedisJsonCodec.decodeTokenFamily(json);
        if (!family.isRevoked() && isFamilyRevoked(trimmed)) {
            return family.withRevoked(clock.instant());
        }
        return family;
    }

    @Override
    public void revokeTokenFamily(String familyId, Instant revokedAt) {
        if (familyId == null || familyId.isBlank()) {
            return;
        }
        String trimmed = familyId.trim();
        Instant effectiveRevokedAt = revokedAt != null ? revokedAt : clock.instant();
        OAuth2TokenFamily existing = findTokenFamily(trimmed);
        Duration retention = resolveFamilyRetention(existing, null);

        redisTemplate.execute(
                OAuth2RedisLuaScripts.REVOKE_FAMILY_SCRIPT,
                List.of(familyRevokedKey(trimmed), familyAtsKey(trimmed), familyRtsKey(trimmed)),
                prefix,
                String.valueOf(Math.max(1L, retention.getSeconds()))
        );

        if (existing != null) {
            if (!existing.isRevoked()) {
                redisTemplate.opsForValue().set(
                        familyKey(trimmed),
                        OAuth2RedisJsonCodec.encodeTokenFamily(existing.withRevoked(effectiveRevokedAt)),
                        retention
                );
            }
            redisTemplate.opsForSet().remove(
                    subjectFamiliesKey(existing.getSubjectId(), existing.getTenantId()),
                    trimmed
            );
        }
    }

    @Override
    public OAuth2RefreshRotateResult rotateRefreshToken(String oldRefreshTokenHash,
                                                          String clientId,
                                                          OAuth2AccessToken newAccessToken,
                                                          Duration accessTokenTtl,
                                                          OAuth2RefreshToken newRefreshToken,
                                                          Duration refreshTokenTtl,
                                                          Instant now) {
        if (oldRefreshTokenHash == null || oldRefreshTokenHash.isBlank()
                || clientId == null || clientId.isBlank()) {
            return OAuth2RefreshRotateResult.notFoundOrExpired();
        }
        String trimmedOldHash = oldRefreshTokenHash.trim();
        String stateRaw = redisTemplate.opsForValue().get(refreshTokenStateKey(trimmedOldHash));
        if (stateRaw == null || stateRaw.isBlank()) {
            return OAuth2RefreshRotateResult.notFoundOrExpired();
        }

        ParsedRtState parsedState = parseRtState(stateRaw);
        if (parsedState == null || parsedState.familyId() == null) {
            return OAuth2RefreshRotateResult.notFoundOrExpired();
        }
        if (!clientId.equals(parsedState.clientId())) {
            return OAuth2RefreshRotateResult.clientMismatch();
        }

        String familyId = parsedState.familyId();
        OAuth2TokenFamily family = findTokenFamily(familyId);
        Duration retention = resolveFamilyRetention(family, null);
        Instant effectiveNow = now != null ? now : clock.instant();

        String rotatedOldStateVal = "ROTATED|"
                + encodePipeField(familyId) + "|"
                + encodePipeField(parsedState.clientId()) + "|"
                + encodePipeField(parsedState.subjectId()) + "|"
                + encodePipeField(parsedState.tenantId()) + "|"
                + parsedState.expiresAtMillis() + "|"
                + parsedState.maxExpiresAtMillis();

        String newAtHash = newAccessToken != null ? newAccessToken.getTokenHash() : "";
        String newAtJson = newAccessToken != null ? OAuth2RedisJsonCodec.encodeAccessToken(newAccessToken) : "";
        long newAtTtlSec = newAccessToken != null
                ? Math.max(1L, normalizeTtl(accessTokenTtl, Duration.ofMinutes(30)).getSeconds()) : 1L;
        String newAtKey = newAccessToken != null ? accessTokenKey(newAtHash) : noopPlaceholderKey("at");

        String newRtHash = newRefreshToken != null ? newRefreshToken.getTokenHash() : "";
        String newRtJson = newRefreshToken != null ? OAuth2RedisJsonCodec.encodeRefreshToken(newRefreshToken) : "";
        String newRtStateVal = newRefreshToken != null
                ? formatRtState("ACTIVE", newRefreshToken, parsedState.maxExpiresAtMillis()) : "";
        long newRtTtlSec = newRefreshToken != null
                ? Math.max(1L, normalizeTtl(refreshTokenTtl, Duration.ofDays(7)).getSeconds()) : 1L;
        String newRtKey = newRefreshToken != null ? refreshTokenKey(newRtHash) : noopPlaceholderKey("rt");
        String newRtStateKey = newRefreshToken != null ? refreshTokenStateKey(newRtHash) : noopPlaceholderKey("rtstate");

        String scriptResult = redisTemplate.execute(
                OAuth2RedisLuaScripts.ROTATE_REFRESH_TOKEN_SCRIPT,
                List.of(
                        refreshTokenKey(trimmedOldHash),
                        refreshTokenStateKey(trimmedOldHash),
                        familyRevokedKey(familyId),
                        familyAtsKey(familyId),
                        familyRtsKey(familyId),
                        newAtKey,
                        newRtKey,
                        newRtStateKey
                ),
                String.valueOf(effectiveNow.toEpochMilli()),
                String.valueOf(Math.max(1L, retention.getSeconds())),
                prefix,
                newAtHash,
                newAtJson,
                String.valueOf(newAtTtlSec),
                newRtHash,
                newRtJson,
                newRtStateVal,
                String.valueOf(newRtTtlSec),
                rotatedOldStateVal
        );

        if (scriptResult == null || "NOT_FOUND".equals(scriptResult)) {
            return OAuth2RefreshRotateResult.notFoundOrExpired();
        }
        if ("REUSE_DETECTED".equals(scriptResult)) {
            if (family != null && !family.isRevoked()) {
                redisTemplate.opsForValue().set(
                        familyKey(familyId),
                        OAuth2RedisJsonCodec.encodeTokenFamily(family.withRevoked(effectiveNow)),
                        retention
                );
            }
            redisTemplate.opsForSet().remove(
                    subjectFamiliesKey(parsedState.subjectId(), parsedState.tenantId()),
                    familyId
            );
            return OAuth2RefreshRotateResult.reuseDetected(
                    familyId,
                    parsedState.clientId(),
                    parsedState.subjectId(),
                    parsedState.tenantId()
            );
        }
        if ("FAMILY_EXPIRED".equals(scriptResult)) {
            return OAuth2RefreshRotateResult.familyExpired(family);
        }
        if (scriptResult.startsWith("ROTATED\n")) {
            String oldRtJson = scriptResult.substring("ROTATED\n".length());
            OAuth2RefreshToken oldRt = OAuth2RedisJsonCodec.decodeRefreshToken(oldRtJson);
            OAuth2TokenFamily updatedFamily = family;
            if (family != null && newRefreshToken != null) {
                updatedFamily = OAuth2TokenFamily.builder()
                        .familyId(family.getFamilyId())
                        .clientId(family.getClientId())
                        .subjectId(family.getSubjectId())
                        .tenantId(family.getTenantId())
                        .scopes(family.getScopes())
                        .currentRefreshTokenHash(newRefreshToken.getTokenHash())
                        .issuedAt(family.getIssuedAt())
                        .maxExpiresAt(family.getMaxExpiresAt())
                        .revoked(false)
                        .build();
                if (!isFamilyRevoked(familyId)) {
                    redisTemplate.opsForValue().set(
                            familyKey(familyId),
                            OAuth2RedisJsonCodec.encodeTokenFamily(updatedFamily),
                            retention
                    );
                }
            }
            return OAuth2RefreshRotateResult.rotated(oldRt, updatedFamily);
        }
        return OAuth2RefreshRotateResult.notFoundOrExpired();
    }

    @Override
    public int revokeTokenFamiliesBySubject(String subjectId, String tenantId, String clientId, Instant revokedAt) {
        if (subjectId == null || subjectId.isBlank()) {
            return 0;
        }
        String trimmedSubject = subjectId.trim();
        String trimmedClient = (clientId != null && !clientId.isBlank()) ? clientId.trim() : null;
        Instant effectiveRevokedAt = revokedAt != null ? revokedAt : clock.instant();
        String subKey = subjectFamiliesKey(trimmedSubject, tenantId);

        Set<String> familyIds = redisTemplate.opsForSet().members(subKey);
        if (familyIds == null || familyIds.isEmpty()) {
            return 0;
        }

        List<String> snapshot = new ArrayList<>(familyIds);
        int revokedCount = 0;
        for (String famId : snapshot) {
            if (famId == null || famId.isBlank()) {
                continue;
            }
            OAuth2TokenFamily family = findTokenFamily(famId);
            if (family == null) {
                redisTemplate.opsForSet().remove(subKey, famId);
                continue;
            }
            if (trimmedClient == null || trimmedClient.equals(family.getClientId())) {
                boolean alreadyRevoked = family.isRevoked();
                revokeTokenFamily(famId, effectiveRevokedAt);
                if (!alreadyRevoked) {
                    revokedCount++;
                }
            }
        }
        return revokedCount;
    }

    private boolean isFamilyRevoked(String familyId) {
        if (familyId == null || familyId.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.hasKey(familyRevokedKey(familyId.trim())));
    }

    private Duration resolveFamilyRetention(OAuth2TokenFamily family, Duration requestedTtl) {
        if (requestedTtl != null && !requestedTtl.isNegative() && !requestedTtl.isZero()) {
            return requestedTtl;
        }
        if (family != null && family.getMaxExpiresAt() != null) {
            Duration remaining = Duration.between(clock.instant(), family.getMaxExpiresAt());
            if (!remaining.isNegative() && !remaining.isZero()) {
                return remaining;
            }
            return Duration.ofMinutes(1);
        }
        return DEFAULT_FAMILY_RETENTION;
    }

    private String formatRtState(String status, OAuth2RefreshToken token, long maxExpiresMs) {
        return status + "|"
                + encodePipeField(token.getFamilyId()) + "|"
                + encodePipeField(token.getClientId()) + "|"
                + encodePipeField(token.getSubjectId()) + "|"
                + encodePipeField(token.getTenantId()) + "|"
                + token.getExpiresAt().toEpochMilli() + "|"
                + maxExpiresMs;
    }

    private static ParsedRtState parseRtState(String raw) {
        String[] parts = raw.split("\\|", -1);
        if (parts.length < 7) {
            return null;
        }
        try {
            return new ParsedRtState(
                    parts[0],
                    decodePipeField(parts[1]),
                    decodePipeField(parts[2]),
                    decodePipeField(parts[3]),
                    decodePipeField(parts[4]),
                    Long.parseLong(parts[5]),
                    Long.parseLong(parts[6])
            );
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String encodePipeField(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return CryptoUtil.encodeBase64Url(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodePipeField(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return null;
        }
        return new String(CryptoUtil.decodeBase64Url(encoded), StandardCharsets.UTF_8);
    }

    private static Duration normalizeTtl(Duration ttl, Duration fallback) {
        return (ttl != null && !ttl.isNegative() && !ttl.isZero()) ? ttl : fallback;
    }

    private static String normalizePrefix(String keyPrefix) {
        String base = (keyPrefix != null && !keyPrefix.isBlank()) ? keyPrefix.trim() : "ateng:oauth2:";
        return base.endsWith(":") ? base : (base + ":");
    }

    private String accessTokenKey(String hash) {
        return prefix + "at:" + hash;
    }

    private String authRequestKey(String hash) {
        return prefix + "authreq:" + hash;
    }

    private String authCodeKey(String hash) {
        return prefix + "code:" + hash;
    }

    private String usedAuthCodeKey(String hash) {
        return prefix + "code:used:" + hash;
    }

    private String refreshTokenKey(String hash) {
        return prefix + "rt:" + hash;
    }

    private String refreshTokenStateKey(String hash) {
        return prefix + "rt:state:" + hash;
    }

    private String familyKey(String familyId) {
        return prefix + "family:" + familyId;
    }

    private String familyRevokedKey(String familyId) {
        return prefix + "family:revoked:" + familyId;
    }

    private String familyAtsKey(String familyId) {
        return prefix + "family:ats:" + familyId;
    }

    private String familyRtsKey(String familyId) {
        return prefix + "family:rts:" + familyId;
    }

    private String subjectFamiliesKey(String subjectId, String tenantId) {
        String tenantSeg = (tenantId != null && !tenantId.isBlank())
                ? encodePipeField(tenantId.trim()) : DEFAULT_TENANT_SEGMENT;
        return prefix + "sub:families:" + tenantSeg + ":" + encodePipeField(subjectId);
    }

    private String noopPlaceholderKey(String kind) {
        return prefix + "noop:" + kind;
    }

    private record ParsedRtState(
            String status,
            String familyId,
            String clientId,
            String subjectId,
            String tenantId,
            long expiresAtMillis,
            long maxExpiresAtMillis
    ) {
    }
}
