package io.github.atengk.boot.sample.http.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 外部出站安全防线自检结果视图对象
 * 汇总 Opt-in 禁 3xx 重定向、安全 DnsResolver 内网拦截与显式剥离全部内部上下文头验证结果
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OutboundSecurityProbeVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 3xx 重定向实测接收到的 HTTP 状态码（启用 followRedirects=false 时原样返回 301/302/307/308）
     */
    private int redirectHttpStatus;

    /**
     * 未跟随重定向返回的目标 Location 响应头
     */
    private String locationHeader;

    /**
     * 是否未跟随跳转直接拦截返回 3xx（true 表示防重定向穿透生效）
     */
    private boolean redirectBlocked;

    /**
     * 外部安全外呼模板是否成功剥离 X-Trace-Id、X-Tenant-Id、X-User-Id 及 X-Ignore-Tenant
     */
    private boolean internalHeadersStripped;

    /**
     * SafeDnsResolver 是否成功拦截内网/保留地址（如 127.0.0.1）出站建连
     */
    private boolean internalDnsBlocked;

    /**
     * 被 SafeDnsResolver 拦截并中止建连的目标主机标识
     */
    private String blockedTargetHost;
}
