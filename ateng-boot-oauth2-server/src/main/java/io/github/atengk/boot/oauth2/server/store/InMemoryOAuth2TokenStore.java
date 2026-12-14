package io.github.atengk.boot.oauth2.server.store;

import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2CodeConsumeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2BoundedTtlStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于 {@link OAuth2BoundedTtlStore} 与 {@link ReentrantLock} 的虚拟线程安全默认内存令牌存储实现
 * <p>
 * 以严格摘要键托管访问令牌、待决授权请求、一次性授权码与刷新令牌；内置 {@code codeHash} 已消费重放窗口追踪，
 * 并在检测到重放或外部吊销时通过内存家族索引 {@code O(k)} 级联自毁整个令牌家族下全部活跃令牌。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryOAuth2TokenStore implements OAuth2TokenStore {

    private static final Duration DEFAULT_FAMILY_RETENTION = Duration.ofDays(30);

    private final long maxLocalEntries;
    private final Clock clock;
    private final OAuth2BoundedTtlStore<OAuth2AccessToken> accessTokenStore;
    private final OAuth2BoundedTtlStore<OAuth2AuthorizationRequest> authRequestStore;
    private final OAuth2BoundedTtlStore<OAuth2AuthorizationCode> authCodeStore;
    private final OAuth2BoundedTtlStore<ConsumedCodeMarker> consumedCodeMarkerStore;
    private final OAuth2BoundedTtlStore<OAuth2RefreshToken> refreshTokenStore;
    private final OAuth2BoundedTtlStore<OAuth2TokenFamily> tokenFamilyStore;
    private final OAuth2BoundedTtlStore<Instant> revokedFamilyStore;

    private final ReentrantLock codeConsumeLock = new ReentrantLock();
    private final ReentrantLock familyLock = new ReentrantLock();
    private final Map<String, FamilyTokens> familyIndex = new LinkedHashMap<>(64, 0.75f, true);

    public InMemoryOAuth2TokenStore() {
        this(100_000L, Clock.systemUTC());
    }

    public InMemoryOAuth2TokenStore(long maxLocalEntries, Clock clock) {
        this.maxLocalEntries = maxLocalEntries > 0 ? maxLocalEntries : 100_000L;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.accessTokenStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, Duration.ofMinutes(30), this.clock);
        this.authRequestStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, Duration.ofMinutes(5), this.clock);
        this.authCodeStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, Duration.ofMinutes(5), this.clock);
        this.consumedCodeMarkerStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, Duration.ofMinutes(5), this.clock);
        this.refreshTokenStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, Duration.ofDays(7), this.clock);
        this.tokenFamilyStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, DEFAULT_FAMILY_RETENTION, this.clock);
        this.revokedFamilyStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, DEFAULT_FAMILY_RETENTION, this.clock);
    }

    @Override
    public void saveAccessToken(OAuth2AccessToken accessToken, Duration ttl) {
        if (accessToken == null) {
            return;
        }
        String familyId = accessToken.getFamilyId();
        if (familyId == null) {
            accessTokenStore.put(accessToken.getTokenHash(), accessToken, ttl);
            return;
        }
        familyLock.lock();
        try {
            if (isFamilyRevokedLocked(familyId)) {
                return;
            }
            accessTokenStore.put(accessToken.getTokenHash(), accessToken, ttl);
            getOrCreateFamilyTokensLocked(familyId).accessTokenHashes.add(accessToken.getTokenHash());
        } finally {
            familyLock.unlock();
        }
    }

    @Override
    public OAuth2AccessToken findAccessTokenByHash(String tokenHash) {
        OAuth2AccessToken token = accessTokenStore.get(tokenHash);
        if (token == null) {
            return null;
        }
        if (token.isExpired(clock.instant())) {
            accessTokenStore.remove(tokenHash);
            return null;
        }
        if (token.getFamilyId() != null && isFamilyRevoked(token.getFamilyId())) {
            accessTokenStore.remove(tokenHash);
            return null;
        }
        return token;
    }

    @Override
    public void deleteAccessTokenByHash(String tokenHash) {
        OAuth2AccessToken existing = accessTokenStore.consume(tokenHash);
        if (existing != null && existing.getFamilyId() != null) {
            familyLock.lock();
            try {
                FamilyTokens tokens = familyIndex.get(existing.getFamilyId());
                if (tokens != null) {
                    tokens.accessTokenHashes.remove(tokenHash);
                }
            } finally {
                familyLock.unlock();
            }
        }
    }

    @Override
    public void saveAuthorizationRequest(OAuth2AuthorizationRequest request, Duration ttl) {
        if (request == null) {
            return;
        }
        authRequestStore.put(request.getRequestHash(), request, ttl);
    }

    @Override
    public OAuth2AuthorizationRequest findAuthorizationRequestByHash(String requestHash) {
        OAuth2AuthorizationRequest request = authRequestStore.get(requestHash);
        if (request == null) {
            return null;
        }
        if (request.isExpired(clock.instant())) {
            authRequestStore.remove(requestHash);
            return null;
        }
        return request;
    }

    @Override
    public OAuth2AuthorizationRequest consumeAuthorizationRequestByHash(String requestHash) {
        OAuth2AuthorizationRequest request = authRequestStore.consume(requestHash);
        if (request == null || request.isExpired(clock.instant())) {
            return null;
        }
        return request;
    }

    @Override
    public void saveAuthorizationCode(OAuth2AuthorizationCode authorizationCode, Duration ttl) {
        if (authorizationCode == null) {
            return;
        }
        authCodeStore.put(authorizationCode.getCodeHash(), authorizationCode, ttl);
    }

    @Override
    public OAuth2CodeConsumeResult consumeAuthorizationCodeByHash(String codeHash, Duration replayMarkerTtl) {
        if (codeHash == null || codeHash.isBlank()) {
            return OAuth2CodeConsumeResult.notFound();
        }
        codeConsumeLock.lock();
        try {
            OAuth2AuthorizationCode code = authCodeStore.consume(codeHash);
            if (code != null) {
                Duration effectiveMarkerTtl = (replayMarkerTtl != null
                        && !replayMarkerTtl.isNegative() && !replayMarkerTtl.isZero())
                        ? replayMarkerTtl : Duration.ofMinutes(5);
                consumedCodeMarkerStore.put(
                        codeHash,
                        new ConsumedCodeMarker(code.getFamilyId(), code.getClientId(), code.getSubjectId()),
                        effectiveMarkerTtl
                );
                if (code.isExpired(clock.instant())) {
                    return OAuth2CodeConsumeResult.notFound();
                }
                return OAuth2CodeConsumeResult.valid(code);
            }
            ConsumedCodeMarker replay = consumedCodeMarkerStore.get(codeHash);
            if (replay != null) {
                return OAuth2CodeConsumeResult.replayed(
                        replay.familyId(), replay.clientId(), replay.subjectId());
            }
            return OAuth2CodeConsumeResult.notFound();
        } finally {
            codeConsumeLock.unlock();
        }
    }

    @Override
    public void saveRefreshToken(OAuth2RefreshToken refreshToken, Duration ttl) {
        if (refreshToken == null) {
            return;
        }
        familyLock.lock();
        try {
            if (isFamilyRevokedLocked(refreshToken.getFamilyId())) {
                return;
            }
            refreshTokenStore.put(refreshToken.getTokenHash(), refreshToken, ttl);
            getOrCreateFamilyTokensLocked(refreshToken.getFamilyId()).refreshTokenHashes.add(refreshToken.getTokenHash());
        } finally {
            familyLock.unlock();
        }
    }

    @Override
    public OAuth2RefreshToken findRefreshTokenByHash(String tokenHash) {
        OAuth2RefreshToken token = refreshTokenStore.get(tokenHash);
        if (token == null) {
            return null;
        }
        if (token.isExpired(clock.instant())) {
            refreshTokenStore.remove(tokenHash);
            return null;
        }
        if (isFamilyRevoked(token.getFamilyId())) {
            refreshTokenStore.remove(tokenHash);
            return null;
        }
        return token;
    }

    @Override
    public void saveTokenFamily(OAuth2TokenFamily family, Duration ttl) {
        if (family == null) {
            return;
        }
        Duration effectiveTtl = resolveFamilyTtl(family, ttl);
        familyLock.lock();
        try {
            tokenFamilyStore.put(family.getFamilyId(), family, effectiveTtl);
            if (family.isRevoked()) {
                revokedFamilyStore.put(
                        family.getFamilyId(),
                        family.getRevokedAt() != null ? family.getRevokedAt() : clock.instant(),
                        effectiveTtl
                );
            }
        } finally {
            familyLock.unlock();
        }
    }

    @Override
    public OAuth2TokenFamily findTokenFamily(String familyId) {
        if (familyId == null || familyId.isBlank()) {
            return null;
        }
        return tokenFamilyStore.get(familyId.trim());
    }

    @Override
    public void revokeTokenFamily(String familyId, Instant revokedAt) {
        if (familyId == null || familyId.isBlank()) {
            return;
        }
        String trimmedId = familyId.trim();
        Instant effectiveRevokedAt = revokedAt != null ? revokedAt : clock.instant();
        familyLock.lock();
        try {
            OAuth2TokenFamily existing = tokenFamilyStore.get(trimmedId);
            Duration retention = resolveFamilyTtl(existing, null);
            revokedFamilyStore.put(trimmedId, effectiveRevokedAt, retention);
            if (existing != null && !existing.isRevoked()) {
                tokenFamilyStore.put(trimmedId, existing.withRevoked(effectiveRevokedAt), retention);
            }
            FamilyTokens tokens = familyIndex.remove(trimmedId);
            if (tokens != null) {
                for (String atHash : tokens.accessTokenHashes) {
                    accessTokenStore.remove(atHash);
                }
                for (String rtHash : tokens.refreshTokenHashes) {
                    refreshTokenStore.remove(rtHash);
                }
            }
        } finally {
            familyLock.unlock();
        }
    }

    private boolean isFamilyRevoked(String familyId) {
        if (familyId == null || familyId.isBlank()) {
            return false;
        }
        familyLock.lock();
        try {
            return isFamilyRevokedLocked(familyId.trim());
        } finally {
            familyLock.unlock();
        }
    }

    private boolean isFamilyRevokedLocked(String familyId) {
        if (revokedFamilyStore.get(familyId) != null) {
            return true;
        }
        OAuth2TokenFamily family = tokenFamilyStore.get(familyId);
        return family != null && family.isRevoked();
    }

    private FamilyTokens getOrCreateFamilyTokensLocked(String familyId) {
        FamilyTokens existing = familyIndex.get(familyId);
        if (existing != null) {
            return existing;
        }
        while (familyIndex.size() >= maxLocalEntries) {
            Iterator<Map.Entry<String, FamilyTokens>> it = familyIndex.entrySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        FamilyTokens created = new FamilyTokens();
        familyIndex.put(familyId, created);
        return created;
    }

    private Duration resolveFamilyTtl(OAuth2TokenFamily family, Duration requestedTtl) {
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

    private record ConsumedCodeMarker(String familyId, String clientId, String subjectId) {
    }

    private static final class FamilyTokens {
        private final Set<String> accessTokenHashes = new LinkedHashSet<>();
        private final Set<String> refreshTokenHashes = new LinkedHashSet<>();
    }
}
