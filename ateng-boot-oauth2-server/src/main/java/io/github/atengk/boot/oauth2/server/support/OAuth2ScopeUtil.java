package io.github.atengk.boot.oauth2.server.support;

import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * OAuth 2.0 Scope 集合解析与规范化工具
 * 严格遵循 RFC 6749 §3.3 NQCHAR 字符集合法性约束，拦截非法控制字符与注入字符
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2ScopeUtil {

    private OAuth2ScopeUtil() {
    }

    /**
     * 解析空格分隔的 {@code scope} 参数字符串为保序不可变集合
     *
     * @param rawScope 原始 scope 字符串（可为 null 或空白）
     * @return 解析后的 Scope 集合（空白入参返回空集合）
     */
    public static Set<String> parseScopes(String rawScope) {
        if (rawScope == null || rawScope.isBlank()) {
            return Collections.emptySet();
        }
        String[] parts = rawScope.trim().split("\\s+");
        Set<String> result = new LinkedHashSet<>(parts.length);
        for (String part : parts) {
            if (!part.isEmpty()) {
                if (!isValidScopeToken(part)) {
                    throw OAuth2ProtocolException.invalidScope("请求的 scope 包含非法字符: " + part);
                }
                result.add(part);
            }
        }
        return Collections.unmodifiableSet(result);
    }

    /**
     * 将 Scope 集合格式化为 RFC 6749 标准单空格分隔字符串
     *
     * @param scopes Scope 集合
     * @return 空格分隔文本；为空集合时返回 {@code null}
     */
    public static String formatScopes(Collection<String> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String scope : scopes) {
            if (scope != null && !scope.isBlank()) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(scope.trim());
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    /**
     * 校验单个 scope-token 是否符合 RFC 6749 §3.3 {@code scope-token = 1*( %x21 / %x23-5B / %x5D-7E )}
     *
     * @param token 单个 Scope 标识
     * @return true 表示合法
     */
    public static boolean isValidScopeToken(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            char ch = token.charAt(i);
            boolean valid = ch == 0x21
                    || (ch >= 0x23 && ch <= 0x5B)
                    || (ch >= 0x5D && ch <= 0x7E);
            if (!valid) {
                return false;
            }
        }
        return true;
    }
}
