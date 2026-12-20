package io.github.atengk.boot.web.sign.enums;

/**
 * {@code @ApiSign} 接口权限 Scope 匹配模式枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
public enum ScopeMode {

    /**
     * 严格全匹配模式：调用方应用必须同时具备注解声明的所有 Scope 权限（支持 {@code *} 与冒号前缀通配）
     */
    ALL,

    /**
     * 任一满足模式：调用方应用只需具备注解声明的任意一个 Scope 权限即可放行
     */
    ANY
}
