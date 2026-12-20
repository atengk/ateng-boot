package io.github.atengk.boot.webhook.core;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Webhook 出站自定义请求头合并与安全校验器
 * <p>
 * 强制拦截协议保留请求头、框架内部上下文请求头（如 {@code X-Trace-Id}、{@code X-Tenant-Id}、
 * {@code X-User-Id}、{@code Sa-Same-Token}）与 CRLF/NUL 注入字符，同时允许显式配置外部鉴权头（如 {@code Authorization}、{@code X-Api-Key}）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class WebhookHeaderValidator {

    private WebhookHeaderValidator() {
    }

    /**
     * 合并端点级与请求级自定义请求头并执行全量安全校验
     *
     * @param endpointHeaders 端点级自定义请求头（可为 null）
     * @param requestHeaders  单次请求级覆盖请求头（可为 null）
     * @return 校验通过且去重后的只读请求头映射（请求级大小写不敏感覆盖端点级）
     */
    public static Map<String, String> mergeAndValidate(Map<String, String> endpointHeaders,
                                                       Map<String, String> requestHeaders) {
        if ((endpointHeaders == null || endpointHeaders.isEmpty())
                && (requestHeaders == null || requestHeaders.isEmpty())) {
            return Collections.emptyMap();
        }
        Map<String, String> merged = new LinkedHashMap<>();
        Map<String, String> lowerToActualKey = new LinkedHashMap<>();
        appendValidated(merged, lowerToActualKey, endpointHeaders);
        appendValidated(merged, lowerToActualKey, requestHeaders);
        return Collections.unmodifiableMap(merged);
    }

    private static void appendValidated(Map<String, String> merged,
                                        Map<String, String> lowerToActualKey,
                                        Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String rawName = entry.getKey();
            String value = entry.getValue();
            String validatedName = validateHeaderName(rawName);
            validateHeaderValue(validatedName, value);

            String lower = validatedName.toLowerCase(Locale.ROOT);
            String previousKey = lowerToActualKey.put(lower, validatedName);
            if (previousKey != null && !previousKey.equals(validatedName)) {
                merged.remove(previousKey);
            }
            merged.put(validatedName, value);
        }
    }

    private static String validateHeaderName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN, "自定义请求头名称不能为空");
        }
        String name = rawName.trim();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c <= 0x1F || c == 0x7F || Character.isWhitespace(c) || c == ':') {
                throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN,
                        "自定义请求头名称包含非法字符: " + name);
            }
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (WebhookHeaderConstants.RESERVED_HEADERS.contains(lower)) {
            throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN,
                    "禁止通过自定义请求头覆盖协议保留头: " + name);
        }
        if (WebhookHeaderConstants.FORBIDDEN_INTERNAL_HEADERS.contains(lower)) {
            throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN,
                    "禁止向外部端点注入框架内部上下文请求头: " + name);
        }
        return name;
    }

    private static void validateHeaderValue(String headerName, String value) {
        if (value == null) {
            throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN,
                    "自定义请求头值不能为 null: " + headerName);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || (c <= 0x1F && c != '\t') || c == 0x7F) {
                throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN,
                        "自定义请求头值包含非法控制字符或换行符: " + headerName);
            }
        }
    }
}
