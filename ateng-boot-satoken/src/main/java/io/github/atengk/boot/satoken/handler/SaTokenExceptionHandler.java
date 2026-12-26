package io.github.atengk.boot.satoken.handler;

import cn.dev33.satoken.exception.ApiDisabledException;
import cn.dev33.satoken.exception.DisableServiceException;
import cn.dev33.satoken.exception.FirewallCheckException;
import cn.dev33.satoken.exception.NotHttpBasicAuthException;
import cn.dev33.satoken.exception.NotHttpDigestAuthException;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.exception.NotRoleException;
import cn.dev33.satoken.exception.NotSafeException;
import cn.dev33.satoken.exception.SaTokenException;
import cn.dev33.satoken.exception.SameTokenInvalidException;
import cn.dev33.satoken.exception.TotpAuthException;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.SaTokenExceptionExclusionMatcher;
import io.github.atengk.boot.satoken.util.SaTokenPathNormalizer;
import io.github.atengk.boot.web.handler.GlobalExceptionHandler;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.util.AntPathMatcher;
import org.springframework.util.ClassUtils;
import org.springframework.util.PathMatcher;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Sa-Token 鉴权异常全局映射处理器
 * <p>
 * 1. 全量覆盖 Sa-Token 1.46.0 细分异常（登录、角色、权限、二级认证、封禁、Same-Token、HTTP Basic/Digest、TOTP、
 *    API 禁用、防火墙及可选签名异常），修正 {@link DisableServiceException} 剩余封禁秒数/永久封禁与 {@code TOKEN_FREEZE} 提示；
 * 2. 日志严防明文凭据外泄（清洗 {@link NotLoginException} 与 {@link SameTokenInvalidException} 携带的原始 Token），
 *    支持 {@code exception-handler.mask-auth-detail} 按需隐藏内部角色/权限码；
 * 3. 与 {@code ateng-boot-web} ADR-0123 深度对齐：动态解析 {@code TraceFilter} 头、标记 {@code ERROR_RESPONSE_ATTRIBUTE}、
 *    自动继承 {@code ateng.boot.web.exception.use-http-status} 并允许本模块独立覆写；
 * 4. 统一依托 {@link SaTokenPathNormalizer} 剥离 {@code contextPath} 并拦截全量路径穿越变体。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
@ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
public class SaTokenExceptionHandler {

    private static final boolean WEB_HELPER_PRESENT = ClassUtils.isPresent(
            "io.github.atengk.boot.web.util.ServletUtil",
            SaTokenExceptionHandler.class.getClassLoader()
    );
    private static final boolean WEB_GLOBAL_HANDLER_PRESENT = ClassUtils.isPresent(
            "io.github.atengk.boot.web.handler.GlobalExceptionHandler",
            SaTokenExceptionHandler.class.getClassLoader()
    );

    private final PathMatcher pathMatcher = new AntPathMatcher();
    private final SaTokenProperties properties;
    private final List<SaTokenExceptionExclusionMatcher> exclusionMatchers;
    private final Environment environment;
    private final SaTokenMetricsRecorder metricsRecorder;

    public SaTokenExceptionHandler() {
        this(null, Collections.emptyList(), null, null);
    }

    public SaTokenExceptionHandler(SaTokenProperties properties) {
        this(properties, Collections.emptyList(), null, null);
    }

    public SaTokenExceptionHandler(SaTokenProperties properties,
                                   List<SaTokenExceptionExclusionMatcher> exclusionMatchers) {
        this(properties, exclusionMatchers, null, null);
    }

