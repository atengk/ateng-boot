package io.github.atengk.boot.sample.mfa.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 账户恢复码全量扫描与原子核销响应视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class RecoveryConsumeVO {

    private boolean consumed;
    private int matchedIndex;
    private int remainingCount;
    private boolean needsRehash;
}
