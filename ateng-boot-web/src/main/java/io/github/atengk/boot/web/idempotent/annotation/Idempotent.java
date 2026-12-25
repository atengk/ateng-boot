package io.github.atengk.boot.web.idempotent.annotation;

import java.lang.annotation.*;
import java.util.concurrent.TimeUnit;

/**
 * Web 接口防重幂等注解
 * 支持标注于 Controller 方法或类上，提供标准请求头幂等键（如 {@code Idempotency-Key}）、安全 SpEL 业务键绑定
 * 与通用请求特征指纹哈希防抖三种模式
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface Idempotent {

    /**
     * 幂等业务键 SpEL 表达式（如 "#dto.orderNo" 或 "#userId + '_' + #orderNo"）
     * 当 {@link #header()} 与本属性均为空时，自动提取当前请求特征（租户 + 路由 + 方法 + 用户/匿名IP + 明文入参 SHA-256）作为防重指纹
     *
     * @return SpEL 表达式
     */
    String key() default "";

    /**
     * 基于 HTTP 请求头提取客户端幂等令牌的头名称（如 {@code "Idempotency-Key"}）
     * 优先级高于 {@link #key()} 与自动指纹；配置非空时默认强制要求客户端携带该请求头（受 {@link #headerRequired()} 控制）
     *
     * @return 幂等请求头名称
     */
    String header() default "";

    /**
     * 当 {@link #header()} 非空时，是否强制要求请求必须携带该请求头（默认 true，缺失时 Fail-Closed 返回 400；
     * 设为 false 时缺失自动回退至 {@link #key()} 或自动请求指纹）
     *
     * @return 是否强制要求幂等请求头
     */
    boolean headerRequired() default true;

    /**
     * 幂等键微命名空间前缀（可选，便于特定业务分组隔离）
     *
     * @return 业务前缀
     */
    String prefix() default "";

    /**
     * 锁有效时长 / 防抖时间窗口（默认 3）
     *
     * @return 超时数值
     */
    long timeout() default 3;

    /**
     * 时间单位（默认秒）
     *
     * @return 时间单位
     */
    TimeUnit timeUnit() default TimeUnit.SECONDS;

    /**
     * 重复提交触发拦截时的提示文本（为空时使用 ResultCode.REPEAT_SUBMIT 默认提示并完整保留 i18n messageKey）
     *
     * @return 业务提示文案
     */
    String message() default "";

    /**
     * 业务执行发生异常时是否主动释放锁（默认 true，允许用户立即修正参数重试）
     *
     * @return 异常是否释放锁
     */
    boolean delKeyOnException() default true;

    /**
     * 业务执行正常完成后是否立即主动释放锁（默认 false，保持窗口期内防抖；设为 true 时退化为纯并发互斥锁）
     *
     * @return 成功后是否立即释放锁
     */
    boolean delKeyOnSuccess() default false;
}
