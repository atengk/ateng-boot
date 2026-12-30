package io.github.atengk.boot.web.shutdown;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.CidrMatcher;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * 优雅停机 PreStop 端点最小权限访问守卫
 * <p>
 * 强制校验直连 TCP 对端地址（{@link HttpServletRequest#getRemoteAddr()}，绝不信任可伪造的 X-Forwarded-For / X-Real-IP 代理头）
 * 以及可选的停机认证令牌（{@code X-Pre-Stop-Token}，恒定时间比对），防止公网误触或恶意触发永久摘流 DoS。
 * 无 HTTP Servlet 请求上下文的编程式内部调用自动放行。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Slf4j
final class PreStopAccessGuard {

    static final String TOKEN_HEADER = "X-Pre-Stop-Token";

    private PreStopAccessGuard() {
    }

    /**
     * 校验当前 HTTP 请求是否有权访问 PreStop 端点；无 HTTP 上下文时直接放行
     *
     * @param properties 优雅停机配置属性
     */
    static void verifyAccess(WebProperties.GracefulShutdownProperties properties) {
        if (properties == null) {
            return;
        }
        HttpServletRequest request = ServletUtil.getRequest();
        if (request == null) {
            // 编程式直调或非 Web 上下文调用放行
            return;
        }

        // 1. 强校验直连 TCP Peer IP（严禁读取 XFF / X-Real-IP 等客户端可伪造代理头）
        List<String> allowedIps = properties.getAllowedIps();
        if (allowedIps != null && !allowedIps.isEmpty()) {
            String remoteIp = IpUtil.normalizeIp(request.getRemoteAddr());
            if (!CidrMatcher.matchesAny(remoteIp, allowedIps)) {
                log.warn("[Graceful Shutdown] Blocked unauthorized pre-stop request from direct remoteAddr=[{}]",
                        sanitize(remoteIp));
                markForbiddenStatus();
                throw new BusinessException(CommonResultCode.FORBIDDEN.getCode(), "禁止从未授权来源访问优雅停机端点");
            }
        }

        // 2. 若配置了停机令牌，恒定时间比对 X-Pre-Stop-Token 请求头
        String expectedToken = properties.getToken();
        if (StringUtils.hasText(expectedToken)) {
            String providedToken = request.getHeader(TOKEN_HEADER);
            if (!StringUtils.hasText(providedToken) || !constantTimeEquals(expectedToken, providedToken)) {
                log.warn("[Graceful Shutdown] Blocked pre-stop request with invalid or missing {} header from [{}]",
                        TOKEN_HEADER, sanitize(request.getRemoteAddr()));
                markForbiddenStatus();
                throw new BusinessException(CommonResultCode.FORBIDDEN.getCode(), "优雅停机访问令牌无效或缺失");
            }
        }
    }

    private static void markForbiddenStatus() {
        HttpServletResponse response = ServletUtil.getResponse();
        if (response != null && !response.isCommitted()) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] actualBytes = actual.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, actualBytes);
    }

    private static String sanitize(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return value.replace('\r', '_').replace('\n', '_');
    }
}
