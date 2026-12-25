package io.github.atengk.boot.web.filter;

import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.core.Ordered;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.Objects;

/**
 * HTTP 安全响应头防御与容器指纹清洗过滤器
 * <p>
 * 以高优先级（{@code HIGHEST_PRECEDENCE + 5}）注册并覆盖 {@code ERROR} 分发，确保前置 IP/CORS/413 短路响应
 * 与容器 {@code /error} 响应均完整携带 OWASP ASVS 现代基线安全响应头：
 * 1. 默认注入 {@code X-Content-Type-Options: nosniff}、{@code X-Frame-Options: SAMEORIGIN}、
 * {@code X-XSS-Protection: 0}（防 XS-Leaks）与 {@code Referrer-Policy: strict-origin-when-cross-origin}；
 * 2. 支持按需配置 {@code Content-Security-Policy}、{@code Permissions-Policy}、仅 HTTPS 生效的
 * {@code Strict-Transport-Security} 及跨源隔离头（COOP/CORP/COEP）；
 * 3. 主动擦除 {@code Server} 与 {@code X-Powered-By} 技术栈指纹，并在 {@code reset()} 后自动补齐基线头。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class SecurityHeadersFilter extends OncePerRequestFilter implements Ordered {

    /**
     * 过滤器执行优先级：紧随 TraceFilter(+0) 之后，早于 IP 防火墙(+10)、CORS(+20) 与请求体缓存(+30)
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 5;

    public static final String HEADER_X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";
    public static final String HEADER_X_FRAME_OPTIONS = "X-Frame-Options";
    public static final String HEADER_X_XSS_PROTECTION = "X-XSS-Protection";
    public static final String HEADER_REFERRER_POLICY = "Referrer-Policy";
    public static final String HEADER_CONTENT_SECURITY_POLICY = "Content-Security-Policy";
    public static final String HEADER_PERMISSIONS_POLICY = "Permissions-Policy";
    public static final String HEADER_STRICT_TRANSPORT_SECURITY = "Strict-Transport-Security";
    public static final String HEADER_CROSS_ORIGIN_OPENER_POLICY = "Cross-Origin-Opener-Policy";
    public static final String HEADER_CROSS_ORIGIN_RESOURCE_POLICY = "Cross-Origin-Resource-Policy";
    public static final String HEADER_CROSS_ORIGIN_EMBEDDER_POLICY = "Cross-Origin-Embedder-Policy";
    public static final String HEADER_SERVER = "Server";
    public static final String HEADER_X_POWERED_BY = "X-Powered-By";

    public static final String VALUE_NOSNIFF = "nosniff";

    private final WebProperties.SecurityHeadersProperties properties;

    public SecurityHeadersFilter(WebProperties.SecurityHeadersProperties properties) {
        this.properties = Objects.requireNonNull(properties, "SecurityHeadersProperties must not be null");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        // 1. 若全局未启用或命中排除路径白名单，直接放行
        if (!properties.isEnabled() || ServletUtil.matchesAnyPath(request, properties.getExcludeUrls())) {
            filterChain.doFilter(request, response);
            return;
        }

        // 2. 注入配置的基线安全响应头（containsHeader 守卫防覆盖）
        boolean isSecureRequest = request != null && request.isSecure();
        injectSecurityHeaders(response, isSecureRequest);

        // 3. 包装响应对象以擦除或隐藏 Server / X-Powered-By 指纹头，并在 reset() 后重新补齐基线头
        boolean needWrapper = properties.isRemoveServerHeader() || properties.isRemovePoweredByHeader();
        HttpServletResponse effectiveResponse = needWrapper
                ? new SecurityHeadersResponseWrapper(response, properties.isRemoveServerHeader(),
                        properties.isRemovePoweredByHeader(), () -> injectSecurityHeaders(response, isSecureRequest))
                : response;

        // 4. 执行后续过滤器链与 Servlet
        filterChain.doFilter(request, effectiveResponse);
    }

    private void injectSecurityHeaders(HttpServletResponse response, boolean isSecureRequest) {
        // (1) X-Content-Type-Options: nosniff
        if (properties.isContentTypeOptions() && !response.containsHeader(HEADER_X_CONTENT_TYPE_OPTIONS)) {
            response.setHeader(HEADER_X_CONTENT_TYPE_OPTIONS, VALUE_NOSNIFF);
        }
        // (2) X-Frame-Options
        if (StringUtils.hasText(properties.getFrameOptions()) && !response.containsHeader(HEADER_X_FRAME_OPTIONS)) {
            response.setHeader(HEADER_X_FRAME_OPTIONS, properties.getFrameOptions());
        }
        // (3) X-XSS-Protection
        if (StringUtils.hasText(properties.getXssProtection()) && !response.containsHeader(HEADER_X_XSS_PROTECTION)) {
            response.setHeader(HEADER_X_XSS_PROTECTION, properties.getXssProtection());
        }
        // (4) Referrer-Policy
        if (StringUtils.hasText(properties.getReferrerPolicy()) && !response.containsHeader(HEADER_REFERRER_POLICY)) {
            response.setHeader(HEADER_REFERRER_POLICY, properties.getReferrerPolicy());
        }
        // (5) Content-Security-Policy (可选)
        if (StringUtils.hasText(properties.getContentSecurityPolicy()) && !response.containsHeader(HEADER_CONTENT_SECURITY_POLICY)) {
            response.setHeader(HEADER_CONTENT_SECURITY_POLICY, properties.getContentSecurityPolicy());
        }
        // (6) Permissions-Policy (可选)
        if (StringUtils.hasText(properties.getPermissionsPolicy()) && !response.containsHeader(HEADER_PERMISSIONS_POLICY)) {
            response.setHeader(HEADER_PERMISSIONS_POLICY, properties.getPermissionsPolicy());
        }
        // (7) Strict-Transport-Security (可选，严格仅在 HTTPS 安全连接下发)
        if (isSecureRequest
                && StringUtils.hasText(properties.getStrictTransportSecurity())
                && !response.containsHeader(HEADER_STRICT_TRANSPORT_SECURITY)) {
            response.setHeader(HEADER_STRICT_TRANSPORT_SECURITY, properties.getStrictTransportSecurity());
        }
        // (8) Cross-Origin-Opener-Policy (可选)
        if (StringUtils.hasText(properties.getCrossOriginOpenerPolicy()) && !response.containsHeader(HEADER_CROSS_ORIGIN_OPENER_POLICY)) {
            response.setHeader(HEADER_CROSS_ORIGIN_OPENER_POLICY, properties.getCrossOriginOpenerPolicy());
        }
        // (9) Cross-Origin-Resource-Policy (可选)
        if (StringUtils.hasText(properties.getCrossOriginResourcePolicy()) && !response.containsHeader(HEADER_CROSS_ORIGIN_RESOURCE_POLICY)) {
            response.setHeader(HEADER_CROSS_ORIGIN_RESOURCE_POLICY, properties.getCrossOriginResourcePolicy());
        }
        // (10) Cross-Origin-Embedder-Policy (可选)
        if (StringUtils.hasText(properties.getCrossOriginEmbedderPolicy()) && !response.containsHeader(HEADER_CROSS_ORIGIN_EMBEDDER_POLICY)) {
            response.setHeader(HEADER_CROSS_ORIGIN_EMBEDDER_POLICY, properties.getCrossOriginEmbedderPolicy());
        }
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    public WebProperties.SecurityHeadersProperties getProperties() {
        return properties;
    }

    /**
     * 安全响应包装器，专职拦截和抹除 Server / X-Powered-By 指纹头，并在 reset() 后自动恢复安全响应头
     */
    static class SecurityHeadersResponseWrapper extends HttpServletResponseWrapper {

        private final boolean removeServerHeader;
        private final boolean removePoweredByHeader;
        private final Runnable reInjectAction;

        public SecurityHeadersResponseWrapper(HttpServletResponse response, boolean removeServerHeader) {
            this(response, removeServerHeader, true, null);
        }

        public SecurityHeadersResponseWrapper(HttpServletResponse response,
                                              boolean removeServerHeader,
                                              boolean removePoweredByHeader,
                                              Runnable reInjectAction) {
            super(response);
            this.removeServerHeader = removeServerHeader;
            this.removePoweredByHeader = removePoweredByHeader;
            this.reInjectAction = reInjectAction;
        }

        private boolean isSuppressedHeader(String name) {
            if (name == null) {
                return false;
            }
            return (removeServerHeader && HEADER_SERVER.equalsIgnoreCase(name))
                    || (removePoweredByHeader && HEADER_X_POWERED_BY.equalsIgnoreCase(name));
        }

        @Override
        public void reset() {
            super.reset();
            if (reInjectAction != null) {
                reInjectAction.run();
            }
        }

        @Override
        public void setHeader(String name, String value) {
            if (isSuppressedHeader(name)) {
                return;
            }
            super.setHeader(name, value);
        }

        @Override
        public void addHeader(String name, String value) {
            if (isSuppressedHeader(name)) {
                return;
            }
            super.addHeader(name, value);
        }

        @Override
        public boolean containsHeader(String name) {
            if (isSuppressedHeader(name)) {
                return false;
            }
            return super.containsHeader(name);
        }

        @Override
        public String getHeader(String name) {
            if (isSuppressedHeader(name)) {
                return null;
            }
            return super.getHeader(name);
        }

        @Override
        public Collection<String> getHeaders(String name) {
            if (isSuppressedHeader(name)) {
                return Collections.emptyList();
            }
            return super.getHeaders(name);
        }

        @Override
        public Collection<String> getHeaderNames() {
            Collection<String> names = super.getHeaderNames();
            if ((!removeServerHeader && !removePoweredByHeader) || names == null || names.isEmpty()) {
                return names;
            }
            return names.stream()
                    .filter(name -> !isSuppressedHeader(name))
                    .toList();
        }
    }
}
