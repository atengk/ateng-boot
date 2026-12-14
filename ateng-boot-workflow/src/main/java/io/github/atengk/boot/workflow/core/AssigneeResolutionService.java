package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.spi.AssigneeResolveContext;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 节点审批人与抄送人解析协同服务
 * <p>
 * 引擎原生内置求解 USERS / STARTER / FORM_FIELD / STARTER_SELECT，
 * 并将 ROLES / DEPT_LEADER / REPORT_LINE / CUSTOM（以及显式覆写 supports 的类型）委派给上层 SPI。
 * 最终结果自动去除空白项并保序去重。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class AssigneeResolutionService {

    private final List<WorkflowAssigneeResolver> resolvers;

    public AssigneeResolutionService(List<WorkflowAssigneeResolver> resolvers) {
        this.resolvers = resolvers != null ? List.copyOf(resolvers) : Collections.emptyList();
    }

    /**
     * 解析并去重目标用户标识列表
     *
     * @param context 选人解析上下文
     * @return 保序去重后的用户标识列表（永不为 null）
     */
    public List<String> resolve(AssigneeResolveContext context) {
        if (context == null || context.getAssigneeConfig() == null || context.getAssigneeConfig().getType() == null) {
            return Collections.emptyList();
        }
        AssigneeConfig config = context.getAssigneeConfig();
        AssigneeType type = config.getType();

        // 1. 优先检查是否有 SPI 显式覆写该类型
        for (WorkflowAssigneeResolver resolver : resolvers) {
            if (resolver != null && resolver.supports(type)) {
                return deduplicate(invokeResolver(resolver, context, type));
            }
        }

        // 2. 内置求解 4 类零组织表依赖类型
        List<String> rawUsers = switch (type) {
            case USERS -> config.getValues();
            case STARTER -> StringUtils.hasText(context.getStarterId())
                    ? List.of(context.getStarterId())
                    : Collections.emptyList();
            case FORM_FIELD -> resolveFromFormField(context, config);
            case STARTER_SELECT -> resolveFromStarterSelect(context);
            case ROLES, DEPT_LEADER, REPORT_LINE, CUSTOM -> resolveViaSpi(context, type);
        };

        return deduplicate(rawUsers);
    }

    private List<String> resolveViaSpi(AssigneeResolveContext context, AssigneeType type) {
        if (resolvers.isEmpty()) {
            throw new WorkflowException(WorkflowResultCode.ASSIGNEE_RESOLVE_FAILED,
                    "选人类型 [" + type.getCode() + "] 需要上层提供 WorkflowAssigneeResolver SPI 实现");
        }
        List<String> merged = new ArrayList<>();
        for (WorkflowAssigneeResolver resolver : resolvers) {
            if (resolver == null) {
                continue;
            }
            List<String> resolved = invokeResolver(resolver, context, type);
            if (!CollectionUtils.isEmpty(resolved)) {
                merged.addAll(resolved);
            }
        }
        return merged;
    }

    private List<String> invokeResolver(WorkflowAssigneeResolver resolver,
                                        AssigneeResolveContext context,
                                        AssigneeType type) {
        try {
            List<String> result = resolver.resolve(context);
            return result != null ? result : Collections.emptyList();
        } catch (WorkflowException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new WorkflowException(WorkflowResultCode.ASSIGNEE_RESOLVE_FAILED,
                    "解析节点 [" + (context.getNode() != null ? context.getNode().getNodeId() : "unknown")
                            + "] 选人类型 [" + type.getCode() + "] 失败: " + ex.getMessage(), ex);
        }
    }

    private List<String> resolveFromFormField(AssigneeResolveContext context, AssigneeConfig config) {
        if (!StringUtils.hasText(config.getFormField()) || CollectionUtils.isEmpty(context.getFormData())) {
            return Collections.emptyList();
        }
        Object value = ConditionTreeEvaluator.traverseMap(context.getFormData(), config.getFormField().trim());
        return extractUserIds(value);
    }

    private List<String> resolveFromStarterSelect(AssigneeResolveContext context) {
        if (context.getNode() == null || !StringUtils.hasText(context.getNode().getNodeId())
                || CollectionUtils.isEmpty(context.getStarterSelectedAssignees())) {
            return Collections.emptyList();
        }
        return context.getStarterSelectedAssignees().getOrDefault(context.getNode().getNodeId().trim(),
                Collections.emptyList());
    }

    private static List<String> extractUserIds(Object value) {
        if (value == null) {
            return Collections.emptyList();
        }
        if (value instanceof Collection<?> col) {
            List<String> list = new ArrayList<>(col.size());
            for (Object item : col) {
                if (item != null && StringUtils.hasText(item.toString())) {
                    list.add(item.toString().trim());
                }
            }
            return list;
        }
        if (value instanceof String str) {
            if (!StringUtils.hasText(str)) {
                return Collections.emptyList();
            }
            String[] parts = str.split(",");
            List<String> list = new ArrayList<>(parts.length);
            for (String part : parts) {
                if (StringUtils.hasText(part)) {
                    list.add(part.trim());
                }
            }
            return list;
        }
        String text = value.toString().trim();
        return StringUtils.hasText(text) ? List.of(text) : Collections.emptyList();
    }

    /**
     * 过滤空白字符串并按原始顺序去重
     *
     * @param users 原始用户标识集合
     * @return 去重后的用户标识列表
     */
    public static List<String> deduplicate(Collection<String> users) {
        if (CollectionUtils.isEmpty(users)) {
            return Collections.emptyList();
        }
        Set<String> ordered = new LinkedHashSet<>(users.size());
        for (String user : users) {
            if (StringUtils.hasText(user)) {
                ordered.add(user.trim());
            }
        }
        return ordered.isEmpty() ? Collections.emptyList() : new ArrayList<>(ordered);
    }
}
