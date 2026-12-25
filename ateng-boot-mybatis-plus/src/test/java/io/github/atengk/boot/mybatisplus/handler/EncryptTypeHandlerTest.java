package io.github.atengk.boot.mybatisplus.handler;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration;
import io.github.atengk.boot.mybatisplus.enums.CryptoAlgorithm;
import io.github.atengk.boot.mybatisplus.enums.CryptoWriteVersion;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 持久层加密类型处理器单测（覆盖 v2 AEAD / 国密 SM4 / SIV 防篡改 / 多密钥环轮换 / v1 兼容 / 启动体检）
 *
 * @author Ateng
 * @since 2026-10-16
 */
@DisplayName("持久层加密类型处理器单测")
class EncryptTypeHandlerTest {

    private EncryptTypeHandler handler;

    @TableName(value = "t_crypto_bad_no_handler", autoResultMap = true)
    static class MissingHandlerEntity {
        @FieldEncrypt
        private String mobile;
    }

    @TableName(value = "t_crypto_bad_no_resultmap")
    static class MissingAutoResultMapEntity {
        @FieldEncrypt
        @TableField(typeHandler = EncryptTypeHandler.class)
        private String mobile;
    }

    @TableName(value = "t_crypto_bad_mismatch", autoResultMap = true)
    static class MismatchedStrategyEntity {
        @FieldEncrypt(deterministic = false)
        @TableField(typeHandler = DeterministicEncryptTypeHandler.class)
        private String mobile;
    }

    @TableName(value = "t_crypto_ok", autoResultMap = true)
    static class ValidCryptoEntity {
        @FieldEncrypt(deterministic = true, failOnDecryptError = true)
        @TableField(typeHandler = EncryptTypeHandler.class)
        private String mobile;
    }

    @BeforeEach
    void setUp() {
        handler = new EncryptTypeHandler();
        EncryptTypeHandler.resetGlobalConfig();
    }

    @AfterEach
    void tearDown() {
        EncryptTypeHandler.resetGlobalConfig();
    }

    @Test
    @DisplayName("写入数据时：默认以 v2 AES_GCM 认证加密写入 PreparedStatement 并透明还原明文")
    void shouldEncryptPlaintextIntoPreparedStatement() throws SQLException {
        PreparedStatement ps = mock(PreparedStatement.class);
        String plaintext = "13800138000";

        handler.setNonNullParameter(ps, 1, plaintext, JdbcType.VARCHAR);

        verify(ps).setString(org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.argThat(cipher -> {
            assertThat(cipher).isNotEqualTo(plaintext);
            assertThat(cipher).startsWith("v2:AES_GCM:default:");
            assertThat(EncryptTypeHandler.decrypt(cipher)).isEqualTo(plaintext);
            return true;
        }));
    }

    @Test
    @DisplayName("读取数据时（按列名/索引/存储过程）：自动透明解密为明文")
    void shouldDecryptCiphertextFromResultSetAndCallableStatement() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        String namePlain = "张三丰";
        String idCardPlain = "id_card_110101";
        when(rs.getString("name")).thenReturn(EncryptTypeHandler.encrypt(namePlain));
        when(rs.getString(2)).thenReturn(EncryptTypeHandler.encrypt(idCardPlain));

        assertThat(handler.getNullableResult(rs, "name")).isEqualTo(namePlain);
        assertThat(handler.getNullableResult(rs, 2)).isEqualTo(idCardPlain);

