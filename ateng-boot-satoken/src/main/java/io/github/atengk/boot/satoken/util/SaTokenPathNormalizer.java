package io.github.atengk.boot.satoken.util;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Sa-Token 统一请求路径规范化与遍历防卫工具
 * <p>
 * 统一收敛 {@code AtengSaTokenInterceptor}、{@code SameTokenGlobalFilter} 与 {@code SaTokenExceptionHandler}
 * 三处的路径提取、精确 {@code contextPath} 边界剥离（杜绝 {@code /app} 误截 {@code /application}）
 * 以及全量路径穿越/编码混淆段 Fail-Closed 检测。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public final class SaTokenPathNormalizer {

    private static final UrlPathHelper URL_PATH_HELPER = UrlPathHelper.defaultInstance;
    private static final Pattern MULTI_SLASH_PATTERN = Pattern.compile("/+");

    private SaTokenPathNormalizer() {
    }

    /**
     * 安全提取当前请求归一化后的应用内路径（自动精确剥离 contextPath 并折叠多余斜杠）
     *
     * @param request HTTP 请求对象
     * @return 归一化路径（始终以 {@code /} 开头；请求为空或无 URI 时返回空串）
     */
    public static String resolveLookupPath(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String rawUri = request.getRequestURI();
        if (rawUri == null || rawUri.isBlank()) {
            return "";
        }
        try {
            String lookupPath = URL_PATH_HELPER.getLookupPathForRequest(request);
            if (lookupPath != null && !lookupPath.isBlank()) {
                return collapseSlashes(lookupPath);
            }
        } catch (Exception ignored) {
            // Mock 或特殊容器环境下平滑回退至原生 URI + contextPath 精确剥离
        }
        return collapseSlashes(stripContextPath(rawUri, request.getContextPath()));
    }

    /**
     * 基于原始 {@code requestURI} 直接剥离 {@code contextPath} 并折叠多斜杠（供未经过 DispatcherServlet 的前置 Filter 使用）
     *
     * @param request HTTP 请求对象
     * @return 归一化路径（缺省返回 {@code /}）
     */
    public static String resolveRawNormalizedPath(HttpServletRequest request) {
        if (request == null) {
            return "/";
        }
        String stripped = stripContextPath(request.getRequestURI(), request.getContextPath());
        if (stripped == null || stripped.isEmpty()) {
            return "/";
        }
        return collapseSlashes(stripped);
    }

    /**
     * 精确边界剥离 Servlet {@code contextPath}，防止 {@code contextPath="/app"} 误截 {@code "/application/info"}
     *
     * @param uri         原始请求 URI
     * @param contextPath 应用上下文路径
     * @return 剥离上下文路径后的应用相对路径
     */
    public static String stripContextPath(String uri, String contextPath) {
        if (uri == null || uri.isEmpty()) {
            return "";
        }
        if (contextPath == null || contextPath.isEmpty() || "/".equals(contextPath)) {
            return uri;
        }
        String normalizedCtx = contextPath.endsWith("/")
                ? contextPath.substring(0, contextPath.length() - 1)
                : contextPath;
        if (normalizedCtx.isEmpty()) {
            return uri;
        }
        if (uri.equals(normalizedCtx)) {
            return "/";
        }
        if (uri.startsWith(normalizedCtx) && uri.length() > normalizedCtx.length()) {
            char boundary = uri.charAt(normalizedCtx.length());
            if (boundary == '/' || boundary == ';') {
                return uri.substring(normalizedCtx.length());
            }
        }
        return uri;
    }

    /**
     * 规范化路由匹配模式（去首尾空白并补齐前导斜杠）
     *
     * @param rawPattern 原始路径模式
     * @return 规范化后的路径模式；若输入空白则返回 null
     */
    public static String normalizePattern(String rawPattern) {
        if (rawPattern == null || rawPattern.isBlank()) {
            return null;
        }
        String trimmed = rawPattern.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    /**
     * 检测路径是否包含目录遍历、矩阵参数、反斜杠、控制字符或百分号编码混淆风险（Fail-Closed）
     *
     * @param path 待检测的原始 URI 或归一化路径
     * @return true 表示存在路径穿越或混淆绕过风险
     */
    public static boolean containsTraversalRisk(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '\\' || c == ';' || c == '\0' || c == '\r' || c == '\n') {
                return true;
            }
        }
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.contains("//")
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c")
                || lower.contains("%3b")
                || lower.contains("%00")
                || lower.contains("%252e")
                || lower.contains("%252f")
                || lower.contains("%255c")
                || lower.contains("%253b")
                || lower.contains("%2500")
                || lower.contains("%2525")) {
            return true;
        }
        int start = 0;
        int length = lower.length();
        while (start <= length) {
            int end = lower.indexOf('/', start);
            if (end < 0) {
                end = length;
            }
            String segment = lower.substring(start, end);
            if ("..".equals(segment) || ".".equals(segment)) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    private static String collapseSlashes(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        String collapsed = MULTI_SLASH_PATTERN.matcher(path).replaceAll("/");
        return collapsed.startsWith("/") ? collapsed : "/" + collapsed;
    }
}
