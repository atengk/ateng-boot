package io.github.atengk.boot.web.version.enums;

/**
 * API 多版本路由匹配策略枚举
 *
 * @author Ateng
 * @since 2026-12-25
 */
public enum ApiVersionMatchMode {

    /**
     * 精确匹配（默认）：请求版本必须与接口声明版本数学等价（如 1 与 1.0 等价，2 仅匹配 2）
     */
    EXACT,

    /**
     * 向下兼容匹配：请求版本大于等于接口声明版本即可匹配，并在多个候选版本间由路由比较器自动择优命中最高兼容版本
     */
    COMPATIBLE
}
