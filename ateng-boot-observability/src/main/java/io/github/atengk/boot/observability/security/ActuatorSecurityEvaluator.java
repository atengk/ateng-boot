package io.github.atengk.boot.observability.security;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.CidrMatcher;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.observability.properties.ObservabilityProperties;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 容器无关的 Actuator 端点安全策略评估内核
 * <p>
 * 统一承载路径规整与目录穿越防卫、可配置白名单判定、代理头防伪造客户端 IP 提取、
 * {@code X-Actuator-Token} / HTTP Basic Auth 恒定时间比对及规范 JSON 拒访报文构造，
 * 供 Servlet ({@link ActuatorEndpointSecurityFilter}) 与 WebFlux ({@link ReactiveActuatorEndpointSecurityFilter}) 对称复用。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-28
 */
public final class ActuatorSecurityEvaluator {

    /**
     * 授权凭证请求头名称
     */
    public static final String ACTUATOR_TOKEN_HEADER = "X-Actuator-Token";

    /**
     * HTTP Basic Auth 请求头名称
     */
    public static final String AUTHORIZATION_HEADER = "Authorization";

    /**
     * 默认 Actuator 端点基础路径
     */
    public static final String DEFAULT_BASE_PATH = "/actuator";

    private static final Pattern MULTI_SLASH_PATTERN = Pattern.compile("/+");

    private static final List<String> DEFAULT_WHITELISTED_ENDPOINTS = List.of(
            "health",
            "info",
            "prometheus",
            "pre-stop"
    );

    private static final String[] IP_HEADER_CANDIDATES = {
            "X-Forwarded-For",
            "X-Real-IP",
            "Proxy-Client-IP",
            "WL-Proxy-Client-IP"
    };

    private ActuatorSecurityEvaluator() {
    }

    /**
     * 安全评估决策结果
     *
     * @param allowed         是否允许放行
     * @param actuatorPath    是否为受管控的 Actuator 端点请求
     * @param normalizedPath  规整后的相对请求路径
     * @param clientIp        提取后的客户端真实 IP（非 Actuator 请求或跳过加固时为空串）
     * @param reason          拒绝访问原因（放行时为 null）
     * @param stealthMode     是否开启 404 隐身防扫描模式
     */
    public record Decision(
            boolean allowed,
            boolean actuatorPath,
            String normalizedPath,
            String clientIp,
            String reason,
            boolean stealthMode
    ) {
    }

    /**
     * 执行 Actuator 请求安全策略评估
     *
     * @param rawPath            已剥离 contextPath / webflux base-path 的原始相对路径
     * @param rawRemoteAddr      网络层直连对端地址
     * @param headerGetter       请求头读取函数
     * @param properties         可观测配置属性
     * @param normalizedBasePath 已规整的 Actuator 基础路径（空串表示根路径 "/"）
     * @return 安全决策结果
     */
    public static Decision evaluate(
            String rawPath,
            String rawRemoteAddr,
            Function<String, String> headerGetter,
            ObservabilityProperties properties,
            String normalizedBasePath) {
        String basePath = normalizedBasePath != null ? normalizedBasePath : DEFAULT_BASE_PATH;
        String path = normalizeRequestPath(rawPath);

        if (!path.equals(basePath) && !path.startsWith(basePath + "/")) {
            return new Decision(true, false, path, "", null, false);
        }

        String subPath = path.substring(basePath.length());
        if (subPath.endsWith("/") && subPath.length() > 1) {
            subPath = subPath.substring(0, subPath.length() - 1);
        }

        ObservabilityProperties.SecurityProperties security = properties != null ? properties.getSecurity() : null;

        if (!containsTraversalSegment(path) && isWhitelisted(subPath, security)) {
            return new Decision(true, true, path, "", null, false);
        }

        boolean lockdownEnabled = security == null || security.isLockdownEnabled();
        if (!lockdownEnabled) {
            return new Decision(true, true, path, "", null, false);
        }

        Function<String, String> safeHeaderGetter = headerGetter != null ? headerGetter : name -> null;
        String clientIp = extractClientIp(rawRemoteAddr, safeHeaderGetter, security);

        List<String> allowedIpRanges = security != null ? security.getAllowedIpRanges() : Collections.emptyList();
        if (allowedIpRanges != null && !allowedIpRanges.isEmpty() && CidrMatcher.matchesAny(clientIp, allowedIpRanges)) {
            return new Decision(true, true, path, clientIp, null, false);
        }

        String configuredToken = security != null ? security.getToken() : null;
        ObservabilityProperties.BasicAuthProperties basicAuth = security != null ? security.getBasicAuth() : null;

        String requestToken = safeHeaderGetter.apply(ACTUATOR_TOKEN_HEADER);
        boolean tokenValid = isTokenValid(requestToken, configuredToken);

        String authHeader = safeHeaderGetter.apply(AUTHORIZATION_HEADER);
        boolean basicAuthValid = isBasicAuthValid(authHeader, basicAuth);

        if (tokenValid || basicAuthValid) {
            return new Decision(true, true, path, clientIp, null, false);
        }

        String reason;
        if (requestToken != null && !requestToken.isBlank()) {
            reason = "未授权访问高危端点：X-Actuator-Token 凭据缺失或不匹配";
        } else if (authHeader != null && authHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            reason = "未授权访问高危端点：Basic Auth 账号密码不匹配";
        } else if ((configuredToken == null || configuredToken.isBlank())
                && (basicAuth == null || !basicAuth.isEnabled())) {
            reason = "高危敏感端点已加固锁定，未配置授权 Token 拒绝访问";
        } else {
            reason = "未授权访问高危端点：来源 IP 未在白名单且未提供有效授权凭据";
        }

        boolean stealthMode = security != null && security.isStealthMode();
        return new Decision(false, true, path, clientIp, reason, stealthMode);
    }

