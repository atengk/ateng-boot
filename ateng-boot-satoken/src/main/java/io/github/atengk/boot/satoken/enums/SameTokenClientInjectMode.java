package io.github.atengk.boot.satoken.enums;

/**
 * 微服务内部 Same-Token 出站客户端注入边界策略枚举
 * <p>
 * 用于约束 {@code SameTokenClientHttpRequestInterceptor} 自动注入 {@code SA-SAME-TOKEN} 的目标主机范围，
 * 防止调用公网第三方 API 或 Webhook 时泄露内网零信任凭据。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public enum SameTokenClientInjectMode {

    /**
     * 安全默认模式：仅向显式 {@code client-allowed-hosts} 白名单、本地环回（localhost/127.0.0.1/::1）、
     * RFC1918/ULA 私网 IP 以及无点号内网服务名（如 {@code order-service}）注入，自动阻断公网第三方域名
     */
    ALLOWLIST_OR_LOCAL,

    /**
     * 严格白名单模式：仅当目标主机命中 {@code client-allowed-hosts} 时才注入
     */
    ALLOWLIST_ONLY,

    /**
     * 兼容全量模式：向所有出站请求无条件注入（存在向外部接口外泄内网密钥风险，仅用于明确知悉风险的过渡场景）
     */
    ALL
}
