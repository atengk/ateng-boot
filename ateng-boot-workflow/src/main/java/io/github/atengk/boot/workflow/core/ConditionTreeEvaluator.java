package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.workflow.enums.ConditionLogic;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.graph.ConditionGroup;
import io.github.atengk.boot.workflow.model.graph.ConditionRule;
import io.github.atengk.boot.workflow.spi.ConditionEvaluationContext;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 纯 Java 零反射结构化条件逻辑树求值器
 * <p>
 * 支持最大嵌套深度护栏、点分 Map 取数（form.* / vars.* / starter.* / tenantId）
 * 以及基于 {@link BigDecimal} 的精确数值比较。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class ConditionTreeEvaluator {

    private final int maxConditionDepth;

    public ConditionTreeEvaluator(int maxConditionDepth) {
        this.maxConditionDepth = Math.max(1, maxConditionDepth);
    }

    /**
     * 递归求值结构化条件树
     *
     * @param group   条件组
     * @param context 求值上下文
     * @return true 表示条件组命中
     */
    public boolean evaluate(ConditionGroup group, ConditionEvaluationContext context) {
        if (group == null) {
            return false;
        }
        return evaluateGroup(group, context, 1);
    }

    private boolean evaluateGroup(ConditionGroup group, ConditionEvaluationContext context, int depth) {
        if (depth > maxConditionDepth) {
            throw new WorkflowException(WorkflowResultCode.CONDITION_EVALUATION_FAILED,
                    "条件逻辑树嵌套深度超过最大安全上限: " + maxConditionDepth);
        }
        List<ConditionRule> rules = group.getRules();
        List<ConditionGroup> children = group.getChildren();
        boolean hasRules = !CollectionUtils.isEmpty(rules);
        boolean hasChildren = !CollectionUtils.isEmpty(children);
        if (!hasRules && !hasChildren) {
            return false;
        }

        ConditionLogic logic = group.getLogic() != null ? group.getLogic() : ConditionLogic.AND;
        return switch (logic) {
            case AND -> evaluateAnd(rules, children, context, depth);
            case OR -> evaluateOr(rules, children, context, depth);
            case NOT -> !evaluateAnd(rules, children, context, depth);
        };
    }

    private boolean evaluateAnd(List<ConditionRule> rules,
                                List<ConditionGroup> children,
                                ConditionEvaluationContext context,
                                int depth) {
        if (rules != null) {
            for (ConditionRule rule : rules) {
                if (!evaluateRule(rule, context)) {
                    return false;
                }
            }
        }
        if (children != null) {
            for (ConditionGroup child : children) {
                if (!evaluateGroup(child, context, depth + 1)) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean evaluateOr(List<ConditionRule> rules,
                               List<ConditionGroup> children,
                               ConditionEvaluationContext context,
                               int depth) {
        if (rules != null) {
            for (ConditionRule rule : rules) {
                if (evaluateRule(rule, context)) {
                    return true;
                }
            }
        }
        if (children != null) {
            for (ConditionGroup child : children) {
                if (evaluateGroup(child, context, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean evaluateRule(ConditionRule rule, ConditionEvaluationContext context) {
        if (rule == null || !StringUtils.hasText(rule.getFieldPath()) || rule.getOperator() == null) {
            throw new WorkflowException(WorkflowResultCode.CONDITION_EVALUATION_FAILED,
                    "条件规则字段路径与操作符不能为空");
        }
        Object actual = resolveFieldValue(rule.getFieldPath().trim(), context);
        ConditionOperator op = rule.getOperator();
        Object expected = rule.getValue();
        List<Object> expectedList = rule.getValues();

        return switch (op) {
            case IS_NULL -> actual == null || (actual instanceof String s && s.isBlank());
            case NOT_NULL -> actual != null && !(actual instanceof String s && s.isBlank());
            case EQ -> compareEquality(actual, expected);
            case NE -> !compareEquality(actual, expected);
            case GT -> actual != null && expected != null && compareOrdered(actual, expected) > 0;
            case GE -> actual != null && expected != null && compareOrdered(actual, expected) >= 0;
            case LT -> actual != null && expected != null && compareOrdered(actual, expected) < 0;
            case LE -> actual != null && expected != null && compareOrdered(actual, expected) <= 0;
            case IN -> containsInCollection(actual, expectedList, expected);
            case NOT_IN -> !containsInCollection(actual, expectedList, expected);
            case CONTAINS -> containsValue(actual, expected);
            case STARTS_WITH -> actual != null && expected != null && actual.toString().startsWith(expected.toString());
            case ENDS_WITH -> actual != null && expected != null && actual.toString().endsWith(expected.toString());
        };
    }

    /**
     * 零反射点分路径读取上下文值
     *
     * @param path    路径（支持 form.*、vars.*、starter.*、tenantId；无前缀先查 formData 后回退 variables）
     * @param context 求值上下文
     * @return 解析出的值
     */
    public Object resolveFieldValue(String path, ConditionEvaluationContext context) {
        if (!StringUtils.hasText(path) || context == null) {
            return null;
        }
        if ("tenantId".equals(path)) {
            return context.getTenantId();
        }
        if ("starter.id".equals(path) || "starter".equals(path)) {
            return context.getStarterId();
        }
        if (path.startsWith("form.")) {
            return traverseMap(context.getFormData(), path.substring("form.".length()));
        }
        if (path.startsWith("vars.")) {
            return traverseMap(context.getVariables(), path.substring("vars.".length()));
        }
        MapLookup formLookup = traverseMapWithPresence(context.getFormData(), path);
        if (formLookup.found) {
            return formLookup.value;
        }
        return traverseMap(context.getVariables(), path);
    }

    /**
     * 从根 Map 按点分路径安全读取嵌套值（零 JavaBean 反射）
     *
     * @param root 根 Map
     * @param path 点分路径
     * @return 取到的值，路径不存在返回 null
     */
    public static Object traverseMap(Map<?, ?> root, String path) {
        return traverseMapWithPresence(root, path).value;
    }

    private static MapLookup traverseMapWithPresence(Map<?, ?> root, String path) {
        if (root == null || !StringUtils.hasText(path)) {
            return MapLookup.NOT_FOUND;
        }
        if (root.containsKey(path)) {
            return new MapLookup(true, root.get(path));
        }
        String[] segments = path.split("\\.");
        Object current = root;
        for (int i = 0; i < segments.length; i++) {
            if (!(current instanceof Map<?, ?> map)) {
                return MapLookup.NOT_FOUND;
            }
            String seg = segments[i];
            if (!map.containsKey(seg)) {
                return MapLookup.NOT_FOUND;
            }
            current = map.get(seg);
        }
        return new MapLookup(true, current);
    }

    private boolean compareEquality(Object actual, Object expected) {
        if (actual == null && expected == null) {
            return true;
        }
        if (actual == null || expected == null) {
            return false;
        }
        BigDecimal leftNum = tryToBigDecimal(actual);
        BigDecimal rightNum = tryToBigDecimal(expected);
        if (leftNum != null && rightNum != null) {
            return leftNum.compareTo(rightNum) == 0;
        }
        if (actual instanceof Boolean || expected instanceof Boolean) {
            return Boolean.parseBoolean(actual.toString()) == Boolean.parseBoolean(expected.toString());
        }
        return Objects.equals(actual, expected) || Objects.equals(actual.toString(), expected.toString());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private int compareOrdered(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return actual == expected ? 0 : (actual == null ? -1 : 1);
        }
        BigDecimal leftNum = tryToBigDecimal(actual);
        BigDecimal rightNum = tryToBigDecimal(expected);
        if (leftNum != null && rightNum != null) {
            return leftNum.compareTo(rightNum);
        }
        if (actual.getClass().equals(expected.getClass()) && actual instanceof Comparable comparable) {
            return comparable.compareTo(expected);
        }
        return actual.toString().compareTo(expected.toString());
    }

    private boolean containsInCollection(Object actual, List<Object> values, Object singleValue) {
        if (actual == null) {
            return false;
        }
        Collection<?> candidates = values;
        if (CollectionUtils.isEmpty(candidates) && singleValue instanceof Collection<?> col) {
            candidates = col;
        }
        if (CollectionUtils.isEmpty(candidates)) {
            return false;
        }
        for (Object item : candidates) {
            if (compareEquality(actual, item)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsValue(Object actual, Object expected) {
        if (actual == null || expected == null) {
            return false;
        }
        if (actual instanceof Collection<?> col) {
            for (Object item : col) {
                if (compareEquality(item, expected)) {
                    return true;
                }
            }
            return false;
        }
        if (actual instanceof Map<?, ?> map) {
            return map.containsKey(expected) || map.containsKey(expected.toString());
        }
        return actual.toString().contains(expected.toString());
    }

    private static BigDecimal tryToBigDecimal(Object val) {
        if (val instanceof BigDecimal bd) {
            return bd;
        }
        if (val instanceof Number num) {
            if (num instanceof Double d && (d.isNaN() || d.isInfinite())) {
                return null;
            }
            if (num instanceof Float f && (f.isNaN() || f.isInfinite())) {
                return null;
            }
            return new BigDecimal(num.toString());
        }
        if (val instanceof String s) {
            String trimmed = s.trim();
            if (trimmed.isEmpty()) {
                return null;
            }
            try {
                return new BigDecimal(trimmed);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private record MapLookup(boolean found, Object value) {
        static final MapLookup NOT_FOUND = new MapLookup(false, null);
    }
}
