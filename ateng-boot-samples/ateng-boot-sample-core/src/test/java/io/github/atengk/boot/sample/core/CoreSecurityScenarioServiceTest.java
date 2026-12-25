package io.github.atengk.boot.sample.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.id.Snowflake;
import io.github.atengk.boot.core.id.SnowflakeIdInfo;
import io.github.atengk.boot.core.model.Pair;
import io.github.atengk.boot.core.model.Triple;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.sample.core.dto.AsymmetricCryptoRequest;
import io.github.atengk.boot.sample.core.dto.KdfAndStreamRequest;
import io.github.atengk.boot.sample.core.dto.PasswordCheckRequest;
import io.github.atengk.boot.sample.core.dto.PaymentCryptoRequest;
import io.github.atengk.boot.sample.core.dto.SecurityCryptoRequest;
import io.github.atengk.boot.sample.core.dto.SignAndVerifyRequest;
import io.github.atengk.boot.sample.core.model.SampleUserDTO;
import io.github.atengk.boot.sample.core.service.CoreSecurityScenarioService;
import io.github.atengk.boot.sample.core.vo.AsymmetricCryptoVO;
import io.github.atengk.boot.sample.core.vo.IdGenerateVO;
import io.github.atengk.boot.sample.core.vo.KdfAndStreamVO;
import io.github.atengk.boot.sample.core.vo.PasswordCheckVO;
import io.github.atengk.boot.sample.core.vo.PaymentCryptoVO;
import io.github.atengk.boot.sample.core.vo.SecurityCryptoVO;
import io.github.atengk.boot.sample.core.vo.SignAndVerifyVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Core 安全、加解密与敏感脱敏场景端到端集成测试
 *
 * @author Ateng
 * @since 2026-10-19
 */
@SpringBootTest
class CoreSecurityScenarioServiceTest {

    @Autowired
    private CoreSecurityScenarioService securityScenarioService;

    @Autowired
    private Snowflake snowflake;

