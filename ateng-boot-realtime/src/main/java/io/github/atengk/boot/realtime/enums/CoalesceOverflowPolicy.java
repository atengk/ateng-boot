package io.github.atengk.boot.realtime.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 高频推流合流器待冲刷桶容量溢出治理策略枚举
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Getter
@RequiredArgsConstructor
public enum CoalesceOverflowPolicy {

    /**
     * 丢弃最旧挂起桶以腾出容量（默认，适合允许丢弃的行情/大屏/进度场景）
     */
    DROP_OLDEST("drop_oldest", "丢弃最旧桶"),

    /**
     * 立即冲刷最旧挂起桶后再写入新桶（避免静默丢失业务合流数据）
     */
    FLUSH_OLDEST("flush_oldest", "抢先冲刷最旧桶");

    private final String code;
    private final String description;
}
