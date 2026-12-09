package io.github.atengk.boot.mybatisplus.handler;

import io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 持久层加密类型处理器单测
 *
 * @author Ateng
 * @since 2026-10-16
 */
@DisplayName("持久层加密类型处理器单测")
class EncryptTypeHandlerTest {

    private EncryptTypeHandler handler;

    @BeforeEach
    void setUp() {
        handler = new EncryptTypeHandler();
        EncryptTypeHandler.setGlobalSecretKey(null); // 重置为默认内置密钥
        EncryptTypeHandler.setGlobalFailOnDecryptError(false); // 重置快速报错开关
    }

    @AfterEach
    void tearDown() {
        EncryptTypeHandler.setGlobalSecretKey(null);
        EncryptTypeHandler.setGlobalFailOnDecryptError(false);
    }

    @Test
    @DisplayName("写入数据时：自动将明文加密为 Base64 密文写入 PreparedStatement")
    void shouldEncryptPlaintextIntoPreparedStatement() throws SQLException {
        PreparedStatement ps = mock(PreparedStatement.class);
        String plaintext = "13800138000";

        handler.setNonNullParameter(ps, 1, plaintext, JdbcType.VARCHAR);

        // 验证写入的参数不是明文，并且解密后能够还原原始明文
        verify(ps).setString(org.mockito.ArgumentMatchers.eq(1), org.mockito.ArgumentMatchers.argThat(cipher -> {
            assertThat(cipher).isNotEqualTo(plaintext);
            assertThat(EncryptTypeHandler.decrypt(cipher)).isEqualTo(plaintext);
            return true;
        }));
    }

    @Test
    @DisplayName("读取数据时（按列名）：自动从 ResultSet 读取密文并解密为明文")
    void shouldDecryptCiphertextFromResultSetByColumnName() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        String plaintext = "张三丰";
        String ciphertext = EncryptTypeHandler.encrypt(plaintext);

        when(rs.getString("name")).thenReturn(ciphertext);

        String result = handler.getNullableResult(rs, "name");
        assertThat(result).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("读取数据时（按列索引）：自动从 ResultSet 读取密文并解密为明文")
    void shouldDecryptCiphertextFromResultSetByColumnIndex() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        String plaintext = "id_card_110101";
        String ciphertext = EncryptTypeHandler.encrypt(plaintext);

        when(rs.getString(2)).thenReturn(ciphertext);

        String result = handler.getNullableResult(rs, 2);
        assertThat(result).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("存储过程读取时：自动从 CallableStatement 读取密文并解密为明文")
    void shouldDecryptCiphertextFromCallableStatement() throws SQLException {
        CallableStatement cs = mock(CallableStatement.class);
        String plaintext = "bank_card_622202";
        String ciphertext = EncryptTypeHandler.encrypt(plaintext);

        when(cs.getString(3)).thenReturn(ciphertext);

        String result = handler.getNullableResult(cs, 3);
        assertThat(result).isEqualTo(plaintext);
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

        String result = handler.getNullableResult(rs, "legacy");
        assertThat(result).isEqualTo(legacyPlaintext);
    }

