package io.github.atengk.boot.auditdiff.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 显式忽略对象变更审计比对的字段或类级注解
 * 优先级高于 {@link DiffField}，用于排除口令哈希、技术版本号或内部噪音属性
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DiffIgnore {
}
