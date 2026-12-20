package io.github.atengk.boot.oauth2.server;

import io.github.atengk.boot.core.util.RsaUtil;
import io.github.atengk.boot.oauth2.server.crypto.LocalRsaJwsKeyManager;
import io.github.atengk.boot.oauth2.server.enums.OAuth2KeyStatus;
import io.github.atengk.boot.oauth2.server.model.OAuth2SigningKey;
import io.github.atengk.boot.oauth2.server.support.OAuth2IdTokenVerifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link OAuth2IdTokenVerifier} 验签与可选租户声明提取单元测试
 *
 * @author Ateng
 * @since 2026-12-15
 */
class OAuth2IdTokenVerifierTest {

    private static final String ISSUER = "https://auth.example.com";
    private static final String CLIENT_ID = "shared-spa";

    @Test
    void shouldExtractStringTenantClaimWithDefaultAndCustomNames() {
        LocalRsaJwsKeyManager keyManager = createActiveKeyManager();
        Instant now = Instant.parse("2026-12-15T10:00:00Z");

        String jws = signIdToken(keyManager, baseClaims(now), Map.of(
                "tenant_id", "  tenant-biz-a  ",
                "org_tenant_id", "org-42"
        ));

        OAuth2IdTokenVerifier.VerifiedIdTokenHint defaultHint = OAuth2IdTokenVerifier.verifyIdTokenHint(
                jws, ISSUER, CLIENT_ID, keyManager);
        assertThat(defaultHint.subjectId()).isEqualTo("user-1001");
        assertThat(defaultHint.clientId()).isEqualTo(CLIENT_ID);
        assertThat(defaultHint.audiences()).containsExactly(CLIENT_ID);
        assertThat(defaultHint.issuer()).isEqualTo(ISSUER);
        assertThat(defaultHint.tenantId()).isEqualTo("tenant-biz-a");

        OAuth2IdTokenVerifier.VerifiedIdTokenHint customHint = OAuth2IdTokenVerifier.verifyIdTokenHint(
                jws, ISSUER, CLIENT_ID, keyManager, "  org_tenant_id  ");
        assertThat(customHint.tenantId()).isEqualTo("org-42");
    }

    @Test
    void shouldConvertExactIntegerClaimsToDecimalString() {
        LocalRsaJwsKeyManager keyManager = createActiveKeyManager();
        Instant now = Instant.parse("2026-12-15T10:00:00Z");

        String intJws = signIdToken(keyManager, baseClaims(now), Map.of("tenant_id", 10086));
        assertThat(OAuth2IdTokenVerifier.verifyIdTokenHint(intJws, ISSUER, CLIENT_ID, keyManager).tenantId())
                .isEqualTo("10086");

        String longJws = signIdToken(keyManager, baseClaims(now), Map.of("tenant_id", 9007199254740993L));
        assertThat(OAuth2IdTokenVerifier.verifyIdTokenHint(longJws, ISSUER, CLIENT_ID, keyManager).tenantId())
                .isEqualTo("9007199254740993");

        String bigIntJws = signIdToken(keyManager, baseClaims(now),
                Map.of("tenant_id", new BigInteger("123456789012345678901234567890")));
        assertThat(OAuth2IdTokenVerifier.verifyIdTokenHint(bigIntJws, ISSUER, CLIENT_ID, keyManager).tenantId())
                .isEqualTo("123456789012345678901234567890");
    }

    @Test
    void shouldTolerateBlankMissingAndUnsupportedClaimTypes() {
        LocalRsaJwsKeyManager keyManager = createActiveKeyManager();
        Instant now = Instant.parse("2026-12-15T10:00:00Z");

        String missingJws = signIdToken(keyManager, baseClaims(now), Map.of());
        assertThat(OAuth2IdTokenVerifier.verifyIdTokenHint(missingJws, ISSUER, CLIENT_ID, keyManager).tenantId())
                .isNull();

        List<Object> ignoredValues = List.of(
                "",
                "   ",
                12.34d,
                true,
                List.of("tenant-a"),
                Map.of("id", "tenant-a")
        );
        for (Object value : ignoredValues) {
            String jws = signIdToken(keyManager, baseClaims(now), Map.of("tenant_id", value));
            assertThat(OAuth2IdTokenVerifier.verifyIdTokenHint(jws, ISSUER, CLIENT_ID, keyManager).tenantId())
                    .as("value=%s", value)
                    .isNull();
        }
    }

