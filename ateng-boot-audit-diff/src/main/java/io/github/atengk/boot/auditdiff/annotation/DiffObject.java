package io.github.atengk.boot.auditdiff.annotation;

import io.github.atengk.boot.auditdiff.enums.DiffScanMode;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明在业务对象类或 Java {@code record} 上的审计元数据注解
 * 用于指定业务对象编码、可读名称及类级字段扫描策略
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DiffObject {

    /**
     * 业务对象类型编码（缺省时取目标类简单类名）
     *
     * @return 业务对象类型编码
     */
    String bizType() default "";

    /**
     * 业务对象可读中文名称（缺省时回退 bizType）
     *
     * @return 可读对象名称
     */
    String name() default "";

    /**
     * 类级字段扫描模式（默认跟随全局配置或调用选项）
     *
     * @return 字段扫描策略
     */
    DiffScanMode scanMode() default DiffScanMode.DEFAULT;
}
