package io.github.atengk.boot.mybatisplus.util;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.mybatisplus.entity.Identifiable;
import io.github.atengk.boot.mybatisplus.entity.LogicDeletable;
import io.github.atengk.boot.mybatisplus.entity.TenantAware;
import org.springframework.core.GenericTypeResolver;
import org.springframework.util.ReflectionUtils;

import java.io.Serializable;
import java.lang.reflect.Field;
import java.util.UUID;

/**
 * 持久层正交能力接口与主键策略元数据解析助手
 * <p>
 * 统一为 {@link BatchUtil} 与 {@code DefaultMetaObjectHandler} 提供基于 {@link ClassValue} 零内存泄漏缓存的
 * 类型解析、受管 {@link IdentifierGenerator} 主键生成桥接、全局 {@link IdType} 策略回退与多租户 Fail-Fast 转换。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-20
 */
public final class EntityContractHelper {

    private static final String FIELD_TENANT_ID = "tenantId";
    private static final String FIELD_DELETED = "deleted";

    /**
     * 使用 JDK ClassValue 绑定实体元数据，确保动态代理或热重载场景下 ClassLoader 可被安全 GC 回收
     */
    private static final ClassValue<ContractMetadata> METADATA_CACHE = new ClassValue<>() {
        @Override
        protected ContractMetadata computeValue(Class<?> type) {
            return resolveMetadata(type);
        }
    };

    /**
     * Spring 容器受管的分布式发号器桥接引用（确保批量写入与单条插入共享同一 workerId/datacenterId）
     */
    private static volatile IdentifierGenerator identifierGenerator;

    /**
     * MyBatis-Plus 全局主键策略回退值（仅在实体 @TableId 未显式指定或为 IdType.NONE 时生效，默认 ASSIGN_ID）
     */
    private static volatile IdType globalIdType = IdType.ASSIGN_ID;

    private EntityContractHelper() {
    }

    /**
     * 绑定 Spring 容器受管的 {@link IdentifierGenerator} 实例
     *
     * @param generator 受管发号器实例（为 null 时回退至 {@link IdUtil} 默认雪花发号器）
     */
    public static void setIdentifierGenerator(IdentifierGenerator generator) {
        identifierGenerator = generator;
    }

    /**
     * 获取当前绑定的受管 {@link IdentifierGenerator} 实例
     *
     * @return 受管发号器，未绑定时返回 null
     */
    public static IdentifierGenerator getIdentifierGenerator() {
        return identifierGenerator;
    }

    /**
     * 设置全局回退主键策略（与 {@code mybatis-plus.global-config.db-config.id-type} 对齐）
     *
     * @param idType 全局主键策略（为 null 时默认 {@link IdType#ASSIGN_ID}）
     */
    public static void setGlobalIdType(IdType idType) {
        globalIdType = (idType != null) ? idType : IdType.ASSIGN_ID;
    }

    /**
     * 获取当前全局回退主键策略
     *
     * @return 全局回退主键策略
     */
    public static IdType getGlobalIdType() {
        return globalIdType;
    }

    /**
     * 对称重置全局发号器与主键策略绑定（容器销毁或单测 {@code @AfterEach} 复位用）
     */
    public static void reset() {
        identifierGenerator = null;
        globalIdType = IdType.ASSIGN_ID;
    }

    /**
     * 为实现 {@link Identifiable} 接口的实体自愈主键值
     * <p>
     * 仅当主键当前为 {@code null} 且有效 {@code @TableId} 策略非 {@link IdType#AUTO}、{@link IdType#INPUT} 与 {@link IdType#NONE} 时分配：
     * {@link IdType#ASSIGN_UUID} 分配无连字符 32 位 UUID，其余优先委托受管 {@link IdentifierGenerator} 生成雪花 ID。
     * </p>
     *
     * @param entity 实现 {@link Identifiable} 的实体实例
     */
    @SuppressWarnings("unchecked")
    public static void autoAssignId(Identifiable<?> entity) {
        if (entity == null || entity.getId() != null) {
            return;
        }
        ContractMetadata metadata = getMetadata(entity.getClass());
        IdType effectiveType = resolveEffectiveIdType(metadata.idType);
        if (!isAutoAssignableIdType(effectiveType)) {
            return;
        }
        Serializable generatedId = generateIdValue(entity, effectiveType, metadata.idValueType);
        if (generatedId != null) {
            ((Identifiable<Serializable>) entity).setId(generatedId);
        }
    }

