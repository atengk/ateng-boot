package io.github.atengk.boot.realtime.enums;

/**
 * WebSocket 握手响应头 {@code Sec-WebSocket-Protocol} 回写清洗策略枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
public enum SubprotocolEchoMode {

    /**
     * 安全白名单模式（默认）：仅在鉴权成功后回写首个命中允许列表且绝不等于提取 Token 的子协议
     */
    WHITELIST,

    /**
     * 静默禁用模式：即使客户端携带 Sec-WebSocket-Protocol 也不回写该响应头
     */
    NONE,

    /**
     * 历史兼容模式：仅在鉴权成功后兼容回写客户端首个声明的子协议
     */
    LEGACY
}
