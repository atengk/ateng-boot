package io.github.atengk.boot.satoken.model;

import org.springframework.util.PathMatcher;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * HTTP Method 感知的声明式免鉴权白名单规则
 * <p>
 * 承载 {@code @Anonymous} 与 {@code @SaIgnore} 扫描提取的 AntPath 模式及限定 HTTP 方法集合，
 * 根治同一 RESTful 路径下公开读接口（如 {@code GET /api/articles/*}）意外放行写/删接口
 * （如 {@code DELETE /api/articles/*}）的跨方法越权漏洞。
 * </p>
 *
 * @param pattern     已转译的 AntPath 路径模式（以 {@code /} 开头）
 * @param httpMethods 允许免鉴权放行的全大写 HTTP 方法集合；为空集时表示匹配任意 HTTP 方法
 * @author Ateng
 * @since 2026-12-26
 */
public record AnonymousRule(String pattern, Set<String> httpMethods) {

    public AnonymousRule {
        pattern = pattern != null ? pattern.trim() : "";
        if (httpMethods == null || httpMethods.isEmpty()) {
            httpMethods = Collections.emptySet();
        } else {
            Set<String> normalized = new LinkedHashSet<>();
            for (String method : httpMethods) {
                if (method != null && !method.isBlank()) {
                    normalized.add(method.trim().toUpperCase(Locale.ROOT));
                }
            }
            httpMethods = normalized.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(normalized);
        }
    }

    /**
     * 构造匹配全部 HTTP 方法的规则
     *
     * @param pattern AntPath 路径模式
     * @return AnonymousRule 实例
     */
    public static AnonymousRule anyMethod(String pattern) {
        return new AnonymousRule(pattern, Collections.emptySet());
    }

    /**
     * 构造限定 HTTP 方法集合的规则
     *
     * @param pattern     AntPath 路径模式
     * @param httpMethods 允许的 HTTP 方法集合
     * @return AnonymousRule 实例
     */
    public static AnonymousRule of(String pattern, Collection<String> httpMethods) {
        return new AnonymousRule(pattern, httpMethods != null ? new LinkedHashSet<>(httpMethods) : Collections.emptySet());
    }

    /**
     * 判断是否不限制 HTTP 方法
     *
     * @return true 表示全方法匹配
     */
    public boolean matchesAllMethods() {
        return httpMethods.isEmpty();
    }

    /**
     * 判断当前规则是否命中指定请求路径与 HTTP 方法
     *
     * @param pathMatcher Spring AntPath 匹配器
     * @param lookupPath  归一化后的请求路径
     * @param httpMethod  请求 HTTP 方法（若为 null/空白，仅放行全方法规则，遵守 Fail-Closed）
     * @return true 表示命中放行
     */
    public boolean matches(PathMatcher pathMatcher, String lookupPath, String httpMethod) {
        if (pattern.isEmpty() || lookupPath == null || lookupPath.isBlank()) {
            return false;
        }
        if (!httpMethods.isEmpty()) {
            if (httpMethod == null || httpMethod.isBlank()) {
                return false;
            }
            if (!httpMethods.contains(httpMethod.trim().toUpperCase(Locale.ROOT))) {
                return false;
            }
        }
        if (pattern.equals(lookupPath)) {
            return true;
        }
        return pathMatcher != null && pathMatcher.match(pattern, lookupPath);
    }
}
