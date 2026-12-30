package io.github.atengk.boot.core.properties;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 异步线程池运行时增强配置属性
 * 继承自 {@link AsyncPoolProperties} 作为默认主线程池参数，同时聚合下游多业务独立线程池配置
 * <p>
 * 实现 Spring 原生 {@link Validator} 契约执行启动期参数校验，不依赖第三方 JSR-303 实现。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ateng.boot.async")
public class AsyncProperties extends AsyncPoolProperties implements Validator {

    /**
     * 命名多业务受管线程池配置字典
     */
    private Map<String, AsyncPoolProperties> pools = new LinkedHashMap<>();

    public AsyncProperties() {
        // 主线程池显式初始化专属默认前缀
        setThreadNamePrefix("ateng-async-");
        setVirtualThreadNamePrefix("ateng-vt-async-");
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return AsyncProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        AsyncProperties props = (AsyncProperties) target;
        validatePool("", props, errors);
        if (props.pools != null) {
            for (Map.Entry<String, AsyncPoolProperties> entry : props.pools.entrySet()) {
                if (entry.getValue() != null) {
                    validatePool("pools[" + entry.getKey() + "].", entry.getValue(), errors);
                }
            }
        }
    }

    private void validatePool(String prefix, AsyncPoolProperties pool, Errors errors) {
        if (pool.getCorePoolSize() < 1) {
            errors.rejectValue(prefix + "corePoolSize", "min.invalid",
                    "核心线程数 corePoolSize 必须大于等于 1");
        }
        if (pool.getMaxPoolSize() < 1) {
            errors.rejectValue(prefix + "maxPoolSize", "min.invalid",
                    "最大线程数 maxPoolSize 必须大于等于 1");
        } else if (pool.getCorePoolSize() >= 1 && pool.getMaxPoolSize() < pool.getCorePoolSize()) {
            errors.rejectValue(prefix + "maxPoolSize", "range.invalid",
                    "最大线程数 maxPoolSize (" + pool.getMaxPoolSize() + ") 不能小于核心线程数 corePoolSize (" + pool.getCorePoolSize() + ")");
        }
        if (pool.getQueueCapacity() < 0) {
            errors.rejectValue(prefix + "queueCapacity", "min.invalid",
                    "阻塞队列容量 queueCapacity 不能为负数");
        }
        if (pool.getKeepAlive() == null || pool.getKeepAlive().isNegative()) {
            errors.rejectValue(prefix + "keepAlive", "invalid",
                    "空闲线程存活时间 keepAlive 不能为空或负数");
        }
        if (pool.getAwaitTermination() == null || pool.getAwaitTermination().isNegative()) {
            errors.rejectValue(prefix + "awaitTermination", "invalid",
                    "优雅停机等待时间 awaitTermination 不能为空或负数");
        }
        if (pool.getConcurrencyLimit() < -1 || pool.getConcurrencyLimit() == 0) {
            errors.rejectValue(prefix + "concurrencyLimit", "range.invalid",
                    "虚拟线程并发上限 concurrencyLimit 必须为 -1（无界）或正整数");
        }
        if (pool.getMode() == null) {
            errors.rejectValue(prefix + "mode", "notnull.invalid",
                    "线程运行模式 mode 不能为空");
        }
        if (pool.getRejectedPolicy() == null) {
            errors.rejectValue(prefix + "rejectedPolicy", "notnull.invalid",
                    "任务拒绝策略 rejectedPolicy 不能为空");
        }
    }
}
