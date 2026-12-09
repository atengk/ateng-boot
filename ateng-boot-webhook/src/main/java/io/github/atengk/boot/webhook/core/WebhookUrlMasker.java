package io.github.atengk.boot.webhook.core;

import java.net.URI;

/**
 * Webhook URL 凭据与查询参数安全脱敏工具
 * <p>
 * 强制掩码 URL 中携带的 userinfo 凭据、查询参数与锚点片段，防止敏感 Token 泄露至异常信息或日志。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class WebhookUrlMasker {

    private WebhookUrlMasker() {
    }

    /**
     * 对目标 URL 执行凭据与查询参数安全脱敏
     *
     * @param rawUrl 原始 URL 字符串（可为 null）
     * @return 脱敏后的安全展示字符串；输入为空时返回空串
     */
    public static String maskUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String trimmed = rawUrl.trim();
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme != null && host != null) {
                StringBuilder sb = new StringBuilder();
                sb.append(scheme).append("://");
                if (uri.getRawUserInfo() != null) {
                    sb.append("***@");
                }
                sb.append(host);
                if (uri.getPort() != -1) {
                    sb.append(':').append(uri.getPort());
                }
                if (uri.getRawPath() != null) {
                    sb.append(uri.getRawPath());
                }
                if (uri.getRawQuery() != null) {
                    sb.append("?***");
                }
                if (uri.getRawFragment() != null) {
                    sb.append("#***");
                }
                return sb.toString();
            }
        } catch (IllegalArgumentException ignored) {
            // 畸形 URL 回退至基础字符截断脱敏
        }
        return maskFallback(trimmed);
    }

    private static String maskFallback(String url) {
        String result = url;
        int queryIdx = result.indexOf('?');
        if (queryIdx >= 0) {
            result = result.substring(0, queryIdx) + "?***";
        }
        int schemeIdx = result.indexOf("://");
        if (schemeIdx >= 0) {
            int authorityStart = schemeIdx + 3;
            int pathStart = result.indexOf('/', authorityStart);
            int authorityEnd = pathStart >= 0 ? pathStart : result.length();
            int atIdx = result.indexOf('@', authorityStart);
            if (atIdx >= 0 && atIdx < authorityEnd) {
                result = result.substring(0, authorityStart) + "***@" + result.substring(atIdx + 1);
            }
        }
        return result;
    }
}
