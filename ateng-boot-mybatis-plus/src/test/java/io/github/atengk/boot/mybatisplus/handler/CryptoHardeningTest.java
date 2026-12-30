package io.github.atengk.boot.mybatisplus.handler;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.enums.CryptoAlgorithm;
import io.github.atengk.boot.mybatisplus.enums.CryptoWriteVersion;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 透明字段加密 V2 AEAD（AES-GCM / SM4-GCM / SIV）、多密钥环无停机轮换与启动期四重体检对抗测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("透明字段加密 V2 AEAD、国密 SM4、多密钥轮换与启动体检测试")
class CryptoHardeningTest {

    @AfterEach
    void resetCryptoState() {
        EncryptTypeHandler.resetGlobalConfig();
    }

    @Test
    @DisplayName("AES-GCM 与国密 SM4-GCM 均输出 v2 前缀且随机 IV 防模式泄露，密文篡改时严格模式立即拒止")
    void shouldSupportAesGcmAndSm4GcmAndRejectTampering() {
        MybatisPlusProperties.CryptoProperties aesProps = new MybatisPlusProperties.CryptoProperties();
        aesProps.setSecretKey("raw:prod-aes-master-secret-2026");
        aesProps.setAlgorithm(CryptoAlgorithm.AES_GCM);
        aesProps.setWriteVersion(CryptoWriteVersion.V2);
        EncryptTypeHandler.configure(aesProps);

        String plain = "13800138000";
        String c1 = EncryptTypeHandler.encrypt(plain);
        String c2 = EncryptTypeHandler.encrypt(plain);
        assertThat(c1).startsWith("v2:AES_GCM:default:");
        assertThat(c2).startsWith("v2:AES_GCM:default:");
        assertThat(c1).isNotEqualTo(c2);
        assertThat(EncryptTypeHandler.decrypt(c1)).isEqualTo(plain);
        assertThat(EncryptTypeHandler.isManagedCiphertext(c1)).isTrue();

        // 篡改 AEAD 负载尾字节：严格处理器在全局 failOnDecryptError=false 下仍必须 Fail-Closed 抛错
        String tampered = tamperLastBase64Char(c1);
        StrictEncryptTypeHandler strictHandler = new StrictEncryptTypeHandler();
        java.sql.ResultSet rs = org.mockito.Mockito.mock(java.sql.ResultSet.class);
        try {
            org.mockito.Mockito.when(rs.getString("phone")).thenReturn(tampered);
        } catch (Exception ignored) {
        }
        assertThatThrownBy(() -> strictHandler.getNullableResult(rs, "phone"))
                .isInstanceOf(IllegalStateException.class);

        // 切换至国密 SM4-GCM 写入，且原有 AES-GCM 密文仍可无缝双向兼容解密
        MybatisPlusProperties.CryptoProperties sm4Props = new MybatisPlusProperties.CryptoProperties();
        sm4Props.setSecretKey("raw:prod-aes-master-secret-2026");
        sm4Props.setAlgorithm(CryptoAlgorithm.SM4_GCM);
        sm4Props.setWriteVersion(CryptoWriteVersion.V2);
        EncryptTypeHandler.configure(sm4Props);

        String sm4Cipher = EncryptTypeHandler.encrypt(plain);
        assertThat(sm4Cipher).startsWith("v2:SM4_GCM:default:");
        assertThat(EncryptTypeHandler.decrypt(sm4Cipher)).isEqualTo(plain);
        assertThat(EncryptTypeHandler.decrypt(c1)).isEqualTo(plain);
    }

    @Test
    @DisplayName("确定性加密 AES-SIV 与 SM4-SIV 恒定输出支持等值检索，且严格模式阻断篡改")
    void shouldSupportDeterministicAesSivAndSm4Siv() {
        MybatisPlusProperties.CryptoProperties props = new MybatisPlusProperties.CryptoProperties();
        props.setSecretKey("base64:" + Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes()));
        props.setAlgorithm(CryptoAlgorithm.AES_GCM);
        EncryptTypeHandler.configure(props);

        String email = "alice@example.com";
        String d1 = EncryptTypeHandler.encryptDeterministic(email);
        String d2 = EncryptTypeHandler.encryptDeterministic(email);
        String dOther = EncryptTypeHandler.encryptDeterministic("bob@example.com");
        assertThat(d1).startsWith("v2:AES_SIV:default:");
        assertThat(d1).isEqualTo(d2);
        assertThat(d1).isNotEqualTo(dOther);
        assertThat(EncryptTypeHandler.decrypt(d1)).isEqualTo(email);