    public SaTokenExceptionHandler(SaTokenProperties properties,
                                   List<SaTokenExceptionExclusionMatcher> exclusionMatchers,
                                   Environment environment,
                                   SaTokenMetricsRecorder metricsRecorder) {
        this.properties = properties;
        this.environment = environment;
        this.metricsRecorder = metricsRecorder;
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
            String lookupPath = SaTokenPathNormalizer.resolveLookupPath(request);
            if (!lookupPath.isBlank()
                    && !SaTokenPathNormalizer.containsTraversalRisk(rawUri)
                    && !SaTokenPathNormalizer.containsTraversalRisk(lookupPath)) {
                for (String rawPattern : excludePaths) {
                    String pattern = SaTokenPathNormalizer.normalizePattern(rawPattern);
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
        recordRejection("not_login");
        String msg = switch (e.getType()) {
            case NotLoginException.NOT_TOKEN -> "未提供访问凭据 (Token)";
            case NotLoginException.INVALID_TOKEN -> "访问凭据 (Token) 无效";
            case NotLoginException.TOKEN_TIMEOUT -> "访问凭据 (Token) 已过期，请重新登录";
            case NotLoginException.BE_REPLACED -> "当前账号已在其他设备登录，您已被顶下线";
            case NotLoginException.KICK_OUT -> "当前账号已被踢下线";
            case NotLoginException.TOKEN_FREEZE -> "访问凭据 (Token) 已因长期未操作冻结，请重新登录";
            case NotLoginException.NO_PREFIX -> "访问凭据缺少指定前缀";
            default -> "会话未登录或登录状态已失效";
        };
        // 日志严禁打印 e.getMessage()，防止 Sa-Token 拼接的明文 Token 落盘
        log.warn("鉴权拦截 - 会话未登录: loginType={}, type={}, reason={}", e.getLoginType(), e.getType(), msg);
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
        recordRejection("not_role");
        log.warn("鉴权拦截 - 缺少角色: loginType={}, role={}", e.getLoginType(), e.getRole());
        String msg = isMaskAuthDetail()
                ? "无权访问：当前账号缺少所需角色"
                : "无权访问：缺少所需角色 [" + e.getRole() + "]";
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), msg));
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
        recordRejection("not_permission");
        log.warn("鉴权拦截 - 缺少权限: loginType={}, permission={}", e.getLoginType(), e.getPermission());
        String msg = isMaskAuthDetail()
                ? "无权访问：当前账号缺少所需权限"
                : "无权访问：缺少所需权限码 [" + e.getPermission() + "]";
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), msg));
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
        recordRejection("not_safe");
        log.warn("鉴权拦截 - 二级安全认证未通过: loginType={}, service={}", e.getLoginType(), e.getService());
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "无权访问：当前操作需要二级安全认证"));
    }

    /**
     * 拦截账号或服务封禁异常 (DisableServiceException)
     *
     * @param e 异常实例
     * @return 403 服务封禁响应（准确区分永久封禁 -1 与剩余封禁秒数）
     */
    @ExceptionHandler(DisableServiceException.class)
    public Result<Void> handleDisableServiceException(DisableServiceException e) {
        rethrowIfExcluded(e);
        recordRejection("disabled");
        long remainSeconds = e.getDisableTime();
        log.warn("鉴权拦截 - 服务已被封禁: loginType={}, service={}, level={}, remainSeconds={}",
                e.getLoginType(), e.getService(), e.getLevel(), remainSeconds);
        String msg = formatDisableMessage(remainSeconds);
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), msg));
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
        recordRejection("same_token");
        // 不打印 e.getMessage()，防止 SaSameTemplate 将无效 token 原文输出进日志
        log.warn("鉴权拦截 - 微服务内部 Same-Token 无效或缺失");
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "微服务内部鉴权凭据无效或已失效"));
    }

    /**
     * 拦截 HTTP Basic 认证未通过异常 (NotHttpBasicAuthException)
     *
     * @param e 异常实例
     * @return 401 响应（保底补齐 WWW-Authenticate: Basic 头）
     */
    @ExceptionHandler(NotHttpBasicAuthException.class)
    public Result<Void> handleNotHttpBasicAuthException(NotHttpBasicAuthException e) {
        rethrowIfExcluded(e);
        recordRejection("http_basic");
        ensureWwwAuthenticateHeader("Basic realm=\"Sa-Token\"");
        log.warn("鉴权拦截 - HTTP Basic 认证未通过");
        return finalizeErrorResult(Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "HTTP Basic 认证未通过"));
    }

    /**
     * 拦截 HTTP Digest 认证未通过异常 (NotHttpDigestAuthException)
     *
     * @param e 异常实例
     * @return 401 响应（保底补齐 WWW-Authenticate: Digest 头）
     */
    @ExceptionHandler(NotHttpDigestAuthException.class)
    public Result<Void> handleNotHttpDigestAuthException(NotHttpDigestAuthException e) {
        rethrowIfExcluded(e);
        recordRejection("http_digest");
        ensureWwwAuthenticateHeader("Digest realm=\"Sa-Token\"");
        log.warn("鉴权拦截 - HTTP Digest 认证未通过");
        return finalizeErrorResult(Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "HTTP Digest 认证未通过"));
    }

    /**
     * 拦截 TOTP 动态口令校验失败异常 (TotpAuthException)
     *
     * @param e 异常实例
     * @return 401 动态口令认证失败响应
     */
    @ExceptionHandler(TotpAuthException.class)
    public Result<Void> handleTotpAuthException(TotpAuthException e) {
        rethrowIfExcluded(e);
        recordRejection("totp");
        log.warn("鉴权拦截 - TOTP 动态口令校验失败");
        return finalizeErrorResult(Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "动态口令 (TOTP) 验证失败或已过期"));
    }

    /**
     * 拦截接口被禁用异常 (ApiDisabledException)
     *
     * @param e 异常实例
     * @return 403 接口禁用响应
     */
    @ExceptionHandler(ApiDisabledException.class)
    public Result<Void> handleApiDisabledException(ApiDisabledException e) {
        rethrowIfExcluded(e);
        recordRejection("api_disabled");
        log.warn("鉴权拦截 - 接口已被禁用: message={}", e.getMessage());
        return finalizeErrorResult(Result.fail(CommonResultCode.FORBIDDEN.getCode(), "当前接口已被禁用"));
    }

    /**
     * 拦截防火墙校验异常 (FirewallCheckException)
     *
     * @param e 异常实例
     * @return 400 非法请求拦截响应（默认脱敏不回显恶意路径原文）
     */
    @ExceptionHandler(FirewallCheckException.class)
    public Result<Void> handleFirewallCheckException(FirewallCheckException e) {
        rethrowIfExcluded(e);
        recordRejection("firewall");
        log.warn("安全防火墙拦截非法请求: message={}", e.getMessage());
        boolean includeDetail = properties != null && properties.getFirewall() != null
                && properties.getFirewall().isIncludeDetail();
        String msg = includeDetail ? "非法请求拦截: " + e.getMessage() : "非法请求，已被安全防火墙拦截";
        return finalizeErrorResult(Result.fail(CommonResultCode.BAD_REQUEST.getCode(), msg));
    }

    /**
     * 拦截其它通用 Sa-Token 异常 (SaTokenException，弱适配可选插件如 SaSignException)
     *
     * @param e 异常实例
     * @return 400/401 业务错误响应
     */
    @ExceptionHandler(SaTokenException.class)
    public Result<Void> handleSaTokenException(SaTokenException e) {
        rethrowIfExcluded(e);
        String className = e.getClass().getName();
        if (className.endsWith(".SaSignException")) {
            recordRejection("sign");
            log.warn("鉴权拦截 - Sa-Token 参数签名校验失败: code={}", e.getCode());
            return finalizeErrorResult(Result.fail(CommonResultCode.UNAUTHORIZED.getCode(), "请求参数签名无效或已过期"));
        }
        recordRejection("sa_token_other");
        log.warn("鉴权拦截 - Sa-Token 框架异常: code={}, message={}", e.getCode(), e.getMessage());
        return finalizeErrorResult(Result.fail(CommonResultCode.BAD_REQUEST.getCode(), e.getMessage()));
    }

    static String formatDisableMessage(long remainSeconds) {
        if (remainSeconds == -1L) {
            return "当前账号已被永久封禁";
        }
        if (remainSeconds <= 0L) {
            return "当前账号已被限制访问";
        }
        return "当前账号已被封禁，剩余解封时间: " + remainSeconds + " 秒";
    }

    private void rethrowIfExcluded(SaTokenException e) {
        if (!hasExclusionRules()) {
            return;
        }
        HttpServletRequest request = resolveCurrentRequest();
        if (shouldExclude(request, e)) {
            log.debug("鉴权异常命中协议路径豁免策略，向上透传异常: path={}, exception={}",
                    SaTokenPathNormalizer.resolveLookupPath(request), e.getClass().getSimpleName());
            throw e;
        }
    }

    private boolean isMaskAuthDetail() {
        return properties != null && properties.getExceptionHandler() != null
                && properties.getExceptionHandler().isMaskAuthDetail();
    }

    private boolean resolveUseHttpStatus() {
        if (properties != null && properties.getExceptionHandler() != null
                && properties.getExceptionHandler().getUseHttpStatus() != null) {
            return properties.getExceptionHandler().getUseHttpStatus();
        }
        if (environment != null) {
            Boolean webUseHttpStatus = environment.getProperty("ateng.boot.web.exception.use-http-status", Boolean.class);
            if (webUseHttpStatus != null) {
                return webUseHttpStatus;
            }
        }
        return false;
    }

    private List<String> resolveExcludePaths() {
        if (properties == null || properties.getExceptionHandler() == null) {
            return Collections.emptyList();
        }
        List<String> excludePaths = properties.getExceptionHandler().getExcludePaths();
        return excludePaths != null ? excludePaths : Collections.emptyList();
    }

    private void ensureWwwAuthenticateHeader(String defaultChallenge) {
        HttpServletResponse response = resolveCurrentResponse();
        if (response != null && !response.isCommitted()) {
            String existing = response.getHeader("WWW-Authenticate");
            if (existing == null || existing.isBlank()) {
                response.setHeader("WWW-Authenticate", defaultChallenge);
            }
        }
    }

    private static HttpServletRequest resolveCurrentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getRequest();
        }
        return null;
    }

    private static HttpServletResponse resolveCurrentResponse() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            return servletAttributes.getResponse();
        }
        return null;
    }

    private Result<Void> finalizeErrorResult(Result<Void> result) {
        if (result == null) {
            return null;
        }
        HttpServletRequest request = resolveCurrentRequest();
        HttpServletResponse response = resolveCurrentResponse();
        if (request != null && WEB_GLOBAL_HANDLER_PRESENT) {
            WebErrorAttributeMarker.mark(request);
        }
        applyOptionalHttpStatus(result, response);
        if (!WEB_HELPER_PRESENT) {
            return result;
        }
        try {
            if (WebServletErrorWriter.tryWriteDirectJson(request, result)) {
                return null;
            }
        } catch (IOException ex) {
            log.error("写入非 JSON 协商鉴权响应失败", ex);
        }
        return result;
    }

    private void applyOptionalHttpStatus(Result<Void> result, HttpServletResponse response) {
        if (!resolveUseHttpStatus() || response == null || response.isCommitted()) {
            return;
        }
        if (response.getStatus() >= 400) {
            return;
        }
        Integer code = result.getCode();
        if (code != null && code >= 400 && code < 600) {
            response.setStatus(code);
        }
    }

    private void recordRejection(String reason) {
        SaTokenMetricsRecorder recorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.Holder.get();
        try {
            recorder.recordRejection(reason);
        } catch (Exception ignored) {
        }
    }

    private static final class WebErrorAttributeMarker {
        private static void mark(HttpServletRequest request) {
            request.setAttribute(GlobalExceptionHandler.ERROR_RESPONSE_ATTRIBUTE, Boolean.TRUE);
        }
    }

    private static final class WebServletErrorWriter {
        private static boolean tryWriteDirectJson(HttpServletRequest request, Result<Void> result) throws IOException {
            String traceHeader = TraceFilter.resolveHeaderName(request);
            String traceId = TraceFilter.resolveTraceId(request);
            return ServletUtil.writeDirectJsonIfNonJsonNegotiation(result, traceHeader, traceId);
        }
    }
}
