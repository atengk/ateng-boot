package io.github.atengk.boot.webhook.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Webhook 单次物理投递终态枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum WebhookDeliveryStatus implements IBaseEnum<String> {

    /**
     * 远端返回 2xx 响应，投递成功
     */
    SUCCESS("SUCCESS", "投递成功"),

    /**
     * 遭遇可重试失败且尚未耗尽最大尝试次数，等待外部补偿调度重试
     */
    RETRYABLE_FAILURE("RETRYABLE_FAILURE", "可重试失败"),

    /**
     * 遭遇不可重试终态失败或已达到最大尝试次数上限，进入死信终态
     */
    DEAD_LETTERED("DEAD_LETTERED", "已进入死信");

    private final String code;
    private final String label;
}