    @Test
    @DisplayName("测试容器 Snowflake Bean 与静态门面 IdUtil 同步一致")
    void testSnowflakeAndIdUtilSynchronized() {
        Snowflake active = IdUtil.getSnowflake();
        assertThat(active.getWorkerId()).isEqualTo(snowflake.getWorkerId());
        assertThat(active.getDatacenterId()).isEqualTo(snowflake.getDatacenterId());
        assertThat(active.getEpoch()).isEqualTo(snowflake.getEpoch());

        IdGenerateVO vo = securityScenarioService.generateDistributedId();
        assertThat(vo.getWorkerId()).isEqualTo(1L);
        assertThat(vo.getDatacenterId()).isEqualTo(1L);
        assertThat(vo.getRestoredId()).isEqualTo(vo.getId());

        SnowflakeIdInfo parsed = IdUtil.parseSnowflake(vo.getId());
        assertThat(parsed.workerId()).isEqualTo(1L);
        assertThat(parsed.datacenterId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("测试DesensitizeUtil敏感数据动态掩码")
    void testDesensitizePrimitives() {
        Triple<String, String, String> result = securityScenarioService.desensitizePrimitives();
        assertThat(result.left()).isEqualTo("138****5678");
        assertThat(result.middle()).isEqualTo("110101********2345");
        assertThat(result.right()).isEqualTo("诸**明");
    }

    @Test
    @DisplayName("测试@FieldSensitive序列化掩码与内存真明文不变量")
    void testVerifyInMemoryPlaintextAndJsonMasking() {
        Pair<String, SampleUserDTO> pair = securityScenarioService.verifyInMemoryPlaintextAndJsonMasking();
        String json = pair.left();
        SampleUserDTO user = pair.right();

        // 1. JSON 输出已完成脱敏掩码
        assertThat(json)
                .contains("\"phone\":\"138****5678\"")
                .contains("\"idCard\":\"110101********2345\"")
                .contains("\"name\":\"诸**明\"")
                .contains("\"email\":\"a****k@example.com\"")
                .contains("\"secretToken\":\"TO################56\"")
                .contains("\"customCode\":\"12###67890\"");

        // 2. 核心红线守护：内存实体中绝对保持 100% 原始真实明文，严禁污染业务实体
        assertThat(user.getName()).isEqualTo("诸葛孔明");
        assertThat(user.getPhone()).isEqualTo("13812345678");
        assertThat(user.getIdCard()).isEqualTo("110101199003072345");
        assertThat(user.getEmail()).isEqualTo("atengk@example.com");
        assertThat(user.getSecretToken()).isEqualTo("TOPSECRETTOKEN123456");
        assertThat(user.getCustomCode()).isEqualTo("1234567890");
    }

    @Test
    @DisplayName("测试CryptoUtil AES/GCM认证加解密")
    void testEncryptAndDecryptAesGcm() {
        String original = "ConfidentialCredential@2026";
        Pair<String, String> pair = securityScenarioService.encryptAndDecryptAesGcm(original);

        assertThat(pair.left()).isNotBlank().isNotEqualTo(original);
        assertThat(pair.right()).isEqualTo(original);
    }

    @Test
    @DisplayName("测试CryptoUtil AES/CBC对称加解密")
    void testEncryptAndDecryptAesCbc() {
        String original = "SecurePassword#9988";
        Pair<String, String> pair = securityScenarioService.encryptAndDecryptAesCbc(original);

        assertThat(pair.left()).isNotBlank().isNotEqualTo(original);
        assertThat(pair.right()).isEqualTo(original);
    }

    @Test
    @DisplayName("测试DigestUtil SHA-256与MD5哈希摘要计算")
    void testCalculateDigests() {
        String text = "HelloWorld";
        Pair<String, String> digests = securityScenarioService.calculateDigests(text);

        // SHA-256 64 位十六进制
        assertThat(digests.left()).hasSize(64);
        // MD5 32 位十六进制
        assertThat(digests.right()).hasSize(32);
    }

    @Test
    @DisplayName("测试DesensitizeUtil扩展敏感类型掩码")
    void testDesensitizeExtendedTypes() {
        Triple<String, String, String> result = securityScenarioService.desensitizeExtendedTypes();
        // 统一社会信用代码前2后4明文，中间12位掩码
        assertThat(result.left()).isEqualTo("91************000X");
        // 密钥/Token保留前4后4
        assertThat(result.middle()).isEqualTo("sk-p****************cdef");
        // 护照号保留前2后3
        assertThat(result.right()).isEqualTo("G1****678");
    }

    @Test
    @DisplayName("测试HexUtil十六进制编解码与对称还原")
    void testDemonstrateHexEncoding() {
        String raw = "AtengBoot2026";
        Pair<String, String> pair = securityScenarioService.demonstrateHexEncoding(raw);

        assertThat(pair.left()).matches("^[0-9a-f]+$");
        assertThat(pair.right()).isEqualTo(raw);
    }

    @Test
    @DisplayName("测试HmacUtil密钥加签与防侧信道比对")
    void testDemonstrateHmacSigning() {
        String payload = "orderId=10086&amount=88.88";
        String secretKey = "SecureSampleKey2026";

        Triple<String, String, Boolean> result = securityScenarioService.demonstrateHmacSigning(payload, secretKey);

        assertThat(result.left()).hasSize(64); // SHA-256 Hex 64 字符
        assertThat(result.middle()).isNotBlank();
        assertThat(result.right()).isTrue();
    }

    @Test
    @DisplayName("测试ChecksumUtil数据校验和计算")
    void testDemonstrateChecksum() {
        String data = "123456789";
        Triple<String, String, String> result = securityScenarioService.demonstrateChecksum(data);

        assertThat(result.left()).isEqualTo("cbf43926");
        assertThat(result.middle()).isEqualTo("e3069283");
        assertThat(result.right()).isEqualTo("091e01de");
    }

    @Test
    @DisplayName("测试支付安全服务国密 SM4/CBC 往返加解密与 SM3 杂凑摘要闭环")
    void testProcessPaymentCryptoWithSm4AndSm3() {
        String rawPayload = "orderId=20261112001&currency=CNY&amount=199.00";
        PaymentCryptoRequest request = PaymentCryptoRequest.builder()
                .tradeNo("TX-SM4-SM3-001")
                .amount(new BigDecimal("199.00"))
                .channel("ALIPAY")
                .secretKey("merchantSecretKey2026")
                .rawPayload(rawPayload)
                .build();

        PaymentCryptoVO first = securityScenarioService.processPaymentCryptoAndVerify(request);
        assertThat(first.getSm4CbcCiphertext()).isNotBlank().isNotEqualTo(rawPayload);
        assertThat(first.getSm4CbcDecrypted()).isEqualTo(rawPayload);
        assertThat(first.getSm3Hex()).matches("^[0-9a-f]{64}$");

        // 同明文二次加密因随机密钥与随机 IV 产生不同密文，但 SM3 摘要严格一致；不同明文摘要不同
        PaymentCryptoVO second = securityScenarioService.processPaymentCryptoAndVerify(request);
        assertThat(second.getSm4CbcCiphertext()).isNotBlank().isNotEqualTo(first.getSm4CbcCiphertext());
        assertThat(second.getSm3Hex()).isEqualTo(first.getSm3Hex());

        PaymentCryptoRequest changed = PaymentCryptoRequest.builder()
                .tradeNo("TX-SM4-SM3-002")
                .amount(new BigDecimal("200.00"))
                .channel("ALIPAY")
                .secretKey("merchantSecretKey2026")
                .rawPayload(rawPayload + "&tampered=1")
                .build();
        PaymentCryptoVO third = securityScenarioService.processPaymentCryptoAndVerify(changed);
        assertThat(third.getSm3Hex()).matches("^[0-9a-f]{64}$").isNotEqualTo(first.getSm3Hex());
    }

    @Test
    @DisplayName("测试纯 JDK 原生国密 HmacSM3 签名与恒定时间防篡改验签闭环")
    void testSignAndVerifyScenario() {
        SignAndVerifyRequest request = SignAndVerifyRequest.builder()
                .payload("bizOrderNo=ORD-20261113-949&amount=198.00")
                .secretKey("AtengSm3SecretKey2026")
                .build();

        SignAndVerifyVO vo = securityScenarioService.signAndVerifyScenario(request);

        assertThat(vo.getHmacSm3Hex()).matches("^[0-9a-f]{64}$");
        assertThat(vo.getHmacSm3Base64()).isNotBlank();
        assertThat(vo.isSm3HexVerified()).isTrue();
        assertThat(vo.isSm3Base64Verified()).isTrue();
        assertThat(vo.isSm3TamperBlocked()).isTrue();
        assertThat(vo.getHmacSha256Hex()).matches("^[0-9a-f]{64}$");
        assertThat(vo.getSm3DigestHex()).matches("^[0-9a-f]{64}$");
    }

    @Test
    @DisplayName("测试 generateSm4Key() 与字符串级带 AAD 的 AES-GCM 加解密及篡改防御闭环")
    void testProcessSymmetricCryptoScenario() {
        SecurityCryptoRequest request = SecurityCryptoRequest.builder()
                .plaintext("SM4+AES-GCM-AAD-机密载荷")
                .aad("tenant=t001;channel=APP")
                .build();

        SecurityCryptoVO vo = securityScenarioService.processSymmetricCryptoScenario(request);

        assertThat(vo.getSm4KeyByteLength()).isEqualTo(16);
        assertThat(vo.getSm4CbcCiphertext()).isNotBlank().isNotEqualTo(request.getPlaintext());
        assertThat(vo.getSm4CbcDecrypted()).isEqualTo(request.getPlaintext());
        assertThat(vo.getGcmCiphertextWithAad()).isNotBlank().isNotEqualTo(request.getPlaintext());
        assertThat(vo.getGcmDecryptedWithAad()).isEqualTo(request.getPlaintext());
        assertThat(vo.isAadTamperBlocked()).isTrue();
        assertThat(vo.getSm4GcmCiphertextWithAad()).isNotBlank().isNotEqualTo(request.getPlaintext());
        assertThat(vo.getSm4GcmDecryptedWithAad()).isEqualTo(request.getPlaintext());
        assertThat(vo.isSm4GcmAadTamperBlocked()).isTrue();

        // 验证 Service 层 BusinessAssert 第二道防线拦截空白与 null 入参
        assertThatThrownBy(() -> securityScenarioService.signAndVerifyScenario(null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> securityScenarioService.processSymmetricCryptoScenario(
                SecurityCryptoRequest.builder().plaintext("data").aad("  ").build()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("测试PasswordUtil口令慢哈希、恒定时间校验与迭代升级闭环")
    void testVerifyPasswordLifecycle() {
        PasswordCheckRequest request = PasswordCheckRequest.builder()
                .username("alice.chen")
                .rawPassword("Ateng#Sec2026!")
                .legacyIterations(20_000)
                .build();

        PasswordCheckVO vo = securityScenarioService.verifyPasswordLifecycle(request);

        assertThat(vo.getUsername()).isEqualTo("alice.chen");
        assertThat(vo.getEncodedPassword()).startsWith("$pbkdf2-sha256$600000$");
        assertThat(vo.getSecondEncodedPassword()).startsWith("$pbkdf2-sha256$600000$");
        assertThat(vo.isSaltUnique()).isTrue();
        assertThat(vo.isMatched()).isTrue();
        assertThat(vo.isWrongPasswordRejected()).isTrue();
        assertThat(vo.isLegacyNeedsUpgrade()).isTrue();
        assertThat(vo.getUpgradedPassword()).startsWith("$pbkdf2-sha256$600000$");
        assertThat(vo.isCurrentNeedsUpgrade()).isFalse();
        assertThat(vo.isDummyCheckRejected()).isTrue();

        assertThatThrownBy(() -> securityScenarioService.verifyPasswordLifecycle(null))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> securityScenarioService.verifyPasswordLifecycle(
                PasswordCheckRequest.builder().username("alice.chen").rawPassword("   ").build()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("测试纯 JDK RSA-OAEP-SHA256 / RSASSA-PSS 与国密 SM2 非对称加解密及签验闭环")
    void testVerifyAsymmetricCrypto() {
        AsymmetricCryptoRequest request = AsymmetricCryptoRequest.builder()
                .plaintext("aesSessionKey=k-20261127-prod")
                .signPayload("POST\n/api/settlement\n1794052800000\nnonce-9001\namount=500.00")
                .sm2UserId("MERCHANT_APP_01")
                .build();

        AsymmetricCryptoVO vo = securityScenarioService.verifyAsymmetricCrypto(request);

        assertThat(vo.isRsaKeyPemRoundTripValid()).isTrue();
        assertThat(vo.getRsaOaepCiphertext()).isNotBlank();
        assertThat(vo.getRsaOaepDecrypted()).isEqualTo(request.getPlaintext());
        assertThat(vo.isRsaSha256Verified()).isTrue();
        assertThat(vo.isRsaPssVerified()).isTrue();
        assertThat(vo.isRsaTamperBlocked()).isTrue();

        assertThat(vo.getSm2PublicKeyHex()).hasSize(130).startsWith("04");
        assertThat(vo.getSm2C1c3c2Ciphertext()).isNotBlank();
        assertThat(vo.getSm2DerCiphertext()).isNotBlank();
        assertThat(vo.getSm2C1c3c2Decrypted()).isEqualTo(request.getPlaintext());
        assertThat(vo.getSm2DerDecrypted()).isEqualTo(request.getPlaintext());
        assertThat(vo.isSm2DerVerified()).isTrue();
        assertThat(vo.isSm2RawVerified()).isTrue();
        assertThat(vo.isSm2UserIdIsolated()).isTrue();
        assertThat(vo.isSm2TamperBlocked()).isTrue();
        assertThat(vo.getRsaJwkKid()).hasSize(43);
        assertThat(vo.isRsaJwkRoundTripValid()).isTrue();

        assertThatThrownBy(() -> securityScenarioService.verifyAsymmetricCrypto(null))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("测试 HKDF 密钥派生、HMAC-SHA512、流式摘要与自包含 Packed AEAD 闭环")
    void testVerifyKdfAndStream() {
        KdfAndStreamRequest request = KdfAndStreamRequest.builder()
                .masterSecret("ateng-tenant-master-key-2026")
                .salt("ateng-salt-v1")
                .info("tenant=t001:payload-enc")
                .payload("OrderNo=ORD20261127001&Amount=188.00")
                .aad("tenant=t001;scene=settlement")
                .build();

        KdfAndStreamVO vo = securityScenarioService.verifyKdfAndStream(request);

        assertThat(vo.getHkdfSha256KeyHex()).matches("^[0-9a-f]{64}$");
        assertThat(vo.getHkdfSm3KeyHex()).matches("^[0-9a-f]{64}$");
        assertThat(vo.isHkdfDomainIsolated()).isTrue();
        assertThat(vo.getHmacSha512Hex()).matches("^[0-9a-f]{128}$");
        assertThat(vo.isHmacSha512Verified()).isTrue();
        assertThat(vo.getSha256StreamHex()).matches("^[0-9a-f]{64}$");
        assertThat(vo.getSha512StreamHex()).matches("^[0-9a-f]{128}$");
        assertThat(vo.getSm3StreamHex()).matches("^[0-9a-f]{64}$");
        assertThat(vo.getAesGcmPackedCiphertext()).isNotBlank();
        assertThat(vo.getAesGcmPackedDecrypted()).isEqualTo(request.getPayload());
        assertThat(vo.getSm4GcmPackedCiphertext()).isNotBlank();
        assertThat(vo.getSm4GcmPackedDecrypted()).isEqualTo(request.getPayload());
        assertThat(vo.getBase64UrlToken()).doesNotContain("=").doesNotContain("+").doesNotContain("/");
        assertThat(vo.getBase64UrlDecoded()).isEqualTo(request.getPayload());
        assertThat(vo.isConstantTimeEqualsValid()).isTrue();

        assertThatThrownBy(() -> securityScenarioService.verifyKdfAndStream(null))
                .isInstanceOf(BusinessException.class);
    }
}
