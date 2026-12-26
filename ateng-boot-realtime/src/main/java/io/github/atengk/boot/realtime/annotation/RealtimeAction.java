package io.github.atengk.boot.realtime.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明式实时通信客户端上行事件动作处理注解
 * <p>
 * 标注在 Spring 受管 Bean 的方法上，将客户端发来的上行消息按事件标识（event）路由分发至对应方法执行；
 * 支持元注解组合、Spring AOP 代理方法自动解析以及通过 {@link #async()} 将耗时数据库/远程 RPC 动作卸载至受管异步线程池，
 * 释放 WebSocket 容器 I/O 线程。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Target({ElementType.METHOD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RealtimeAction {

    /**
     * 绑定的业务事件标识名（如 "chat:send", "room:join", "order:sync"；禁止空白或保留指令名 $subscribe / $unsubscribe / ping）
     *
     * @return 业务事件名
     */
    String value();

    /**
     * 是否卸载至 Core 受管异步线程池执行（默认 false；涉及数据库、远程调用或耗时计算的上行动作建议开启以防阻塞 I/O 线程）
     *
     * @return true 表示异步调度执行并自动透传五维上下文（MDC / User / Tenant / IgnoreTenant / RealtimeSession）
     */
    boolean async() default false;
}
