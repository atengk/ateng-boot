package io.github.atengk.boot.i18n.spi;

import java.util.List;

/**
 * 动态国际化作用域回退链解析 SPI
 * 按优先级从高到低返回当前调用上下文待探测的作用域序列（如 {@code ["tenant:t1", "default"]}），
 * 实现局部定制覆写与公共基线兜底的层级查找语义而底座零耦合业务上下文
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface I18nScopeResolver {

    /**
     * 默认基础作用域名称
     */
    String DEFAULT_SCOPE = "default";

    /**
     * 解析当前生效的作用域优先级序列（排在前面的优先级最高）
     *
     * @return 作用域列表；返回 null 或空列表时由内核自动回退至默认作用域
     */
    List<String> resolveScopes();

    /**
     * 构造仅包含默认单一作用域的解析器
     *
     * @param defaultScope 默认作用域名称（空白时回退 {@link #DEFAULT_SCOPE}）
     * @return 作用域解析器实例
     */
    static I18nScopeResolver single(String defaultScope) {
        String effective = (defaultScope != null && !defaultScope.isBlank()) ? defaultScope.trim() : DEFAULT_SCOPE;
        List<String> scopes = List.of(effective);
        return () -> scopes;
    }
}
