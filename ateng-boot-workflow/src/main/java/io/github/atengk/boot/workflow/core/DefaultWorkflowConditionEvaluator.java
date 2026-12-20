package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.core.util.SpelUtil;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.spi.ConditionEvaluationContext;
import io.github.atengk.boot.workflow.spi.WorkflowConditionEvaluator;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 默认双层安全条件求值器
 * <p>
 * 首选纯 Java 结构化条件树 {@link ConditionTreeEvaluator}；
 * 若配置了 SpEL 表达式且显式开启 {@code ateng.boot.workflow.condition.spel-enabled=true}，
 * 则委托 Core {@link SpelUtil} 以只读安全上下文执行求值。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class DefaultWorkflowConditionEvaluator implements WorkflowConditionEvaluator {

    private final WorkflowProperties properties;
    private final ConditionTreeEvaluator treeEvaluator;

    public DefaultWorkflowConditionEvaluator(WorkflowProperties properties) {
        this.properties = properties;
        this.treeEvaluator = new ConditionTreeEvaluator(properties.getMaxConditionDepth());
    }

    @Override
    public boolean evaluate(ConditionEvaluationContext context) {
        if (context == null || context.getEdge() == null) {
            return false;
        }
        WorkflowEdge edge = context.getEdge();
        if (Boolean.TRUE.equals(edge.getDefaultEdge())) {
            return true;
        }
        if (edge.getConditionGroup() != null) {
            return treeEvaluator.evaluate(edge.getConditionGroup(), context);
        }
        if (StringUtils.hasText(edge.getSpelExpression())) {
            return evaluateSpel(edge.getSpelExpression().trim(), context);
        }
        return false;
    }

    private boolean evaluateSpel(String expression, ConditionEvaluationContext context) {
        WorkflowProperties.ConditionProperties cfg = properties.getCondition();
        if (!cfg.isSpelEnabled()) {
            throw new WorkflowException(WorkflowResultCode.SPEL_DISABLED,
                    "默认禁用 SpEL 条件求值，如需启用请配置 ateng.boot.workflow.condition.spel-enabled=true");
        }
        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> form = context.getFormData() != null
                ? Collections.unmodifiableMap(context.getFormData())
                : Collections.emptyMap();
        Map<String, Object> vars = context.getVariables() != null
                ? Collections.unmodifiableMap(context.getVariables())
                : Collections.emptyMap();
        root.put("form", form);
        root.put("vars", vars);
        root.put("starter", Collections.singletonMap("id", context.getStarterId()));
        root.put("tenantId", context.getTenantId() != null ? context.getTenantId() : "");

        SpelUtil.EvaluationOptions options = SpelUtil.EvaluationOptions.builder()
                .allowMapPropertyAccess(true)
                .maxExpressionLength(cfg.getMaxSpelLength())
                .maxAstDepth(cfg.getMaxSpelAstDepth())
                .maxAstNodes(cfg.getMaxSpelAstNodes())
                .disallowMatches(true)
                .disallowWrite(true)
                .build();

        try {
            Boolean result = SpelUtil.evaluate(expression, root, root, Boolean.class, options);
            return Boolean.TRUE.equals(result);
        } catch (Exception ex) {
            throw new WorkflowException(WorkflowResultCode.CONDITION_EVALUATION_FAILED,
                    "受控只读 SpEL 条件求值失败: " + ex.getMessage(), ex);
        }
    }
}
