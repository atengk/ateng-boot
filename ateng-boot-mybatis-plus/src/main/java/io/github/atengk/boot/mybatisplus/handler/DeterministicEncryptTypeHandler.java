package io.github.atengk.boot.mybatisplus.handler;

import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;

import java.lang.reflect.Field;

/**
 * 确定性数据持久层透明加解密 MyBatis 类型处理器
 * <p>
 * 写入数据库时基于域隔离 HKDF 子密钥与 HMAC-SHA256 / HmacSM3 合成初始化向量（SIV）执行确定性 AEAD 认证加密
 * （{@code v2:<AES_SIV|SM4_SIV>:<keyId>:<payload>}，灰度回滚至 {@code V1} 时输出 {@code v1:} 确定性密文），
 * 对相同明文在相同密钥下始终生成一致密文，支持精确等值检索（EQ/NE/IN/NOT_IN）；
 * 读取时复用父类透明解密与多密钥环/历史明文平滑兼容能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-09
 */
public class DeterministicEncryptTypeHandler extends EncryptTypeHandler {

    /**
     * 默认构造器（确定性加密，遵循全局 failOnDecryptError 配置）
     */
    public DeterministicEncryptTypeHandler() {
        super(true, null);
    }

    /**
     * MyBatis 类型构造器
     *
     * @param type 目标字段类型
     */
    public DeterministicEncryptTypeHandler(Class<?> type) {
        super(true, null);
    }

    /**
     * MyBatis-Plus 字段感知构造器：自动感知 {@link FieldEncrypt#failOnDecryptError()} 列级严格模式
     *
     * @param type  目标字段类型
     * @param field 目标实体字段元信息
     */
    public DeterministicEncryptTypeHandler(Class<?> type, Field field) {
        super(true, resolveStrictOverride(field));
    }

    /**
     * 受保护构造器（支持列级严格模式处理器显式覆写 failOnDecryptError 策略）
     *
     * @param failOnDecryptError 检测到受管密文解密失败时是否快速报错
     */
    protected DeterministicEncryptTypeHandler(boolean failOnDecryptError) {
        super(true, failOnDecryptError);
    }

    private static Boolean resolveStrictOverride(Field field) {
        if (field == null) {
            return null;
        }
        FieldEncrypt annotation = field.getAnnotation(FieldEncrypt.class);
        return (annotation != null && annotation.failOnDecryptError()) ? Boolean.TRUE : null;
    }
}
