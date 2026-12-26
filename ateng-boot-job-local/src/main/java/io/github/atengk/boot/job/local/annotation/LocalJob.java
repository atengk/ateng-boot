package io.github.atengk.boot.job.local.annotation;

import io.github.atengk.boot.job.local.enums.OverlappingStrategy;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 工业级单机定时任务声明式注解
 * <p>
 * 标注于 Spring 受管 Bean 的方法上，赋予其开箱即用的定时调度、并发防卫、MDC 链路追踪与运维治理能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface LocalJob {

    /**
     * 任务唯一标识名称（{@link #name()} 的别名）
     * <p>
     * 缺省为空时，自动使用 {@code 类名#方法名} 作为唯一标识。
     * </p>
     *
     * @return 任务名称
     */
    @AliasFor("name")
    String value() default "";

    /**
     * 任务唯一标识名称（{@link #value()} 的别名）
     *
     * @return 任务名称
     */
    @AliasFor("value")
    String name() default "";

    /**
     * Cron 调度周期表达式（标准 Spring 6 位 Cron 格式，如 {@code 0 0 2 * * ?}）
     *
     * @return Cron 表达式
     */
    String cron() default "";

    /**
     * 固定频率调度间隔（上次开始执行到本次开始执行的间隔，支持强类型时间字符串，如 {@code 30s}、{@code 1m}）
     *
     * @return 固定频率时长
     */
    String fixedRate() default "";

    /**
     * 固定延迟调度间隔（上次执行结束到本次开始执行的间隔，支持强类型时间字符串，如 {@code 10s}、{@code 5m}）
     *
     * @return 固定延迟时长
     */
    String fixedDelay() default "";

    /**
     * 应用启动就绪后的首次调度延迟启动时长（支持强类型时间字符串，如 {@code 5s}、{@code 10s}）
     *
     * @return 初始延迟时长
     */
    String initialDelay() default "";

    /**
     * 并发重叠防卫策略（默认 {@link OverlappingStrategy#DISCARD} 防雪崩跳过）
     *
     * @return 并发策略
     */
    OverlappingStrategy strategy() default OverlappingStrategy.DISCARD;

    /**
     * 单次任务执行的硬超时熔断阈值（支持强类型时间字符串，如 {@code 30s}、{@code 1m}，缺省为空表示不限时）
     *
     * @return 硬超时时长
     */
    String timeout() default "";

    /**
     * 单次任务执行的软性慢任务预警阈值（支持强类型时间字符串，如 {@code 10s}、{@code 30s}，缺省为空表示不启用）
     * <p>
     * 与 {@link #timeout()} 硬超时强制中断不同，达到该阈值时仅发布 {@code JobSlowEvent} 与慢任务指标（可选联动防风暴告警），
     * 绝不中断业务线程；若同时配置了 {@link #timeout()}，必须严格满足 {@code slowThreshold < timeout}。
     * </p>
     *
     * @return 软性慢任务预警时长
     */
    String slowThreshold() default "";

    /**
     * 任务执行失败后的最大自适应退避重试次数（默认 0，表示不重试）
     *
     * @return 最大重试次数
     */
    int maxRetries() default 0;

    /**
     * 任务执行失败后的重试退避间隔（支持强类型时间字符串，如 {@code 1s}、{@code 5s}，默认 {@code 1s}）
     *
     * @return 重试间隔
     */
    String retryInterval() default "1s";

    /**
     * 是否开启多节点轻量集群互斥防重（需配合集群锁提供者，默认 false）
     *
     * @return 是否开启集群互斥锁
     */
    boolean clusterLock() default false;

    /**
     * 集群互斥锁的安全租约防死锁时长（缺省为空，运行时自动沿用全局配置 {@code ateng.boot.job.local.cluster-lock.default-lease-time}，默认 {@code 5m}）
     *
     * @return 锁租约时长
     */
    String clusterLockLeaseTime() default "";

    /**
     * 集群互斥锁的最小持有时长（支持强类型时间字符串，如 {@code 5s}，默认空表示不启用最小持有窗口）
     * <p>
     * 防止极短耗时任务立即释放锁后，因多节点毫秒级 NTP 时钟偏移引发同一周期重复调度；
     * 采用非阻塞剩余租期收缩策略，不占用 Worker 线程睡眠等待。
     * </p>
     *
     * @return 最小锁持有时长
     */
    String clusterLockMinHoldTime() default "";

    /**
     * 任务的人读业务描述（用于 Actuator 运维端点与管理后台展示）
     *
     * @return 任务描述
     */
    String description() default "";

    /**
     * 任务静态启动开关（默认 true 开启）
     *
     * @return 是否启用
     */
    boolean enabled() default true;

    /**
     * 任务触发硬超时强中断后的同 Bean 降级补偿方法名（默认空，代表未声明方法级降级）
     * <p>
     * 支持以下任一参数签名（按优先级匹配）：
     * {@code (JobContext, Throwable)}、{@code (JobContext)}、{@code (Throwable)} 或无参 {@code ()}。
     * </p>
     *
     * @return 降级补偿方法名
     */
    String fallbackMethod() default "";

    /**
     * SaaS 多租户 {@code ITERATE} 全租户轮询模态下的受管并发度（默认 1 表示串行遍历）
     * <p>
     * 值 {@code <= 0} 时自动归一化为 {@code 1}；当大于 {@code 1} 时，通过受管 Worker 线程池与
     * {@code Semaphore(tenantConcurrency)} 背压并发遍历各有效租户。
     * </p>
     *
     * @return 多租户并发度
     */
    int tenantConcurrency() default 1;

    /**
     * SaaS 多租户调度模态（默认 {@link io.github.atengk.boot.job.local.enums.JobTenantMode#IGNORE} 忽略租户）
     * <ul>
     *   <li>{@link io.github.atengk.boot.job.local.enums.JobTenantMode#IGNORE}：系统级全局忽略租户执行</li>
     *   <li>{@link io.github.atengk.boot.job.local.enums.JobTenantMode#PARAM}：从入参提取 tenantId，单租户隔离执行</li>
     *   <li>{@link io.github.atengk.boot.job.local.enums.JobTenantMode#ITERATE}：自动轮询 TenantProvider 全租户 Fail-Safe 遍历执行</li>
     * </ul>
     *
     * @return 租户调度模态
     */
    io.github.atengk.boot.job.local.enums.JobTenantMode tenantMode() default io.github.atengk.boot.job.local.enums.JobTenantMode.IGNORE;

    /**
     * 任务显式调度时区标识（如 {@code Asia/Shanghai}、{@code UTC}，支持 {@code ${...}} 占位符）
     * <p>
     * 缺省为空时继承全局 {@code ateng.boot.job.local.zone}，均未配置时沿用 JVM 系统默认时区。
     * </p>
     *
     * @return 时区 ID 文本
     */
    String zone() default "";

    /**
     * 集群互斥锁看门狗自动续期覆写开关（支持 {@code "true"}、{@code "false"} 或 {@code ${...}} 占位符）
     * <p>
     * 缺省为空表示继承全局 {@code ateng.boot.job.local.cluster-lock.auto-renew} 开关。
     * </p>
     *
     * @return 自动续期布尔字符串
     */
    String clusterLockAutoRenew() default "";

    /**
     * 是否声明为纯手动触发运维任务（默认 false）
     * <p>
     * 仅当显式声明 {@code manual = true} 时允许省略 {@code cron}/{@code fixedRate}/{@code fixedDelay}
     * 并注册为 {@link io.github.atengk.boot.job.local.enums.TriggerType#MANUAL}；
     * 否则未配置任何调度周期仍将在启动期 Fail-Fast 报错防呆。
     * </p>
     *
     * @return 是否纯手动触发任务
     */
    boolean manual() default false;
}
