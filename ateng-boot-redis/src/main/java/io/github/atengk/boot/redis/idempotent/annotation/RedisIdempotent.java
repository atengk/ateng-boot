package io.github.atengk.boot.redis.idempotent.annotation;

import io.github.atengk.boot.redis.idempotent.enums.DuplicateStrategy;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 业务级声明式分布式防重幂等注解
 * <p>
 * 声明于业务方法上，依托 Redis/Redisson Lua CAS 持有者令牌与三态状态机实施防重保护；
 * 未显式指定的时长与策略默认自动继承 {@code ateng.boot.redis.idempotent.*} 全局配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RedisIdempotent {

    /**
     * 业务唯一幂等键或 SpEL 表达式（如 "#orderId"、"#dto.bizNo"、"#tenantId + ':' + #req.id"）
     * 留空时默认降级采用方法全限定签名（含参数类型）作为兜底键
     */
    String key() default "";

    /**
     * 幂等键业务前缀（留空时继承全局配置 ateng.boot.redis.idempotent.prefix）
     */
    String prefix() default "";

    /**
     * 终态幂等凭证保留时长表达式（支持 "10m"、"30s"、"1h" 等标准时长；留空继承全局 default-expire 配置）
     */
    String expire() default "";

    /**
     * 执行中占位锁独立超时时长表达式（支持 "30s"、"1m" 等；留空继承全局 lock-expire，全局亦为空时对齐 expire）
     */
    String lockExpire() default "";

    /**
     * 业务执行抛出异常时是否主动删除防重 Key 以允许上游立即重试
     * （显式设为 false 时强制保留 FAILED 终态；保持默认 true 时结合全局配置与 {@link #onFailure()} 判定）
     */
    boolean deleteOnFailure() default true;

    /**
     * 失败处理策略显式覆写（支持 "DELETE" / "KEEP_FAILED"；留空时若 deleteOnFailure=false 则保留 FAILED，否则继承全局 delete-on-failure）
     */
    String onFailure() default "";

    /**
     * 重复请求命中时的处理策略（留空数组表示继承全局 ateng.boot.redis.idempotent.duplicate-strategy；单值写法如 strategy = DuplicateStrategy.REPLAY_RESULT）
     */
    DuplicateStrategy[] strategy() default {};

    /**
     * 是否自动在业务幂等键前叠加当前线程租户 ID（{@code TenantContextHolder.getTenantId()}）实现多租户逻辑隔离（默认 false）
     */
    boolean tenantIsolated() default false;

    /**
     * 重复提交或并发重入被拦截时的提示消息（留空则自动区分处理中/已完成文案）
     */
    String message() default "";

    /**
     * 幂等拦截后的同类降级方法名称（留空则按 strategy 抛出 IdempotentException 或返回重放值）
     */
    String fallbackMethod() default "";

    /**
     * 幂等切面生效条件 SpEL 表达式（留空表示始终生效；求值结果为 false 时跳过幂等校验直接放行）
     */
    String condition() default "";
}
