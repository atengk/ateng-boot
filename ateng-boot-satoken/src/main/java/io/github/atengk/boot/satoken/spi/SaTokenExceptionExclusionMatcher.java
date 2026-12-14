package io.github.atengk.boot.satoken.spi;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Sa-Token 全局异常拦截豁免匹配器 SPI
 * <p>
 * 允许业务或标准协议模块（如 OAuth2/OIDC 协议端点）基于请求路径、请求头或异常类型动态判定
 * {@code SaTokenExceptionHandler} 是否应跳过拦截并向上透传原始异常，
 * 避免将需要返回标准 HTTP 400/401 协议响应的异常改写为统一 {@code Result} 结构。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface SaTokenExceptionExclusionMatcher {

    /**
     * 判断当前请求与异常是否应豁免全局 Sa-Token 异常拦截
     *
     * @param request   当前 HTTP 请求（非 Web 环境可能为 null）
     * @param exception 待处理的 Sa-Token 异常实例
     * @return true 表示豁免并向上透传异常；false 表示按默认规则转译为 Result
     */
    boolean shouldExclude(HttpServletRequest request, Throwable exception);
}
