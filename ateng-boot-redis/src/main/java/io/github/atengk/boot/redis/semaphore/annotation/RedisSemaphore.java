package io.github.atengk.boot.redis.semaphore.annotation;

import io.github.atengk.boot.redis.semaphore.enums.SemaphoreMode;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式分布式信号量并发度治理注解
 * <p>
 * 标注于方法上，用于限制全集群同时执行重型任务（批量导出、模型推理、外部慢接口调用）的并发数；
 * 默认采用租约型信号量（{@link SemaphoreMode#EXPIRABLE}），宕机超期后许可证自动回收归还，彻底防永久死锁。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RedisSemaphore {

    /**
     * 信号量业务名称或 SpEL 表达式（与 {@link #name()} 等价；留空时采用方法全限定签名兜底）
     */
    @AliasFor("name")
    String value() default "";

    /**
     * 信号量业务名称或 SpEL 表达式（支持 #param、#p0、#tenantId、#userId）
     */
    @AliasFor("value")
    String name() default "";

    /**
     * 总许可证并发配额（必须大于 0）
     */
    int totalPermits();

    /**
     * 单次调用申请的许可证数量（默认 1，且不能超过 totalPermits）
     */
    int acquirePermits() default 1;

    /**
     * 获取许可证最大等待时长表达式（如 "0s" 非阻塞、"2s"、"500ms"，默认 "0s" 快速失败）
     */
    String waitTimeout() default "0s";

    /**
     * 租约模式下单次许可存活时长表达式（如 "30s"、"2m"；留空继承全局 ateng.boot.redis.semaphore.default-lease-time）
     */
    String leaseTime() default "";

    /**
     * 底层信号量模式（留空数组表示继承全局 ateng.boot.redis.semaphore.mode；单值如 mode = SemaphoreMode.CLASSIC）
     */
    SemaphoreMode[] mode() default {};

    /**
     * 获取许可证超时时的提示文案（留空使用默认 429 提示）
     */
    String message() default "";

    /**
     * 并发超限时的同类降级方法名称（留空则直接抛出 429 业务异常）
     */
    String fallbackMethod() default "";

    /**
     * 信号量切面生效条件 SpEL 表达式（留空表示始终生效；为 false 时跳过并发度控制）
     */
    String condition() default "";
}
