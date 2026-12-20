package io.github.atengk.boot.core.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link RsaUtil} 纯 JDK 原生 RSA 非对称加解密与数字签名单元测试
 *
 * @author Ateng
 * @since 2026-11-27
 */
@DisplayName("RsaUtil 非对称加解密与数字签名原语测试")
class RsaUtilTest {

    @Test
    @DisplayName("支持 2048/3072/4096 位密钥对生成并拒绝弱密钥位长")
    void shouldGenerateValidKeySizesAndRejectWeakSizes() {
        for (int size : new int[]{2048, 3072, 4096}) {
            KeyPair kp = RsaUtil.generateKeyPair(size);
            assertNotNull(kp);
            assertEquals(size, ((RSAKey) kp.getPublic()).getModulus().bitLength());
            assertEquals(size, ((RSAKey) kp.getPrivate()).getModulus().bitLength());
        }

        assertThrows(IllegalArgumentException.class, () -> RsaUtil.generateKeyPair(1024));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.generateKeyPair(512));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.generateKeyPair(0));
    }

    @Test
    @DisplayName("支持 PEM / Base64 / DER 格式 X.509 公钥与 PKCS#8 私钥互转解析，并明确拒绝 PKCS#1")
    void shouldParseAndEncodePemBase64DerKeys() {
        KeyPair kp = RsaUtil.generateKeyPair();

        String pubPem = RsaUtil.encodePublicKeyToPem(kp.getPublic());
        String priPem = RsaUtil.encodePrivateKeyToPem(kp.getPrivate());
        String pubBase64 = RsaUtil.encodePublicKeyBase64(kp.getPublic());
        String priBase64 = RsaUtil.encodePrivateKeyBase64(kp.getPrivate());

        assertTrue(pubPem.startsWith("-----BEGIN PUBLIC KEY-----"));
        assertTrue(pubPem.endsWith("-----END PUBLIC KEY-----"));
        assertTrue(priPem.startsWith("-----BEGIN PRIVATE KEY-----"));
        assertTrue(priPem.endsWith("-----END PRIVATE KEY-----"));

        PublicKey fromPemPub = RsaUtil.parsePublicKey(pubPem);
        PublicKey fromB64Pub = RsaUtil.parsePublicKey(pubBase64);
        PublicKey fromDerPub = RsaUtil.parsePublicKey(kp.getPublic().getEncoded());
        assertArrayEquals(kp.getPublic().getEncoded(), fromPemPub.getEncoded());
        assertArrayEquals(kp.getPublic().getEncoded(), fromB64Pub.getEncoded());
        assertArrayEquals(kp.getPublic().getEncoded(), fromDerPub.getEncoded());

        PrivateKey fromPemPri = RsaUtil.parsePrivateKey(priPem);
        PrivateKey fromB64Pri = RsaUtil.parsePrivateKey(priBase64);
        PrivateKey fromDerPri = RsaUtil.parsePrivateKey(kp.getPrivate().getEncoded());
        assertArrayEquals(kp.getPrivate().getEncoded(), fromPemPri.getEncoded());
        assertArrayEquals(kp.getPrivate().getEncoded(), fromB64Pri.getEncoded());
        assertArrayEquals(kp.getPrivate().getEncoded(), fromDerPri.getEncoded());

        assertNull(RsaUtil.encodePublicKeyToPem(null));
        assertNull(RsaUtil.encodePrivateKeyToPem(null));
        assertNull(RsaUtil.encodePublicKeyBase64(null));
        assertNull(RsaUtil.encodePrivateKeyBase64(null));

        // 模拟传统 OpenSSL PKCS#1 私钥头结构（合法 Base64 DER 载荷），必须抛出包含明确转换提示的异常
        String fakePkcs1 = "-----BEGIN RSA PRIVATE KEY-----\nMIIBOgIBAAJBALeFakePkcs1Payload=\n-----END RSA PRIVATE KEY-----";
        IllegalArgumentException pkcs1Ex = assertThrows(IllegalArgumentException.class,
                () -> RsaUtil.parsePrivateKey(fakePkcs1));
        assertTrue(pkcs1Ex.getMessage().contains("PKCS#1"));
        assertTrue(pkcs1Ex.getMessage().contains("PKCS#8"));
    }

    @Test
    @DisplayName("RSA-OAEP-SHA256 双向加解密、明文长度边界校验与篡改拦截")
    void shouldEncryptDecryptOaepWithBoundsAndTamperDetection() {
        KeyPair kp = RsaUtil.generateKeyPair(2048);
        String pubPem = RsaUtil.encodePublicKeyToPem(kp.getPublic());
        String priPem = RsaUtil.encodePrivateKeyToPem(kp.getPrivate());

        String plain = "{\"sessionKey\":\"sm4-aes-demo-2026\",\"scope\":\"payment\"}";
        String cipherB64 = RsaUtil.encryptOaepBase64(plain, pubPem);
        String decrypted = RsaUtil.decryptOaepBase64(cipherB64, priPem);
        assertEquals(plain, decrypted);

        // 最大允许明文长度 boundary = 256 - 66 = 190 字节
        int maxPlainBytes = RsaUtil.getOaepMaxPlaintextBytes(kp.getPublic());
        assertEquals(190, maxPlainBytes);

        byte[] maxBytes = new byte[maxPlainBytes];
        for (int i = 0; i < maxBytes.length; i++) {
            maxBytes[i] = (byte) (i & 0x7f);
        }
        byte[] maxCipher = RsaUtil.encryptOaep(maxBytes, kp.getPublic());
        assertArrayEquals(maxBytes, RsaUtil.decryptOaep(maxCipher, kp.getPrivate()));

        // 空明文 (0 字节) 合法单块
        byte[] emptyCipher = RsaUtil.encryptOaep(new byte[0], pubPem);
        assertArrayEquals(new byte[0], RsaUtil.decryptOaep(emptyCipher, priPem));

        // 超出上限 1 字节快速失败
        byte[] overBytes = new byte[maxPlainBytes + 1];
        IllegalArgumentException lenEx = assertThrows(IllegalArgumentException.class,
                () -> RsaUtil.encryptOaep(overBytes, kp.getPublic()));
        assertTrue(lenEx.getMessage().contains("190"));

        // 篡改密文或错私钥必须抛出脱敏 IllegalStateException 且保留 cause
        byte[] tamperedCipher = maxCipher.clone();
        tamperedCipher[0] ^= 0x01;
        IllegalStateException tamperEx = assertThrows(IllegalStateException.class,
                () -> RsaUtil.decryptOaep(tamperedCipher, kp.getPrivate()));
        assertNotNull(tamperEx.getCause());
        assertEquals("RSA-OAEP 解密执行失败", tamperEx.getMessage());

        KeyPair otherKp = RsaUtil.generateKeyPair(2048);
        assertThrows(IllegalStateException.class, () -> RsaUtil.decryptOaep(maxCipher, otherKp.getPrivate()));

        // 空参防御
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.encryptOaep((byte[]) null, kp.getPublic()));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.decryptOaep((byte[]) null, kp.getPrivate()));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.decryptOaep(new byte[0], kp.getPrivate()));
    }

    @Test
    @DisplayName("SHA256withRSA 与 RSASSA-PSS 数字签名、验签及防篡改验证")
    void shouldSignAndVerifySha256AndPss() {
        KeyPair kp = RsaUtil.generateKeyPair(2048);
        KeyPair otherKp = RsaUtil.generateKeyPair(2048);
        String pubPem = RsaUtil.encodePublicKeyToPem(kp.getPublic());
        String priPem = RsaUtil.encodePrivateKeyToPem(kp.getPrivate());
        String payload = "POST\n/api/v2/settlement\n1794052800000\nnonce-rsa-01\n{\"amount\":888.88}";
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);

        // 1. SHA256withRSA
        String sha256Sig = RsaUtil.signSha256Base64(payload, priPem);
        assertTrue(RsaUtil.verifySha256Base64(payload, sha256Sig, pubPem));
        assertFalse(RsaUtil.verifySha256Base64(payload + "!", sha256Sig, pubPem));
        assertFalse(RsaUtil.verifySha256Base64(payload, sha256Sig, RsaUtil.encodePublicKeyBase64(otherKp.getPublic())));

        // 2. RSASSA-PSS (SHA-256)
        byte[] pssSig = RsaUtil.signPss(payloadBytes, kp.getPrivate());
        assertTrue(RsaUtil.verifyPss(payloadBytes, pssSig, kp.getPublic()));
        assertFalse(RsaUtil.verifyPss((payload + "!").getBytes(StandardCharsets.UTF_8), pssSig, kp.getPublic()));

        String pssSigB64 = RsaUtil.signPssBase64(payload, priPem);
        assertTrue(RsaUtil.verifyPssBase64(payload, pssSigB64, pubPem));
        assertFalse(RsaUtil.verifyPssBase64(payload, sha256Sig, pubPem)); // PSS 与 PKCS1v1.5 签名不可混用

        byte[] tamperedPss = pssSig.clone();
        tamperedPss[tamperedPss.length - 1] ^= 0x01;
        assertFalse(RsaUtil.verifyPss(payloadBytes, tamperedPss, kp.getPublic()));

        // 3. 空值与异常参数防御
        assertFalse(RsaUtil.verifySha256Base64(null, sha256Sig, pubPem));
        assertFalse(RsaUtil.verifySha256Base64(payload, null, pubPem));
        assertFalse(RsaUtil.verifySha256Base64(payload, "not-base64!!!", pubPem));
        assertFalse(RsaUtil.verifyPssBase64(payload, pssSigB64, "invalid-pub-key"));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.signPss(null, kp.getPrivate()));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.signSha256(payloadBytes, null));
    }

    @Test
    @DisplayName("RFC 7638 官方测试向量: 剥离 MSB=1 模数前导 0x00 符号字节并精确匹配 Thumbprint kid")
    void shouldMatchRfc7638OfficialVectorAndStripLeadingSignByte() throws Exception {
        String officialN = "0vx7agoebGcQSuuPiLJXZptN9nndrQmbXEps2aiAFbWhM78LhWx4cbbfAAtVT86zwu1RK7aPFFxuhDR1L6tSoc_BJECPebWKRXjBZCiFV4n3oknjhMstn64tZ_2W-5JsGY4Hc5n9yBXArwl93lqt7_RN5w6Cf0h4QyQ5v-65YGjQR0_FDW2QvzqY368QQMicAtaSqzs8KJZgnYb9c7d0zgdAZHzu6qMQvRL5hajrn1n91CbOpbISD08qNLyrdkt-bFTWhAI4vMQFh6WeZu0fM4lFd2NcRwr3XPksINHaQ-G_xBniIqbw0Ls1jF44-csFCur-kEgU8awapJzKnqDKgw";
        String officialE = "AQAB";
        String expectedThumbprint = "NzbLsXh8uDCcd-6MNwXF4W_7noWXFZAfHkxZsRGC9Xs";

        BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(officialN));
        BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(officialE));
        RSAPublicKey officialKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new RSAPublicKeySpec(modulus, exponent));

        // 确认该模数最高位为 1，导致 BigInteger.toByteArray() 含 257 字节且首字节为 0x00
        byte[] signedBytes = officialKey.getModulus().toByteArray();
        assertEquals(257, signedBytes.length);
        assertEquals(0x00, signedBytes[0]);

        byte[] unsignedBytes = RsaUtil.toUnsignedBigEndianBytes(officialKey.getModulus());
        assertEquals(256, unsignedBytes.length);
        assertEquals((byte) 0xD2, unsignedBytes[0]);

        assertEquals(officialN, RsaUtil.encodeModulusBase64Url(officialKey));
        assertEquals(officialE, RsaUtil.encodeExponentBase64Url(officialKey));
        assertEquals(expectedThumbprint, RsaUtil.computeJwkThumbprint(officialKey));
        assertEquals(expectedThumbprint, RsaUtil.computeJwkThumbprint((PublicKey) officialKey));

        Map<String, Object> jwk = RsaUtil.toJwkMap(officialKey);
        assertEquals("RSA", jwk.get("kty"));
        assertEquals("sig", jwk.get("use"));
        assertEquals("RS256", jwk.get("alg"));
        assertEquals(expectedThumbprint, jwk.get("kid"));
        assertEquals(officialN, jwk.get("n"));
        assertEquals(officialE, jwk.get("e"));
        assertThrows(UnsupportedOperationException.class, () -> jwk.put("extra", "immutable"));
    }

    @Test
    @DisplayName("标准 RSA 公钥 JWK 导出、自定义元数据、JDK 对称互转与签名互认")
    void shouldExportAndRoundTripJwkAcrossKeySizesAndVerifySignature() {
        for (int keySize : new int[]{2048, 3072, 4096}) {
            KeyPair kp = RsaUtil.generateKeyPair(keySize);
            RSAPublicKey rsaPublicKey = (RSAPublicKey) kp.getPublic();

            Map<String, Object> jwk = RsaUtil.toJwkMap(kp.getPublic());
            String n = (String) jwk.get("n");
            String e = (String) jwk.get("e");
            String kid = (String) jwk.get("kid");

            assertFalse(n.contains("="));
            assertFalse(e.contains("="));
            assertFalse(kid.contains("="));
            assertEquals(keySize / 8, Base64.getUrlDecoder().decode(n).length);
            assertEquals(keySize / 8, RsaUtil.toUnsignedBigEndianBytes(rsaPublicKey.getModulus()).length);

            RSAPublicKey restored = RsaUtil.parsePublicKeyFromJwk(jwk);
            assertArrayEquals(rsaPublicKey.getEncoded(), restored.getEncoded());

            byte[] data = ("oidc-jwk-verify-" + keySize).getBytes(StandardCharsets.UTF_8);
            byte[] signature = RsaUtil.signSha256(data, kp.getPrivate());
            assertTrue(RsaUtil.verifySha256(data, signature, restored));

            Map<String, Object> customJwk = RsaUtil.toJwkMap(rsaPublicKey, "custom-kid-" + keySize, "enc", "RSA-OAEP-256");
            assertEquals("custom-kid-" + keySize, customJwk.get("kid"));
            assertEquals("enc", customJwk.get("use"));
            assertEquals("RSA-OAEP-256", customJwk.get("alg"));
        }
    }

    @Test
    @DisplayName("JWK 与无符号整数边界参数及非法输入防御校验")
    void shouldValidateUnsignedIntegerAndJwkBoundaryInputs() {
        assertArrayEquals(new byte[]{0}, RsaUtil.toUnsignedBigEndianBytes(BigInteger.ZERO));
        assertEquals("AA", RsaUtil.encodeBase64UrlUInt(BigInteger.ZERO));
        assertArrayEquals(new byte[]{(byte) 0x80}, RsaUtil.toUnsignedBigEndianBytes(BigInteger.valueOf(0x80)));

        assertThrows(IllegalArgumentException.class, () -> RsaUtil.toUnsignedBigEndianBytes(null));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.toUnsignedBigEndianBytes(BigInteger.ONE.negate()));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.encodeModulusBase64Url(null));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.encodeExponentBase64Url(null));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.computeJwkThumbprint((RSAPublicKey) null));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.toJwkMap((RSAPublicKey) null));

        PublicKey nonRsaPublicKey = new PublicKey() {
            @Override
            public String getAlgorithm() {
                return "EC";
            }

            @Override
            public String getFormat() {
                return "X.509";
            }

            @Override
            public byte[] getEncoded() {
                return new byte[0];
            }
        };
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.computeJwkThumbprint(nonRsaPublicKey));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.toJwkMap(nonRsaPublicKey));

        assertThrows(IllegalArgumentException.class, () -> RsaUtil.parsePublicKeyFromJwk(null));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.parsePublicKeyFromJwk(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.parsePublicKeyFromJwk(Map.of("kty", "EC", "n", "AQAB", "e", "AQAB")));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.parsePublicKeyFromJwk(Map.of("kty", "RSA", "e", "AQAB")));
        assertThrows(IllegalArgumentException.class, () -> RsaUtil.parsePublicKeyFromJwk(Map.of("kty", "RSA", "n", "!!!invalid", "e", "AQAB")));
    }
}