        StrictDeterministicEncryptTypeHandler strictDet = new StrictDeterministicEncryptTypeHandler();
        java.sql.ResultSet detRs = org.mockito.Mockito.mock(java.sql.ResultSet.class);
        try {
            org.mockito.Mockito.when(detRs.getString("email")).thenReturn(tamperLastBase64Char(d1));
        } catch (Exception ignored) {
        }
        assertThatThrownBy(() -> strictDet.getNullableResult(detRs, "email"))
                .isInstanceOf(IllegalStateException.class);

        // 切换 SM4_GCM 后确定性加密自动路由至 SM4_SIV
        props.setAlgorithm(CryptoAlgorithm.SM4_GCM);
        EncryptTypeHandler.configure(props);
        String sm4Det = EncryptTypeHandler.encryptDeterministic(email);
        assertThat(sm4Det).startsWith("v2:SM4_SIV:default:");
        assertThat(sm4Det).isEqualTo(EncryptTypeHandler.encryptDeterministic(email));
        assertThat(EncryptTypeHandler.decrypt(sm4Det)).isEqualTo(email);
        assertThat(EncryptTypeHandler.decrypt(d1)).isEqualTo(email);
    }

    @Test
    @DisplayName("多密钥环轮换：v1 历史密文 -> v2:k1 -> v2:k2 跨版本无停机平滑解密")
    void shouldRotateKeyRingWithoutDowntimeAcrossV1AndV2() {
        String legacyKey = "LegacySecretKey2025ForV1";
        // 阶段 1：写入 V1 历史密文
        MybatisPlusProperties.CryptoProperties v1Props = new MybatisPlusProperties.CryptoProperties();
        v1Props.setSecretKey(legacyKey);
        v1Props.setWriteVersion(CryptoWriteVersion.V1);
        EncryptTypeHandler.configure(v1Props);
        String v1Cipher = EncryptTypeHandler.encrypt("secret-v1");
        assertThat(v1Cipher).startsWith("v1:");

        // 阶段 2：升级 V2 并激活 k1（保留 legacy default 密钥兼容 v1）
        MybatisPlusProperties.CryptoProperties k1Props = new MybatisPlusProperties.CryptoProperties();
        k1Props.setSecretKey(legacyKey);
        k1Props.setActiveKeyId("k1");
        k1Props.setKeys(new LinkedHashMap<>(Map.of("k1", "raw:key-ring-k1-secret-material")));
        EncryptTypeHandler.configure(k1Props);
        String k1Cipher = EncryptTypeHandler.encrypt("secret-k1");
        assertThat(k1Cipher).startsWith("v2:AES_GCM:k1:");

        // 阶段 3：轮换激活主密钥至 k2，同时保留 k1 与 default
        MybatisPlusProperties.CryptoProperties k2Props = new MybatisPlusProperties.CryptoProperties();
        k2Props.setSecretKey(legacyKey);
        k2Props.setActiveKeyId("k2");
        Map<String, String> ring = new LinkedHashMap<>();
        ring.put("k1", "raw:key-ring-k1-secret-material");
        ring.put("k2", "hex:00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff");
        k2Props.setKeys(ring);
        EncryptTypeHandler.configure(k2Props);

        String k2Cipher = EncryptTypeHandler.encrypt("secret-k2");
        assertThat(k2Cipher).startsWith("v2:AES_GCM:k2:");
        assertThat(EncryptTypeHandler.decrypt(k2Cipher)).isEqualTo("secret-k2");
        assertThat(EncryptTypeHandler.decrypt(k1Cipher)).isEqualTo("secret-k1");
        assertThat(EncryptTypeHandler.decrypt(v1Cipher)).isEqualTo("secret-v1");
    }

    @Test
    @DisplayName("字段感知构造器应原生激活 @FieldEncrypt(deterministic=true, failOnDecryptError=true)")
    void shouldHonorFieldEncryptAnnotationAttributesInFieldAwareConstructor() throws Exception {
        MybatisPlusProperties.CryptoProperties props = new MybatisPlusProperties.CryptoProperties();
        props.setSecretKey("raw:field-aware-key-2026");
        props.setFailOnDecryptError(false);
        EncryptTypeHandler.configure(props);

        Field field = ValidCryptoEntity.class.getDeclaredField("idCard");
        EncryptTypeHandler handler = new EncryptTypeHandler(String.class, field);

        // 确认 deterministic=true 与 failOnDecryptError=true 均自动激活
        java.sql.PreparedStatement ps = org.mockito.Mockito.mock(java.sql.PreparedStatement.class);
        org.mockito.ArgumentCaptor<String> captor = org.mockito.ArgumentCaptor.forClass(String.class);
        handler.setNonNullParameter(ps, 1, "440301199001011234", null);
        handler.setNonNullParameter(ps, 2, "440301199001011234", null);
        org.mockito.Mockito.verify(ps, org.mockito.Mockito.times(2)).setString(org.mockito.ArgumentMatchers.anyInt(), captor.capture());
        String c1 = captor.getAllValues().get(0);
        String c2 = captor.getAllValues().get(1);
        assertThat(c1).startsWith("v2:AES_SIV:").isEqualTo(c2);

        java.sql.ResultSet tamperedRs = org.mockito.Mockito.mock(java.sql.ResultSet.class);
        org.mockito.Mockito.when(tamperedRs.getString("id_card")).thenReturn(tamperLastBase64Char(c1));
        assertThatThrownBy(() -> handler.getNullableResult(tamperedRs, "id_card"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("CryptoEntityStartupValidator 应拦截全部四类危险实体加密配置并放行合规实体")
    void shouldValidateAllFourRulesInCryptoEntityStartupValidator() {
        MybatisPlusProperties.CryptoProperties validKeyProps = new MybatisPlusProperties.CryptoProperties();
        validKeyProps.setSecretKey("raw:validator-prod-key-2026");
        EncryptTypeHandler.configure(validKeyProps);

        TableInfo validInfo = buildTableInfo(ValidCryptoEntity.class);
        assertThatCode(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(validInfo), validKeyProps))
                .doesNotThrowAnyException();

        // 规则 1：标注 @FieldEncrypt 漏配 TypeHandler
        TableInfo missingHandler = buildTableInfo(MissingHandlerEntity.class);
        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(missingHandler), validKeyProps))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未配置 EncryptTypeHandler");

        // 规则 2：配置 EncryptTypeHandler 漏开 autoResultMap = true
        TableInfo missingAutoResultMap = buildTableInfo(MissingAutoResultMapEntity.class);
        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(missingAutoResultMap), validKeyProps))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("autoResultMap = true");

        // 规则 3：deterministic 策略冲突
        TableInfo conflictDeterministic = buildTableInfo(ConflictDeterministicEntity.class);
        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(conflictDeterministic), validKeyProps))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("deterministic");

        // 规则 4：存在加密实体但未配置独立密钥时默认阻断启动，显式 allowInsecureDevKey=true 才放行
        EncryptTypeHandler.resetGlobalConfig();
        MybatisPlusProperties.CryptoProperties defaultDevProps = new MybatisPlusProperties.CryptoProperties();
        assertThatThrownBy(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(validInfo), defaultDevProps))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allow-insecure-dev-key");

        defaultDevProps.setAllowInsecureDevKey(true);
        assertThatCode(() -> CryptoEntityStartupValidator.validateTableInfos(List.of(validInfo), defaultDevProps))
                .doesNotThrowAnyException();
    }

    private static TableInfo buildTableInfo(Class<?> entityClass) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        return TableInfoHelper.initTableInfo(assistant, entityClass);
    }

    private static String tamperLastBase64Char(String cipherText) {
        int lastIdx = cipherText.length() - 1;
        char last = cipherText.charAt(lastIdx);
        char replacement = (last == 'A') ? 'B' : 'A';
        return cipherText.substring(0, lastIdx) + replacement;
    }

    @TableName(value = "t_crypto_valid", autoResultMap = true)
    static class ValidCryptoEntity {
        private Long id;

        @FieldEncrypt(deterministic = true, failOnDecryptError = true)
        @TableField(typeHandler = EncryptTypeHandler.class)
        private String idCard;
    }

    @TableName(value = "t_crypto_missing_handler", autoResultMap = true)
    static class MissingHandlerEntity {
        private Long id;

        @FieldEncrypt
        private String phone;
    }

    @TableName("t_crypto_missing_auto_rm")
    static class MissingAutoResultMapEntity {
        private Long id;

        @FieldEncrypt
        @TableField(typeHandler = EncryptTypeHandler.class)
        private String phone;
    }

    @TableName(value = "t_crypto_conflict", autoResultMap = true)
    static class ConflictDeterministicEntity {
        private Long id;

        @FieldEncrypt(deterministic = false)
        @TableField(typeHandler = DeterministicEncryptTypeHandler.class)
        private String email;
    }
}
