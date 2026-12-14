package io.github.atengk.boot.auditdiff.core;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffIgnore;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import lombok.Getter;

import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 JDK 原生 {@link ClassValue} 缓存的业务对象反射元数据解析器
 * 兼容普通 POJO、父类继承与 Java {@code record}，同时支持零 ORM 依赖纯类名反射探测 {@code @FieldEncrypt} 与 Core {@code @FieldSensitive}
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
final class DiffClassMetadata {

    private static final String JACOCO_FIELD_NAME = "$jacocoData";
    private static final String DEFAULT_ID_FIELD = "id";

    private static final ClassValue<DiffClassMetadata> CACHE = new ClassValue<>() {
        @Override
        protected DiffClassMetadata computeValue(Class<?> type) {
            return inspect(type);
        }
    };

    private final Class<?> targetClass;
    private final String bizType;
    private final String bizName;
    private final DiffScanMode scanMode;
    private final boolean classIgnored;
    private final DiffFieldMeta idField;
    private final List<DiffFieldMeta> fields;
    private final Map<String, DiffFieldMeta> fieldIndex;

    private DiffClassMetadata(Class<?> targetClass,
                              String bizType,
                              String bizName,
                              DiffScanMode scanMode,
                              boolean classIgnored,
                              DiffFieldMeta idField,
                              List<DiffFieldMeta> fields,
                              Map<String, DiffFieldMeta> fieldIndex) {
        this.targetClass = targetClass;
        this.bizType = bizType;
        this.bizName = bizName;
        this.scanMode = scanMode;
        this.classIgnored = classIgnored;
        this.idField = idField;
        this.fields = fields;
        this.fieldIndex = fieldIndex;
    }

    /**
     * 获取并缓存指定类型的不可变审计元数据
     *
     * @param type 目标类型
     * @return 元数据对象
     */
    static DiffClassMetadata resolve(Class<?> type) {
        return CACHE.get(type);
    }

    /**
     * 按属性名 O(1) 查找字段元数据
     *
     * @param fieldName 字段属性名
     * @return 匹配的字段元数据，不存在返回 null
     */
    DiffFieldMeta findField(String fieldName) {
        return fieldName != null ? fieldIndex.get(fieldName) : null;
    }

    private static DiffClassMetadata inspect(Class<?> type) {
        DiffObject diffObject = type.getAnnotation(DiffObject.class);
        String bizType = (diffObject != null && hasText(diffObject.bizType()))
                ? diffObject.bizType().trim()
                : type.getSimpleName();
        String bizName = (diffObject != null && hasText(diffObject.name()))
                ? diffObject.name().trim()
                : bizType;
        DiffScanMode scanMode = diffObject != null ? diffObject.scanMode() : DiffScanMode.DEFAULT;
        boolean classIgnored = type.isAnnotationPresent(DiffIgnore.class);

        if (classIgnored) {
            return new DiffClassMetadata(type, bizType, bizName, scanMode, true,
                    null, Collections.emptyList(), Collections.emptyMap());
        }

        Map<String, DiffFieldMeta> collected = new LinkedHashMap<>();
        if (type.isRecord()) {
            collectRecordComponents(type, collected);
        } else {
            collectClassHierarchyFields(type, collected);
        }

        DiffFieldMeta idField = collected.get(DEFAULT_ID_FIELD);
        List<DiffFieldMeta> sorted = new ArrayList<>(collected.values());
        sorted.sort(Comparator.comparingInt(DiffFieldMeta::getOrder)
                .thenComparingInt(DiffFieldMeta::getDeclarationIndex));

        return new DiffClassMetadata(type, bizType, bizName, scanMode, false,
                idField, Collections.unmodifiableList(sorted), Collections.unmodifiableMap(collected));
    }

