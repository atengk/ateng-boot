package io.github.atengk.boot.web.ratelimit.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;

/**
 * 接口限流防刷运行时配置属性
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.web.ratelimit")
public class RateLimiterProperties {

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
     * 分布式限流键（Redisson）显式固定空闲过期时长；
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
