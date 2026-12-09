package io.github.atengk.boot.mybatisplus.handler;

/**
 * 严格模式确定性数据持久层透明加解密 MyBatis 类型处理器
 * <p>
 * 写入行为与 {@link DeterministicEncryptTypeHandler} 完全一致（HMAC-SHA256 SIV 确定性 AES-CBC 加密，支持精确等值检索）；
 * 读取时强制开启列级 {@code failOnDecryptError = true}，即使全局 {@code ateng.boot.mybatis-plus.crypto.fail-on-decrypt-error=false}，
 * 检测到带 {@code v1:} 前缀的密文发生密钥不匹配、损坏或截断时也将立即抛出 {@link IllegalStateException} 快速报错。
 * 配合 {@code @FieldEncrypt(deterministic = true, failOnDecryptError = true)} 与
 * {@code @TableField(typeHandler = StrictDeterministicEncryptTypeHandler.class)} 使用。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class StrictDeterministicEncryptTypeHandler extends DeterministicEncryptTypeHandler {

    /**
     * 默认构造器（强制开启当前确定性加密列的解密失败快速报错策略）
     */
    public StrictDeterministicEncryptTypeHandler() {
        super(true);
    }
}