        CallableStatement cs = mock(CallableStatement.class);
        String bankPlain = "bank_card_622202";
        when(cs.getString(3)).thenReturn(EncryptTypeHandler.encrypt(bankPlain));
        assertThat(handler.getNullableResult(cs, 3)).isEqualTo(bankPlain);
    }

    @Test
    @DisplayName("空值与空串处理：null 返回 null，空串原样返回")
    void shouldHandleNullAndEmptyGracefully() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("empty_col")).thenReturn("");
        when(rs.getString("null_col")).thenReturn(null);

        assertThat(handler.getNullableResult(rs, "empty_col")).isEqualTo("");
        assertThat(handler.getNullableResult(rs, "null_col")).isNull();
    }

    @Test
    @DisplayName("历史明文兜底：数据库中已存在的非加密明文在解密失败时原样返回，不崩溃")
    void shouldFallbackToRawStringWhenDecryptionFailsOnPlaintext() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        String legacyPlaintext = "plain-unencrypted-legacy-data";
        when(rs.getString("legacy")).thenReturn(legacyPlaintext);

        assertThat(handler.getNullableResult(rs, "legacy")).isEqualTo(legacyPlaintext);
    }

    @Test
    @DisplayName("默认 v2 协议支持自定义全局密钥及防御性密钥副本保护")
    void shouldSupportCustomGlobalSecretKeyAndDefensiveClone() {
        String customKey = "CustomSecretKey1234567890abcdef";
        EncryptTypeHandler.setGlobalSecretKey(customKey);

        String plaintext = "sensitivePassword999";
        String ciphertext = EncryptTypeHandler.encrypt(plaintext);
        assertThat(ciphertext).startsWith("v2:AES_GCM:default:");
        assertThat(EncryptTypeHandler.decrypt(ciphertext)).isEqualTo(plaintext);

        // 篡改 resolveKeyBytes() 返回副本不得影响内部密钥状态
        byte[] leaked = EncryptTypeHandler.resolveKeyBytes();
        leaked[0] ^= (byte) 0xFF;
        assertThat(EncryptTypeHandler.decrypt(ciphertext)).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("支持 V1 灰度回滚写入与无前缀历史密文平滑兼容解密")
    void shouldSupportV1RollbackAndLegacyNoPrefixCiphertext() {
        EncryptTypeHandler.setGlobalWriteVersion(CryptoWriteVersion.V1);
        String plaintext = "my-secret-token-2026";
        String v1Cipher = EncryptTypeHandler.encrypt(plaintext);
        assertThat(v1Cipher).startsWith(EncryptTypeHandler.CIPHER_PREFIX_V1);

        // 切回默认 V2 写入后，依然无缝解密 V1 密文与无前缀历史密文
        EncryptTypeHandler.setGlobalWriteVersion(CryptoWriteVersion.V2);
        assertThat(EncryptTypeHandler.decrypt(v1Cipher)).isEqualTo(plaintext);
        String legacyNoPrefixCipher = v1Cipher.substring(3);
        assertThat(EncryptTypeHandler.decrypt(legacyNoPrefixCipher)).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("支持纯原生国密 SM4_GCM 与 SM4_SIV 加解密以及密文篡改零容忍拦截")
    void shouldSupportSm4GcmAndSm4SivAndRejectTampering() {
        MybatisPlusProperties.CryptoProperties props = new MybatisPlusProperties.CryptoProperties();
        props.setAlgorithm(CryptoAlgorithm.SM4_GCM);
        props.setSecretKey("hex:0123456789abcdef0123456789abcdef");
        props.setFailOnDecryptError(true);
        EncryptTypeHandler.configure(props);

        String plaintext = "国密SM4高敏身份证号11010119900101001X";
        String randomCipher = EncryptTypeHandler.encrypt(plaintext);
        String detCipher1 = EncryptTypeHandler.encryptDeterministic(plaintext);
        String detCipher2 = EncryptTypeHandler.encryptDeterministic(plaintext);

        assertThat(randomCipher).startsWith("v2:SM4_GCM:default:");
        assertThat(detCipher1).startsWith("v2:SM4_SIV:default:");
        assertThat(detCipher1).isEqualTo(detCipher2);
        assertThat(EncryptTypeHandler.decrypt(randomCipher)).isEqualTo(plaintext);
        assertThat(EncryptTypeHandler.decrypt(detCipher1)).isEqualTo(plaintext);

        // 篡改密文载荷最后一个字节：必须被 GCM Tag 认证拦下
        String[] parts = detCipher1.split(":");
        byte[] payload = Base64.getDecoder().decode(parts[3]);
        payload[payload.length - 1] ^= 0x01;
        String tampered = parts[0] + ":" + parts[1] + ":" + parts[2] + ":" + Base64.getEncoder().encodeToString(payload);
        assertThatThrownBy(() -> EncryptTypeHandler.decrypt(tampered))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(Exception.class);

        // 篡改密文协议头中的 keyId（试图跨 keyId 重放）：必须被 AAD / 密钥环校验拦下
        String forgedHeader = "v2:SM4_SIV:other:" + parts[3];
        assertThatThrownBy(() -> EncryptTypeHandler.decrypt(forgedHeader))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("多密钥环支持新密钥加密写入、旧密钥（v2 与 v1）无停机平滑解密")
    void shouldSupportZeroDowntimeKeyRingRotation() {
        // 1. 阶段一：仅使用 k1 写入 v1 与 v2 密文
        MybatisPlusProperties.CryptoProperties stage1 = new MybatisPlusProperties.CryptoProperties();
        stage1.setActiveKeyId("k1");
        stage1.setKeys(Map.of("k1", "base64:" + Base64.getEncoder().encodeToString(CryptoUtil.generateKey(256))));
        EncryptTypeHandler.configure(stage1);
        String v2WithK1 = EncryptTypeHandler.encrypt("order-secret-k1");
        String detWithK1 = EncryptTypeHandler.encryptDeterministic("13800138000");

        EncryptTypeHandler.setGlobalWriteVersion(CryptoWriteVersion.V1);
        String v1WithK1 = EncryptTypeHandler.encrypt("legacy-v1-k1");

        // 2. 阶段二：新增 k2 并切换 activeKeyId = k2
        MybatisPlusProperties.CryptoProperties stage2 = new MybatisPlusProperties.CryptoProperties();
        stage2.setActiveKeyId("k2");
        Map<String, String> ring = new LinkedHashMap<>();
        ring.put("k1", stage1.getKeys().get("k1"));
        ring.put("k2", "base64:" + Base64.getEncoder().encodeToString(CryptoUtil.generateKey(256)));
        stage2.setKeys(ring);
        stage2.setFailOnDecryptError(true);
        EncryptTypeHandler.configure(stage2);

        String v2WithK2 = EncryptTypeHandler.encrypt("order-secret-k2");
        assertThat(v2WithK2).startsWith("v2:AES_GCM:k2:");
        assertThat(EncryptTypeHandler.decrypt(v2WithK2)).isEqualTo("order-secret-k2");
        assertThat(EncryptTypeHandler.decrypt(v2WithK1)).isEqualTo("order-secret-k1");
        assertThat(EncryptTypeHandler.decrypt(detWithK1)).isEqualTo("13800138000");
        assertThat(EncryptTypeHandler.decrypt(v1WithK1)).isEqualTo("legacy-v1-k1");
    }

    @Test
    @DisplayName("parseKeyMaterial 正确区分 24 字符 AES-128 Base64 密钥与 24 字节 ASCII 口令及显式前缀")
    void shouldParseBase64HexRawAnd24CharBase64Aes128KeyCorrectly() {
        byte[] raw16 = new byte[16];
        for (int i = 0; i < 16; i++) {
            raw16[i] = (byte) (i + 1);
        }
        String base64Of16 = Base64.getEncoder().encodeToString(raw16);
        assertThat(base64Of16).hasSize(24).endsWith("==");

        EncryptTypeHandler.setGlobalSecretKey(base64Of16);
        assertThat(EncryptTypeHandler.resolveKeyBytes()).isEqualTo(raw16);

        // 显式 raw: 保留原字节
        EncryptTypeHandler.setGlobalSecretKey("raw:" + base64Of16);
        assertThat(EncryptTypeHandler.resolveKeyBytes()).hasSize(24);

        // 显式 hex: 解析为精确字节
        EncryptTypeHandler.setGlobalSecretKey("hex:00112233445566778899aabbccddeeff");
        assertThat(EncryptTypeHandler.resolveKeyBytes()).hasSize(16);

        // 显式 base64: 非法格式立即 Fail-Fast
        assertThatThrownBy(() -> EncryptTypeHandler.setGlobalSecretKey("base64:!!!invalid!!!"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("默认 failOnDecryptError=false 时：密钥不匹配或损坏 v1/v2 密文平滑回退原值")
    void shouldFallbackSilentlyByDefaultOnKeyMismatchAndCorruptedCiphertext() {
        EncryptTypeHandler.setGlobalSecretKey("MockKeyOne1234567890");
        String cipher = EncryptTypeHandler.encryptDeterministic("13800138000");

        EncryptTypeHandler.setGlobalSecretKey("MockKeyTwo0987654321");
        assertThat(EncryptTypeHandler.decrypt(cipher)).isEqualTo(cipher);
        assertThat(EncryptTypeHandler.decrypt("v1:not-valid-base64!!!")).isEqualTo("v1:not-valid-base64!!!");
        assertThat(EncryptTypeHandler.decrypt("v1:AAAA")).isEqualTo("v1:AAAA");
        assertThat(EncryptTypeHandler.decrypt("v2:AES_GCM:missing:AAAA")).isEqualTo("v2:AES_GCM:missing:AAAA");
    }

    @Test
    @DisplayName("开启全局 failOnDecryptError=true 时：v1/v2 密文异常快速抛出 IllegalStateException 且无前缀明文仍放行")
    void shouldFailFastWhenGlobalFailOnDecryptErrorEnabled() {
        EncryptTypeHandler.setGlobalSecretKey("MockNodeKeyA123456");
        String v2Cipher = EncryptTypeHandler.encryptDeterministic("sensitive-value-123");
        EncryptTypeHandler.setGlobalWriteVersion(CryptoWriteVersion.V1);
        String v1Cipher = EncryptTypeHandler.encryptDeterministic("legacy-v1-value");
        EncryptTypeHandler.setGlobalWriteVersion(CryptoWriteVersion.V2);

        EncryptTypeHandler.setGlobalSecretKey("MockNodeKeyB654321");
        EncryptTypeHandler.setGlobalFailOnDecryptError(true);

        assertThatThrownBy(() -> EncryptTypeHandler.decrypt(v2Cipher))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("v2")
                .hasCauseInstanceOf(Exception.class);

        assertThatThrownBy(() -> EncryptTypeHandler.decrypt(v1Cipher))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("v1")
                .hasCauseInstanceOf(Exception.class);

        assertThatThrownBy(() -> EncryptTypeHandler.decrypt("v1:not-valid-base64!!!"))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> EncryptTypeHandler.decrypt("v1:AAAA"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("截断");

        EncryptTypeHandler.setGlobalSecretKey("MockNodeKeyA123456");
        assertThat(EncryptTypeHandler.decrypt(v2Cipher)).isEqualTo("sensitive-value-123");
        assertThat(EncryptTypeHandler.decrypt(v1Cipher)).isEqualTo("legacy-v1-value");
        assertThat(EncryptTypeHandler.decrypt("13800138000")).isEqualTo("13800138000");
    }

    @Test
    @DisplayName("EncryptTypeHandler(Class, Field) 构造器自动激活 @FieldEncrypt(deterministic, failOnDecryptError)")
    void shouldHonorFieldEncryptAnnotationViaFieldConstructor() throws Exception {
        EncryptTypeHandler.setGlobalSecretKey("MockFieldAnnoKey123456");
        Field mobileField = ValidCryptoEntity.class.getDeclaredField("mobile");
        EncryptTypeHandler fieldAware = new EncryptTypeHandler(String.class, mobileField);
        assertThat(fieldAware.isDeterministic()).isTrue();

        PreparedStatement ps = mock(PreparedStatement.class);
        fieldAware.setNonNullParameter(ps, 1, "13911112222", JdbcType.VARCHAR);
        verify(ps).setString(1, EncryptTypeHandler.encryptDeterministic("13911112222"));

        // 全局为 false 时，因字段标注 failOnDecryptError=true，遇到错误密钥仍必须快速报错
        String cipher = EncryptTypeHandler.encryptDeterministic("13911112222");
        EncryptTypeHandler.setGlobalSecretKey("OtherFieldAnnoKey999999");
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("mobile")).thenReturn(cipher);
        assertThatThrownBy(() -> fieldAware.getNullableResult(rs, "mobile"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("列级 StrictEncryptTypeHandler 与 StrictDeterministicEncryptTypeHandler 在全局关闭时依然强制快速报错")
    void shouldEnforceColumnLevelStrictHandlersRegardlessOfGlobalFlag() throws SQLException {
        assertThat(EncryptTypeHandler.isGlobalFailOnDecryptError()).isFalse();

        EncryptTypeHandler.setGlobalSecretKey("MockColumnKeyA123456");
        StrictEncryptTypeHandler strictHandler = new StrictEncryptTypeHandler();
        StrictDeterministicEncryptTypeHandler strictDeterministicHandler = new StrictDeterministicEncryptTypeHandler();

        String randomCipher = EncryptTypeHandler.encrypt("secret-phone");
        String detCipher = EncryptTypeHandler.encryptDeterministic("13900139000");

        PreparedStatement ps = mock(PreparedStatement.class);
        strictDeterministicHandler.setNonNullParameter(ps, 1, "13900139000", JdbcType.VARCHAR);
        verify(ps).setString(1, detCipher);

        ResultSet okRs = mock(ResultSet.class);
        when(okRs.getString("phone")).thenReturn(randomCipher);
        when(okRs.getString(1)).thenReturn(detCipher);
        when(okRs.getString("legacy")).thenReturn("plain-legacy-phone");
        assertThat(strictHandler.getNullableResult(okRs, "phone")).isEqualTo("secret-phone");
        assertThat(strictDeterministicHandler.getNullableResult(okRs, 1)).isEqualTo("13900139000");
        assertThat(strictHandler.getNullableResult(okRs, "legacy")).isEqualTo("plain-legacy-phone");

        String wrongKeyPhoneCipher = EncryptTypeHandler.encryptDeterministic("secret-phone");
        EncryptTypeHandler.setGlobalSecretKey("MockColumnKeyB654321");
        ResultSet badRs = mock(ResultSet.class);
        when(badRs.getString("phone")).thenReturn(wrongKeyPhoneCipher);
        when(badRs.getString("det_phone")).thenReturn(detCipher);
        when(badRs.getString("corrupt")).thenReturn("v1:AAAA");

        assertThatThrownBy(() -> strictHandler.getNullableResult(badRs, "phone"))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(Exception.class);
        assertThatThrownBy(() -> strictDeterministicHandler.getNullableResult(badRs, "det_phone"))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(Exception.class);
        assertThatThrownBy(() -> strictHandler.getNullableResult(badRs, "corrupt"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("CryptoEntityStartupValidator 启动期精准阻断漏配 Handler、漏开 autoResultMap、策略冲突与未配独立密钥")
    void shouldValidateEntityCryptoConfigurationOnStartup() {
        MybatisConfiguration mpConfig = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(mpConfig, "");
        TableInfo missingHandler = TableInfoHelper.initTableInfo(assistant, MissingHandlerEntity.class);
        TableInfo missingAutoResultMap = TableInfoHelper.initTableInfo(assistant, MissingAutoResultMapEntity.class);
        TableInfo mismatched = TableInfoHelper.initTableInfo(assistant, MismatchedStrategyEntity.class);
        TableInfo valid = TableInfoHelper.initTableInfo(assistant, ValidCryptoEntity.class);

        MybatisPlusProperties.CryptoProperties props = new MybatisPlusProperties.CryptoProperties();

        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(missingHandler), props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未配置 EncryptTypeHandler");

        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(missingAutoResultMap), props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("autoResultMap = true");

        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(mismatched), props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("deterministic = false");

        // 合规实体但未配置独立密钥且未允许开发态密钥 -> 阻断启动
        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(valid), props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allow-insecure-dev-key");

        // 显式允许开发态密钥或配置独立密钥 -> 放行
        props.setAllowInsecureDevKey(true);
        assertThatCode(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(valid), props))
                .doesNotThrowAnyException();

        props.setAllowInsecureDevKey(false);
        EncryptTypeHandler.setGlobalSecretKey("ProdIndependentKey2026!!");
        assertThatCode(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(valid), props))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("AtengMybatisPlusAutoConfiguration 初始化应正确同步 crypto.fail-on-decrypt-error 配置")
    void shouldSyncFailOnDecryptErrorFromAutoConfiguration() {
        MybatisPlusProperties properties = new MybatisPlusProperties();
        properties.getCrypto().setFailOnDecryptError(true);

        AtengMybatisPlusAutoConfiguration configuration = new AtengMybatisPlusAutoConfiguration(properties);
        configuration.initGlobalConfig();

        assertThat(EncryptTypeHandler.isGlobalFailOnDecryptError()).isTrue();
        assertThatThrownBy(() -> EncryptTypeHandler.decrypt("v1:AAAA"))
                .isInstanceOf(IllegalStateException.class);
    }
}
