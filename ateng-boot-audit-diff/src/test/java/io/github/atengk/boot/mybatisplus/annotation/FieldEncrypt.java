package io.github.atengk.boot.mybatisplus.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 仅供单元测试验证 {@code ateng-boot-audit-diff} 零 ORM 编译耦合反射探测的同名桩注解
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface FieldEncrypt {

    boolean deterministic() default false;

    boolean failOnDecryptError() default false;
}
