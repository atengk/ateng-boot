package io.github.atengk.boot.core.validation;

import io.github.atengk.boot.core.annotation.InEnum;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

import java.lang.reflect.Array;
import java.util.Collection;

/**
 * {@link InEnum} 注解的 JSR-303 约束校验器实现
 * 校验属性值（支持单值、枚举实例本身、{@link Collection} 集合及数组）是否属于目标 {@link IBaseEnum} 枚举的有效编码值
 *
 * @author Ateng
 * @since 2026-10-28
 */
public class InEnumValidator implements ConstraintValidator<InEnum, Object> {

    private Class<? extends IBaseEnum<?>> enumClass;

    @Override
    public void initialize(InEnum constraintAnnotation) {
        Class<? extends IBaseEnum<?>> target = constraintAnnotation.value();
        if (target == null || !target.isEnum()) {
            throw new IllegalArgumentException("@InEnum 指定的目标类型必须是实现 IBaseEnum 的枚举类: "
                    + (target != null ? target.getName() : "null"));
        }
        this.enumClass = target;
    }

    @Override
    public boolean isValid(Object value, ConstraintValidatorContext context) {
        // 空值放行：若为必填参数，由 @NotNull 或 @NotBlank 负责防御
        if (value == null) {
            return true;
        }
        if (enumClass == null) {
            return false;
        }
        if (value instanceof Collection<?> collection) {
            for (Object element : collection) {
                if (element == null || !isSingleValueValid(element)) {
                    return false;
                }
            }
            return true;
        }
        if (value.getClass().isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                Object element = Array.get(value, i);
                if (element == null || !isSingleValueValid(element)) {
                    return false;
                }
            }
            return true;
        }
        return isSingleValueValid(value);
    }

    private boolean isSingleValueValid(Object value) {
        // 直接传入目标枚举实例自身视为合法
        if (enumClass.isInstance(value)) {
            return true;
        }
        return EnumUtil.isValidCode(enumClass, value);
    }
}
