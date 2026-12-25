package io.github.atengk.boot.web.annotation;

import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.web.audit.OperateLogUrlStrategy;
import org.springframework.core.annotation.AliasFor;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 结构化业务操作审计注解
 * 声明在 Controller 方法或类上，自动拦截采集操作人、IP、耗时、出入参（联动视图脱敏）并异步持久化
 *
 * @author Ateng
 * @since 2026-10-18
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface OperateLog {

    /**
     * 模块或操作说明快捷别名（等价于 module）
     *
     * @return 快捷模块说明
     */
    @AliasFor("module")
    String value() default "";

    /**
     * 功能模块名称（如“用户管理”、“订单服务”）
     *
     * @return 模块名称
     */
    @AliasFor("value")
    String module() default "";

    /**
     * 操作标题或业务说明（如“新增用户”、“导出报表”）
     *
     * @return 操作标题
     */
    String title() default "";

    /**
     * 操作动作类型分类（默认 OTHER）
     *
     * @return 操作动作分类
     */
    OperateTypeEnum type() default OperateTypeEnum.OTHER;

    /**
     * 详细业务操作描述（支持普通静态文案，或内联 {@code #{...}} 安全 SpEL 模板片段，如 {@code "删除订单 #{#orderNo}"}）
     *
     * @return 业务描述或模板
     */
    String description() default "";

    /**
     * 业务单据号/业务主键 SpEL 表达式（如 {@code "#dto.orderNo"} 或 {@code "#result?.data?.id"}），
     * 求值结果非空时自动写入 {@code OperateLogModel.extra["bizNo"]}，便于按业务单号精准检索审计流水
     *
     * @return 业务单据号 SpEL 表达式
     */
    String bizNo() default "";

    /**
     * 审计记录条件 SpEL 表达式（如 {@code "#result != null && #result.code == 200"}），
     * 为空时默认记录；求值为 {@code false} 时跳过本次审计持久化与事件发布
     *
     * @return 条件 SpEL 表达式
     */
    String condition() default "";

    /**
     * 是否采集并记录请求入参（默认 true）
     *
     * @return true 记录入参，false 忽略
     */
    boolean saveParams() default true;

    /**
     * 是否采集并记录响应出参（默认 true，自动联动 @FieldSensitive 视图脱敏）
     *
     * @return true 记录出参，false 忽略
     */
    boolean saveResult() default true;

    /**
     * 需排除或掩码的敏感请求入参字段名列表（如 password、token、secret 等，不区分大小写）
     * 提示：若接口路径变量（@PathVariable）包含敏感句柄且需一并脱敏 requestParams，请同步将其参数名加入此列表
     *
     * @return 排除入参字段清单
     */
    String[] excludeParams() default {};

    /**
     * 请求 URL 采集策略（默认 {@link OperateLogUrlStrategy#DEFAULT}，继承全局配置与路径规则；
     * 若路径变量含敏感句柄，可设为 {@link OperateLogUrlStrategy#BEST_MATCHING_PATTERN}）
     *
     * @return URL 采集策略
     */
    OperateLogUrlStrategy urlStrategy() default OperateLogUrlStrategy.DEFAULT;
}