    private static void collectRecordComponents(Class<?> recordType, Map<String, DiffFieldMeta> collected) {
        RecordComponent[] components = recordType.getRecordComponents();
        if (components == null) {
            return;
        }
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            Field backingField = findDeclaredFieldQuietly(recordType, component.getName());
            DiffField diffField = resolveAnnotation(component, backingField, DiffField.class);
            FieldSensitive fieldSensitive = resolveAnnotation(component, backingField, FieldSensitive.class);
            boolean ignored = hasAnnotation(component, backingField, DiffIgnore.class);
            boolean mybatisFieldEncrypt = hasAnnotationByClassName(component, backingField,
                    AuditDiffProperties.SecurityProperties.FIELD_ENCRYPT_ANNOTATION_NAME);
            Class<?> elementType = resolveCollectionElementType(component.getGenericType(), component.getType());
            DiffFieldMeta meta = buildFieldMeta(component.getName(), component.getType(), elementType,
                    null, component.getAccessor(), diffField, fieldSensitive, ignored, mybatisFieldEncrypt, i);
            collected.put(component.getName(), meta);
        }
    }

    private static void collectClassHierarchyFields(Class<?> leafClass, Map<String, DiffFieldMeta> collected) {
        List<Class<?>> hierarchy = new ArrayList<>();
        Class<?> current = leafClass;
        while (current != null && current != Object.class) {
            hierarchy.add(current);
            current = current.getSuperclass();
        }
        int index = 0;
        for (int c = hierarchy.size() - 1; c >= 0; c--) {
            Class<?> clazz = hierarchy.get(c);
            for (Field field : clazz.getDeclaredFields()) {
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers) || Modifier.isTransient(modifiers)
                        || field.isSynthetic() || JACOCO_FIELD_NAME.equals(field.getName())) {
                    continue;
                }
                DiffField diffField = field.getAnnotation(DiffField.class);
                FieldSensitive fieldSensitive = field.getAnnotation(FieldSensitive.class);
                boolean ignored = field.isAnnotationPresent(DiffIgnore.class);
                boolean mybatisFieldEncrypt = hasAnnotationByClassName(null, field,
                        AuditDiffProperties.SecurityProperties.FIELD_ENCRYPT_ANNOTATION_NAME);
                Class<?> elementType = resolveCollectionElementType(field.getGenericType(), field.getType());
                DiffFieldMeta meta = buildFieldMeta(field.getName(), field.getType(), elementType,
                        field, null, diffField, fieldSensitive, ignored, mybatisFieldEncrypt, index++);
                collected.put(field.getName(), meta);
            }
        }
    }

    private static DiffFieldMeta buildFieldMeta(String name,
                                                Class<?> fieldType,
                                                Class<?> collectionElementType,
                                                Field field,
                                                Method accessor,
                                                DiffField diffField,
                                                FieldSensitive fieldSensitive,
                                                boolean ignored,
                                                boolean mybatisFieldEncrypt,
                                                int declarationIndex) {
        boolean annotated = diffField != null;
        String label = (diffField != null && hasText(diffField.label())) ? diffField.label().trim() : name;
        int order = diffField != null ? diffField.order() : 0;
        String dictType = (diffField != null && hasText(diffField.dictType())) ? diffField.dictType().trim() : "";
        Class<?> enumClass = (diffField != null && diffField.enumClass() != DiffField.None.class)
                ? diffField.enumClass()
                : null;
        boolean nested = diffField != null && diffField.nested();
        boolean ordered = diffField != null && diffField.ordered();
        String elementKey = (diffField != null && hasText(diffField.elementKey())) ? diffField.elementKey().trim() : "";
        String datePattern = (diffField != null && hasText(diffField.datePattern())) ? diffField.datePattern().trim() : "";
        int maxLength = diffField != null ? diffField.maxLength() : -1;
        boolean encrypted = diffField != null && diffField.encrypted();

        SensitiveRule sensitiveRule = resolveSensitiveRule(diffField, fieldSensitive);
        return new DiffFieldMeta(name, label, order, fieldType, collectionElementType, field, accessor,
                annotated, ignored, dictType, enumClass, nested, ordered, elementKey, datePattern,
                maxLength, encrypted, mybatisFieldEncrypt, sensitiveRule, declarationIndex);
    }

    private static SensitiveRule resolveSensitiveRule(DiffField diffField, FieldSensitive fieldSensitive) {
        if (diffField != null && diffField.sensitiveType() != SensitiveType.NONE) {
            return new SensitiveRule(diffField.sensitiveType(), diffField.startInclude(), diffField.endExclude(),
                    diffField.keepHead(), diffField.keepTail(), diffField.maskChar());
        }
        if (fieldSensitive != null && fieldSensitive.value() != SensitiveType.NONE) {
            return new SensitiveRule(fieldSensitive.value(), fieldSensitive.startInclude(), fieldSensitive.endExclude(),
                    fieldSensitive.keepHead(), fieldSensitive.keepTail(), fieldSensitive.maskChar());
        }
        return null;
    }

    private static boolean hasAnnotationByClassName(RecordComponent component, Field field, String annotationClassName) {
        if (component != null) {
            for (Annotation ann : component.getAnnotations()) {
                if (annotationClassName.equals(ann.annotationType().getName())) {
                    return true;
                }
            }
        }
        if (field != null) {
            for (Annotation ann : field.getAnnotations()) {
                if (annotationClassName.equals(ann.annotationType().getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Class<?> resolveCollectionElementType(Type genericType, Class<?> rawType) {
        if (rawType != null && rawType.isArray()) {
            return rawType.getComponentType();
        }
        if (genericType instanceof ParameterizedType pt) {
            Type[] args = pt.getActualTypeArguments();
            if (args.length == 1 && args[0] instanceof Class<?> cls) {
                return cls;
            }
        }
        return null;
    }

    private static Field findDeclaredFieldQuietly(Class<?> clazz, String name) {
        try {
            return clazz.getDeclaredField(name);
        } catch (NoSuchFieldException ignored) {
            return null;
        }
    }

    private static <A extends Annotation> A resolveAnnotation(RecordComponent component, Field field, Class<A> type) {
        A ann = component.getAnnotation(type);
        if (ann != null) {
            return ann;
        }
        return field != null ? field.getAnnotation(type) : null;
    }

    private static boolean hasAnnotation(RecordComponent component, Field field, Class<? extends Annotation> type) {
        return component.isAnnotationPresent(type) || (field != null && field.isAnnotationPresent(type));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 脱敏策略规范载体
     */
    record SensitiveRule(SensitiveType type, int startInclude, int endExclude,
                         int keepHead, int keepTail, char maskChar) {
        String mask(String text) {
            if (text == null) {
                return null;
            }
            return type.mask(text, startInclude, endExclude, keepHead, keepTail, maskChar);
        }
    }

    /**
     * 单个字段或 Record 组件不可变元数据描述
     */
    @Getter
    static final class DiffFieldMeta {
        private final String fieldName;
        private final String fieldLabel;
        private final int order;
        private final Class<?> fieldType;
        private final Class<?> collectionElementType;
        private final Field field;
        private final Method accessor;
        private final boolean annotated;
        private final boolean ignored;
        private final String dictType;
        private final Class<?> enumClass;
        private final boolean nested;
        private final boolean ordered;
        private final String elementKey;
        private final String datePattern;
        private final int maxLength;
        private final boolean encrypted;
        private final boolean mybatisFieldEncrypt;
        private final SensitiveRule sensitiveRule;
        private final int declarationIndex;

        private DiffFieldMeta(String fieldName,
                              String fieldLabel,
                              int order,
                              Class<?> fieldType,
                              Class<?> collectionElementType,
                              Field field,
                              Method accessor,
                              boolean annotated,
                              boolean ignored,
                              String dictType,
                              Class<?> enumClass,
                              boolean nested,
                              boolean ordered,
                              String elementKey,
                              String datePattern,
                              int maxLength,
                              boolean encrypted,
                              boolean mybatisFieldEncrypt,
                              SensitiveRule sensitiveRule,
                              int declarationIndex) {
            this.fieldName = fieldName;
            this.fieldLabel = fieldLabel;
            this.order = order;
            this.fieldType = fieldType;
            this.collectionElementType = collectionElementType;
            this.field = field;
            this.accessor = accessor;
            this.annotated = annotated;
            this.ignored = ignored;
            this.dictType = dictType;
            this.enumClass = enumClass;
            this.nested = nested;
            this.ordered = ordered;
            this.elementKey = elementKey;
            this.datePattern = datePattern;
            this.maxLength = maxLength;
            this.encrypted = encrypted;
            this.mybatisFieldEncrypt = mybatisFieldEncrypt;
            this.sensitiveRule = sensitiveRule;
            this.declarationIndex = declarationIndex;
        }

        /**
         * 读取目标实例上的字段值（按需执行访问权限检查并保留反射异常因果链）
         *
         * @param target 目标实例
         * @return 属性值
         */
        Object readValue(Object target) {
            if (target == null) {
                return null;
            }
            try {
                if (accessor != null) {
                    if (!accessor.canAccess(target)) {
                        accessor.trySetAccessible();
                    }
                    return accessor.invoke(target);
                }
                if (field != null) {
                    if (!field.canAccess(target)) {
                        field.trySetAccessible();
                    }
                    return field.get(target);
                }
                return null;
            } catch (Throwable ex) {
                throw new AuditDiffException(AuditDiffResultCode.DIFF_COMPUTE_FAILED,
                        "读取对象属性 [" + fieldName + "] 失败: " + ex.getMessage(), ex);
            }
        }
    }
}
