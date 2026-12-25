package io.github.atengk.boot.mybatisplus.handler;

import com.fasterxml.jackson.core.type.TypeReference;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;
import org.springframework.core.ResolvableType;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 泛型增强型 JSON / JSONB 字段类型转换抽象基类
 * <p>
 * 依托 Spring {@link ResolvableType} 递归物化单层及多层继承链上的复杂嵌套泛型实参
 * （如 {@code BaseListHandler<E> extends GenericJsonTypeHandler<List<E>>} 的具体子类），
 * 亦支持传入 {@link TypeReference} 构造，内置持久层明文 ObjectMapper 与可写空容器保底。
 * </p>
 *
 * @param <T> 实体属性目标泛型类型
 * @author Ateng
 * @since 2026-10-27
 */
@MappedJdbcTypes(value = {JdbcType.VARCHAR, JdbcType.OTHER, JdbcType.CLOB, JdbcType.LONGVARCHAR}, includeNullJdbcType = true)
@MappedTypes({Object.class})
public abstract class GenericJsonTypeHandler<T> extends AtengJacksonTypeHandler<T> {

    /**
     * 标记是否通过 TypeReference 或带泛型参数的 Field 显式锁定目标类型
     */
    private final boolean explicitGenericProvided;

    /**
     * 惰性缓存当前子类经 ResolvableType 递归物化后的泛型实参
     */
    private volatile Type resolvedSubclassType;

    public GenericJsonTypeHandler() {
        super(Object.class, Object.class);
        this.explicitGenericProvided = false;
    }

    public GenericJsonTypeHandler(Class<?> type) {
        super(type, type);
        this.explicitGenericProvided = false;
    }

    public GenericJsonTypeHandler(Class<?> type, Field field) {
        super(type, field);
        this.explicitGenericProvided = field != null && field.getGenericType() instanceof ParameterizedType;
    }

    public GenericJsonTypeHandler(TypeReference<T> typeReference) {
        super(Object.class, (typeReference != null) ? typeReference.getType() : Object.class);
        this.explicitGenericProvided = (typeReference != null);
    }

    @Override
    public Type getFieldType() {
        if (explicitGenericProvided) {
            return super.getFieldType();
        }
        Type cached = this.resolvedSubclassType;
        if (cached == null) {
            Type resolved = findGenericType(getClass());
            cached = (resolved != null && resolved != Object.class) ? resolved : super.getFieldType();
            this.resolvedSubclassType = cached;
        }
        return cached;
    }

    /**
     * 基于 Spring {@link ResolvableType} 递归物化当前类继承层次中的泛型实参，消除多层继承导致的 {@code TypeVariable} 擦除问题
     *
     * @param clazz 待解析的具体子类 Class
     * @return 物化后的 Type，未解析出具体类型时返回 {@code Object.class}
     */
    private static Type findGenericType(Class<?> clazz) {
        if (clazz == null || clazz == GenericJsonTypeHandler.class) {
            return Object.class;
        }
        ResolvableType resolved = ResolvableType.forClass(clazz).as(GenericJsonTypeHandler.class).getGeneric(0);
        return toResolvedType(resolved);
    }

    private static Type toResolvedType(ResolvableType resolvableType) {
        if (resolvableType == null || resolvableType == ResolvableType.NONE) {
            return Object.class;
        }
        Class<?> rawClass = resolvableType.resolve();
        if (rawClass == null) {
            return Object.class;
        }
        if (resolvableType.isArray() || !resolvableType.hasGenerics()) {
            return rawClass;
        }
        ResolvableType[] generics = resolvableType.getGenerics();
        Type[] resolvedArgs = new Type[generics.length];
        for (int i = 0; i < generics.length; i++) {
            resolvedArgs[i] = toResolvedType(generics[i]);
        }
        return new ResolvedParameterizedType(rawClass, resolvedArgs);
    }

    private static final class ResolvedParameterizedType implements ParameterizedType {

        private final Class<?> rawType;
        private final Type[] actualTypeArguments;

        private ResolvedParameterizedType(Class<?> rawType, Type[] actualTypeArguments) {
            this.rawType = rawType;
            this.actualTypeArguments = actualTypeArguments;
        }

        @Override
        public Type[] getActualTypeArguments() {
            return actualTypeArguments.clone();
        }

        @Override
        public Type getRawType() {
            return rawType;
        }

        @Override
        public Type getOwnerType() {
            return rawType.getEnclosingClass();
        }

        @Override
        public String getTypeName() {
            String args = Arrays.stream(actualTypeArguments)
                    .map(Type::getTypeName)
                    .collect(Collectors.joining(", "));
            return rawType.getTypeName() + "<" + args + ">";
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ParameterizedType that)) {
                return false;
            }
            return Objects.equals(rawType, that.getRawType())
                    && Objects.equals(getOwnerType(), that.getOwnerType())
                    && Arrays.equals(actualTypeArguments, that.getActualTypeArguments());
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(actualTypeArguments) ^ Objects.hashCode(getOwnerType()) ^ Objects.hashCode(rawType);
        }

        @Override
        public String toString() {
            return getTypeName();
        }
    }
}