    /**
     * 构造拒绝访问的标准 Result JSON 字符串
     *
     * @param decision 安全评估拒绝决策
     * @return JSON 字符串
     */
    public static String buildRejectJson(Decision decision) {
        if (decision != null && decision.stealthMode()) {
            Result<?> result = Result.fail(404, "Not Found");
            return Objects.requireNonNullElse(JsonUtil.toJsonString(result), "{\"code\":404,\"msg\":\"Not Found\"}");
        }
        String message = decision != null && decision.reason() != null ? decision.reason() : "Forbidden";
        Result<?> result = Result.fail(403, "Actuator 端点访问拒绝: " + message);
        return Objects.requireNonNullElse(JsonUtil.toJsonString(result), "{\"code\":403,\"msg\":\"Forbidden\"}");
    }

    /**
     * 规整基础路径（兼容根路径 {@code /} 归一化为空串，其余路径补齐前导斜杠并去除尾部多余斜杠；空白或 null 回落默认值）
     *
     * @param basePath 原始基础路径
     * @return 规整后基础路径
     */
    public static String normalizeBasePath(String basePath) {
        if (basePath == null || basePath.isBlank()) {
            return DEFAULT_BASE_PATH;
        }
        String normalized = MULTI_SLASH_PATTERN.matcher(basePath.strip()).replaceAll("/");
        if ("/".equals(normalized)) {
            return "";
        }
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isEmpty() ? DEFAULT_BASE_PATH : normalized;
    }

    /**
     * 规整请求相对路径（折叠连续斜杠防止绕过）
     *
     * @param rawPath 原始路径
     * @return 规整路径
     */
    public static String normalizeRequestPath(String rawPath) {
        if (rawPath == null) {
            return "";
        }
        return MULTI_SLASH_PATTERN.matcher(rawPath).replaceAll("/");
    }

