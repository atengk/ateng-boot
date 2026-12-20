package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;

import java.util.Objects;

/**
 * 默认实时连接租户归属解析器
 * <p>
 * 当类路径存在 {@code ateng-boot-satoken} 且容器内配置了超级管理员跨租户切换规则时，
 * 严格对齐 {@code ateng.boot.satoken.tenant}（{@code allowSuperAdminSwitch}、{@code platformTenantIds}
 * 与可选 {@code TenantHeaderSwitchValidator}）与 {@code isSuperAdmin} 校验 {@code X-Tenant-Id} 请求头
 * （以及显式开启 {@code ateng.boot.realtime.auth.allow-query-tenant-switch=true} 时的 {@code ?tenantId} 参数）；
 * 未引入 {@code ateng-boot-satoken} 或未满足切换条件时采取 Fail-Closed 策略，发现跨租户尝试立即抛出 403。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class DefaultRealtimeTenantResolver implements RealtimeTenantResolver {

    public static final String DEFAULT_TENANT_HEADER = "X-Tenant-Id";

    private final RealtimeProperties properties;
    private final ApplicationContext applicationContext;

    public DefaultRealtimeTenantResolver() {
        this(new RealtimeProperties(), null);
    }

    public DefaultRealtimeTenantResolver(RealtimeProperties properties, ApplicationContext applicationContext) {
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.applicationContext = applicationContext;
    }

    @Override
    public Long resolveTenantId(RealtimeHandshakeContext context,
                                String loginType,
                                Object loginId,
                                Long originTenantId,
                                Object rawLoginUser) {
        if (context == null) {
            return originTenantId;
        }
        RealtimeProperties.AuthProperties authProps = properties.getAuth();
        String configuredHeader = authProps != null ? authProps.getTenantHeaderName() : null;
        boolean allowQuerySwitch = authProps != null && authProps.isAllowQueryTenantSwitch();

        if (AtengSaTokenSupport.isAvailable()) {
            return AtengSaTokenSupport.resolveSwitchedTenantId(
                    context, loginType, loginId, originTenantId, rawLoginUser, configuredHeader, allowQuerySwitch, applicationContext);
        }

        String headerName = (configuredHeader != null && !configuredHeader.isBlank())
                ? configuredHeader.trim()
                : DEFAULT_TENANT_HEADER;
        String rawTarget = context.getHeader(headerName);
        String source = "header(" + headerName + ")";
        if ((rawTarget == null || rawTarget.isBlank()) && allowQuerySwitch) {
            rawTarget = context.getQueryParam("tenantId");
            source = "query(tenantId)";
        }
        if (rawTarget == null || rawTarget.isBlank()) {
            return originTenantId;
        }
        Long targetTenantId = parseTenantIdStrictly(rawTarget, source);
        if (Objects.equals(targetTenantId, originTenantId)) {
            return originTenantId;
        }
        throw new RealtimeAuthRejectedException(HttpStatus.FORBIDDEN,
                "未引入 ateng-boot-satoken 跨租户治理组件或缺少自定义 RealtimeTenantResolver，拒绝跨租户切换: " + source);
    }

    static Long parseTenantIdStrictly(String rawTarget, String source) {
        try {
            return Long.parseLong(rawTarget.trim());
        } catch (NumberFormatException ex) {
            throw new RealtimeAuthRejectedException(HttpStatus.BAD_REQUEST,
                    "非法的租户标识格式: " + source);
        }
    }
}