    /**
     * 按配置策略为普通 POJO（未实现 {@link Identifiable}）反射自愈 {@code @TableId} 字段
     *
     * @param entity 实体对象
     */
    public static void autoAssignCustomTableId(Object entity) {
        if (entity == null) {
            return;
        }
        ContractMetadata metadata = getMetadata(entity.getClass());
        IdType effectiveType = resolveEffectiveIdType(metadata.idType);
        if (metadata.idField == null || !isAutoAssignableIdType(effectiveType)) {
            return;
        }
        ReflectionUtils.makeAccessible(metadata.idField);
        Object current = ReflectionUtils.getField(metadata.idField, entity);
        if (current != null) {
            return;
        }
        Object generatedId = generateIdValue(entity, effectiveType, metadata.idValueType);
        if (generatedId != null) {
            ReflectionUtils.setField(metadata.idField, entity, generatedId);
        }
    }

    /**
     * 获取实体的 {@code @TableId} 主键值（优先走 {@link Identifiable} 接口快速路径）
     *
     * @param entity 实体对象
     * @return 主键值，无主键或未赋值时返回 {@code null}
     */
    public static Comparable<?> getEntityId(Object entity) {
        if (entity == null) {
            return null;
        }
        if (entity instanceof Identifiable<?> identifiable) {
            Object id = identifiable.getId();
            if (id instanceof Comparable<?> comparable) {
                return comparable;
            }
            return id != null ? id.toString() : null;
        }
        ContractMetadata metadata = getMetadata(entity.getClass());
        if (metadata.idField == null) {
            return null;
        }
        ReflectionUtils.makeAccessible(metadata.idField);
        Object value = ReflectionUtils.getField(metadata.idField, entity);
        if (value instanceof Comparable<?> comparable) {
            return comparable;
        }
        return value != null ? value.toString() : null;
    }

    /**
     * 判断实体所属 {@code @TableId} 主键策略（结合全局 {@link IdType} 回退）是否需要框架自动填充
     *
     * @param entityClass 实体类
     * @return 当有效策略为 {@link IdType#ASSIGN_ID} 或 {@link IdType#ASSIGN_UUID} 时返回 {@code true}
     */
    public static boolean shouldAutoAssignId(Class<?> entityClass) {
        if (entityClass == null) {
            return false;
        }
        return isAutoAssignableIdType(resolveEffectiveIdType(getMetadata(entityClass).idType));
    }

    /**
     * 若实现 {@link TenantAware} 的实体尚未显式设置租户标识，且当前未处于忽略租户态，则从 {@link TenantContextHolder} 注入
     *
     * @param tenantAware 实现 {@link TenantAware} 的实体实例
     */
    @SuppressWarnings("unchecked")
    public static void fillTenantIdIfNull(TenantAware<?> tenantAware) {
        if (tenantAware == null || tenantAware.getTenantId() != null || TenantContextHolder.isIgnoreTenant()) {
            return;
        }
        String rawTenantId = TenantContextHolder.getTenantId();
        if (rawTenantId == null || rawTenantId.isBlank()) {
            return;
        }
        ContractMetadata metadata = getMetadata(tenantAware.getClass());
        Serializable converted = convertTenantId(metadata.tenantIdType, rawTenantId);
        if (converted != null) {
            ((TenantAware<Serializable>) tenantAware).setTenantId(converted);
        }
    }

