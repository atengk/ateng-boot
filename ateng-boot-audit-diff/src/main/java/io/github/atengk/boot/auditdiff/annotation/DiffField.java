package io.github.atengk.boot.auditdiff.annotation;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.enums.SensitiveType;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明在字段或 Java {@code record} 组件上的审计元数据注解
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DiffField {

    /**
     * 字段可读中文标签（缺省时取字段属性名）
     *
     * @return 字段展示标签
     */
    String label() default "";

    /**
     * 明细排序权重（升序排列，默认值 0）
     *
     * @return 排序权重
     */
    int order() default 0;

    /**
     * 动态字典类型编码（交由 DiffDictResolver 批量译文）
     *
     * @return 字典类型编码
     */
    String dictType() default "";

    /**
     * 码值对应的 {@link IBaseEnum} 枚举类（用于整型/字符串状态码自动翻译展示标签）
     *
     * @return 枚举类型
     */
    Class<? extends IBaseEnum<?>> enumClass() default None.class;

    /**
     * PII 脱敏类型（默认 NONE；当与 @FieldSensitive 同时存在时以显式非 NONE 策略为准）
     *
     * @return 脱敏类型
     */
    SensitiveType sensitiveType() default SensitiveType.NONE;

    /**
     * 自定义掩码起始索引（包含，仅在 sensitiveType 为 CUSTOM 时生效）
     *
     * @return 起始索引
     */
    int startInclude() default 0;

    /**
     * 自定义掩码结束索引（不包含，仅在 sensitiveType 为 CUSTOM 时生效）
     *
     * @return 结束索引
     */
    int endExclude() default 0;

    /**
     * 自定义头部保留字符数（仅在 sensitiveType 为 KEEP_HEAD_TAIL 时生效）
     *
     * @return 头部保留字符数
     */
    int keepHead() default 0;

    /**
     * 自定义尾部保留字符数（仅在 sensitiveType 为 KEEP_HEAD_TAIL 时生效）
     *
     * @return 尾部保留字符数
     */
    int keepTail() default 0;

    /**
     * 自定义脱敏替换掩码字符（默认 '*'）
     *
     * @return 掩码字符
     */
    char maskChar() default '*';

    /**
     * 是否标记为加密或高敏字段（true 时触发防线 2 默认熔断输出保护占位符）
     *
     * @return 是否加密保护
     */
    boolean encrypted() default false;

    /**
     * 是否对嵌套自定义对象执行递归下钻（默认 false 防关联图爆炸）
     *
     * @return 是否嵌套下钻
     */
    boolean nested() default false;

    /**
     * 集合字段是否严格按顺序逐位置对比（默认 false 按无序集合差集拆条）
     *
     * @return 是否按顺序比对
     */
    boolean ordered() default false;

    /**
     * 复合对象集合的元素对齐主键属性名（非空时按主键对齐并下钻子字段）
     *
     * @return 元素主键属性名
     */
    String elementKey() default "";

    /**
     * 字段专属日期时间格式化模板（缺省时回退全局默认格式）
     *
     * @return 日期时间格式串
     */
    String datePattern() default "";

    /**
     * 单字段最大展示与存储字符上限（-1 表示继承全局 maxValueLength）
     *
     * @return 最大字符上限
     */
    int maxLength() default -1;

    /**
     * {@link #enumClass()} 默认未指定哨兵接口
     */
    interface None extends IBaseEnum<String> {
    }
}
