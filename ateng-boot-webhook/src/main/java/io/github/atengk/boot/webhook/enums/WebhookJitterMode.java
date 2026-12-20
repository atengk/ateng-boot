package io.github.atengk.boot.webhook.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Webhook 重试退避时间随机抖动策略枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum WebhookJitterMode implements IBaseEnum<String> {

    /**
     * 半区间平滑抖动：实际退避时延在 [0.5 * delay, 1.0 * delay] 内均匀分布（默认）
     */
    EQUAL("EQUAL", "半区间平滑抖动"),

    /**
     * 全区间随机抖动：实际退避时延在 [0, delay] 内均匀分布
     */
    FULL("FULL", "全区间随机抖动"),

    /**
     * 无随机抖动：严格返回确定性计算时延
     */
    NONE("NONE", "无随机抖动");

    private final String code;
    private final String label;
}
