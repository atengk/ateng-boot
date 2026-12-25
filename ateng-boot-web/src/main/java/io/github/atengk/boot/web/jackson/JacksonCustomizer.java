package io.github.atengk.boot.web.jackson;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.DeserializationConfig;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.KeyDeserializer;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.introspect.AnnotatedMethod;
import com.fasterxml.jackson.databind.module.SimpleDeserializers;
import com.fasterxml.jackson.databind.module.SimpleKeyDeserializers;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.deser.LocalTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalTimeSerializer;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.constant.DatePattern;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.jackson.ContextualLongToStringSerializer;
import io.github.atengk.boot.web.properties.WebProperties;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.core.Ordered;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.io.IOException;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;
import java.util.List;
import java.util.TimeZone;

/**
 * Jackson 序列化与反序列化增强定制器
 * <p>
 * 核心增强：
 * 1. 实现 {@link Ordered}（顺序 {@value #ORDER}，早于 Spring Boot 默认 Order 0 的 {@code StandardJackson2ObjectMapperBuilderCustomizer}），
 *    在提供东八区默认时区的同时尊重用户显式配置的 {@code spring.jackson.time-zone}；
 * 2. 长整型与 {@link BigInteger} 防前端精度丢失转字符串（支持 {@code @JsonFormat(shape = NUMBER)} 与 {@code @NumericLong} 豁免）；
 * 3. {@link LocalDateTime} 宽容反序列化（同时兼容 {@code yyyy-MM-dd HH:mm:ss}、毫秒小数与 ISO-8601 {@code T} 分隔格式）；
 * 4. 强类型通用枚举 {@link BaseEnumDeserializer} 及 {@code Map<IBaseEnum, V>} {@link KeyDeserializer} 自动注册，并自动让位给显式 {@code @JsonCreator}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-15
 */
public class JacksonCustomizer implements Jackson2ObjectMapperBuilderCustomizer, Ordered {

    /**
     * 定制器优先级：置于 Spring Boot 标准 JacksonProperties 定制器（Order = 0）之前，
     * 使框架仅作为缺省基线生效，用户显式配置的 {@code spring.jackson.*} 始终可覆盖
     */
    public static final int ORDER = -100;

    public static final String DEFAULT_DATE_TIME_FORMAT = DatePattern.NORM_DATETIME_PATTERN;
    public static final String DEFAULT_DATE_FORMAT = DatePattern.NORM_DATE_PATTERN;
    public static final String DEFAULT_TIME_FORMAT = DatePattern.NORM_TIME_PATTERN;
    public static final String DEFAULT_TIME_ZONE = DatePattern.DEFAULT_TIME_ZONE;

    private static final DateTimeFormatter STANDARD_FLEXIBLE_DATE_TIME_FORMATTER = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .toFormatter();

    private static final DateTimeFormatter ISO_FLEXIBLE_DATE_TIME_FORMATTER = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .toFormatter();

    private final WebProperties webProperties;

