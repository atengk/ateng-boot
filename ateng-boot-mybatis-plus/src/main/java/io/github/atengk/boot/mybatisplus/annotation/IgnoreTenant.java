package io.github.atengk.boot.mybatisplus.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明在 Mapper 接口或 Mapper 方法上的多租户忽略注解
 * 用于细粒度短路绕过 MyBatis-Plus 行级多租户 SQL 拦截改写；
 * 当接口类标注 {@code @IgnoreTenant} 时，个别需要强制开启多租户隔离的方法可显式标注 {@code @IgnoreTenant(false)} 覆写。
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Inherited
public @interface IgnoreTenant {

    /**
     * 是否忽略行级多租户过滤（默认 {@code true}；设为 {@code false} 可在类级 {@code @IgnoreTenant} 下按方法显式恢复租户隔离）
     *
     * @return true 表示忽略多租户过滤；false 表示恢复强制多租户过滤
     */
    boolean value() default true;
}
