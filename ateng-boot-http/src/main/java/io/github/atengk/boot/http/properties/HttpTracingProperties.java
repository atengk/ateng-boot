package io.github.atengk.boot.http.properties;

import lombok.Data;

/**
 * HTTP 链路追踪与四维上下文出站透传配置属性类
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Data
public class HttpTracingProperties {

    /**
     * 是否启用四维上下文出站透传拦截器（默认：true）
     */
    private boolean enabled = true;

    /**
     * 当单次调用与命名客户端均未显式指定 propagate-context 时的全局默认上下文透传策略（默认：true，保持既有内部微服务透传行为；
     * 设为 false 可开启“零信任默认不透传”模式，仅显式配置 propagate-context=true 的客户端才会透传租户与用户头）
     */
    private boolean defaultPropagateContext = true;

    /**
     * 当请求判定为非信任域（propagateContext = false）时是否仍保留注入 X-Trace-Id（默认：true，仅剥离租户与用户身份；
     * 设为 false 时连同 X-Trace-Id 一并剥离，避免向外部泄露内部链路追踪标识）
     */
    private boolean propagateTraceIdOnUntrusted = true;

    /**
     * 链路追踪标识请求头键名（默认：X-Trace-Id）
     */
    private String traceIdHeader = "X-Trace-Id";

    /**
     * 多租户标识请求头键名（默认：X-Tenant-Id）
     */
    private String tenantIdHeader = "X-Tenant-Id";

    /**
     * 当前登录用户标识请求头键名（默认：X-User-Id）
     */
    private String userIdHeader = "X-User-Id";

    /**
     * 忽略租户过滤标识请求头键名（默认：X-Ignore-Tenant）
     */
    private String ignoreTenantHeader = "X-Ignore-Tenant";
}
