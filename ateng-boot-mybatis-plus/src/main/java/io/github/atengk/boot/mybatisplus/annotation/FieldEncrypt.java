package io.github.atengk.boot.mybatisplus.annotation;

import io.github.atengk.boot.mybatisplus.handler.EncryptTypeHandler;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 持久层字段透明加密标注注解
 * 声明实体字段在落盘写入数据库时自动加密为 AES 密文，在查询读取时自动解密为明文
 * 配合 @TableField(typeHandler = EncryptTypeHandler.class) 使用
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
     * 启用后将基于 HMAC-SHA256 合成初始化向量（SIV）执行确定性 AES-CBC 加密，
     * 相同明文始终生成一致密文，支持通过 DynamicQueryHelper 执行 EQ、NE、IN、NOT_IN 等精确等值检索。
     * 默认 false 为概率性随机 IV 加密（不可检索，抵御词频分析）。
     *
     * @return true 若为确定性加密；否则 false
     */
    boolean deterministic() default false;

    /**
     * 检测到带 "v1:" 前缀的密文解密失败时是否快速报错，默认 false（遵循全局配置 ateng.boot.mybatis-plus.crypto.fail-on-decrypt-error）。
     * <p>
     * 若需在全局未开启严格模式时针对单个高敏列单独开启解密失败快速报错，可将此属性设为 {@code true}，
     * 并配合 {@code @TableField(typeHandler = StrictEncryptTypeHandler.class)}
     * （确定性检索列配合 {@code StrictDeterministicEncryptTypeHandler.class}）使用。
     * </p>
     *
     * @return 是否在当前字段上开启解密失败快速报错
     */
    boolean failOnDecryptError() default false;
}
