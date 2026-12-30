package io.github.atengk.boot.mybatisplus.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式细粒度数据权限可重复注解容器
 * <p>
 * 支撑在多表 JOIN 查询的同一个 Mapper 方法上标注多个 {@link DataScope}，
 * 按不同 {@code alias} 或 {@code table} 分别注入各自数据表的权限过滤条件。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Documented
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface DataScopes {

    /**
     * 声明的多表数据权限规则集合
     *
     * @return {@link DataScope} 数组
     */
    DataScope[] value();
}
