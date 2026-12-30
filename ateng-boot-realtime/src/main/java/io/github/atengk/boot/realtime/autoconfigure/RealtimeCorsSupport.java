package io.github.atengk.boot.realtime.autoconfigure;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 实时通信 WebSocket / SSE 跨域配置清洗与防呆校验辅助工具
 * <p>
 * 基于 {@code scheme / host / port} 结构化语义识别一切无边界全局通配符（含 {@code *}、{@code **}、
 * {@code *://*}、{@code https://*:*}、{@code https://*.*} 与 {@code null}），
 * 在 {@code allow-credentials=true} 组合下启动期 Fail-Fast 阻断，并在搭配 Cookie 鉴权时输出 CSWSH 高危告警。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Slf4j
public final class RealtimeCorsSupport {

    private RealtimeCorsSupport() {
    }

    /**
     * 清洗并去重跨域来源模式列表（保持声明顺序）
     *
     * @param cors 跨域配置属性（可空）
     * @return 清洗后的不可变来源模式列表（永不为 null）
     */
    public static List<String> sanitizeOrigins(RealtimeProperties.CorsProperties cors) {
        if (cors == null || cors.getAllowedOrigins() == null || cors.getAllowedOrigins().isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> sanitized = new LinkedHashSet<>();
        for (String origin : cors.getAllowedOrigins()) {
            if (origin != null) {
                String trimmed = origin.trim();
                if (!trimmed.isEmpty()) {
                    sanitized.add(trimmed);
                }
            }
        }
        return sanitized.isEmpty() ? Collections.emptyList() : List.copyOf(sanitized);
    }

    /**
     * 结构化判定来源模式是否为无边界全局通配符或危险的 {@code null} 来源
     * <p>
     * 拦截 {@code *}、{@code **}、{@code *.* }、{@code http://*}、{@code https://*:*}、
     * {@code https://*.*}、{@code *://*}、{@code null} 等一切未锚定具体域名的宽泛模式，
     * 同时合法放行 {@code https://*.example.com}、{@code http://localhost:*} 等受限模式。
     * </p>
     *
     * @param pattern 来源模式
     * @return true 表示为无边界全局通配符或 {@code null} 来源
     */
    public static boolean isUnboundedWildcard(String pattern) {
        if (pattern == null) {
            return false;
        }
        String normalized = pattern.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return false;
        }
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if ("null".equals(normalized)) {
            return true;
        }

        // 剥离可选协议前缀（如 http://、https://、ws://、wss://、*://）
        String authority = normalized;
        int schemeIdx = authority.indexOf("://");
        if (schemeIdx >= 0) {
            authority = authority.substring(schemeIdx + 3);
        }
        if (authority.isEmpty()) {
            return true;
        }

        // 剥离尾部端口（兼容 IPv6 字面量 [::1]:8080，避免误切冒号）
        String host = authority;
        if (!host.startsWith("[")) {
            int lastColon = host.lastIndexOf(':');
            if (lastColon >= 0) {
                host = host.substring(0, lastColon);
            }
        }
        if (host.isEmpty()) {
            return true;
        }

        // 若主机名仅由通配符 '*' 与点号 '.' 组成（例如 "*"、"**"、"*.*"、"*.*.*"），则未锚定任何域名标签，属于无边界通配符
        boolean hasAnchorChar = false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c != '*' && c != '.') {
                hasAnchorChar = true;
                break;
            }
        }
        return !hasAnchorChar;
    }

    /**
     * 校验跨域配置组合安全性
     *
     * @param cors 跨域配置属性（可空）
     * @throws IllegalStateException 当 allowCredentials=true 且包含无边界全局通配符或 {@code null} 时抛出
     */
    public static void validate(RealtimeProperties.CorsProperties cors) {
        validate(cors, false);
    }

    /**
     * 校验跨域配置组合安全性，并在开启 Cookie 鉴权搭配无边界通配符时输出 CSWSH 高危风险提醒
     *
     * @param cors            跨域配置属性（可空）
     * @param allowCookieAuth 当前是否允许 Cookie 提取鉴权凭据
     * @throws IllegalStateException 当 allowCredentials=true 且包含无边界全局通配符或 {@code null} 时抛出
     */
    public static void validate(RealtimeProperties.CorsProperties cors, boolean allowCookieAuth) {
        if (cors == null) {
            return;
        }
        List<String> origins = sanitizeOrigins(cors);
        boolean hasUnboundedWildcard = origins.stream().anyMatch(RealtimeCorsSupport::isUnboundedWildcard);
        if (!hasUnboundedWildcard) {
            return;
        }
        if (cors.isAllowCredentials()) {
            throw new IllegalStateException(
                    "Invalid CORS configuration: ateng.boot.realtime.cors.allow-credentials=true "
                            + "cannot be used together with unbounded wildcard or 'null' allowed-origins " + origins
                            + ". Configure explicit origins or bounded subdomain patterns (e.g. \"https://*.example.com\").");
        }
        if (allowCookieAuth) {
            log.warn("[Realtime-Security] 高危 CSWSH 风险提醒：当前 CORS 包含无边界通配符 allowed-origins={} 且开启了 Cookie 鉴权 (allow-cookie-auth=true)，"
                    + "恶意第三方站点可能借浏览器自动携带的 Cookie 发起跨站 WebSocket 劫持；"
                    + "生产环境强烈建议收窄 allowed-origins 白名单、关闭 allow-cookie-auth=false 或启用一次性短票据 (query-ticket-only=true)！", origins);
        } else {
            log.warn("[Realtime] 当前 CORS 配置包含无边界通配符 allowed-origins={}，生产环境建议收窄为明确的前端域名白名单以防跨站风险", origins);
        }
    }
}
