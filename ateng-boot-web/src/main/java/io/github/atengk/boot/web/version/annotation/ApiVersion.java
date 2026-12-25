package io.github.atengk.boot.web.version.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式 API 版本控制注解
 * 支持标注于 Controller 类或方法上，配合 Spring MVC 原生 RequestCondition 挂载 URL 路径版本前缀（/v{version}/）与请求头版本（X-API-Version）双向精准分流
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ApiVersion {

    /**
     * API 版本字符串标识（如 "1", "1.0", "2"）
     * 默认值为 "1"
     *
     * @return 字符串版本标识
     */
    String value() default "1";

    /**
     * API 主版本数值（如 1, 2）
     * 当需要显式声明数值主版本时使用（如 {@code @ApiVersion(number = 2)}）；
     * 若未提供非默认的 value，则优先以 number 数值生效
     *
     * @return 主版本数值
     */
    int number() default 0;

    /**
     * 标记当前 API 版本是否已进入废弃期（默认 false）
     * 开启后，响应将自动附加 RFC 8594 标准头 {@code Deprecation: true}
     *
     * @return 是否已废弃
     */
    boolean deprecated() default false;

    /**
     * 可选的 API 计划下线时间（RFC 8594 {@code Sunset} 响应头，建议使用 HTTP-date 格式如 {@code Wed, 31 Dec 2027 23:59:59 GMT}）
     * 仅在 {@link #deprecated()} 为 {@code true} 且非空时下发
     *
     * @return 计划下线时间字符串
     */
    String sunset() default "";
}
