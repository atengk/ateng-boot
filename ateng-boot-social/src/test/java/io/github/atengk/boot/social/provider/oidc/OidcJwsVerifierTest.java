package io.github.atengk.boot.social.provider.oidc;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.exception.SocialOidcTokenException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * OidcJwsVerifier 九种非对称 JWS 白名单与协议声明对抗单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class OidcJwsVerifierTest {

    private final OidcJwsVerifier verifier = new OidcJwsVerifier();

    @Test
    @DisplayName("逐一验签白名单全部 9 种非对称算法: RS256/384/512、PS256/384/512 与 ES256/384/512")
    void testVerifyAllNineWhitelistedAsymmetricAlgorithms() {
        KeyPair rsaPair = OidcTestKeyHelper.generateRsaKeyPair();
        KeyPair ec256Pair = OidcTestKeyHelper.generateEcKeyPair("secp256r1");
        KeyPair ec384Pair = OidcTestKeyHelper.generateEcKeyPair("secp384r1");
        KeyPair ec521Pair = OidcTestKeyHelper.generateEcKeyPair("secp521r1");

        OidcJwkSet jwkSet = OidcJwkSet.parse(Map.of("keys", List.of(
                OidcTestKeyHelper.toRsaJwk("rsa_k", (RSAPublicKey) rsaPair.getPublic(), null, "sig"),
                OidcTestKeyHelper.toEcJwk("ec256_k", "P-256", (ECPublicKey) ec256Pair.getPublic(), "ES256"),
                OidcTestKeyHelper.toEcJwk("ec384_k", "P-384", (ECPublicKey) ec384Pair.getPublic(), "ES384"),
                OidcTestKeyHelper.toEcJwk("ec521_k", "P-521", (ECPublicKey) ec521Pair.getPublic(), "ES512"),
                // 非签名用途公钥应被安全忽略而不影响集合加载
                OidcTestKeyHelper.toRsaJwk("enc_ignored", (RSAPublicKey) rsaPair.getPublic(), "RSA-OAEP", "enc")
        )));

        assertThat(jwkSet.size()).isEqualTo(4);
        assertThat(jwkSet.containsKid("enc_ignored")).isFalse();

        Map<String, Object> claims = Map.of(
                "iss", "https://idp.example.com",
                "sub", "u_1001",
                "aud", "oidc_client_01",
                "exp", 1_700_000_600L
        );

        for (String alg : List.of("RS256", "RS384", "RS512", "PS256", "PS384", "PS512")) {
            String jwt = OidcTestKeyHelper.signJwt(alg, "rsa_k", claims, rsaPair.getPrivate());
            OidcJwsVerifier.ParsedJwt parsed = verifier.parseJwt(jwt);
            assertThat(verifier.verifySignature(parsed, jwkSet))
                    .isEqualTo(OidcJwsVerifier.VerifyOutcome.VERIFIED);
        }

        Map<String, KeyPair> ecCases = Map.of(
                "ES256", ec256Pair,
                "ES384", ec384Pair,
                "ES512", ec521Pair
        );
        Map<String, String> ecKids = Map.of(
                "ES256", "ec256_k",
                "ES384", "ec384_k",
                "ES512", "ec521_k"
        );
        for (Map.Entry<String, KeyPair> entry : ecCases.entrySet()) {
            String alg = entry.getKey();
            String jwt = OidcTestKeyHelper.signJwt(alg, ecKids.get(alg), claims, entry.getValue().getPrivate());
            OidcJwsVerifier.ParsedJwt parsed = verifier.parseJwt(jwt);
            assertThat(verifier.verifySignature(parsed, jwkSet))
                    .isEqualTo(OidcJwsVerifier.VerifyOutcome.VERIFIED);
        }
    }

    @Test
    @DisplayName("无条件拒绝 alg=none、对称 HS256/384/512、畸形 JWT 及篡改载荷并抛出 7012")
    void testRejectForbiddenAlgorithmsAndTamperedTokens() {
        Map<String, Object> claims = Map.of(
                "iss", "https://idp.example.com",
                "sub", "attacker",
                "aud", "client_1",
                "exp", 1_700_000_600L
        );

        for (String algNone : List.of("none", "None", "NONE")) {
            assertThatThrownBy(() -> verifier.parseJwt(OidcTestKeyHelper.unsignedNoneJwt(algNone, claims, true)))
                    .isInstanceOf(SocialOidcTokenException.class)
                    .satisfies(ex -> assertThat(((SocialOidcTokenException) ex).getResultCode().getCode()).isEqualTo(7012));
            assertThatThrownBy(() -> verifier.parseJwt(OidcTestKeyHelper.unsignedNoneJwt(algNone, claims, false)))
                    .isInstanceOf(SocialOidcTokenException.class);
        }

        for (String hsAlg : List.of("HS256", "HS384", "HS512")) {
            String hmacJwt = OidcTestKeyHelper.signHmacJwt(hsAlg, "rsa_k", claims, "shared_secret_123456");
            assertThatThrownBy(() -> verifier.parseJwt(hmacJwt))
                    .isInstanceOf(SocialOidcTokenException.class)
                    .satisfies(ex -> assertThat(((SocialOidcTokenException) ex).getResultCode().getCode()).isEqualTo(7012));
        }

        assertThatThrownBy(() -> verifier.parseJwt("invalid.only_two_parts"))
                .isInstanceOf(SocialOidcTokenException.class);

        KeyPair rsaPair = OidcTestKeyHelper.generateRsaKeyPair();
        OidcJwkSet jwkSet = OidcJwkSet.parse(Map.of("keys", List.of(
                OidcTestKeyHelper.toRsaJwk("k1", (RSAPublicKey) rsaPair.getPublic(), "RS256", "sig")
        )));
        String validJwt = OidcTestKeyHelper.signJwt("RS256", "k1", claims, rsaPair.getPrivate());
        String[] segments = validJwt.split("\\.");
        Map<String, Object> tamperedClaims = new LinkedHashMap<>(claims);
        tamperedClaims.put("sub", "admin");
        String tamperedPayload = CryptoUtil.encodeBase64Url(
                JsonUtil.toJsonString(tamperedClaims).getBytes(StandardCharsets.UTF_8));
        String tamperedJwt = segments[0] + "." + tamperedPayload + "." + segments[2];

        OidcJwsVerifier.ParsedJwt parsedTampered = verifier.parseJwt(tamperedJwt);
        assertThat(verifier.verifySignature(parsedTampered, jwkSet))
                .isEqualTo(OidcJwsVerifier.VerifyOutcome.SIGNATURE_INVALID);
    }

    @Test
    @DisplayName("严格校对 iss、aud/azp、exp/nbf 时钟偏移与恒定时间 nonce")
    void testVerifyClaimsAndClockSkewBoundaries() {
        Instant fixedNow = Instant.ofEpochSecond(1_700_000_000L);
        Clock fixedClock = Clock.fixed(fixedNow, ZoneOffset.UTC);

        Map<String, Object> validMultiAudClaims = new LinkedHashMap<>();
        validMultiAudClaims.put("iss", "https://idp.example.com");
        validMultiAudClaims.put("sub", "sub_001");
        validMultiAudClaims.put("aud", List.of("client_a", "other_api"));
        validMultiAudClaims.put("azp", "client_a");
        validMultiAudClaims.put("exp", 1_699_999_950L);
        validMultiAudClaims.put("nbf", 1_700_000_050L);
        validMultiAudClaims.put("nonce", "nonce_expected_123");

        // 在 60s clockSkew 容忍范围内合法
        verifier.verifyClaims(validMultiAudClaims, "https://idp.example.com", "client_a",
                "nonce_expected_123", Duration.ofSeconds(60), fixedClock);

        // 缩短 clockSkew 至 30s 则触发过期阻断
        assertThatThrownBy(() -> verifier.verifyClaims(validMultiAudClaims, "https://idp.example.com",
                "client_a", "nonce_expected_123", Duration.ofSeconds(30), fixedClock))
                .isInstanceOf(SocialOidcTokenException.class);

        // 多值 aud 缺少 azp 或 azp 不匹配立即阻断
        Map<String, Object> missingAzp = new LinkedHashMap<>(validMultiAudClaims);
        missingAzp.remove("azp");
        missingAzp.put("exp", 1_700_000_600L);
        missingAzp.put("nbf", 1_699_999_900L);
        assertThatThrownBy(() -> verifier.verifyClaims(missingAzp, "https://idp.example.com",
                "client_a", "nonce_expected_123", Duration.ofSeconds(60), fixedClock))
                .isInstanceOf(SocialOidcTokenException.class);

        // nonce 不匹配阻断
        assertThatThrownBy(() -> verifier.verifyClaims(validMultiAudClaims, "https://idp.example.com",
                "client_a", "wrong_nonce", Duration.ofSeconds(60), fixedClock))
                .isInstanceOf(SocialOidcTokenException.class);
    }
}
