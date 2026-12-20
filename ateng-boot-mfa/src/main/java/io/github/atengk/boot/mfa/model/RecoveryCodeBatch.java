package io.github.atengk.boot.mfa.model;

import java.util.List;

/**
 * 一次性紧急恢复码成对签发载体
 * <p>
 * 强制深拷贝为不可变列表并在 {@link #toString()} 中严禁输出任何明文恢复码或存储哈希，
 * 保障生产日志零凭据外泄。
 * </p>
 *
 * @param plainCodes  展示给用户妥善保存的一次性恢复码明文列表
 * @param hashedCodes 供业务侧持久化存储的 PBKDF2-HMAC-SHA256 加盐慢哈希列表（与明文下标一一对应）
 * @author Ateng
 * @since 2026-12-09
 */
public record RecoveryCodeBatch(
        List<String> plainCodes,
        List<String> hashedCodes
) {

    public RecoveryCodeBatch {
        plainCodes = plainCodes == null ? List.of() : List.copyOf(plainCodes);
        hashedCodes = hashedCodes == null ? List.of() : List.copyOf(hashedCodes);
    }

    @Override
    public String toString() {
        return "RecoveryCodeBatch["
                + "count=" + plainCodes.size()
                + ", plainCodes=[PROTECTED]"
                + ", hashedCodes=[PROTECTED]"
                + ']';
    }
}
