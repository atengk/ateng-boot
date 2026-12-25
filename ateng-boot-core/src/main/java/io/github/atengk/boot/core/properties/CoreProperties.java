package io.github.atengk.boot.core.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

/**
 * ateng-boot-core 核心通用底座配置属性
 * <p>
 * 实现 Spring 原生 {@link Validator} 契约以在属性绑定阶段直接执行启动期 Fail-Fast 校验，
 * 不依赖 {@code hibernate-validator} 等第三方 JSR-303 实现，确保轻量化无 Web/无校验器应用平滑启动。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ateng.boot.core")
public class CoreProperties implements Validator {

    /**
     * Snowflake 雪花发号器专属配置
     */
    @NestedConfigurationProperty
    private SnowflakeProperties snowflake = new SnowflakeProperties();

    /**
     * 进程内内存缓存配置
     */
    @NestedConfigurationProperty
    private CacheProperties cache = new CacheProperties();

    /**
     * 系统基线与环境防卫配置
     */
    @NestedConfigurationProperty
    private SystemProperties system = new SystemProperties();

    /**
     * 日志引擎与文件持久化配置
     */
    @NestedConfigurationProperty
    private LoggingProperties logging = new LoggingProperties();

    /**
     * 方法级慢调用告警配置
     */
    @NestedConfigurationProperty
    private SlowAlertProperties slowAlert = new SlowAlertProperties();

    /**
     * 网络通信与网卡探测配置
     */
    @NestedConfigurationProperty
    private NetProperties net = new NetProperties();

    /**
     * 跨线程与跨消息通道上下文安全治理配置
     */
    @NestedConfigurationProperty
    private ContextProperties context = new ContextProperties();

    @Override
    public boolean supports(Class<?> clazz) {
        return CoreProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        CoreProperties props = (CoreProperties) target;
        if (props.snowflake != null) {
            Long workerId = props.snowflake.getWorkerId();
            if (workerId != null && (workerId < 0L || workerId > 31L)) {
                errors.rejectValue("snowflake.workerId", "range.invalid",
                        "Snowflake workerId 必须在 [0, 31] 范围内，当前值: " + workerId);
            }
            Long datacenterId = props.snowflake.getDatacenterId();
            if (datacenterId != null && (datacenterId < 0L || datacenterId > 31L)) {
                errors.rejectValue("snowflake.datacenterId", "range.invalid",
                        "Snowflake datacenterId 必须在 [0, 31] 范围内，当前值: " + datacenterId);
            }
            if (props.snowflake.getClockBackoffTolerance() != null
                    && props.snowflake.getClockBackoffTolerance().isNegative()) {
                errors.rejectValue("snowflake.clockBackoffTolerance", "negative.invalid",
                        "Snowflake clockBackoffTolerance 不能为负数");
            }
        }
        if (props.cache != null) {
            if (props.cache.getDefaultMaxCapacity() < 1) {
                errors.rejectValue("cache.defaultMaxCapacity", "min.invalid",
                        "缓存默认最大容量 defaultMaxCapacity 必须大于等于 1");
            }
            if (props.cache.getDefaultTtl() != null && props.cache.getDefaultTtl().isNegative()) {
                errors.rejectValue("cache.defaultTtl", "negative.invalid",
                        "缓存默认存活时间 defaultTtl 不能为负数");
            }
        }
        if (props.slowAlert != null) {
            if (props.slowAlert.getMaxArgsLength() < 1) {
                errors.rejectValue("slowAlert.maxArgsLength", "min.invalid",
                        "慢调用告警入参最大截断长度 maxArgsLength 必须大于等于 1");
            }
            if (props.slowAlert.getDefaultThreshold() != null && props.slowAlert.getDefaultThreshold().isNegative()) {
                errors.rejectValue("slowAlert.defaultThreshold", "negative.invalid",
                        "慢调用告警默认阈值 defaultThreshold 不能为负数");
            }
        }
        if (props.logging != null && props.logging.getFile() != null) {
            if (props.logging.getFile().getMaxHistory() < 0) {
                errors.rejectValue("logging.file.maxHistory", "min.invalid",
                        "日志归档保留天数 maxHistory 不能为负数");
            }
        }
    }
}
