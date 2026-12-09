package io.github.atengk.boot.mfa.model;

/**
 * 一次性恢复码无早退全量扫描核销结果模型
 *
 * @param matched      是否命中任意一条有效恢复码哈希
 * @param matchedIndex 命中的哈希在入参列表中的 0-based 下标（未命中时为 {@code -1}）
 * @param matchedHash  命中的存储哈希值（未命中时为 {@code null}，可用于宿主侧原子删减该凭据）
 * @author Ateng
 * @since 2026-12-09
 */
public record RecoveryCodeMatchResult(
        boolean matched,
        int matchedIndex,
        String matchedHash
) {

    /**
     * 构造核销命中结果
     *
     * @param index 命中下标
     * @param hash  命中的存储哈希
     * @return 命中结果实例
     */
    public static RecoveryCodeMatchResult matched(int index, String hash) {
        return new RecoveryCodeMatchResult(true, index, hash);
    }

    /**
     * 构造核销未命中结果
     *
     * @return 未命中结果实例
     */
    public static RecoveryCodeMatchResult notMatched() {
        return new RecoveryCodeMatchResult(false, -1, null);
    }
}
