package io.github.atengk.boot.satoken.handler;

import cn.dev33.satoken.exception.DisableServiceException;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.exception.NotRoleException;
import cn.dev33.satoken.exception.NotSafeException;
import cn.dev33.satoken.exception.SaTokenException;
import cn.dev33.satoken.exception.SameTokenInvalidException;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.SaTokenExceptionExclusionMatcher;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.annotation.Order;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.ClassUtils;
import org.springframework.util.PathMatcher;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Sa-Token 鉴权异常全局映射处理器
 * 统一拦截登录、权限、角色、二级认证等鉴权框架异常，保持 HTTP 200 与统一 Result 显式契约响应
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
@ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
public class SaTokenExceptionHandler {

    private static final boolean SERVLET_UTIL_PRESENT = ClassUtils.isPresent(
            "io.github.atengk.boot.web.util.ServletUtil",
            SaTokenExceptionHandler.class.getClassLoader()
    );

    private final PathMatcher pathMatcher = new AntPathMatcher();
    private final UrlPathHelper urlPathHelper = UrlPathHelper.defaultInstance;
    private final SaTokenProperties properties;
    private final List<SaTokenExceptionExclusionMatcher> exclusionMatchers;

    public SaTokenExceptionHandler() {
        this(null, Collections.emptyList());
    }

    public SaTokenExceptionHandler(SaTokenProperties properties) {
        this(properties, Collections.emptyList());
    }

    public SaTokenExceptionHandler(SaTokenProperties properties,
                                   List<SaTokenExceptionExclusionMatcher> exclusionMatchers) {
        this.properties = properties;
        if (exclusionMatchers != null && !exclusionMatchers.isEmpty()) {
            this.exclusionMatchers = exclusionMatchers.stream()
                    .filter(Objects::nonNull)
                    .sorted(AnnotationAwareOrderComparator.INSTANCE)
                    .toList();
        } else {
            this.exclusionMatchers = Collections.emptyList();
        }
    }

    /**
     * 判断当前是否配置了任意协议路径豁免规则或 SPI 匹配器
     *
     * @return true 表示存在生效中的豁免配置或 SPI 匹配器
     */
    public boolean hasExclusionRules() {
        List<String> excludePaths = resolveExcludePaths();
        return (excludePaths != null && !excludePaths.isEmpty()) || !exclusionMatchers.isEmpty();
    }

    /**
     * 判断指定请求与异常是否命中协议路径豁免策略
     *
     * @param request   当前 HTTP 请求（非 Web 环境可为 null）
     * @param exception 待处理的异常实例
     * @return true 表示命中豁免，应跳过统一 Result 包装向上透传
     */
    public boolean shouldExclude(HttpServletRequest request, Throwable exception) {
        if (!hasExclusionRules()) {
            return false;
        }
        List<String> excludePaths = resolveExcludePaths();
        if (request != null && excludePaths != null && !excludePaths.isEmpty()) {
            String rawUri = request.getRequestURI();
            String lookupPath = resolveLookupPath(request);
            if (!lookupPath.isBlank()
                    && !containsTraversalSegment(rawUri)
                    && !containsTraversalSegment(lookupPath)) {
                for (String rawPattern : excludePaths) {
                    String pattern = normalizePattern(rawPattern);
                    if (pattern != null && (pattern.equals(lookupPath) || pathMatcher.match(pattern, lookupPath))) {
                        return true;
                    }
                }
            }
        }
        for (SaTokenExceptionExclusionMatcher matcher : exclusionMatchers) {
            try {
                if (matcher.shouldExclude(request, exception)) {
                    return true;
                }
            } catch (Exception ex) {
                log.warn("SaTokenExceptionExclusionMatcher [{}] 执行异常，已跳过该匹配器: {}",
                        matcher.getClass().getName(), ex.getMessage());
            }
        }
        return false;
    }

