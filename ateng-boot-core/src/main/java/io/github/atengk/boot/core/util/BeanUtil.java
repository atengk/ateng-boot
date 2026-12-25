package io.github.atengk.boot.core.util;

import org.springframework.beans.BeanUtils;
import org.springframework.util.ReflectionUtils;

import java.beans.PropertyDescriptor;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * JavaBean 属性拷贝与转换增强工具
 * 基于 Spring BeanUtils 原生能力，提供类型安全的自动实例化拷贝（兼容非公有无参构造与 Java 17 Record 目标类型）、批量集合转换与非空覆盖
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class BeanUtil {

    private BeanUtil() {
    }

    /**
     * 将源对象属性拷贝至新实例化的目标类型对象中
     * <p>支持标准 JavaBean（含包级/私有无参构造）以及 Java 17 {@code record} 目标类型（按组件名称自动映射构造参数）。</p>
     *
     * @param source      源数据对象
     * @param targetClass 目标类型 Class
     * @param <T>         目标泛型
     * @return 目标实例；当 source 为 null 时直接返回 null（空安全）
     */
    public static <T> T copy(Object source, Class<T> targetClass) {
        if (source == null) {
            return null;
        }
        Objects.requireNonNull(targetClass, "targetClass 不能为空");
        if (targetClass.isRecord()) {
            return copyToRecord(source, targetClass);
        }
        T target;
        try {
            target = BeanUtils.instantiateClass(targetClass);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法通过反射实例化目标类: " + targetClass.getName(), e);
        }
        BeanUtils.copyProperties(source, target);
        return target;
    }

    /**
     * 将源对象集合批量拷贝为目标类型的新列表
     *
     * @param sourceList  源对象集合
     * @param targetClass 目标类型 Class
     * @param <T>         目标泛型
     * @return 目标类型列表；源集合为空或 null 时返回不可变空集合
     */
    public static <T> List<T> copyList(Collection<?> sourceList, Class<T> targetClass) {
        if (sourceList == null || sourceList.isEmpty()) {
            return Collections.emptyList();
        }
        Objects.requireNonNull(targetClass, "targetClass 不能为空");
        List<T> resultList = new ArrayList<>(sourceList.size());
        for (Object source : sourceList) {
            if (source != null) {
                resultList.add(copy(source, targetClass));
            }
        }
        return resultList;
    }

    /**
     * 属性拷贝并忽略源对象中的 null 值（仅用源对象的非空属性覆盖目标对象）
     * 适用于局部更新、Patch 补丁合并等业务场景
     *
     * @param source 源数据对象
     * @param target 目标数据对象
     */
    public static void copyIgnoreNull(Object source, Object target) {
        if (source == null || target == null) {
            return;
        }
        String[] nullProperties = getNullPropertyNames(source);
        BeanUtils.copyProperties(source, target, nullProperties);
    }

    /**
     * 提取指定对象中所有值为 null 的 JavaBean 属性名数组
     * <p>直接复用 Spring 缓存的 {@link PropertyDescriptor} 与 getter 方法反射调用，避免每次创建重型 {@code BeanWrapperImpl}。</p>
     *
     * @param source 目标对象
     * @return 值为 null 的属性名数组
     */
    public static String[] getNullPropertyNames(Object source) {
        if (source == null) {
            return new String[0];
        }
        Set<String> emptyNames = new HashSet<>();
        Class<?> sourceClass = source.getClass();
        if (sourceClass.isRecord()) {
            for (RecordComponent component : sourceClass.getRecordComponents()) {
                try {
                    Method accessor = component.getAccessor();
                    ReflectionUtils.makeAccessible(accessor);
                    if (accessor.invoke(source) == null) {
                        emptyNames.add(component.getName());
                    }
                } catch (Exception ignored) {
                    // 忽略不可读或异常字段
                }
            }
            return emptyNames.toArray(new String[0]);
        }

        PropertyDescriptor[] descriptors = BeanUtils.getPropertyDescriptors(sourceClass);
        for (PropertyDescriptor pd : descriptors) {
            String propertyName = pd.getName();
            if ("class".equals(propertyName)) {
                continue;
            }
            Method readMethod = pd.getReadMethod();
            if (readMethod != null) {
                try {
                    ReflectionUtils.makeAccessible(readMethod);
                    if (readMethod.invoke(source) == null) {
                        emptyNames.add(propertyName);
                    }
                } catch (Exception ignored) {
                    // 忽略不可读或异常字段
                }
            }
        }
        return emptyNames.toArray(new String[0]);
    }

    private static <T> T copyToRecord(Object source, Class<T> targetClass) {
        RecordComponent[] components = targetClass.getRecordComponents();
        Class<?>[] paramTypes = new Class<?>[components.length];
        Object[] args = new Object[components.length];
        Map<String, Object> sourceValues = extractReadableProperties(source);

        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            Class<?> paramType = component.getType();
            paramTypes[i] = paramType;
            Object rawValue = sourceValues.get(component.getName());
            if (rawValue != null && isAssignable(paramType, rawValue.getClass())) {
                args[i] = rawValue;
            } else {
                args[i] = defaultValueFor(paramType);
            }
        }
        try {
            Constructor<T> canonicalCtor = targetClass.getDeclaredConstructor(paramTypes);
            return BeanUtils.instantiateClass(canonicalCtor, args);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法通过反射实例化目标 Record 类: " + targetClass.getName(), e);
        }
    }

    private static Map<String, Object> extractReadableProperties(Object source) {
        Map<String, Object> values = new HashMap<>();
        Class<?> sourceClass = source.getClass();
        if (sourceClass.isRecord()) {
            for (RecordComponent component : sourceClass.getRecordComponents()) {
                try {
                    Method accessor = component.getAccessor();
                    ReflectionUtils.makeAccessible(accessor);
                    values.put(component.getName(), accessor.invoke(source));
                } catch (Exception ignored) {
                    // 忽略不可读组件
                }
            }
            return values;
        }
        for (PropertyDescriptor pd : BeanUtils.getPropertyDescriptors(sourceClass)) {
            if ("class".equals(pd.getName())) {
                continue;
            }
            Method readMethod = pd.getReadMethod();
            if (readMethod != null) {
                try {
                    ReflectionUtils.makeAccessible(readMethod);
                    values.put(pd.getName(), readMethod.invoke(source));
                } catch (Exception ignored) {
                    // 忽略不可读属性
                }
            }
        }
        return values;
    }

    private static boolean isAssignable(Class<?> targetType, Class<?> valueType) {
        if (targetType.isAssignableFrom(valueType)) {
            return true;
        }
        if (targetType == boolean.class) {
            return valueType == Boolean.class;
        }
        if (targetType == byte.class) {
            return valueType == Byte.class;
        }
        if (targetType == short.class) {
            return valueType == Short.class;
        }
        if (targetType == int.class) {
            return valueType == Integer.class;
        }
        if (targetType == long.class) {
            return valueType == Long.class;
        }
        if (targetType == float.class) {
            return valueType == Float.class;
        }
        if (targetType == double.class) {
            return valueType == Double.class;
        }
        if (targetType == char.class) {
            return valueType == Character.class;
        }
        return false;
    }

    private static Object defaultValueFor(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
