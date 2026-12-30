package io.github.atengk.boot.mybatisplus.handler;

import java.lang.reflect.Field;

/**
 * 严格模式数据持久层透明加解密 MyBatis 类型处理器
 * <p>
 * 写入行为与 {@link EncryptTypeHandler} 默认随机 IV 认证加密一致；
 * 读取时强制开启列级 {@code failOnDecryptError = true}，即使全局 {@code ateng.boot.mybatis-plus.crypto.fail-on-decrypt-error=false}，
 * 检测到受管密文（{@code v2:} 或 {@code v1:}）发生密钥不匹配、认证篡改或截断时也将立即抛出 {@link IllegalStateException} 快速报错，
 * 同时保持无受管前缀的历史明文数据平滑兼容。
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
        super(false, Boolean.TRUE);
    }

    /**
     * MyBatis 类型构造器
     *
     * @param type 目标字段类型
     */
    public StrictEncryptTypeHandler(Class<?> type) {
        super(false, Boolean.TRUE);
    }

    /**
     * MyBatis-Plus 字段构造器
     *
     * @param type  目标字段类型
     * @param field 目标实体字段元信息
     */
    public StrictEncryptTypeHandler(Class<?> type, Field field) {
        super(false, Boolean.TRUE);
    }
}
