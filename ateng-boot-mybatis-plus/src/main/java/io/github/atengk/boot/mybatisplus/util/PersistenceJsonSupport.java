package io.github.atengk.boot.mybatisplus.util;

import com.fasterxml.jackson.databind.AnnotationIntrospector;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.Annotated;
import com.fasterxml.jackson.databind.introspect.AnnotationIntrospectorPair;
import com.fasterxml.jackson.databind.introspect.JacksonAnnotationIntrospector;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.NumberSerializers;
import com.fasterxml.jackson.databind.ser.std.StringSerializer;
import io.github.atengk.boot.core.jackson.SensitiveJsonSerializer;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.mybatisplus.entity.LogicDeletable;
import org.springframework.beans.BeanUtils;

import java.beans.PropertyDescriptor;
import java.lang.reflect.Method;
import java.util.Objects;

/**
 * 持久层纯净明文 JSON 与 VO 投影支撑工具
 * <p>
 * 恪守 ADR-0012“内存真明文”不变量，基于基础 {@link ObjectMapper} 派生独立的持久层明文副本，
 * 彻底剥离 {@link SensitiveJsonSerializer}（{@code @FieldSensitive} 视图脱敏）与 Web 视图长整型转字符串定制，
 * 避免 JSON 字段落库被永久覆写为星号以及 {@code AtengBaseService} VO 投影在内存层提前脱敏或二次脱敏；
 * 同步支持回收站穿透投影（{@code *WithDeleted}）向显式声明 {@code deleted} 属性的目标 VO 回填逻辑删除标记。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
public final class PersistenceJsonSupport {

    private static final StringSerializer PLAINTEXT_STRING_SERIALIZER = new StringSerializer();

    private static volatile ObjectMapper persistenceObjectMapper = createPlaintextMapper(null);

    private PersistenceJsonSupport() {
    }

    /**
     * 获取当前生效的持久层纯净明文 {@link ObjectMapper}
     *
     * @return 不含视图脱敏序列化器的持久层 ObjectMapper
     */
    public static ObjectMapper getObjectMapper() {
        return persistenceObjectMapper;
    }

    /**
     * 基于 Spring 容器受管 {@link ObjectMapper} 派生并刷新持久层纯净明文实例
     * 保留 {@code JavaTimeModule} 与日期/时区配置，剥离 {@link SensitiveJsonSerializer}，防止脱敏星号落盘或污染内存 VO。
     *
     * @param source Spring 容器中的 ObjectMapper（为 null 时回退至 {@link JsonUtil#createDefaultObjectMapper()}）
     * @return 刷新后的持久层纯净明文 ObjectMapper
     */
    public static ObjectMapper init(ObjectMapper source) {
        ObjectMapper derived = createPlaintextMapper(source);
        persistenceObjectMapper = derived;
        return derived;
    }

    /**
     * 对称重置为出厂默认纯净明文 {@link ObjectMapper}（容器销毁或单测 {@code @AfterEach} 复位用）
     */
    public static void reset() {
        persistenceObjectMapper = createPlaintextMapper(null);
    }

    /**
     * 将持久层实体以“内存真明文”语义投影转换为目标强类型 VO
     * 严防实体上的 {@code @FieldSensitive} 在服务层内存投影阶段提前打码，保证脱敏唯一收敛于 Web HTTP 输出边界。
     *
     * @param entity  源实体对象（可为 null）
     * @param voClass 目标 VO 类型
     * @param <V>     目标 VO 泛型
     * @return 目标 VO 实例，源对象为 null 时返回 null
     */
    public static <V> V convertEntityToVo(Object entity, Class<V> voClass) {
        Objects.requireNonNull(voClass, "voClass 不能为空");
        if (entity == null) {
            return null;
        }
        return persistenceObjectMapper.convertValue(entity, voClass);
    }

    /**
     * 回收站穿透场景专用的实体至 VO 明文投影转换
     * 在执行标准明文转换基础上，若源实体实现 {@link LogicDeletable} 且目标 VO 显式声明了可写的 {@code deleted} 属性，
     * 则自动补填逻辑删除标记（突破实体 {@code deleted} 字段上的 {@code @JsonIgnore} 隐藏限制，兼顾回收站展示与常规接口隐身）。
     *
     * @param entity  源实体对象（可为 null）
     * @param voClass 目标 VO 类型
     * @param <V>     目标 VO 泛型
     * @return 目标 VO 实例，源对象为 null 时返回 null
     */
    public static <V> V convertEntityToVoWithDeleted(Object entity, Class<V> voClass) {
        V vo = convertEntityToVo(entity, voClass);
        if (vo == null || !(entity instanceof LogicDeletable<?> logicDeletable)) {
            return vo;
        }
        Object deletedVal = logicDeletable.getDeleted();
        if (deletedVal == null) {
            return vo;
        }
        try {
            PropertyDescriptor pd = BeanUtils.getPropertyDescriptor(voClass, "deleted");
            if (pd != null && pd.getWriteMethod() != null) {
                Method writeMethod = pd.getWriteMethod();
                Class<?> paramType = writeMethod.getParameterTypes()[0];
                Object converted = paramType.isInstance(deletedVal)
                        ? deletedVal
                        : persistenceObjectMapper.convertValue(deletedVal, paramType);
                writeMethod.invoke(vo, converted);
            }
        } catch (Exception ignored) {
            // 目标 VO 未声明兼容类型的 deleted 属性时平滑跳过
        }
        return vo;
    }

    /**
     * 构建剥离 {@link SensitiveJsonSerializer} 的纯净明文 {@link ObjectMapper}
     * 显式以 {@link StringSerializer} 覆盖被 {@code @FieldSensitive} 标记的字段，阻断 {@link AnnotationIntrospectorPair} 回退至次级内省器。
     */
    public static ObjectMapper createPlaintextMapper(ObjectMapper source) {
        ObjectMapper base = (source != null) ? source.copy() : JsonUtil.createDefaultObjectMapper();
        AnnotationIntrospector existing = base.getSerializationConfig().getAnnotationIntrospector();
        AnnotationIntrospector antiSensitive = new JacksonAnnotationIntrospector() {
            @Override
            public Object findSerializer(Annotated a) {
                Object serializer = super.findSerializer(a);
                if (SensitiveJsonSerializer.class.equals(serializer)) {
                    return PLAINTEXT_STRING_SERIALIZER;
                }
                return serializer;
            }
        };
        if (existing != null) {
            AnnotationIntrospector filtered = new AnnotationIntrospectorPair(antiSensitive, existing) {
                @Override
                public Object findSerializer(Annotated a) {
                    Object primary = _primary.findSerializer(a);
                    if (primary != null) {
                        return SensitiveJsonSerializer.class.equals(primary) ? PLAINTEXT_STRING_SERIALIZER : primary;
                    }
                    Object secondary = _secondary.findSerializer(a);
                    return SensitiveJsonSerializer.class.equals(secondary) ? PLAINTEXT_STRING_SERIALIZER : secondary;
                }
            };
            base.setAnnotationIntrospector(filtered);
        } else {
            base.setAnnotationIntrospector(antiSensitive);
        }
        // 注册高优先级原生数值 Long 序列化器，剥离 Web 视图层注入的 Long->String 定制器，确保数据库 JSON 列保持原始数字类型
        SimpleModule numericLongModule = new SimpleModule("ateng-persistence-plaintext-numeric-long");
        numericLongModule.addSerializer(Long.class, new NumberSerializers.LongSerializer(Long.class));
        numericLongModule.addSerializer(Long.TYPE, new NumberSerializers.LongSerializer(Long.TYPE));
        base.registerModule(numericLongModule);
        return base;
    }
}
