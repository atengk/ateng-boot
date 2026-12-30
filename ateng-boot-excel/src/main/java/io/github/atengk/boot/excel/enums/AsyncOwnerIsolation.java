package io.github.atengk.boot.excel.enums;

/**
 * 异步导出任务属主隔离策略枚举
 * <p>
 * 用于控制任务状态查询、主动取消与文件下载等接口的跨租户 / 跨用户越权（IDOR）防卫口径。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public enum AsyncOwnerIsolation {

    /**
     * 不启用属主校验（默认，100% 兼容无登录上下文或单租户存量调用）
     */
    NONE,

    /**
     * 租户级隔离：任务记录了非空 {@code tenantId} 时，仅允许同租户上下文访问，缺失或不匹配一律 Fail-Closed 拒绝
     */
    TENANT,

    /**
     * 租户与用户双重隔离：任务记录了非空 {@code tenantId} 或 {@code userId} 时，必须同时匹配当前租户与当前用户，缺失或不匹配一律 Fail-Closed 拒绝
     */
    USER_AND_TENANT
}
