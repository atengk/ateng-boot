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
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Slf4j
public final class RealtimeCorsSupport {

    private static final Set<String> UNBOUNDED_WILDCARDS = Set.of(
            "*",
            "http://*",
            "https://*",
            "*://*",
            "ws://*",
            "wss://*"
    );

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
     * 判定来源模式是否为无边界全局通配符
     *
     * @param pattern 来源模式
     * @return true 表示为无边界全局通配符（如 "*"、"http://*"、"https://*"）
     */
    public static boolean isUnboundedWildcard(String pattern) {
        if (pattern == null) {
            return false;
        }
        String normalized = pattern.trim().toLowerCase(Locale.ROOT);
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return UNBOUNDED_WILDCARDS.contains(normalized);
    }

    /**
     * 校验跨域配置组合安全性：
     * <ul>
     *     <li>{@code allow-credentials=true} 搭配无边界通配符时直接 Fail-Fast 抛出 {@link IllegalStateException}；</li>
     *     <li>{@code allow-credentials=false} 搭配无边界通配符时输出生产安全提醒 {@code WARN} 日志。</li>
     * </ul>
     *
     * @param cors 跨域配置属性（可空）
     * @throws IllegalStateException 当 allowCredentials=true 且包含无边界全局通配符时抛出
     */
    public static void validate(RealtimeProperties.CorsProperties cors) {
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
                            + "cannot be used together with unbounded wildcard allowed-origins " + origins
                            + ". Configure explicit origins or bounded subdomain patterns (e.g. \"https://*.example.com\").");
        }
        log.warn("[Realtime] 当前 CORS 配置包含无边界通配符 allowed-origins={}，生产环境建议收窄为明确的前端域名白名单以防跨站风险", origins);
    }
}
