package io.github.atengk.boot.sample.mfa.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 单条恢复码与哈希比对结果视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
public class RecoverySingleVerifyVO {

    private boolean matched;
    private boolean needsRehash;
}
