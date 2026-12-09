package io.github.atengk.boot.mybatisplus.handler;

/**
 * 严格模式数据持久层透明加解密 MyBatis 类型处理器
 * <p>
 * 写入行为与 {@link EncryptTypeHandler} 完全一致（随机 IV AES-CBC 加密并前置 {@code v1:} 版本标识）；
 * 读取时强制开启列级 {@code failOnDecryptError = true}，即使全局 {@code ateng.boot.mybatis-plus.crypto.fail-on-decrypt-error=false}，
 * 检测到带 {@code v1:} 前缀的密文发生密钥不匹配、损坏或截断时也将立即抛出 {@link IllegalStateException} 快速报错，
 * 同时保持无 {@code v1:} 前缀的历史明文数据平滑兼容。
 * 配合 {@code @FieldEncrypt(failOnDecryptError = true)} 与 {@code @TableField(typeHandler = StrictEncryptTypeHandler.class)} 使用。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class StrictEncryptTypeHandler extends EncryptTypeHandler {

    /**
     * 默认构造器（强制开启当前列的解密失败快速报错策略）
     */
    public StrictEncryptTypeHandler() {
        super(true);
    }
}
