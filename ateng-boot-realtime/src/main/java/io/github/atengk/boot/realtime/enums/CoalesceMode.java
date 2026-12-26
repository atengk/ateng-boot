package io.github.atengk.boot.realtime.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 群组高频推流窗口合流策略枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@RequiredArgsConstructor
public enum CoalesceMode {

    /**
     * 最新值覆盖模式（Last-Write-Wins）：同一时间窗口内针对相同合流键仅保留最后写入的一帧消息
     */
    LATEST_ONLY("latest_only", "最新值覆盖"),

    /**
     * 微批合并模式（Micro-Batch）：同一时间窗口内收集多条消息的 data 载荷合并为单一
     * {@code RealtimeMessage<List<Object>>} 下发，并保留调用方原始 {@code event} 与元数据
     */
    MICRO_BATCH("micro_batch", "微批合并");

    private final String code;
    private final String description;
}
