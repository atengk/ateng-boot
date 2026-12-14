package io.github.atengk.boot.auditdiff.spi;

import io.github.atengk.boot.auditdiff.model.DiffFieldContext;

/**
 * 防线 3 动态条件敏感遮蔽扩展 SPI 契约
 * 面向动态系统参数键值或依赖同对象其他字段条件裁决遮蔽的场景，支持多 Bean 按 {@code @Order} 链式判定；
 * 命中遮蔽或执行抛出异常时按 Fail-Closed 原则强制覆写为 {@code ***[PROTECTED]}
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface DiffFieldRedactor {

    /**
     * 判断当前变更字段是否应当触发动态敏感遮蔽
     *
     * @param context 不可变只读字段与宿主对象上下文
     * @return true 表示命中敏感规则，强制遮蔽为 {@code ***[PROTECTED]}
     */
    boolean shouldRedact(DiffFieldContext context);
}
