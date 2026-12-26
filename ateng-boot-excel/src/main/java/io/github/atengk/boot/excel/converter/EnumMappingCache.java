package io.github.atengk.boot.excel.converter;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.annotation.ExcelEnum;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 枚举与字典双向映射元数据解析缓存
 * <p>
 * 基于 {@link ClassValue} 提供抗 ClassLoader 泄漏的 $O(1)$ 元数据缓存：
 * <ul>
 *     <li>对实现 Core {@link IBaseEnum} 契约的枚举走零反射直连快路径（ADR-0060）；</li>
 *     <li>同时兼容常规自定义枚举反射解析与 {@link ExcelEnum} 自定义属性名映射；</li>
 *     <li>按实体类缓存需自动挂载零样板转换器的枚举类型与标注了 {@link ExcelEnum} / {@link ExcelDict} 的基础编码字段类型。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class EnumMappingCache {

    private static final ClassValue<Map<VariantKey, EnumMeta>> ENUM_META_CACHE = new ClassValue<>() {
        @Override
        protected Map<VariantKey, EnumMeta> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>(4);
        }
    };

    private static final ClassValue<EntityConverterProfile> ENTITY_PROFILE_CACHE = new ClassValue<>() {
        @Override
        protected EntityConverterProfile computeValue(Class<?> type) {
            return scanEntityConverterProfile(type);
        }
    };

    private EnumMappingCache() {
    }

    /**
     * 获取或解析枚举元数据
     *
     * @param enumClass 枚举 Class
     * @param excelEnum 注解元数据（可为 null）
     * @return 枚举双向映射元数据
     */
    public static EnumMeta getEnumMeta(Class<?> enumClass, ExcelEnum excelEnum) {
        Class<?> targetEnum = normalizeEnumClass(enumClass);
        if (targetEnum == null) {
            return null;
        }
        if (excelEnum == null) {
            excelEnum = targetEnum.getAnnotation(ExcelEnum.class);
        }
        String codeField = (excelEnum != null && !excelEnum.codeField().isEmpty()) ? excelEnum.codeField() : "code";
        String textField = (excelEnum != null && !excelEnum.textField().isEmpty()) ? excelEnum.textField() : "text";
        boolean ignoreUnmapped = (excelEnum == null || excelEnum.ignoreUnmapped());

        VariantKey key = new VariantKey(codeField, textField, ignoreUnmapped);
        return ENUM_META_CACHE.get(targetEnum)
                .computeIfAbsent(key, k -> parseEnumMeta(targetEnum, codeField, textField, ignoreUnmapped));
    }

    /**
     * 提取目标枚举全部展示标签数组（按声明顺序去重，供 {@code @ExcelDropdown} 自动派生下拉选项）
     *
     * @param enumClass 枚举 Class
     * @param excelEnum 可选 {@link ExcelEnum} 注解（可为 null）
     * @return 有序展示标签数组（非法或空枚举返回空数组）
     */
    public static String[] getDisplayLabels(Class<?> enumClass, ExcelEnum excelEnum) {
        EnumMeta meta = getEnumMeta(enumClass, excelEnum);
        if (meta == null || meta.displayLabels().isEmpty()) {
            return new String[0];
        }
        return meta.displayLabels().toArray(new String[0]);
    }

    /**
     * 解析字段对应的枚举 Class
     *
     * @param field 目标字段
     * @return 对应的枚举 Class；非枚举字段且未显式指定枚举类时返回 null
     */
    public static Class<?> resolveEnumClass(Field field) {
        if (field == null) {
            return null;
        }
        ExcelEnum excelEnum = field.getAnnotation(ExcelEnum.class);
        if (excelEnum != null && excelEnum.value() != ExcelEnum.VoidEnum.class) {
            return normalizeEnumClass(excelEnum.value());
        }
        if (field.getType().isEnum()) {
            return normalizeEnumClass(field.getType());
        }
        return null;
    }

    /**
     * 获取字段上的 @ExcelEnum 注解
     *
     * @param field 目标字段
     * @return 注解实例（若不存在返回 null）
     */
    public static ExcelEnum resolveEnumAnnotation(Field field) {
        return (field != null) ? field.getAnnotation(ExcelEnum.class) : null;
    }

    /**
     * 扫描实体类继承树中包含的全部枚举 Class（抗类加载器泄漏缓存）
     *
     * @param entityClass 实体类 Class
     * @return 实体类引用的枚举类型集合
     */
    public static Set<Class<?>> getEntityEnumClasses(Class<?> entityClass) {
        if (entityClass == null || entityClass == Object.class) {
            return Collections.emptySet();
        }
        return ENTITY_PROFILE_CACHE.get(entityClass).enumClasses();
    }

    /**
     * 获取实体类的枚举与字典自动转换器画像（抗类加载器泄漏缓存）
     *
     * @param entityClass 实体类 Class
     * @return 转换器画像
     */
    public static EntityConverterProfile getEntityConverterProfile(Class<?> entityClass) {
        if (entityClass == null || entityClass == Object.class) {
            return EntityConverterProfile.EMPTY;
        }
        return ENTITY_PROFILE_CACHE.get(entityClass);
    }

    private static Class<?> normalizeEnumClass(Class<?> enumClass) {
        if (enumClass == null) {
            return null;
        }
        if (enumClass.isEnum()) {
            return enumClass;
        }
        Class<?> superClass = enumClass.getSuperclass();
        if (superClass != null && superClass.isEnum()) {
            return superClass;
        }
        return null;
    }

    private static EntityConverterProfile scanEntityConverterProfile(Class<?> entityClass) {
        Set<Class<?>> enumClasses = new HashSet<>();
        Set<Class<?>> scalarTypes = new HashSet<>();
        Class<?> current = entityClass;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                    continue;
                }
                Class<?> fieldType = field.getType();
                Class<?> enumClass = resolveEnumClass(field);
                if (enumClass != null && enumClass.isEnum()) {
                    enumClasses.add(enumClass);
                }
                boolean hasEnumOrDictOnScalar = !fieldType.isEnum()
                        && (field.isAnnotationPresent(ExcelEnum.class) || field.isAnnotationPresent(ExcelDict.class));
                if (hasEnumOrDictOnScalar) {
                    Class<?> boxed = boxPrimitive(fieldType);
                    if (isSupportedDelegatingScalar(boxed)) {
                        scalarTypes.add(boxed);
                    }
                }
            }
            current = current.getSuperclass();
        }
        return new EntityConverterProfile(
                Collections.unmodifiableSet(enumClasses),
                Collections.unmodifiableSet(scalarTypes)
        );
    }

    private static Class<?> boxPrimitive(Class<?> type) {
        if (type == int.class) {
            return Integer.class;
        }
        if (type == long.class) {
            return Long.class;
        }
        if (type == short.class) {
            return Short.class;
        }
        if (type == byte.class) {
            return Byte.class;
        }
        return type;
    }

    private static boolean isSupportedDelegatingScalar(Class<?> type) {
        return type == String.class
                || type == Integer.class
                || type == Long.class
                || type == Short.class
                || type == Byte.class;
    }

    @SuppressWarnings("unchecked")
    private static EnumMeta parseEnumMeta(Class<?> enumClass, String codeField, String textField, boolean ignoreUnmapped) {
        Enum<?>[] constants = ((Class<Enum<?>>) enumClass).getEnumConstants();
        if (constants == null || constants.length == 0) {
            return new EnumMeta(enumClass, Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                    Collections.emptyList(), ignoreUnmapped);
        }

        boolean isBaseEnum = IBaseEnum.class.isAssignableFrom(enumClass);
        boolean defaultCodeField = "code".equals(codeField);
        boolean defaultTextField = "text".equals(textField) || "label".equals(textField);

        Map<Object, String> valueToTextMap = new HashMap<>(constants.length * 4);
        Map<String, Enum<?>> textToEnumMap = new HashMap<>(constants.length * 4);
        Map<String, Object> textToCodeMap = new HashMap<>(constants.length * 4);
        Set<String> orderedLabels = new LinkedHashSet<>(constants.length * 2);

        for (Enum<?> constant : constants) {
            Object codeVal;
            String textVal;
            if (isBaseEnum && defaultCodeField && defaultTextField) {
                // Core IBaseEnum 零反射直连快路径 (ADR-0060)
                IBaseEnum<?> baseEnum = (IBaseEnum<?>) constant;
                codeVal = baseEnum.getCode() != null ? baseEnum.getCode() : constant.name();
                textVal = (baseEnum.getLabel() != null && !baseEnum.getLabel().isEmpty())
                        ? baseEnum.getLabel()
                        : constant.name();
            } else {
                codeVal = extractValue(constant, codeField, true);
                textVal = extractText(constant, textField);
            }

            if (textVal != null && !textVal.isEmpty()) {
                orderedLabels.add(textVal);
            }

            // 1. 实例与原始 code 均能映射到 text
            valueToTextMap.put(constant, textVal);
            valueToTextMap.put(constant.name(), textVal);
            if (codeVal != null) {
                valueToTextMap.put(codeVal, textVal);
                valueToTextMap.put(String.valueOf(codeVal), textVal);
            }

            // 2. 中文 text、code 字符串、name 均能反向映射回枚举实例
            textToEnumMap.put(textVal, constant);
            textToEnumMap.put(constant.name(), constant);
            if (codeVal != null) {
                textToEnumMap.put(String.valueOf(codeVal), constant);
                textToCodeMap.put(textVal, codeVal);
                textToCodeMap.put(constant.name(), codeVal);
                textToCodeMap.put(String.valueOf(codeVal), codeVal);
            } else {
                textToCodeMap.put(textVal, constant.name());
            }
        }

        return new EnumMeta(
                enumClass,
                Collections.unmodifiableMap(valueToTextMap),
                Collections.unmodifiableMap(textToEnumMap),
                Collections.unmodifiableMap(textToCodeMap),
                Collections.unmodifiableList(new ArrayList<>(orderedLabels)),
                ignoreUnmapped
        );
    }

    private static Object extractValue(Enum<?> constant, String customField, boolean fallbackToName) {
        if (constant instanceof IBaseEnum<?> baseEnum && "code".equals(customField)) {
            Object code = baseEnum.getCode();
            if (code != null) {
                return code;
            }
        }
        Object val = invokeGetterOrField(constant, customField);
        if (val != null) {
            return val;
        }
        val = invokeGetterOrField(constant, "value");
        if (val != null) {
            return val;
        }
        return fallbackToName ? constant.name() : null;
    }

    private static String extractText(Enum<?> constant, String customField) {
        if (constant instanceof IBaseEnum<?> baseEnum && ("text".equals(customField) || "label".equals(customField))) {
            String label = baseEnum.getLabel();
            if (label != null && !label.isEmpty()) {
                return label;
            }
        }
        Object val = invokeGetterOrField(constant, customField);
        if (val != null) {
            return String.valueOf(val);
        }
        for (String candidate : new String[]{"label", "desc", "message", "text"}) {
            val = invokeGetterOrField(constant, candidate);
            if (val != null) {
                return String.valueOf(val);
            }
        }
        return constant.name();
    }

    private static Object invokeGetterOrField(Enum<?> constant, String propertyName) {
        if (propertyName == null || propertyName.isEmpty()) {
            return null;
        }
        Class<?> clazz = constant.getClass();
        String getterName = "get" + Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        try {
            Method method = clazz.getMethod(getterName);
            return method.invoke(constant);
        } catch (ReflectiveOperationException ignored) {
        }
        try {
            Method method = clazz.getMethod(propertyName);
            return method.invoke(constant);
        } catch (ReflectiveOperationException ignored) {
        }
        try {
            Field field = clazz.getDeclaredField(propertyName);
            field.setAccessible(true);
            return field.get(constant);
        } catch (ReflectiveOperationException ignored) {
        }
        return null;
    }

    /**
     * 实体类转换器自动装配画像
     *
     * @param enumClasses          实体中引用的全部枚举类型
     * @param annotatedScalarTypes 实体中标注了 {@link ExcelEnum} 或 {@link ExcelDict} 的基础标量编码类型
     */
    public record EntityConverterProfile(
            Set<Class<?>> enumClasses,
            Set<Class<?>> annotatedScalarTypes
    ) {
        static final EntityConverterProfile EMPTY = new EntityConverterProfile(
                Collections.emptySet(), Collections.emptySet()
        );
    }

    /**
     * 枚举双向元数据包装对象
     */
    public record EnumMeta(
            Class<?> enumClass,
            Map<Object, String> valueToTextMap,
            Map<String, Enum<?>> textToEnumMap,
            Map<String, Object> textToCodeMap,
            List<String> displayLabels,
            boolean ignoreUnmapped
    ) {
        public String toText(Object value) {
            if (value == null) {
                return null;
            }
            String text = valueToTextMap.get(value);
            if (text != null) {
                return text;
            }
            text = valueToTextMap.get(String.valueOf(value));
            if (text != null) {
                return text;
            }
            return ignoreUnmapped ? String.valueOf(value) : null;
        }

        public Enum<?> toEnum(String text) {
            if (text == null) {
                return null;
            }
            Enum<?> match = textToEnumMap.get(text);
            if (match != null) {
                return match;
            }
            return textToEnumMap.get(text.trim());
        }

        public Object toCode(String text) {
            if (text == null) {
                return null;
            }
            Object code = textToCodeMap.get(text);
            if (code != null) {
                return code;
            }
            return textToCodeMap.get(text.trim());
        }
    }

    private record VariantKey(String codeField, String textField, boolean ignoreUnmapped) {
    }
}