    public JacksonCustomizer(WebProperties webProperties) {
        this.webProperties = webProperties != null ? webProperties : new WebProperties();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void customize(Jackson2ObjectMapperBuilder builder) {
        // 1. 统一全局默认时区为东八区（若用户配置了 spring.jackson.time-zone，将由 Order=0 的标准定制器覆盖）
        builder.timeZone(TimeZone.getTimeZone(DEFAULT_TIME_ZONE));
        builder.featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        // 2. 长整型防精度丢失定制（默认启用，支持 @JsonFormat(shape = NUMBER) 数值覆写）
        if (webProperties.isLongToString()) {
            builder.serializerByType(Long.class, ContextualLongToStringSerializer.INSTANCE);
            builder.serializerByType(Long.TYPE, ContextualLongToStringSerializer.INSTANCE);
            builder.serializerByType(BigInteger.class, ContextualLongToStringSerializer.INSTANCE);
        }

        // 3. BigDecimal 防科学计数法平铺输出（默认启用）
        if (webProperties.getJackson().isWriteBigDecimalAsPlain()) {
            builder.featuresToEnable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN);
        } else {
            builder.featuresToDisable(JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN);
        }

        // 4. Java 8 核心时间类型标准化格式化与宽容解析
        DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern(DEFAULT_DATE_TIME_FORMAT);
        DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern(DEFAULT_DATE_FORMAT);
        DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern(DEFAULT_TIME_FORMAT);

        builder.serializerByType(LocalDateTime.class, new LocalDateTimeSerializer(dateTimeFormatter));
        builder.deserializerByType(LocalDateTime.class, new FlexibleLocalDateTimeDeserializer(dateTimeFormatter));

        builder.serializerByType(LocalDate.class, new LocalDateSerializer(dateFormatter));
        builder.deserializerByType(LocalDate.class, new LocalDateDeserializer(dateFormatter));

        builder.serializerByType(LocalTime.class, new LocalTimeSerializer(timeFormatter));
        builder.deserializerByType(LocalTime.class, new LocalTimeDeserializer(timeFormatter));

        // 5. 强类型通用枚举 BaseEnumDeserializer 与 Map<IBaseEnum, V> KeyDeserializer 自动发现与注册
        SimpleModule baseEnumModule = new SimpleModule("AtengBaseEnumModule");
        baseEnumModule.setDeserializers(new SimpleDeserializers() {
            @Override
            public JsonDeserializer<?> findEnumDeserializer(Class<?> type,
                                                          DeserializationConfig config,
                                                          BeanDescription beanDesc) throws JsonMappingException {
                Class<?> targetClass = BaseEnumDeserializer.resolveTargetEnumClass(type);
                if (targetClass != null && IBaseEnum.class.isAssignableFrom(targetClass)
                        && (targetClass == OperateTypeEnum.class || !hasExplicitJsonCreator(beanDesc))) {
                    return new BaseEnumDeserializer<>(targetClass);
                }
                return super.findEnumDeserializer(type, config, beanDesc);
            }

            @Override
            public JsonDeserializer<?> findBeanDeserializer(JavaType type,
                                                          DeserializationConfig config,
                                                          BeanDescription beanDesc) throws JsonMappingException {
                Class<?> targetClass = BaseEnumDeserializer.resolveTargetEnumClass(type.getRawClass());
                if (targetClass != null && IBaseEnum.class.isAssignableFrom(targetClass)
                        && targetClass.isEnum()
                        && (targetClass == OperateTypeEnum.class || !hasExplicitJsonCreator(beanDesc))) {
                    return new BaseEnumDeserializer<>(targetClass);
                }
                return super.findBeanDeserializer(type, config, beanDesc);
            }
        });
        baseEnumModule.setKeyDeserializers(new SimpleKeyDeserializers() {
            @Override
            public KeyDeserializer findKeyDeserializer(JavaType type,
                                                       DeserializationConfig config,
                                                       BeanDescription beanDesc) {
                if (type == null) {
                    return null;
                }
                Class<?> targetClass = BaseEnumDeserializer.resolveTargetEnumClass(type.getRawClass());
                if (targetClass != null && targetClass.isEnum() && IBaseEnum.class.isAssignableFrom(targetClass)) {
                    return BaseEnumDeserializer.createKeyDeserializer(targetClass);
                }
                return super.findKeyDeserializer(type, config, beanDesc);
            }
        });
        // 通过 postConfigurer 追加注册模块，避免在 ORDER = -100 时被 Spring Boot 默认 StandardJackson2ObjectMapperBuilderCustomizer (ORDER = 0) 的 modulesToInstall 覆盖
        builder.postConfigurer(objectMapper -> objectMapper.registerModule(baseEnumModule));
    }

    /**
     * 探测目标枚举是否显式声明了启用状态的 {@link JsonCreator} 工厂方法；若存在则让位给用户自定义反序列化契约
     */
    private static boolean hasExplicitJsonCreator(BeanDescription beanDesc) {
        if (beanDesc == null) {
            return false;
        }
        List<AnnotatedMethod> factoryMethods = beanDesc.getFactoryMethods();
        if (factoryMethods == null || factoryMethods.isEmpty()) {
            return false;
        }
        for (AnnotatedMethod method : factoryMethods) {
            JsonCreator creator = method.getAnnotation(JsonCreator.class);
            if (creator != null && creator.mode() != JsonCreator.Mode.DISABLED) {
                return true;
            }
        }
        return false;
    }

    /**
     * 宽容型 {@link LocalDateTime} 反序列化器：默认接受 {@code yyyy-MM-dd HH:mm:ss}、带毫秒小数与 ISO-8601 {@code T} 格式，
     * 并在字段声明 {@link JsonFormat} 时自动退化为精确格式解析
     */
    static final class FlexibleLocalDateTimeDeserializer extends LocalDateTimeDeserializer {

        FlexibleLocalDateTimeDeserializer(DateTimeFormatter formatter) {
            super(formatter);
        }

        @Override
        protected LocalDateTimeDeserializer withDateFormat(DateTimeFormatter dtf) {
            // 字段显式通过 @JsonFormat 指定格式时，遵循精确格式解析
            return new LocalDateTimeDeserializer(dtf);
        }

        @Override
        public LocalDateTime deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.hasToken(JsonToken.VALUE_STRING)) {
                String text = parser.getText();
                if (text != null) {
                    String trimmed = text.trim();
                    if (trimmed.isEmpty()) {
                        return null;
                    }
                    try {
                        DateTimeFormatter formatter = trimmed.indexOf('T') >= 0
                                ? ISO_FLEXIBLE_DATE_TIME_FORMATTER
                                : STANDARD_FLEXIBLE_DATE_TIME_FORMATTER;
                        return LocalDateTime.parse(trimmed, formatter);
                    } catch (DateTimeParseException ignored) {
                        // 回退给父类处理并按 Jackson 规范抛出标准 InvalidFormatException
                    }
                }
            }
            return super.deserialize(parser, context);
        }
    }
}
