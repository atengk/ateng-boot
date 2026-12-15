package io.github.atengk.boot.oauth2.server;

import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2CodeConsumeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2ConsentRecord;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshRotateResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.store.InMemoryOAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.store.InMemoryOAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.store.RedisOAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.store.RedisOAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2TokenGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 内存有界实现与 Redis Lua 原子实现双模同构外部契约测试
 * 复用同一套读写、TTL、多租户同意隔离、单次授权码重放自毁、并发 RT 零宽限轮换断言，
 * 并显式断言零 {@code KEYS *} 禁用保护。
 *
 * @author Ateng
 * @since 2026-12-14
 */
class OAuth2RedisAndMemoryDualStoreContractTest {

    @Test
    void shouldSatisfySameContractAndConcurrencyGuaranteesAcrossMemoryAndRedisLuaStores() throws Exception {
        ContractClock memoryClock = new ContractClock();
        OAuth2TokenStore memoryTokenStore = new InMemoryOAuth2TokenStore(10_000L, memoryClock);
        OAuth2ConsentStore memoryConsentStore = new InMemoryOAuth2ConsentStore(10_000L, memoryClock);
        verifyDualStoreContract(memoryTokenStore, memoryConsentStore, memoryClock);

        ContractClock redisClock = new ContractClock();
        InMemoryLuaStringRedisTemplate redisTemplate = new InMemoryLuaStringRedisTemplate(redisClock);
        OAuth2TokenStore redisTokenStore = new RedisOAuth2TokenStore(redisTemplate, "ateng:oauth2:", redisClock);
        OAuth2ConsentStore redisConsentStore = new RedisOAuth2ConsentStore(redisTemplate, "ateng:oauth2:", redisClock);
        verifyDualStoreContract(redisTokenStore, redisConsentStore, redisClock);
    }

