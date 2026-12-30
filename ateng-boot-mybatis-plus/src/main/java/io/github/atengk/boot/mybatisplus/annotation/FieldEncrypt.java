package io.github.atengk.boot.mybatisplus.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 持久层字段透明加密标注注解
 * 声明实体字段在落盘写入数据库时自动执行认证加密（默认 {@code v2:} AES-256-GCM 或国密 SM4-128-GCM，支持多密钥环轮换），
 * 在查询读取时自动透明解密为真实明文（向下兼容 {@code v1:} 历史密文与无前缀历史明文）。
 * <p>
 * 配合 {@code @TableName(autoResultMap = true)} 与 {@code @TableField(typeHandler = EncryptTypeHandler.class)} 使用；
 * {@code EncryptTypeHandler} 的 {@code (Class<?>, Field)} 构造器会自动读取本注解的 {@link #deterministic()}
 * 与 {@link #failOnDecryptError()} 属性，亦可显式指定 {@code DeterministicEncryptTypeHandler}、
 * {@code StrictEncryptTypeHandler} 或 {@code StrictDeterministicEncryptTypeHandler}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface FieldEncrypt {

    /**
     * 是否启用确定性加密模式
     * 启用后将基于域隔离 HKDF 派生子密钥与 HMAC-SHA256 / HmacSM3 合成初始化向量（SIV）执行确定性 AEAD 认证加密，
     * 相同明文在相同密钥标识下始终生成一致密文，支持通过 DynamicQueryHelper 执行 EQ、NE、IN、NOT_IN 等精确等值检索。
     * 默认 false 为概率性随机 IV 认证加密（不可检索，抵御词频分析）。
     *
     * @return true 若为确定性加密；否则 false
     */
    boolean deterministic() default false;

    /**
     * 检测到受管密文（{@code v1:} / {@code v2:}）解密失败时是否快速报错，
     * 默认 false（遵循全局配置 {@code ateng.boot.mybatis-plus.crypto.fail-on-decrypt-error}）。
     * <p>
     * 设为 {@code true} 后，即使全局未开启严格模式，当前列遇到密钥错配、密文篡改或截断也将立即抛出 {@link IllegalStateException}。
     * </p>
     *
     * @return 是否在当前字段上开启解密失败快速报错
     */
    boolean failOnDecryptError() default false;
}
