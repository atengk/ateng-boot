package io.github.atengk.boot.workflow.spi;

/**
 * 分支条件求值扩展点 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface WorkflowConditionEvaluator {

    /**
     * 求值指定出边条件是否满足
     *
     * @param context 条件求值上下文
     * @return true 表示条件命中
     */
    boolean evaluate(ConditionEvaluationContext context);
}
