package io.github.atengk.boot.mybatisplus.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 实体复合冲突键（唯一键/唯一索引）声明注解
 * <p>
 * 用于在 PostgreSQL / SQLite 等支持 {@code ON CONFLICT} 语法的方言下执行原生批量 Upsert 操作时，
 * 明确指定生成 {@code ON CONFLICT (col1, col2) [WHERE ...] DO UPDATE SET} 冲突子句的目标冲突列与可选部分唯一索引条件。
 * 若未标注本注解，默认回退至实体的 {@code @TableId} 主键列。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Documented
@Inherited
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface ConflictKeys {

    /**
     * 冲突目标列名或实体属性名数组（例如 {@code {"user_id", "role_id"}} 或 {@code {"userId", "roleId"}}）
     *
     * @return 冲突目标列名或属性名列表
     */
    String[] value();

    /**
     * 可选的部分唯一索引过滤谓词（对应 PostgreSQL / SQLite {@code ON CONFLICT (cols) WHERE <condition>} 子句，例如 {@code "deleted = 0"}）
     * <p>
     * 仅支持只读逻辑条件表达式，严禁包含分号或 SQL 注释字符。
     * </p>
     *
     * @return 部分唯一索引过滤条件，默认为空字符串（不追加 WHERE 子句）
     */
    String where() default "";
}
