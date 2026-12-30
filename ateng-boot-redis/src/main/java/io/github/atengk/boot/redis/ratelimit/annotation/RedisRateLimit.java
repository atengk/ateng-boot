package io.github.atengk.boot.redis.ratelimit.annotation;

import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 业务级声明式分布式令牌桶限流注解
 * <p>
 * 适用于 Service、定时调度、RPC 回调、MQ 消费等非 Web 或通用业务层并发限流；
 * 底层基于 1-RTT 连续令牌桶 Lua 脚本实现，参数修改即时生效，切面优先级默认位于最外层（{@code HIGHEST_PRECEDENCE + 200}），
 * 在幂等、信号量、分布式锁与事务之前提前拦截洪峰流量。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RedisRateLimit {

    /**
     * 限流业务键或 SpEL 表达式（与 {@link #key()} 等价；留空时采用方法全限定签名兜底）
     */
    @AliasFor("key")
    String value() default "";

    /**
     * 限流业务键或 SpEL 表达式（如 "#tenantId + ':sms'"、"#userId"）
     */
    @AliasFor("value")
    String key() default "";

    /**
     * 窗口期内允许发放的最大令牌速率（必须大于 0）
     */
    long rate();

    /**
     * 限流时间窗口时长表达式（支持 "1s"、"100ms"、"1m"、"1h"，默认 "1s"）
     */
    String interval() default "1s";

    /**
     * 单次调用消耗令牌数量（默认 1，且不能大于 rate）
     */
    long permits() default 1L;

    /**
     * 可选阻塞等待最大超时时长表达式（默认 "0s" 非阻塞快速熔断；设置如 "500ms" 可平滑排队削峰）
     */
    String timeout() default "0s";

    /**
     * 触发限流被拒绝时的错误提示文案
     */
    String message() default "请求过于频繁，请稍后再试";

    /**
     * 触发限流后的同类降级方法名称（留空则直接抛出 429 业务异常）
     */
    String fallbackMethod() default "";

    /**
     * 限流切面生效条件 SpEL 表达式（留空表示始终生效；求值结果为 false 时跳过限流）
     */
    String condition() default "";
}