    @Test
    @DisplayName("支持全局自定义密钥动态注入与加解密")
    void shouldSupportCustomGlobalSecretKey() {
        String customKey = "CustomSecretKey1234567890abcdef";
        EncryptTypeHandler.setGlobalSecretKey(customKey);

        String plaintext = "sensitivePassword999";
        String ciphertext = EncryptTypeHandler.encrypt(plaintext);

        assertThat(ciphertext).isNotEqualTo(plaintext);
        assertThat(ciphertext).startsWith(EncryptTypeHandler.CIPHER_PREFIX_V1);
        assertThat(EncryptTypeHandler.decrypt(ciphertext)).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("密文带 v1: 前缀生成与无前缀历史密文平滑兼容解密")
    void shouldSupportV1PrefixAndLegacyNoPrefixCiphertext() {
        String plaintext = "my-secret-token-2026";
        String v1Cipher = EncryptTypeHandler.encrypt(plaintext);
        assertThat(v1Cipher).startsWith("v1:");
        assertThat(EncryptTypeHandler.decrypt(v1Cipher)).isEqualTo(plaintext);

        // 模拟剥离前缀的旧版历史密文，验证无缝平滑解密
        String legacyNoPrefixCipher = v1Cipher.substring(3);
        assertThat(EncryptTypeHandler.decrypt(legacyNoPrefixCipher)).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("默认 failOnDecryptError=false 时：密钥不匹配或损坏 v1 密文仍平滑回退原值，保持向后兼容")
    void shouldFallbackSilentlyByDefaultOnKeyMismatchAndCorruptedV1Ciphertext() {
        EncryptTypeHandler.setGlobalSecretKey("MockKeyOne1234567890");
        String cipher = EncryptTypeHandler.encryptDeterministic("13800138000");

        EncryptTypeHandler.setGlobalSecretKey("MockKeyTwo0987654321");
        assertThat(EncryptTypeHandler.decrypt(cipher)).isEqualTo(cipher);
        assertThat(EncryptTypeHandler.decrypt("v1:not-valid-base64!!!")).isEqualTo("v1:not-valid-base64!!!");
        assertThat(EncryptTypeHandler.decrypt("v1:AAAA")).isEqualTo("v1:AAAA");
    }

    @Test
    @DisplayName("开启全局 failOnDecryptError=true 时：v1 密文密钥错配或损坏快速抛出 IllegalStateException 且保留 cause，无前缀历史明文仍放行")
    void shouldFailFastWhenGlobalFailOnDecryptErrorEnabled() {
        EncryptTypeHandler.setGlobalSecretKey("MockNodeKeyA123456");
        String v1Cipher = EncryptTypeHandler.encryptDeterministic("sensitive-value-123");

        EncryptTypeHandler.setGlobalSecretKey("MockNodeKeyB654321");
        EncryptTypeHandler.setGlobalFailOnDecryptError(true);

        // 1. 密钥不一致解密失败：快速抛出 IllegalStateException 并完整保留底层 cause
        assertThatThrownBy(() -> EncryptTypeHandler.decrypt(v1Cipher))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("v1")
                .hasCauseInstanceOf(Exception.class);

        // 2. 非法 Base64 密文：快速报错并保留 cause
        assertThatThrownBy(() -> EncryptTypeHandler.decrypt("v1:not-valid-base64!!!"))
                .isInstanceOf(IllegalStateException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);

        // 3. 截断过短的 v1 密文：快速报错
        assertThatThrownBy(() -> EncryptTypeHandler.decrypt("v1:AAAA"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("截断");

        // 4. 正确密钥密文正常解密
        EncryptTypeHandler.setGlobalSecretKey("MockNodeKeyA123456");
        assertThat(EncryptTypeHandler.decrypt(v1Cipher)).isEqualTo("sensitive-value-123");

        // 5. 历史未加密纯明文（无 v1: 前缀）即使全局严格模式开启也安全原样返回
        assertThat(EncryptTypeHandler.decrypt("13800138000")).isEqualTo("13800138000");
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

        // 验证确定性写入输出与 EncryptTypeHandler.encryptDeterministic 一致
        PreparedStatement ps = mock(PreparedStatement.class);
        strictDeterministicHandler.setNonNullParameter(ps, 1, "13900139000", JdbcType.VARCHAR);
        verify(ps).setString(1, detCipher);

        // 同密钥可正常通过严格处理器读取解密
        ResultSet okRs = mock(ResultSet.class);
        when(okRs.getString("phone")).thenReturn(randomCipher);
        when(okRs.getString(1)).thenReturn(detCipher);
        when(okRs.getString("legacy")).thenReturn("plain-legacy-phone");
        assertThat(strictHandler.getNullableResult(okRs, "phone")).isEqualTo("secret-phone");
        assertThat(strictDeterministicHandler.getNullableResult(okRs, 1)).isEqualTo("13900139000");
        assertThat(strictHandler.getNullableResult(okRs, "legacy")).isEqualTo("plain-legacy-phone");

        // 切换错误密钥后，即使全局开关为 false，Strict* 处理器也必须立即快速报错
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