    /**
     * 拦截未登录异常 (NotLoginException)
     *
     * @param e 异常实例
     * @return 401 细粒度未登录响应
     */
    @ExceptionHandler(NotLoginException.class)
    public Result<Void> handleNotLoginException(NotLoginException e) {
        rethrowIfExcluded(e);
        String msg = switch (e.getType()) {
            case NotLoginException.NOT_TOKEN -> "未提供访问凭据 (Token)";
            case NotLoginException.INVALID_TOKEN -> "访问凭据 (Token) 无效";
            case NotLoginException.TOKEN_TIMEOUT -> "访问凭据 (Token) 已过期，请重新登录";
            case NotLoginException.BE_REPLACED -> "当前账号已在其他设备登录，您已被顶下线";
            case NotLoginException.KICK_OUT -> "当前账号已被踢下线";
            case NotLoginException.TOKEN_FREEZE -> "当前账号已被冻结";
            case NotLoginException.NO_PREFIX -> "访问凭据缺少指定前缀";
            default -> "会话未登录或登录状态已失效";
        };
        log.warn("鉴权拦截 - 会话未登录: type={}, message={}", e.getType(), e.getMessage());
        return finalizeErrorResult(Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), msg));
    }

    /**
     * 拦截角色不足异常 (NotRoleException)
     *
     * @param e 异常实例
     * @return 403 权限不足响应
     */
    @ExceptionHandler(NotRoleException.class)
    public Result<Void> handleNotRoleException(NotRoleException e) {
        rethrowIfExcluded(e);
        log.warn("鉴权拦截 - 缺少角色: role={}", e.getRole());
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "无权访问：缺少所需角色 [" + e.getRole() + "]"));
    }

    /**
     * 拦截权限码不足异常 (NotPermissionException)
     *
     * @param e 异常实例
     * @return 403 权限不足响应
     */
    @ExceptionHandler(NotPermissionException.class)
    public Result<Void> handleNotPermissionException(NotPermissionException e) {
        rethrowIfExcluded(e);
        log.warn("鉴权拦截 - 缺少权限: permission={}", e.getPermission());
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "无权访问：缺少所需权限码 [" + e.getPermission() + "]"));
    }

    /**
     * 拦截二级安全认证未通过异常 (NotSafeException)
     *
     * @param e 异常实例
     * @return 403 安全拦截响应
     */
    @ExceptionHandler(NotSafeException.class)
    public Result<Void> handleNotSafeException(NotSafeException e) {
        rethrowIfExcluded(e);
        log.warn("鉴权拦截 - 二级安全认证未通过: service={}", e.getService());
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "无权访问：当前操作需要二级安全认证"));
    }

    /**
     * 拦截账号或服务封禁异常 (DisableServiceException)
     *
     * @param e 异常实例
     * @return 403 服务封禁响应
     */
    @ExceptionHandler(DisableServiceException.class)
    public Result<Void> handleDisableServiceException(DisableServiceException e) {
        rethrowIfExcluded(e);
        log.warn("鉴权拦截 - 服务已被封禁: service={}, disableTime={}", e.getService(), e.getDisableTime());
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "当前账号已被封禁至 " + e.getDisableTime()));
    }

    /**
     * 拦截微服务内部 Same-Token 无效异常 (SameTokenInvalidException)
     *
     * @param e 异常实例
     * @return 403 零信任鉴权拦截响应
     */
    @ExceptionHandler(SameTokenInvalidException.class)
    public Result<Void> handleSameTokenInvalidException(SameTokenInvalidException e) {
        rethrowIfExcluded(e);
        log.warn("鉴权拦截 - 微服务内部 Same-Token 无效: message={}", e.getMessage());
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "微服务内部鉴权凭据无效或已失效"));
    }

    /**
     * 拦截其它通用 Sa-Token 异常 (SaTokenException)
     *
     * @param e 异常实例
     * @return 400 业务错误响应
     */
    @ExceptionHandler(SaTokenException.class)
    public Result<Void> handleSaTokenException(SaTokenException e) {
        rethrowIfExcluded(e);
        log.warn("鉴权拦截 - Sa-Token 框架异常: message={}", e.getMessage());
        return finalizeErrorResult(Result.fail(CommonResultCode.BAD_REQUEST.getCode(), e.getMessage()));
    }

    private void rethrowIfExcluded(SaTokenException e) {
        if (!hasExclusionRules()) {
            return;
        }
        HttpServletRequest request = resolveCurrentRequest();
        if (shouldExclude(request, e)) {
            log.debug("鉴权异常命中协议路径豁免策略，向上透传异常: path={}, exception={}",
                    resolveLookupPath(request), e.getClass().getSimpleName());
            throw e;
        }
    }

    private List<String> resolveExcludePaths() {
        if (properties == null || properties.getExceptionHandler() == null) {
            return Collections.emptyList();
        }
        List<String> excludePaths = properties.getExceptionHandler().getExcludePaths();
        return excludePaths != null ? excludePaths : Collections.emptyList();
    }

    private static HttpServletRequest resolveCurrentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }

    private String resolveLookupPath(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        try {
            String lookupPath = urlPathHelper.getLookupPathForRequest(request);
            if (lookupPath != null && !lookupPath.isBlank()) {
                return lookupPath;
            }
        } catch (Exception ignored) {
            // Mock 或非常规容器环境下安全回退至原生 URI 提取
        }
        String uri = request.getRequestURI();
        if (uri == null || uri.isBlank()) {
            return "";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            String stripped = uri.substring(contextPath.length());
            return stripped.isEmpty() ? "/" : stripped;
        }
        return uri;
    }

    private static String normalizePattern(String rawPattern) {
        if (rawPattern == null || rawPattern.isBlank()) {
            return null;
        }
        String trimmed = rawPattern.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    private static boolean containsTraversalSegment(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String normalizedSlash = path.replace('\\', '/');
        int start = 0;
        int length = normalizedSlash.length();
        while (start <= length) {
            int end = normalizedSlash.indexOf('/', start);
            if (end < 0) {
                end = length;
            }
            String segment = normalizedSlash.substring(start, end);
            if ("..".equals(segment) || "%2e%2e".equalsIgnoreCase(segment)) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    private Result<Void> finalizeErrorResult(Result<Void> result) {
        if (result == null || !SERVLET_UTIL_PRESENT) {
            return result;
        }
        try {
            if (WebServletErrorWriter.tryWriteDirectJson(result)) {
                return null;
            }
        } catch (IOException ex) {
            log.error("写入非 JSON 协商鉴权响应失败", ex);
        }
        return result;
    }

    private static final class WebServletErrorWriter {
        private static boolean tryWriteDirectJson(Result<Void> result) throws IOException {
            return ServletUtil.writeDirectJsonIfNonJsonNegotiation(
                    result,
                    TraceFilter.DEFAULT_HEADER,
                    MDC.get(TraceFilter.MDC_TRACE_ID_KEY)
            );
        }
    }
}
