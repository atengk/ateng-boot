package io.github.atengk.boot.notification.adapter;

import io.github.atengk.boot.notification.model.CardActionFallbackStrategy;
import io.github.atengk.boot.notification.properties.NotificationProperties;
import lombok.Builder;
import lombok.Getter;

/**
 * 协同平台报文构建行为控制选项
 * 统一向各平台 {@link NotificationPayloadBuilder} 传递无按钮卡片降级策略与未授权提及清洗开关
 *
 * @author Ateng
 * @since 2026-12-10
 */
@Getter
@Builder
public class NotificationPayloadOptions {

    private static final NotificationPayloadOptions DEFAULTS = NotificationPayloadOptions.builder().build();

    /**
     * 无按钮且无跳转 URL 的 CardMessage 适配策略，默认 DOWNGRADE_TO_MARKDOWN
     */
    @Builder.Default
    private final CardActionFallbackStrategy cardActionFallbackStrategy = CardActionFallbackStrategy.DOWNGRADE_TO_MARKDOWN;

    /**
     * 是否在清洗阶段中和正文内未授权的 {@code <@all>} / {@code <@userId>} / {@code <at>} 提及指令，默认 true
     */
    @Builder.Default
    private final boolean sanitizeUntrustedMentions = true;

    /**
     * 获取默认报文构建选项
     *
     * @return 默认不可变选项
     */
    public static NotificationPayloadOptions defaults() {
        return DEFAULTS;
    }

    /**
     * 基于全局通知配置属性构建报文控制选项
     *
     * @param properties 通知全局配置属性（为 null 时回退默认值）
     * @return 不可变选项实例
     */
    public static NotificationPayloadOptions from(NotificationProperties properties) {
        if (properties == null) {
            return DEFAULTS;
        }
        CardActionFallbackStrategy strategy = properties.getCardActionFallbackStrategy() != null
                ? properties.getCardActionFallbackStrategy()
                : CardActionFallbackStrategy.DOWNGRADE_TO_MARKDOWN;
        return NotificationPayloadOptions.builder()
                .cardActionFallbackStrategy(strategy)
                .sanitizeUntrustedMentions(properties.isSanitizeUntrustedMentions())
                .build();
    }
}