    private void verifyDualStoreContract(OAuth2TokenStore tokenStore,
                                         OAuth2ConsentStore consentStore,
                                         ContractClock clock) throws Exception {
        Instant now = clock.instant();

        // 1. AuthorizationRequest 探测与一次性消费
        String reqHash = OAuth2TokenGenerator.hashToken("req-1");
        tokenStore.saveAuthorizationRequest(OAuth2AuthorizationRequest.builder()
                .requestHash(reqHash)
                .clientId("c1")
                .redirectUri("https://app.example.com/cb")
                .requestedScopes(Set.of("openid"))
                .createdAt(now)
                .expiresAt(now.plusSeconds(60))
                .build(), Duration.ofSeconds(60));
        assertThat(tokenStore.findAuthorizationRequestByHash(reqHash)).isNotNull();
        assertThat(tokenStore.consumeAuthorizationRequestByHash(reqHash)).isNotNull();
        assertThat(tokenStore.consumeAuthorizationRequestByHash(reqHash)).isNull();

        // 2. AuthorizationCode 一次消费 + 重放探测标记
        String codeHash = OAuth2TokenGenerator.hashToken("code-1");
        tokenStore.saveAuthorizationCode(OAuth2AuthorizationCode.builder()
                .codeHash(codeHash)
                .familyId("fam-code-1")
                .clientId("c1")
                .redirectUri("https://app.example.com/cb")
                .subjectId("u1")
                .scopes(Set.of("openid"))
                .issuedAt(now)
                .expiresAt(now.plusSeconds(120))
                .build(), Duration.ofSeconds(120));
        OAuth2CodeConsumeResult firstConsume = tokenStore.consumeAuthorizationCodeByHash(codeHash, Duration.ofMinutes(5));
        assertThat(firstConsume.status()).isEqualTo(OAuth2CodeConsumeResult.Status.VALID);
        OAuth2CodeConsumeResult replayConsume = tokenStore.consumeAuthorizationCodeByHash(codeHash, Duration.ofMinutes(5));
        assertThat(replayConsume.status()).isEqualTo(OAuth2CodeConsumeResult.Status.REPLAYED);
        assertThat(replayConsume.replayedFamilyId()).isEqualTo("fam-code-1");

        // 3. Refresh Token 零宽限原子轮换 + 并发 Reuse Detection 自毁整族
        String familyId = "fam-rt-race";
        String rtHash1 = OAuth2TokenGenerator.hashToken("rt-race-1");
        String atHash1 = OAuth2TokenGenerator.hashToken("at-race-1");

        tokenStore.saveTokenFamily(OAuth2TokenFamily.builder()
                .familyId(familyId)
                .clientId("c1")
                .subjectId("u1")
                .tenantId("t1")
                .scopes(Set.of("openid", "profile"))
                .currentRefreshTokenHash(rtHash1)
                .issuedAt(now)
                .maxExpiresAt(now.plusSeconds(3600))
                .revoked(false)
                .build(), Duration.ofSeconds(3600));
        tokenStore.saveRefreshToken(OAuth2RefreshToken.builder()
                .tokenHash(rtHash1)
                .familyId(familyId)
                .clientId("c1")
                .subjectId("u1")
                .tenantId("t1")
                .scopes(Set.of("openid", "profile"))
                .authTime(now)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .rotated(false)
                .build(), Duration.ofSeconds(600));
        tokenStore.saveAccessToken(OAuth2AccessToken.builder()
                .tokenHash(atHash1)
                .clientId("c1")
                .subjectId("u1")
                .tenantId("t1")
                .grantType(OAuth2GrantType.AUTHORIZATION_CODE)
                .scopes(Set.of("openid", "profile"))
                .familyId(familyId)
                .issuedAt(now)
                .expiresAt(now.plusSeconds(300))
                .build(), Duration.ofSeconds(300));

        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<RotateAttempt>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                String newAtHash = OAuth2TokenGenerator.hashToken("new-at-" + idx);
                String newRtHash = OAuth2TokenGenerator.hashToken("new-rt-" + idx);
                OAuth2AccessToken newAt = OAuth2AccessToken.builder()
                        .tokenHash(newAtHash)
                        .clientId("c1")
                        .subjectId("u1")
                        .tenantId("t1")
                        .grantType(OAuth2GrantType.REFRESH_TOKEN)
                        .scopes(Set.of("openid"))
                        .familyId(familyId)
                        .issuedAt(now)
                        .expiresAt(now.plusSeconds(300))
                        .build();
                OAuth2RefreshToken newRt = OAuth2RefreshToken.builder()
                        .tokenHash(newRtHash)
                        .familyId(familyId)
                        .clientId("c1")
                        .subjectId("u1")
                        .tenantId("t1")
                        .scopes(Set.of("openid"))
                        .authTime(now)
                        .issuedAt(now)
                        .expiresAt(now.plusSeconds(600))
                        .rotated(false)
                        .build();
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                OAuth2RefreshRotateResult res = tokenStore.rotateRefreshToken(
                        rtHash1, "c1", newAt, Duration.ofSeconds(300), newRt, Duration.ofSeconds(600), now);
                return new RotateAttempt(res.status(), newAtHash, newRtHash);
            }));
        }
        ready.await(5, TimeUnit.SECONDS);
        start.countDown();

        int rotatedCount = 0;
        int reuseCount = 0;
        String winnerAtHash = null;
        String winnerRtHash = null;
        for (Future<RotateAttempt> future : futures) {
            RotateAttempt attempt = future.get(10, TimeUnit.SECONDS);
            if (attempt.status() == OAuth2RefreshRotateResult.Status.ROTATED) {
                rotatedCount++;
                winnerAtHash = attempt.atHash();
                winnerRtHash = attempt.rtHash();
            } else if (attempt.status() == OAuth2RefreshRotateResult.Status.REUSE_DETECTED) {
                reuseCount++;
            }
        }
        pool.shutdownNow();

        assertThat(rotatedCount).isEqualTo(1);
        assertThat(reuseCount).isEqualTo(threads - 1);
        assertThat(tokenStore.findTokenFamily(familyId).isRevoked()).isTrue();
        assertThat(tokenStore.findAccessTokenByHash(winnerAtHash)).isNull();
        assertThat(tokenStore.findRefreshTokenByHash(winnerRtHash)).isNull();

        // 4. 按主体与客户端维度批量吊销（验证 TARGET_CLIENT 与 ALL_CLIENTS）
        String famC1 = "fam-sub-c1";
        String famC2 = "fam-sub-c2";
        tokenStore.saveTokenFamily(OAuth2TokenFamily.builder()
                .familyId(famC1).clientId("c1").subjectId("u2").tenantId("t1")
                .scopes(Set.of("openid")).issuedAt(now).build(), Duration.ofMinutes(30));
        tokenStore.saveTokenFamily(OAuth2TokenFamily.builder()
                .familyId(famC2).clientId("c2").subjectId("u2").tenantId("t1")
                .scopes(Set.of("openid")).issuedAt(now).build(), Duration.ofMinutes(30));
        int singleRevoked = tokenStore.revokeTokenFamiliesBySubject("u2", "t1", "c1", now);
        assertThat(singleRevoked).isEqualTo(1);
        assertThat(tokenStore.findTokenFamily(famC1).isRevoked()).isTrue();
        assertThat(tokenStore.findTokenFamily(famC2).isRevoked()).isFalse();

        int remainingRevoked = tokenStore.revokeTokenFamiliesBySubject("u2", "t1", null, now);
        assertThat(remainingRevoked).isEqualTo(1);
        assertThat(tokenStore.findTokenFamily(famC2).isRevoked()).isTrue();

        // 4.1 跨租户同主体分桶隔离（模拟共享客户端 client.tenantId="0" 为不同业务租户签发家族）
        String famBizAC1 = "fam-ct-a-c1";
        String famBizAC2 = "fam-ct-a-c2";
        String famBizBC1 = "fam-ct-b-c1";
        String famBizBC2 = "fam-ct-b-c2";
        String famDefaultC1 = "fam-ct-0-c1";
        String atBizAC1 = OAuth2TokenGenerator.hashToken("at-ct-a-c1");
        String rtBizAC1 = OAuth2TokenGenerator.hashToken("rt-ct-a-c1");
        String atBizAC2 = OAuth2TokenGenerator.hashToken("at-ct-a-c2");
        String atBizBC1 = OAuth2TokenGenerator.hashToken("at-ct-b-c1");
        String rtBizBC1 = OAuth2TokenGenerator.hashToken("rt-ct-b-c1");

        saveFamilyWithTokens(tokenStore, famBizAC1, "c1", "u-cross", "t-biz-a", atBizAC1, rtBizAC1, now);
        saveFamilyWithTokens(tokenStore, famBizAC2, "c2", "u-cross", "t-biz-a", atBizAC2, null, now);
        saveFamilyWithTokens(tokenStore, famBizBC1, "c1", "u-cross", "t-biz-b", atBizBC1, rtBizBC1, now);
        saveFamilyWithTokens(tokenStore, famBizBC2, "c2", "u-cross", "t-biz-b", null, null, now);
        saveFamilyWithTokens(tokenStore, famDefaultC1, "c1", "u-cross", "0", null, null, now);

        // TARGET_CLIENT：仅吊销 t-biz-a/c1 及其 AT/RT
        assertThat(tokenStore.revokeTokenFamiliesBySubject("u-cross", "t-biz-a", "c1", now)).isEqualTo(1);
        assertThat(tokenStore.findTokenFamily(famBizAC1).isRevoked()).isTrue();
        assertThat(tokenStore.findAccessTokenByHash(atBizAC1)).isNull();
        assertThat(tokenStore.findRefreshTokenByHash(rtBizAC1)).isNull();
        assertThat(tokenStore.findTokenFamily(famBizAC2).isRevoked()).isFalse();
        assertThat(tokenStore.findAccessTokenByHash(atBizAC2)).isNotNull();
        assertThat(tokenStore.findTokenFamily(famBizBC1).isRevoked()).isFalse();
        assertThat(tokenStore.findAccessTokenByHash(atBizBC1)).isNotNull();
        assertThat(tokenStore.findRefreshTokenByHash(rtBizBC1)).isNotNull();
        assertThat(tokenStore.findTokenFamily(famBizBC2).isRevoked()).isFalse();
        assertThat(tokenStore.findTokenFamily(famDefaultC1).isRevoked()).isFalse();

        // ALL_CLIENTS：仅吊销 t-biz-a 剩余家族 famBizAC2，绝不误伤 t-biz-b 与默认租户 0
        assertThat(tokenStore.revokeTokenFamiliesBySubject("u-cross", "t-biz-a", null, now)).isEqualTo(1);
        assertThat(tokenStore.findTokenFamily(famBizAC2).isRevoked()).isTrue();
        assertThat(tokenStore.findAccessTokenByHash(atBizAC2)).isNull();
        assertThat(tokenStore.findTokenFamily(famBizBC1).isRevoked()).isFalse();
        assertThat(tokenStore.findTokenFamily(famBizBC2).isRevoked()).isFalse();
        assertThat(tokenStore.findTokenFamily(famDefaultC1).isRevoked()).isFalse();

        // 5. ConsentStore 多租户隔离与 TTL 过期
        consentStore.saveConsent(OAuth2ConsentRecord.builder()
                .subjectId("u1")
                .tenantId("t1")
                .clientId("c1")
                .grantedScopes(Set.of("openid", "profile"))
                .grantedAt(now)
                .expiresAt(now.plusSeconds(30))
                .build());
        assertThat(consentStore.findConsent("u1", "t1", "c1")).isNotNull();
        assertThat(consentStore.findConsent("u1", "t2", "c1")).isNull();
        clock.advanceSeconds(35);
        assertThat(consentStore.findConsent("u1", "t1", "c1")).isNull();
    }

    private static void saveFamilyWithTokens(OAuth2TokenStore tokenStore,
                                             String familyId,
                                             String clientId,
                                             String subjectId,
                                             String tenantId,
                                             String atHash,
                                             String rtHash,
                                             Instant now) {
        tokenStore.saveTokenFamily(OAuth2TokenFamily.builder()
                .familyId(familyId).clientId(clientId).subjectId(subjectId).tenantId(tenantId)
                .scopes(Set.of("openid")).currentRefreshTokenHash(rtHash)
                .issuedAt(now).maxExpiresAt(now.plusSeconds(3600)).revoked(false)
                .build(), Duration.ofSeconds(3600));
        if (atHash != null) {
            tokenStore.saveAccessToken(OAuth2AccessToken.builder()
                    .tokenHash(atHash).clientId(clientId).subjectId(subjectId).tenantId(tenantId)
                    .grantType(OAuth2GrantType.AUTHORIZATION_CODE).scopes(Set.of("openid"))
                    .familyId(familyId).issuedAt(now).expiresAt(now.plusSeconds(1800))
                    .build(), Duration.ofSeconds(1800));
        }
        if (rtHash != null) {
            tokenStore.saveRefreshToken(OAuth2RefreshToken.builder()
                    .tokenHash(rtHash).familyId(familyId).clientId(clientId).subjectId(subjectId).tenantId(tenantId)
                    .scopes(Set.of("openid")).authTime(now).issuedAt(now).expiresAt(now.plusSeconds(3600))
                    .rotated(false).build(), Duration.ofSeconds(3600));
        }
    }

    private record RotateAttempt(OAuth2RefreshRotateResult.Status status, String atHash, String rtHash) {
    }

    static final class ContractClock extends Clock {
        private final AtomicReference<Instant> current = new AtomicReference<>(Instant.parse("2026-12-14T10:00:00Z"));

        void advanceSeconds(long seconds) {
            current.updateAndGet(now -> now.plusSeconds(seconds));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }

    /**
     * 纯内存原子语义 {@link StringRedisTemplate} 仿真器（基于 {@link ReentrantLock} 与显式 {@code KEYS *} 禁用保护）
     */
    static final class InMemoryLuaStringRedisTemplate extends StringRedisTemplate {

        private final ReentrantLock lock = new ReentrantLock();
        private final Clock clock;
        private final Map<String, StringValueEntry> strings = new HashMap<>();
        private final Map<String, SetValueEntry> sets = new HashMap<>();

        private final ValueOperations<String, String> valueOpsProxy;
        private final SetOperations<String, String> setOpsProxy;

        InMemoryLuaStringRedisTemplate(Clock clock) {
            this.clock = clock;
            this.valueOpsProxy = createValueOpsProxy();
            this.setOpsProxy = createSetOpsProxy();
        }

        @Override
        public Set<String> keys(String pattern) {
            throw new AssertionError("Forbidden Redis KEYS * command invoked with pattern: " + pattern);
        }

        @Override
        public ValueOperations<String, String> opsForValue() {
            return valueOpsProxy;
        }

        @Override
        public SetOperations<String, String> opsForSet() {
            return setOpsProxy;
        }

        @Override
        public Boolean hasKey(String key) {
            lock.lock();
            try {
                pruneIfExpiredLocked(key);
                return strings.containsKey(key) || sets.containsKey(key);
            } finally {
                lock.unlock();
            }
        }

        @Override
        public Boolean delete(String key) {
            lock.lock();
            try {
                boolean removedStr = strings.remove(key) != null;
                boolean removedSet = sets.remove(key) != null;
                return removedStr || removedSet;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public Long delete(Collection<String> keys) {
            lock.lock();
            try {
                long count = 0;
                for (String k : keys) {
                    if (Boolean.TRUE.equals(delete(k))) {
                        count++;
                    }
                }
                return count;
            } finally {
                lock.unlock();
            }
        }

        @Override
        public Boolean expire(String key, Duration timeout) {
            lock.lock();
            try {
                long expMs = clock.millis() + timeout.toMillis();
                StringValueEntry str = strings.get(key);
                if (str != null) {
                    strings.put(key, new StringValueEntry(str.value(), expMs));
                    return true;
                }
                SetValueEntry set = sets.get(key);
                if (set != null) {
                    sets.put(key, new SetValueEntry(set.values(), expMs));
                    return true;
                }
                return false;
            } finally {
                lock.unlock();
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            String lua = script.getScriptAsString();
            lock.lock();
            try {
                if (lua.contains("code:used") || lua.contains("REPLAYED\\n")) {
                    return (T) execConsumeCodeLua(keys, args);
                }
                if (lua.contains("FAMILY_EXPIRED")) {
                    return (T) execRotateRtLua(keys, args);
                }
                if (lua.contains("REVOKED")) {
                    return (T) execRevokeFamilyLua(keys, args);
                }
                throw new UnsupportedOperationException("Unsupported Lua script in test stub");
            } finally {
                lock.unlock();
            }
        }

        private String execConsumeCodeLua(List<String> keys, Object... args) {
            String codeKey = keys.get(0);
            String usedKey = keys.get(1);
            long markerSec = Long.parseLong(String.valueOf(args[0]));
            pruneIfExpiredLocked(codeKey);
            StringValueEntry rawEntry = strings.remove(codeKey);
            if (rawEntry != null) {
                String raw = rawEntry.value();
                int nl = raw.indexOf('\n');
                String meta = nl >= 0 ? raw.substring(0, nl) : "";
                strings.put(usedKey, new StringValueEntry(meta, clock.millis() + markerSec * 1000L));
                return "VALID\n" + raw;
            }
            pruneIfExpiredLocked(usedKey);
            StringValueEntry usedEntry = strings.get(usedKey);
            if (usedEntry != null) {
                return "REPLAYED\n" + usedEntry.value();
            }
            return "NOT_FOUND";
        }

        private String execRotateRtLua(List<String> keys, Object... args) {
            String oldRtKey = keys.get(0);
            String oldRtStateKey = keys.get(1);
            String famRevokedKey = keys.get(2);
            String famAtsKey = keys.get(3);
            String famRtsKey = keys.get(4);
            String newAtKey = keys.get(5);
            String newRtKey = keys.get(6);
            String newRtStateKey = keys.get(7);

            long nowMs = Long.parseLong(String.valueOf(args[0]));
            long retentionSec = Long.parseLong(String.valueOf(args[1]));
            String prefix = String.valueOf(args[2]);
            String newAtHash = String.valueOf(args[3]);
            String newAtJson = String.valueOf(args[4]);
            long newAtTtlSec = Long.parseLong(String.valueOf(args[5]));
            String newRtHash = String.valueOf(args[6]);
            String newRtJson = String.valueOf(args[7]);
            String newRtStateVal = String.valueOf(args[8]);
            long newRtTtlSec = Long.parseLong(String.valueOf(args[9]));
            String rotatedOldStateVal = String.valueOf(args[10]);

            pruneIfExpiredLocked(oldRtStateKey);
            StringValueEntry stateEntry = strings.get(oldRtStateKey);
            if (stateEntry == null) {
                return "NOT_FOUND";
            }
            pruneIfExpiredLocked(famRevokedKey);
            StringValueEntry revokedEntry = strings.get(famRevokedKey);
            String stateVal = stateEntry.value();
            String[] stateParts = stateVal.split("\\|", -1);
            String statusStr = stateParts[0];
            if ((revokedEntry != null && "1".equals(revokedEntry.value()))
                    || "ROTATED".equals(statusStr) || "REVOKED".equals(statusStr)) {
                cascadeRevokeInLuaLocked(famRevokedKey, famAtsKey, famRtsKey, prefix, retentionSec);
                return "REUSE_DETECTED";
            }
            long expMs = Long.parseLong(stateParts[5]);
            long maxExpMs = Long.parseLong(stateParts[6]);
            if (nowMs >= expMs) {
                strings.remove(oldRtKey);
                strings.remove(oldRtStateKey);
                return "NOT_FOUND";
            }
            if (maxExpMs > 0 && nowMs >= maxExpMs) {
                return "FAMILY_EXPIRED";
            }
            pruneIfExpiredLocked(oldRtKey);
            StringValueEntry oldRtEntry = strings.remove(oldRtKey);
            if (oldRtEntry == null) {
                return "NOT_FOUND";
            }
            long retMs = clock.millis() + retentionSec * 1000L;
            strings.put(oldRtStateKey, new StringValueEntry(rotatedOldStateVal, retMs));
            if (!newAtHash.isEmpty() && !newAtJson.isEmpty()) {
                strings.put(newAtKey, new StringValueEntry(newAtJson, clock.millis() + newAtTtlSec * 1000L));
                saddLocked(famAtsKey, newAtHash, retMs);
            }
            if (!newRtHash.isEmpty() && !newRtJson.isEmpty()) {
                strings.put(newRtKey, new StringValueEntry(newRtJson, clock.millis() + newRtTtlSec * 1000L));
                strings.put(newRtStateKey, new StringValueEntry(newRtStateVal, retMs));
                saddLocked(famRtsKey, newRtHash, retMs);
            }
            return "ROTATED\n" + oldRtEntry.value();
        }

        private String execRevokeFamilyLua(List<String> keys, Object... args) {
            String prefix = String.valueOf(args[0]);
            long retentionSec = Long.parseLong(String.valueOf(args[1]));
            cascadeRevokeInLuaLocked(keys.get(0), keys.get(1), keys.get(2), prefix, retentionSec);
            return "OK";
        }

        private void cascadeRevokeInLuaLocked(String famRevokedKey,
                                              String famAtsKey,
                                              String famRtsKey,
                                              String prefix,
                                              long retentionSec) {
            long retMs = clock.millis() + retentionSec * 1000L;
            strings.put(famRevokedKey, new StringValueEntry("1", retMs));
            SetValueEntry ats = sets.remove(famAtsKey);
            if (ats != null) {
                for (String h : ats.values()) {
                    strings.remove(prefix + "at:" + h);
                }
            }
            SetValueEntry rts = sets.remove(famRtsKey);
            if (rts != null) {
                for (String h : rts.values()) {
                    strings.remove(prefix + "rt:" + h);
                    String stKey = prefix + "rt:state:" + h;
                    StringValueEntry st = strings.get(stKey);
                    if (st != null) {
                        int pipe = st.value().indexOf('|');
                        if (pipe > 0) {
                            strings.put(stKey, new StringValueEntry("REVOKED" + st.value().substring(pipe), retMs));
                        }
                    }
                }
            }
        }

        private void saddLocked(String key, String value, long expMs) {
            SetValueEntry existing = sets.get(key);
            Set<String> set = existing != null ? new LinkedHashSet<>(existing.values()) : new LinkedHashSet<>();
            set.add(value);
            sets.put(key, new SetValueEntry(set, expMs));
        }

        private void pruneIfExpiredLocked(String key) {
            long nowMs = clock.millis();
            StringValueEntry s = strings.get(key);
            if (s != null && s.expiresAtMillis() > 0 && nowMs >= s.expiresAtMillis()) {
                strings.remove(key);
            }
            SetValueEntry set = sets.get(key);
            if (set != null && set.expiresAtMillis() > 0 && nowMs >= set.expiresAtMillis()) {
                sets.remove(key);
            }
        }

        @SuppressWarnings("unchecked")
        private ValueOperations<String, String> createValueOpsProxy() {
            return (ValueOperations<String, String>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        lock.lock();
                        try {
                            if ("get".equals(name) && args.length == 1) {
                                String k = String.valueOf(args[0]);
                                pruneIfExpiredLocked(k);
                                StringValueEntry e = strings.get(k);
                                return e != null ? e.value() : null;
                            }
                            if ("getAndDelete".equals(name) && args.length == 1) {
                                String k = String.valueOf(args[0]);
                                pruneIfExpiredLocked(k);
                                StringValueEntry e = strings.remove(k);
                                return e != null ? e.value() : null;
                            }
                            if ("set".equals(name) && args.length == 2) {
                                String k = String.valueOf(args[0]);
                                String v = String.valueOf(args[1]);
                                strings.put(k, new StringValueEntry(v, -1L));
                                return null;
                            }
                            if ("set".equals(name) && args.length == 3 && args[2] instanceof Duration d) {
                                String k = String.valueOf(args[0]);
                                String v = String.valueOf(args[1]);
                                strings.put(k, new StringValueEntry(v, clock.millis() + d.toMillis()));
                                return null;
                            }
                        } finally {
                            lock.unlock();
                        }
                        throw new UnsupportedOperationException("Unsupported ValueOperations method: " + name);
                    }
            );
        }

        @SuppressWarnings("unchecked")
        private SetOperations<String, String> createSetOpsProxy() {
            return (SetOperations<String, String>) Proxy.newProxyInstance(
                    SetOperations.class.getClassLoader(),
                    new Class<?>[]{SetOperations.class},
                    (proxy, method, args) -> {
                        String name = method.getName();
                        lock.lock();
                        try {
                            if ("add".equals(name) && args.length == 2 && args[1] instanceof String[] vals) {
                                String k = String.valueOf(args[0]);
                                pruneIfExpiredLocked(k);
                                SetValueEntry existing = sets.get(k);
                                Set<String> set = existing != null
                                        ? new LinkedHashSet<>(existing.values()) : new LinkedHashSet<>();
                                long added = 0;
                                for (String val : vals) {
                                    if (set.add(val)) {
                                        added++;
                                    }
                                }
                                sets.put(k, new SetValueEntry(set, existing != null ? existing.expiresAtMillis() : -1L));
                                return added;
                            }
                            if ("members".equals(name) && args.length == 1) {
                                String k = String.valueOf(args[0]);
                                pruneIfExpiredLocked(k);
                                SetValueEntry existing = sets.get(k);
                                return existing != null
                                        ? Collections.unmodifiableSet(new LinkedHashSet<>(existing.values()))
                                        : Collections.emptySet();
                            }
                            if ("remove".equals(name) && args.length == 2 && args[1] instanceof Object[] vals) {
                                String k = String.valueOf(args[0]);
                                SetValueEntry existing = sets.get(k);
                                if (existing == null) {
                                    return 0L;
                                }
                                Set<String> set = new LinkedHashSet<>(existing.values());
                                long removed = 0;
                                for (Object val : vals) {
                                    if (set.remove(val)) {
                                        removed++;
                                    }
                                }
                                if (set.isEmpty()) {
                                    sets.remove(k);
                                } else {
                                    sets.put(k, new SetValueEntry(set, existing.expiresAtMillis()));
                                }
                                return removed;
                            }
                        } finally {
                            lock.unlock();
                        }
                        throw new UnsupportedOperationException("Unsupported SetOperations method: " + name);
                    }
            );
        }

        private record StringValueEntry(String value, long expiresAtMillis) {
        }

        private record SetValueEntry(Set<String> values, long expiresAtMillis) {
        }
    }
}
