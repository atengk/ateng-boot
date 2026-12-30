package io.github.atengk.boot.web.ratelimit.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;

/**
 * 接口限流防刷运行时配置属性
 * 实现 Spring 原生 {@link Validator}，在启动期校验内存容量、清理周期与键前缀合法性
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.web.ratelimit")
public class RateLimiterProperties implements Validator {

    /**
     * 是否启用接口限流防刷切面与存储引擎
     */
    private boolean enabled = true;

    /**
     * 存储全局 Key 前缀（当 @RateLimiter 未显式覆写自定义 prefix 时生效）
     */
    private String keyPrefix = "rate_limit:";

    /**
     * 底层存储（Redis/Redisson）发生网络或驱动故障时是否降级放行（默认 false 阻断请求；true 记录告警并降级至内存存储）
     */
    private boolean failOpen = false;

    /**
     * 是否在 HTTP 响应中注入标准限流配额响应头（X-RateLimit-Limit、X-RateLimit-Remaining，默认 true）
     */
    private boolean includeHeaders = true;

    /**
     * 触发限流拦截时是否返回物理 HTTP 429 Too Many Requests 状态码（默认 false 遵守 ADR-0004 返回 HTTP 200 + Result.fail(429)）
     */
    private boolean useHttpStatus = false;

    /**
     * 分布式限流键显式固定空闲过期时长；
     * 默认 null 表示启用自适应策略 {@code max(window * 2, minIdleTtl)}；
     * 设为 {@code 0s}（{@link Duration#ZERO}）或负值表示关闭自动过期（保持 {@code ttl = -1}）
     */
    private Duration idleTtl;

    /**
     * 自适应空闲过期策略下的最小保底 TTL（默认 60s，防止极短窗口下令牌桶元数据频繁重建抖动；
     * 设为 {@code 0s} 时退化为纯 {@code window * 2}）
     */
    private Duration minIdleTtl = Duration.ofSeconds(60);

    /**
     * 单机内存存储配置
     */
    @NestedConfigurationProperty
    private InMemory inMemory = new InMemory();

    @Override
    public boolean supports(Class<?> clazz) {
        return RateLimiterProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        RateLimiterProperties props = (RateLimiterProperties) target;
        if (props.keyPrefix != null && (props.keyPrefix.indexOf('\r') >= 0 || props.keyPrefix.indexOf('\n') >= 0)) {
            errors.rejectValue("keyPrefix", "invalid.keyPrefix",
                    "ateng.boot.web.ratelimit.key-prefix 不允许包含换行符");
        }
        if (props.inMemory != null) {
            if (props.inMemory.getMaxCapacity() < 1) {
                errors.rejectValue("inMemory.maxCapacity", "invalid.inMemory.maxCapacity",
                        "ateng.boot.web.ratelimit.in-memory.max-capacity 必须 >= 1");
            }
            Duration interval = props.inMemory.getCleanInterval();
            if (interval == null || interval.isZero() || interval.isNegative()) {
                errors.rejectValue("inMemory.cleanInterval", "invalid.inMemory.cleanInterval",
                        "ateng.boot.web.ratelimit.in-memory.clean-interval 必须大于 0");
            }
        }
    }

    /**
     * 单机内存存储配置参数
     */
    @Data
    public static class InMemory {

        /**
         * 内存最大限流令牌桶元素容量软上限（防止海量 IP 导致 OOM，默认 100,000）
         */
        private int maxCapacity = 100_000;

        /**
         * 后台定期过期淘汰扫描周期
         */
        private Duration cleanInterval = Duration.ofSeconds(60);
    }
}