    /**
     * 判断是否为免密白名单端点（{@code /actuator} 根索引端点始终受安全拦截保护）
     *
     * @param subPath  相对于 basePath 的子路径
     * @param security 安全属性配置
     * @return true 表示免密放行
     */
    public static boolean isWhitelisted(String subPath, ObservabilityProperties.SecurityProperties security) {
        if (subPath == null || subPath.isEmpty() || "/".equals(subPath)) {
            return false;
        }
        List<String> configured = security != null ? security.getWhitelistedEndpoints() : DEFAULT_WHITELISTED_ENDPOINTS;
        if (configured == null || configured.isEmpty()) {
            return false;
        }
        for (String endpoint : configured) {
            String normalizedEndpoint = normalizeEndpointPattern(endpoint);
            if (normalizedEndpoint == null) {
                continue;
            }
            if (subPath.equals(normalizedEndpoint) || subPath.startsWith(normalizedEndpoint + "/")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 提取客户端真实 IP 地址（默认严格采信网络层 {@code RemoteAddr}）
     *
     * @param rawRemoteAddr 直连地址
     * @param headerGetter  请求头读取函数
     * @param security      安全属性配置
     * @return 客户端 IP
     */
    public static String extractClientIp(
            String rawRemoteAddr,
            Function<String, String> headerGetter,
            ObservabilityProperties.SecurityProperties security) {
        String remoteAddr = rawRemoteAddr != null ? CidrMatcher.stripPort(rawRemoteAddr.trim()) : "";

        boolean trustProxyHeaders = security != null && security.isTrustProxyHeaders();
        List<String> trustedProxies = security != null ? security.getTrustedProxies() : Collections.emptyList();
        boolean fromTrustedProxy = trustedProxies != null && !trustedProxies.isEmpty()
                && !remoteAddr.isEmpty()
                && CidrMatcher.matchesAny(remoteAddr, trustedProxies);

        if ((trustProxyHeaders || fromTrustedProxy) && headerGetter != null) {
            for (String header : IP_HEADER_CANDIDATES) {
                String value = headerGetter.apply(header);
                if (value == null || value.isBlank()) {
                    continue;
                }
                String[] segments = value.split(",");
                for (String segment : segments) {
                    String candidate = CidrMatcher.stripPort(segment.trim());
                    if (candidate != null && !candidate.isEmpty() && !"unknown".equalsIgnoreCase(candidate)) {
                        return candidate;
                    }
                }
            }
        }
        return remoteAddr;
    }

    private static boolean containsTraversalSegment(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        return "..".equals(path)
                || path.startsWith("../")
                || path.endsWith("/..")
                || path.contains("/../");
    }

    private static String normalizeEndpointPattern(String endpoint) {
        if (endpoint == null) {
            return null;
        }
        String normalized = MULTI_SLASH_PATTERN.matcher(endpoint.strip()).replaceAll("/");
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized.isEmpty() ? null : "/" + normalized;
    }

    private static boolean isTokenValid(String requestToken, String configuredToken) {
        if (requestToken == null || requestToken.isBlank() || configuredToken == null || configuredToken.isBlank()) {
            return false;
        }
        byte[] a = requestToken.strip().getBytes(StandardCharsets.UTF_8);
        byte[] b = configuredToken.strip().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    private static boolean isBasicAuthValid(String authHeader, ObservabilityProperties.BasicAuthProperties basicAuth) {
        if (basicAuth == null || !basicAuth.isEnabled()) {
            return false;
        }
        if (authHeader == null || authHeader.isBlank()) {
            return false;
        }
        if (!authHeader.regionMatches(true, 0, "Basic ", 0, 6)) {
            return false;
        }
        String base64Credentials = authHeader.substring(6).trim();
        if (base64Credentials.isEmpty()) {
            return false;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(base64Credentials);
            String credentials = new String(decoded, StandardCharsets.UTF_8);
            int colonIndex = credentials.indexOf(':');
            if (colonIndex < 0) {
                return false;
            }
            String username = credentials.substring(0, colonIndex);
            String password = credentials.substring(colonIndex + 1);

            String configuredUsername = basicAuth.getUsername();
            String configuredPassword = basicAuth.getPassword();
            if (configuredUsername == null || configuredUsername.isBlank()
                    || configuredPassword == null || configuredPassword.isBlank()) {
                return false;
            }

            byte[] userA = username.getBytes(StandardCharsets.UTF_8);
            byte[] userB = configuredUsername.getBytes(StandardCharsets.UTF_8);
            boolean userMatched = MessageDigest.isEqual(userA, userB);

            byte[] passA = password.getBytes(StandardCharsets.UTF_8);
            byte[] passB = configuredPassword.getBytes(StandardCharsets.UTF_8);
            boolean passMatched = MessageDigest.isEqual(passA, passB);

            return userMatched && passMatched;
        } catch (Exception e) {
            return false;
        }
    }
}
