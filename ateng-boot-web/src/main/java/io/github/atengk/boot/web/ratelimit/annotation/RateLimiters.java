package io.github.atengk.boot.web.ratelimit.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 组合限流注解容器，支撑在同一 Controller 方法或类上叠加声明多个不同维度的 {@link RateLimiter} 规则
 * （例如同时对单 IP 限流与全局接口限流，按声明顺序 Fail-Fast 依次校验）
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RateLimiters {

    /**
     * 组合限流规则列表
     *
     * @return 限流规则数组
     */
    RateLimiter[] value();
}
