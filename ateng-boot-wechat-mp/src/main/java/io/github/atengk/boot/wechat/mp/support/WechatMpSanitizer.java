package io.github.atengk.boot.wechat.mp.support;

import org.springframework.web.client.ResourceAccessException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 微信小程序协议敏感凭据脱敏与安全根因提取工具
 * 统一遮蔽日志与异常消息中的密钥、令牌、会话密钥与代理密码，并在网络异常下筛选不含敏感 URL 的真实根因
 *
 * @author Ateng
 * @since 2026-12-24
 */
public final class WechatMpSanitizer {

    private static final String MASK = "***";
    private static final int MAX_CAUSE_DEPTH = 10;

    private static final Pattern URI_USERINFO_PATTERN = Pattern.compile(
            "(://[^:/@\\s]+:)[^@\\s]+(@)"
    );
    private static final Pattern SENSITIVE_KV_PATTERN = Pattern.compile(
            "(?i)(app[_-]?secret|secret|access[_-]?token|session[_-]?key|password|passwd|proxy-authorization|authorization|token)\\s*([=:])\\s*[^&\\s,;\"'}]+"
    );
    private static final Pattern SENSITIVE_JSON_PATTERN = Pattern.compile(
            "(?i)(\"(?:app[_-]?secret|secret|access[_-]?token|session[_-]?key|password|passwd|authorization|token)\"\\s*:\\s*\")[^\"]*(\")"
    );

    private WechatMpSanitizer() {
    }

    /**
     * 脱敏文本中的明文敏感串、URI 认证凭据、Query/KV 参数及 JSON 敏感字段值
     *
     * @param text           待脱敏文本
     * @param literalSecrets 需要精确替换的已知明文凭据（如 appSecret、accessToken、proxyPassword）
     * @return 脱敏后的安全文本
     */
    public static String sanitizeMessage(String text, String... literalSecrets) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String sanitized = text;
        if (literalSecrets != null) {
            for (String secret : literalSecrets) {
                if (secret != null && !secret.isEmpty()) {
                    sanitized = sanitized.replace(secret, MASK);
                }
            }
        }
        sanitized = URI_USERINFO_PATTERN.matcher(sanitized).replaceAll("$1" + MASK + "$2");
        sanitized = SENSITIVE_JSON_PATTERN.matcher(sanitized).replaceAll("$1" + MASK + "$2");
        sanitized = SENSITIVE_KV_PATTERN.matcher(sanitized).replaceAll("$1$2" + MASK);
        return sanitized;
    }

    /**
     * 提取可安全挂载到 {@code WechatMpException.cause} 上的底层真实网络根因
     * 当外层为 {@link ResourceAccessException}（其消息常包含完整带密钥 URL）时，优先下探寻找不含敏感内容的底层异常；
     * 若整条异常链均包含敏感信息则返回 {@code null}，杜绝堆栈打印泄露密钥
     *
     * @param ex             捕获到的原始异常
     * @param literalSecrets 当前调用涉及的已知明文敏感串
     * @return 安全可挂载的根因异常，若无安全候选则返回 null
     */
    public static Throwable extractSafeNetworkCause(Throwable ex, String... literalSecrets) {
        if (ex == null) {
            return null;
        }
        Throwable cursor = (ex instanceof ResourceAccessException) ? ex.getCause() : ex;
        Throwable candidate = null;
        int depth = 0;
        while (cursor != null && depth < MAX_CAUSE_DEPTH) {
            if (!containsSensitiveText(cursor.getMessage(), literalSecrets)) {
                candidate = cursor;
                break;
            }
            cursor = cursor.getCause();
            depth++;
        }
        if (candidate != null && containsSensitiveContent(candidate, literalSecrets)) {
            return null;
        }
        return candidate;
    }

    /**
     * 检查异常自身及整条 cause 链中是否包含任何敏感凭据或疑似含凭据的 URL 查询串
     *
     * @param ex             待核查异常
     * @param literalSecrets 已知明文敏感串
     * @return 若任一节点包含敏感信息返回 true
     */
    public static boolean containsSensitiveContent(Throwable ex, String... literalSecrets) {
        Throwable cursor = ex;
        int depth = 0;
        while (cursor != null && depth < MAX_CAUSE_DEPTH) {
            if (containsSensitiveText(cursor.getMessage(), literalSecrets)) {
                return true;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    private static boolean containsSensitiveText(String message, String... literalSecrets) {
        if (message == null || message.isEmpty()) {
            return false;
        }
        if (literalSecrets != null) {
            for (String secret : literalSecrets) {
                if (secret != null && !secret.isEmpty() && message.contains(secret)) {
                    return true;
                }
            }
        }
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("secret=") || lower.contains("access_token=") || lower.contains("session_key=")) {
            return true;
        }
        if (lower.contains("://") && lower.contains("?")) {
            return true;
        }
        return URI_USERINFO_PATTERN.matcher(message).find();
    }
}
