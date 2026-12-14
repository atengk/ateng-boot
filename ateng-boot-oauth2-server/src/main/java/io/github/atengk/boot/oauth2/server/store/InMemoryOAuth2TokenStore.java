package io.github.atengk.boot.oauth2.server.store;

import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2CodeConsumeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshRotateResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2BoundedTtlStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于 {@link OAuth2BoundedTtlStore} 与 {@link ReentrantLock} 的虚拟线程安全默认内存令牌存储实现
 * <p>
 * 以严格 SHA-256 摘要作为键托管访问令牌、待决授权请求、一次性授权码与刷新令牌；
 * 支持授权码重放追踪、Refresh Token 零宽限原子轮换与 Reuse Detection 全家族级联自毁，
 * 以及基于主体与租户维度的跨/单客户端批量吊销。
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
    private final OAuth2BoundedTtlStore<OAuth2RefreshToken> rotatedOrRevokedRefreshTokenStore;
    private final OAuth2BoundedTtlStore<OAuth2TokenFamily> tokenFamilyStore;
    private final OAuth2BoundedTtlStore<Instant> revokedFamilyStore;

    private final ReentrantLock codeConsumeLock = new ReentrantLock();
    private final ReentrantLock familyLock = new ReentrantLock();
    private final Map<String, FamilyTokens> familyIndex = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<SubjectTenantKey, Set<String>> subjectFamiliesIndex = new LinkedHashMap<>(64, 0.75f, true);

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
        this.rotatedOrRevokedRefreshTokenStore = new OAuth2BoundedTtlStore<>(this.maxLocalEntries, DEFAULT_FAMILY_RETENTION, this.clock);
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
        if (tokenHash == null || tokenHash.isBlank()) {
            return null;
        }
        familyLock.lock();
        try {
            OAuth2RefreshToken token = refreshTokenStore.get(tokenHash);
            if (token == null) {
                return null;
            }
            if (token.isRotated() || token.isExpired(clock.instant()) || isFamilyRevokedLocked(token.getFamilyId())) {
                refreshTokenStore.remove(tokenHash);
                return null;
            }
            return token;
        } finally {
            familyLock.unlock();
        }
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
            SubjectTenantKey subjectKey = new SubjectTenantKey(
                    family.getSubjectId(), normalizeTenant(family.getTenantId()));
            if (family.isRevoked()) {
                revokedFamilyStore.put(
                        family.getFamilyId(),
                        family.getRevokedAt() != null ? family.getRevokedAt() : clock.instant(),
                        effectiveTtl
                );
                removeFromSubjectIndexLocked(subjectKey, family.getFamilyId());
            } else {
                getOrCreateSubjectFamiliesLocked(subjectKey).add(family.getFamilyId());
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
            revokeTokenFamilyLocked(trimmedId, effectiveRevokedAt);
        } finally {
            familyLock.unlock();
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
        Instant effectiveNow = now != null ? now : clock.instant();
        familyLock.lock();
        try {
            OAuth2RefreshToken activeRt = refreshTokenStore.get(oldRefreshTokenHash);
            if (activeRt == null) {
                OAuth2RefreshToken tombstone = rotatedOrRevokedRefreshTokenStore.get(oldRefreshTokenHash);
                if (tombstone == null) {
                    return OAuth2RefreshRotateResult.notFoundOrExpired();
                }
                if (!clientId.equals(tombstone.getClientId())) {
                    return OAuth2RefreshRotateResult.clientMismatch();
                }
                revokeTokenFamilyLocked(tombstone.getFamilyId(), effectiveNow);
                return OAuth2RefreshRotateResult.reuseDetected(
                        tombstone.getFamilyId(),
                        tombstone.getClientId(),
                        tombstone.getSubjectId(),
                        tombstone.getTenantId()
                );
            }

            if (activeRt.isExpired(effectiveNow)) {
                refreshTokenStore.remove(oldRefreshTokenHash);
                FamilyTokens ft = familyIndex.get(activeRt.getFamilyId());
                if (ft != null) {
                    ft.refreshTokenHashes.remove(oldRefreshTokenHash);
                }
                return OAuth2RefreshRotateResult.notFoundOrExpired();
            }

            if (!clientId.equals(activeRt.getClientId())) {
                return OAuth2RefreshRotateResult.clientMismatch();
            }

            OAuth2TokenFamily family = tokenFamilyStore.get(activeRt.getFamilyId());
            if (isFamilyRevokedLocked(activeRt.getFamilyId()) || family == null || family.isRevoked() || activeRt.isRotated()) {
                revokeTokenFamilyLocked(activeRt.getFamilyId(), effectiveNow);
                return OAuth2RefreshRotateResult.reuseDetected(
                        activeRt.getFamilyId(),
                        activeRt.getClientId(),
                        activeRt.getSubjectId(),
                        activeRt.getTenantId()
                );
            }

            if (family.isExpired(effectiveNow)) {
                return OAuth2RefreshRotateResult.familyExpired(family);
            }

            // 执行零宽限一次性轮换：销毁旧 RT、写入墓碑记录，并落地新签发 AT 与 RT
            refreshTokenStore.remove(oldRefreshTokenHash);
            FamilyTokens familyTokens = getOrCreateFamilyTokensLocked(family.getFamilyId());
            familyTokens.refreshTokenHashes.remove(oldRefreshTokenHash);

            Duration markerTtl = resolveFamilyTtl(family, null);
            rotatedOrRevokedRefreshTokenStore.put(oldRefreshTokenHash, copyAsRotated(activeRt), markerTtl);

            if (newAccessToken != null) {
                accessTokenStore.put(newAccessToken.getTokenHash(), newAccessToken, accessTokenTtl);
                familyTokens.accessTokenHashes.add(newAccessToken.getTokenHash());
            }

            OAuth2TokenFamily updatedFamily = family;
            if (newRefreshToken != null) {
                refreshTokenStore.put(newRefreshToken.getTokenHash(), newRefreshToken, refreshTokenTtl);
                familyTokens.refreshTokenHashes.add(newRefreshToken.getTokenHash());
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
                tokenFamilyStore.put(updatedFamily.getFamilyId(), updatedFamily, markerTtl);
            }

            return OAuth2RefreshRotateResult.rotated(activeRt, updatedFamily);
        } finally {
            familyLock.unlock();
        }
    }

    @Override
    public int revokeTokenFamiliesBySubject(String subjectId, String tenantId, String clientId, Instant revokedAt) {
        if (subjectId == null || subjectId.isBlank()) {
            return 0;
        }
        String trimmedSubject = subjectId.trim();
        String normalizedTenant = normalizeTenant(tenantId);
        String trimmedClient = (clientId != null && !clientId.isBlank()) ? clientId.trim() : null;
        Instant effectiveRevokedAt = revokedAt != null ? revokedAt : clock.instant();

        familyLock.lock();
        try {
            SubjectTenantKey key = new SubjectTenantKey(trimmedSubject, normalizedTenant);
            Set<String> familyIds = subjectFamiliesIndex.get(key);
            if (familyIds == null || familyIds.isEmpty()) {
                return 0;
            }
            List<String> targetIds = new ArrayList<>();
            for (String familyId : familyIds) {
                if (trimmedClient == null) {
                    targetIds.add(familyId);
                } else {
                    OAuth2TokenFamily family = tokenFamilyStore.get(familyId);
                    if (family != null && trimmedClient.equals(family.getClientId())) {
                        targetIds.add(familyId);
                    }
                }
            }
            int revokedCount = 0;
            for (String familyId : targetIds) {
                OAuth2TokenFamily existing = tokenFamilyStore.get(familyId);
                boolean alreadyRevoked = existing != null && existing.isRevoked();
                revokeTokenFamilyLocked(familyId, effectiveRevokedAt);
                if (!alreadyRevoked) {
                    revokedCount++;
                }
            }
            return revokedCount;
        } finally {
            familyLock.unlock();
        }
    }

    private void revokeTokenFamilyLocked(String familyId, Instant revokedAt) {
        OAuth2TokenFamily existing = tokenFamilyStore.get(familyId);
        Duration retention = resolveFamilyTtl(existing, null);
        revokedFamilyStore.put(familyId, revokedAt, retention);
        if (existing != null) {
            if (!existing.isRevoked()) {
                tokenFamilyStore.put(familyId, existing.withRevoked(revokedAt), retention);
            }
            removeFromSubjectIndexLocked(
                    new SubjectTenantKey(existing.getSubjectId(), normalizeTenant(existing.getTenantId())),
                    familyId
            );
        }
        FamilyTokens tokens = familyIndex.remove(familyId);
        if (tokens != null) {
            for (String atHash : tokens.accessTokenHashes) {
                accessTokenStore.remove(atHash);
            }
            for (String rtHash : tokens.refreshTokenHashes) {
                OAuth2RefreshToken rt = refreshTokenStore.consume(rtHash);
                if (rt != null) {
                    rotatedOrRevokedRefreshTokenStore.put(rtHash, copyAsRotated(rt), retention);
                }
            }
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

    private Set<String> getOrCreateSubjectFamiliesLocked(SubjectTenantKey key) {
        Set<String> existing = subjectFamiliesIndex.get(key);
        if (existing != null) {
            return existing;
        }
        while (subjectFamiliesIndex.size() >= maxLocalEntries) {
            Iterator<Map.Entry<SubjectTenantKey, Set<String>>> it = subjectFamiliesIndex.entrySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            it.next();
            it.remove();
        }
        Set<String> created = new LinkedHashSet<>();
        subjectFamiliesIndex.put(key, created);
        return created;
    }

    private void removeFromSubjectIndexLocked(SubjectTenantKey key, String familyId) {
        Set<String> ids = subjectFamiliesIndex.get(key);
        if (ids != null) {
            ids.remove(familyId);
            if (ids.isEmpty()) {
                subjectFamiliesIndex.remove(key);
            }
        }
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

    private static OAuth2RefreshToken copyAsRotated(OAuth2RefreshToken source) {
        return OAuth2RefreshToken.builder()
                .tokenHash(source.getTokenHash())
                .familyId(source.getFamilyId())
                .clientId(source.getClientId())
                .subjectId(source.getSubjectId())
                .tenantId(source.getTenantId())
                .scopes(source.getScopes())
                .authTime(source.getAuthTime())
                .issuedAt(source.getIssuedAt())
                .expiresAt(source.getExpiresAt())
                .rotated(true)
                .build();
    }

    private static String normalizeTenant(String tenantId) {
        return (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : "";
    }

    private record ConsumedCodeMarker(String familyId, String clientId, String subjectId) {
    }

    private record SubjectTenantKey(String subjectId, String tenantId) {
    }

    private static final class FamilyTokens {
        private final Set<String> accessTokenHashes = new LinkedHashSet<>();
        private final Set<String> refreshTokenHashes = new LinkedHashSet<>();
    }
}