    @Test
    void shouldDisableTenantExtractionWhenClaimNameIsNullOrBlank() {
        LocalRsaJwsKeyManager keyManager = createActiveKeyManager();
        Instant now = Instant.parse("2026-12-15T10:00:00Z");
        String jws = signIdToken(keyManager, baseClaims(now), Map.of("tenant_id", "tenant-biz-a"));

        assertThat(OAuth2IdTokenVerifier.verifyIdTokenHint(jws, ISSUER, CLIENT_ID, keyManager, null).tenantId())
                .isNull();
        assertThat(OAuth2IdTokenVerifier.verifyIdTokenHint(jws, ISSUER, CLIENT_ID, keyManager, "   ").tenantId())
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"iss", "sub", "aud", "azp", "exp", "iat", "auth_time", "nonce", "at_hash"})
    void shouldRejectReservedProtocolClaimNames(String reservedClaim) {
        LocalRsaJwsKeyManager keyManager = createActiveKeyManager();
        Instant now = Instant.parse("2026-12-15T10:00:00Z");
        String jws = signIdToken(keyManager, baseClaims(now), Map.of());

        assertThat(OAuth2IdTokenVerifier.isReservedProtocolClaim(reservedClaim)).isTrue();
        assertThatThrownBy(() -> OAuth2IdTokenVerifier.verifyIdTokenHint(
                jws, ISSUER, CLIENT_ID, keyManager, reservedClaim))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(reservedClaim);
    }

    @Test
    void shouldPreserveFourArgConstructorAndVerifyExpiredHintWithRetiredKey() {
        OAuth2IdTokenVerifier.VerifiedIdTokenHint legacy = new OAuth2IdTokenVerifier.VerifiedIdTokenHint(
                "user-1001", CLIENT_ID, List.of(CLIENT_ID), ISSUER);
        assertThat(legacy.tenantId()).isNull();

        LocalRsaJwsKeyManager keyManager = createActiveKeyManager();
        Instant past = Instant.parse("2020-01-01T00:00:00Z");
        String expiredJws = signIdToken(keyManager, baseClaims(past), Map.of("tenant_id", "tenant-legacy"));

        // 轮换为新密钥，旧密钥降级为 RETIRED_VERIFY_ONLY
        KeyPair nextPair = RsaUtil.generateKeyPair();
        RSAPublicKey nextPub = (RSAPublicKey) nextPair.getPublic();
        keyManager.rotateKey(new OAuth2SigningKey(
                RsaUtil.computeJwkThumbprint(nextPub), "RS256",
                OAuth2KeyStatus.ACTIVE, nextPub, nextPair.getPrivate()
        ), true);

        OAuth2IdTokenVerifier.VerifiedIdTokenHint verified = OAuth2IdTokenVerifier.verifyIdTokenHint(
                expiredJws, ISSUER, CLIENT_ID, keyManager);
        assertThat(verified.subjectId()).isEqualTo("user-1001");
        assertThat(verified.tenantId()).isEqualTo("tenant-legacy");
    }

    private static LocalRsaJwsKeyManager createActiveKeyManager() {
        KeyPair kp = RsaUtil.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) kp.getPublic();
        OAuth2SigningKey key = new OAuth2SigningKey(
                RsaUtil.computeJwkThumbprint(pub), "RS256",
                OAuth2KeyStatus.ACTIVE, pub, kp.getPrivate()
        );
        return new LocalRsaJwsKeyManager(List.of(key));
    }

    private static Map<String, Object> baseClaims(Instant issuedAt) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", ISSUER);
        claims.put("sub", "user-1001");
        claims.put("aud", CLIENT_ID);
        claims.put("azp", CLIENT_ID);
        claims.put("iat", issuedAt.getEpochSecond());
        claims.put("exp", issuedAt.plusSeconds(3600).getEpochSecond());
        return claims;
    }

    private static String signIdToken(LocalRsaJwsKeyManager keyManager,
                                      Map<String, Object> baseClaims,
                                      Map<String, Object> extraClaims) {
        Map<String, Object> claims = new LinkedHashMap<>(baseClaims);
        claims.putAll(extraClaims);
        return keyManager.sign(null, claims);
    }
}
