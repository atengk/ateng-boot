package io.github.atengk.boot.core.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 密码学原语与格式校验对抗性加固测试
 * 覆盖 {@link Sm2Util}、{@link RsaUtil}、{@link CryptoUtil}、{@link PasswordUtil}、{@link RandomUtil} 与 {@link ValidatorUtil}
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("密码学原语与校验安全加固对抗性测试")
class CoreCryptoHardeningTest {

    @Test
    @DisplayName("Sm2Util 严格 X.509/PKCS#8 OID 校验（拒绝 P-256 曲线）、兼容旧版裸 PEM、掩码 toString 及 DER 畸形防御")
    void shouldHardenSm2KeyParsingDerAndToString() throws Exception {
        Sm2Util.Sm2KeyPair keyPair = Sm2Util.generateKeyPair();

        // 1. toString 绝对不泄露私钥十六进制
        assertThat(keyPair.toString())
                .doesNotContain(keyPair.privateKeyHex())
                .contains("***");

        // 2. 标准 PEM 编码输出带 sm2p256v1 OID 的 X.509 SPKI (91B) 与 PKCS#8 (67B) 且可往返还原
        String pubPem = Sm2Util.encodePublicKeyToPem(keyPair.publicKey());
        String priPem = Sm2Util.encodePrivateKeyToPem(keyPair.privateKey());
        assertThat(Sm2Util.parsePublicKey(pubPem)).isEqualTo(keyPair.publicKey());
        assertThat(Sm2Util.parsePrivateKey(priPem)).isEqualTo(keyPair.privateKey());

        // 3. 向后兼容旧版裸 65B/32B PEM 解析
        String legacyPubPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(keyPair.publicKey().toUncompressedBytes())
                + "\n-----END PUBLIC KEY-----";
        String legacyPriPem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getEncoder().encodeToString(HexUtil.decodeHex(keyPair.privateKeyHex()))
                + "\n-----END PRIVATE KEY-----";
        assertThat(Sm2Util.parsePublicKey(legacyPubPem)).isEqualTo(keyPair.publicKey());
        assertThat(Sm2Util.parsePrivateKey(legacyPriPem)).isEqualTo(keyPair.privateKey());

        // 4. 严格拒绝 NIST P-256 (secp256r1) X.509/PKCS#8 密钥混用为 SM2 密钥
        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair p256Pair = ecGen.generateKeyPair();
        String p256PubPem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getEncoder().encodeToString(p256Pair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";
        String p256PriPem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getEncoder().encodeToString(p256Pair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----";
        assertThatThrownBy(() -> Sm2Util.parsePublicKey(p256PubPem))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Sm2Util.parsePrivateKey(p256PriPem))
                .isInstanceOf(IllegalArgumentException.class);

        // 5. 超长 userId (> 8191 字节 ENTLA 溢出) 快速失败
        byte[] oversizedUserId = new byte[8192];
        assertThatThrownBy(() -> Sm2Util.sign("msg".getBytes(StandardCharsets.UTF_8), keyPair.privateKey(), oversizedUserId))
                .isInstanceOf(IllegalArgumentException.class);

        // 6. 拒绝 DER 签名尾随脏字节与非最短长度编码
        byte[] validSig = Sm2Util.sign("hello-sm2".getBytes(StandardCharsets.UTF_8), keyPair.privateKey());
        byte[] trailingSig = new byte[validSig.length + 1];
        System.arraycopy(validSig, 0, trailingSig, 0, validSig.length);
        trailingSig[validSig.length] = 0x00;
        assertThat(Sm2Util.verify("hello-sm2".getBytes(StandardCharsets.UTF_8), trailingSig, keyPair.publicKey())).isFalse();

        // 7. Sm2Point 拒绝超出素域范围 [0, P-1] 的坐标
        assertThatThrownBy(() -> new Sm2Util.Sm2Point(BigInteger.valueOf(-1), BigInteger.ONE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("RsaUtil 拒绝弱密钥(<2048位)与非法 JWK 参数，正常支持 2048 位 JWK 往返与 RFC 7638 kid")
    void shouldHardenRsaKeySizeAndJwkValidation() throws Exception {
        assertThatThrownBy(() -> RsaUtil.generateKeyPair(1024))
                .isInstanceOf(IllegalArgumentException.class);

        KeyPair pair = RsaUtil.generateKeyPair(2048);
        Map<String, Object> jwk = RsaUtil.toJwkMap((RSAPublicKey) pair.getPublic(), "key-2026", RsaUtil.JWK_USE_SIG, RsaUtil.JWK_ALG_RS256);
        assertThat(jwk).containsEntry("kty", "RSA").containsEntry("kid", "key-2026");
        assertThat(RsaUtil.parsePublicKeyFromJwk(jwk).getEncoded()).isEqualTo(pair.getPublic().getEncoded());
        assertThat(RsaUtil.computeJwkThumbprint(pair.getPublic())).hasSize(43);

        // 拒绝带非法填充 '=' 的 JWK 参数或过弱公钥指数 e=1
        Map<String, Object> badJwk = new LinkedHashMap<>(jwk);
        badJwk.put("e", "AQAB==");
        assertThatThrownBy(() -> RsaUtil.parsePublicKeyFromJwk(badJwk))
                .isInstanceOf(IllegalArgumentException.class);

        Map<String, Object> weakExpJwk = new LinkedHashMap<>(jwk);
        weakExpJwk.put("e", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[]{0x01}));
        assertThatThrownBy(() -> RsaUtil.parsePublicKeyFromJwk(weakExpJwk))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("CryptoUtil 严格要求 GCM IV >= 12 字节防止短 Nonce 削弱认证标签")
    void shouldRejectShortGcmIv() {
        byte[] key = CryptoUtil.generateKey(256);
        byte[] shortIv = new byte[8];
        assertThatThrownBy(() -> CryptoUtil.encryptGcm("secret", key, shortIv))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CryptoUtil.decryptGcm("AAAA", key, shortIv))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("RandomUtil randomLong 极值防溢出与 CSPRNG secure* 全套件校验")
    void shouldSupportExtremeRandomLongAndCsprngSuite() {
        long extreme = RandomUtil.randomLong(Long.MIN_VALUE, Long.MAX_VALUE);
        assertThat(extreme).isBetween(Long.MIN_VALUE, Long.MAX_VALUE);
        assertThat(RandomUtil.randomLong(Long.MAX_VALUE, Long.MAX_VALUE)).isEqualTo(Long.MAX_VALUE);
        assertThat(RandomUtil.randomLong(Long.MIN_VALUE, Long.MIN_VALUE)).isEqualTo(Long.MIN_VALUE);

        assertThat(RandomUtil.secureRandomNumbers(8)).matches("^[0-9]{8}$");
        assertThat(RandomUtil.secureRandomString(16)).matches("^[0-9a-zA-Z]{16}$");
        assertThat(RandomUtil.secureRandomBytes(32)).hasSize(32);
        assertThat(RandomUtil.secureRandomHex(16)).matches("^[0-9a-f]{32}$");
        assertThat(RandomUtil.secureTokenBase64Url(32)).matches("^[A-Za-z0-9_-]{43}$");
    }

    @Test
    @DisplayName("ValidatorUtil 拦截八进制前导零 IPv4、非法身份证省级码与全角数字、恶意 URL 并支持严格 IPv6")
    void shouldHardenValidatorRules() {
        // 拒绝八进制前导零 IPv4（防 SSRF 绕过）
        assertThat(ValidatorUtil.isIpv4("0127.0.0.1")).isFalse();
        assertThat(ValidatorUtil.isIpv4("192.168.01.1")).isFalse();
        assertThat(ValidatorUtil.isIpv4("192.168.0.1")).isTrue();

        // 严格 IPv6（禁止过多组与非法压缩）
        assertThat(ValidatorUtil.isIpv6("2001:db8::1")).isTrue();
        assertThat(ValidatorUtil.isIpv6("::1")).isTrue();
        assertThat(ValidatorUtil.isIpv6("2001:::1")).isFalse();
        assertThat(ValidatorUtil.isIpv6("1:2:3:4:5:6:7:8:9")).isFalse();

        // 身份证省级码校验（99 为非法省码）与全角数字拦截
        assertThat(ValidatorUtil.isIdCard("11010519491231002X")).isTrue();
        assertThat(ValidatorUtil.isIdCard("99010519491231002X")).isFalse();
        assertThat(ValidatorUtil.isIdCard("１１０１０５１９４９１２３１００２X")).isFalse();

        // URL 严格协议与主机校验
        assertThat(ValidatorUtil.isUrl("https://api.example.com:8443/v1/orders?id=1")).isTrue();
        assertThat(ValidatorUtil.isUrl("http://")).isFalse();
        assertThat(ValidatorUtil.isUrl("https://evil.com/path with space")).isFalse();
    }
}