    /**
     * 将字符串租户标识按目标字段类型解析并执行 Fail-Fast 校验
     *
     * @param targetType  目标字段类型（支持 {@code Long}/{@code long}、{@code Integer}/{@code int}、{@code String}、{@link UUID}）
     * @param rawTenantId 原始租户上下文字符串
     * @return 转换后的租户标识，或当上下文为空/类型不支持时返回 {@code null}
     * @throws IllegalArgumentException 当目标为数值或 UUID 类型但上下文格式非法时立即抛出
     */
    public static Serializable convertTenantId(Class<?> targetType, String rawTenantId) {
        if (targetType == null || rawTenantId == null || rawTenantId.isBlank()) {
            return null;
        }
        String trimmed = rawTenantId.trim();
        if (Long.class.equals(targetType) || long.class.equals(targetType)) {
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException(
                        "当前上下文租户标识 [" + rawTenantId + "] 非合法 Long 数字，拒绝静默写入 null", ex);
            }
        }
        if (Integer.class.equals(targetType) || int.class.equals(targetType)) {
            try {
                return Integer.parseInt(trimmed);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException(
                        "当前上下文租户标识 [" + rawTenantId + "] 非合法 Integer 数字，拒绝静默写入 null", ex);
            }
        }
        if (UUID.class.equals(targetType)) {
            try {
                return UUID.fromString(trimmed);
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException(
                        "当前上下文租户标识 [" + rawTenantId + "] 非合法 UUID 格式，拒绝静默写入 null", ex);
            }
        }
        if (String.class.equals(targetType)) {
            return trimmed;
        }
        return null;
    }

    /**
     * 若实现 {@link LogicDeletable} 的实体逻辑删除字段为 {@code null}，则按泛型类型补齐未删除默认值
     *
     * @param logicDeletable 实现 {@link LogicDeletable} 的实体实例
     */
    @SuppressWarnings("unchecked")
    public static void fillLogicNotDeletedIfNull(LogicDeletable<?> logicDeletable) {
        if (logicDeletable == null || logicDeletable.getDeleted() != null) {
            return;
        }
        Serializable defaultVal = resolveDefaultNotDeletedValue(logicDeletable.getClass());
        if (defaultVal != null) {
            ((LogicDeletable<Serializable>) logicDeletable).setDeleted(defaultVal);
        }
    }

    /**
     * 根据 {@link LogicDeletable} 泛型或字段类型推算未删除占位默认值（{@code 0L} / {@code 0} / {@code "0"} / {@code false}）
     *
     * @param entityClass 实体类
     * @return 默认未删除标记值；无法推断时返回 {@code null}
     */
    public static Serializable resolveDefaultNotDeletedValue(Class<?> entityClass) {
        if (entityClass == null) {
            return null;
        }
        Class<?> deletedType = getMetadata(entityClass).deletedType;
        if (Long.class.equals(deletedType) || long.class.equals(deletedType)) {
            return 0L;
        }
        if (Integer.class.equals(deletedType) || int.class.equals(deletedType)) {
            return 0;
        }
        if (String.class.equals(deletedType)) {
            return "0";
        }
        if (Boolean.class.equals(deletedType) || boolean.class.equals(deletedType)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static IdType resolveEffectiveIdType(IdType declaredType) {
        return (declaredType == null || declaredType == IdType.NONE) ? globalIdType : declaredType;
    }

    private static boolean isAutoAssignableIdType(IdType effectiveType) {
        return effectiveType != IdType.AUTO && effectiveType != IdType.INPUT && effectiveType != IdType.NONE;
    }

    private static Serializable generateIdValue(Object entity, IdType idType, Class<?> idValueType) {
        if (idValueType == null) {
            return null;
        }
        IdentifierGenerator generator = identifierGenerator;
        if (idType == IdType.ASSIGN_UUID) {
            if (String.class.equals(idValueType)) {
                return generator != null ? generator.nextUUID(entity) : IdUtil.fastSimpleUUID();
            }
            return null;
        }
        if (Long.class.equals(idValueType) || long.class.equals(idValueType)) {
            if (generator != null) {
                Number nextId = generator.nextId(entity);
                if (nextId != null) {
                    return nextId.longValue();
                }
            }
            return IdUtil.getSnowflakeNextId();
        }
        if (String.class.equals(idValueType)) {
            if (generator != null) {
                Number nextId = generator.nextId(entity);
                if (nextId != null) {
                    return String.valueOf(nextId);
                }
            }
            return IdUtil.getSnowflakeNextIdStr();
        }
        return null;
    }

    private static ContractMetadata getMetadata(Class<?> clazz) {
        return METADATA_CACHE.get(clazz);
    }

    private static ContractMetadata resolveMetadata(Class<?> clazz) {
        Field idField = findTableIdField(clazz);
        IdType idType = IdType.NONE;
        if (idField != null) {
            TableId tableId = idField.getAnnotation(TableId.class);
            if (tableId != null) {
                idType = tableId.type();
            }
        }
        Class<?> idValueType = idField != null ? idField.getType() : null;
        if (idValueType == null && Identifiable.class.isAssignableFrom(clazz)) {
            idValueType = GenericTypeResolver.resolveTypeArgument(clazz, Identifiable.class);
        }

        Class<?> tenantIdType = null;
        if (TenantAware.class.isAssignableFrom(clazz)) {
            tenantIdType = GenericTypeResolver.resolveTypeArgument(clazz, TenantAware.class);
            if (tenantIdType == null) {
                Field tenantField = ReflectionUtils.findField(clazz, FIELD_TENANT_ID);
                tenantIdType = tenantField != null ? tenantField.getType() : null;
            }
        }

        Class<?> deletedType = null;
        if (LogicDeletable.class.isAssignableFrom(clazz)) {
            deletedType = GenericTypeResolver.resolveTypeArgument(clazz, LogicDeletable.class);
            if (deletedType == null) {
                Field deletedField = ReflectionUtils.findField(clazz, FIELD_DELETED);
                deletedType = deletedField != null ? deletedField.getType() : null;
            }
        }

        return new ContractMetadata(idField, idType, idValueType, tenantIdType, deletedType);
    }

    private static Field findTableIdField(Class<?> clazz) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (field.isAnnotationPresent(TableId.class)) {
                    return field;
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private record ContractMetadata(
            Field idField,
            IdType idType,
            Class<?> idValueType,
            Class<?> tenantIdType,
            Class<?> deletedType) {
    }
}
