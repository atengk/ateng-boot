package io.github.atengk.boot.notification.model;

/**
 * 无按钮且无跳转链接的交互卡片（{@link CardMessage}）在企微/钉钉端降级适配策略枚举
 * <p>
 * 鉴于企业微信 {@code template_card} 与钉钉 {@code actionCard} 协议均要求交互链接必填，
 * 本枚举决定未配置任何有效按钮或 {@code singleActionUrl} 时的报文处理行为。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-10
 */
public enum CardActionFallbackStrategy {

    /**
     * 降级渲染为原生 Markdown 消息（默认）：保留标题、主题色提示、主图与 @人，彻底消除伪造厂商官网 URL 且保证 100% 平台合规送达
     */
    DOWNGRADE_TO_MARKDOWN,

    /**
     * 兼容兜底默认官方 URL：仍渲染为卡片并填入平台默认官方地址（兼容旧版默认行为）
     */
    FALLBACK_DEFAULT_URL,

    /**
     * 省略卡片跳转区域/按钮字段：仍渲染为卡片结构但跳过填充伪造跳转 URL（适用于自建/定制接收网关）
     */
    OMIT_ACTION
}
