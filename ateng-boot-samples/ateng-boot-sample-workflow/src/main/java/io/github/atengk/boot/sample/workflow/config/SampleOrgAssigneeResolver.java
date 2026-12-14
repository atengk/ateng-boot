package io.github.atengk.boot.sample.workflow.config;

import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.spi.AssigneeResolveContext;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 与业务组织架构表完全解耦的示例审批人解析器 SPI 实现
 * <p>
 * 按需将 {@link AssigneeType#ROLES}、{@link AssigneeType#DEPT_LEADER}、
 * {@link AssigneeType#REPORT_LINE} 与 {@link AssigneeType#CUSTOM} 映射为候选处理人清单；
 * 在真实生产项目中可替换为查询自有组织/权限中心服务。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
public class SampleOrgAssigneeResolver implements WorkflowAssigneeResolver {

    private static final Map<String, List<String>> ROLE_MEMBERS = Map.of(
            "DEPT_MANAGER", List.of("mgr_zhang"),
            "FINANCE_AUDIT", List.of("fin_li", "fin_wang"),
            "LEGAL_COUNSEL", List.of("legal_zhao"),
            "EXEC_COMMITTEE", List.of("vp_chen", "cfo_wu", "ceo_sun"),
            "HR_BP", List.of("hr_zhou")
    );

    private static final Map<String, List<String>> DEPT_LEADERS = Map.of(
            "RD", List.of("mgr_zhang", "vp_chen"),
            "SALES", List.of("mgr_qian", "vp_chen"),
            "FINANCE", List.of("fin_li", "cfo_wu"),
            "OPS", List.of("mgr_zhou", "vp_chen")
    );

    private static final Map<String, List<String>> REPORT_CHAINS = Map.of(
            "alice", List.of("mgr_zhang", "vp_chen", "ceo_sun"),
            "bob", List.of("mgr_qian", "vp_chen", "ceo_sun"),
            "carol", List.of("mgr_zhou", "vp_chen", "ceo_sun")
    );

    @Override
    public List<String> resolve(AssigneeResolveContext context) {
        if (context == null || context.getAssigneeConfig() == null || context.getAssigneeConfig().getType() == null) {
            return Collections.emptyList();
        }
        AssigneeConfig config = context.getAssigneeConfig();
        AssigneeType type = config.getType();
        return switch (type) {
            case ROLES -> resolveByRoles(config);
            case DEPT_LEADER -> resolveByDeptLeader(context, config);
            case REPORT_LINE -> resolveByReportLine(context, config);
            case CUSTOM -> resolveByCustomRule(config);
            default -> Collections.emptyList();
        };
    }

    private List<String> resolveByRoles(AssigneeConfig config) {
        if (CollectionUtils.isEmpty(config.getValues())) {
            return Collections.emptyList();
        }
        List<String> resolved = new ArrayList<>();
        for (String roleCode : config.getValues()) {
            if (StringUtils.hasText(roleCode)) {
                resolved.addAll(ROLE_MEMBERS.getOrDefault(roleCode.trim(), Collections.emptyList()));
            }
        }
        return resolved;
    }

    private List<String> resolveByDeptLeader(AssigneeResolveContext context, AssigneeConfig config) {
        String dept = extractDeptCode(context, config);
        if (!StringUtils.hasText(dept)) {
            return Collections.emptyList();
        }
        List<String> chain = DEPT_LEADERS.getOrDefault(dept.trim().toUpperCase(), Collections.emptyList());
        if (chain.isEmpty()) {
            return Collections.emptyList();
        }
        int level = config.getLevel() != null && config.getLevel() > 0 ? config.getLevel() : 1;
        int index = Math.min(level - 1, chain.size() - 1);
        return List.of(chain.get(index));
    }

    private List<String> resolveByReportLine(AssigneeResolveContext context, AssigneeConfig config) {
        String starterId = context.getStarterId();
        if (!StringUtils.hasText(starterId)) {
            return Collections.emptyList();
        }
        List<String> chain = REPORT_CHAINS.getOrDefault(starterId.trim(), Collections.emptyList());
        if (chain.isEmpty()) {
            return Collections.emptyList();
        }
        int level = config.getLevel() != null && config.getLevel() > 0 ? config.getLevel() : 1;
        if (level > chain.size()) {
            return Collections.emptyList();
        }
        return List.of(chain.get(level - 1));
    }

    private List<String> resolveByCustomRule(AssigneeConfig config) {
        if (CollectionUtils.isEmpty(config.getParams())) {
            return Collections.emptyList();
        }
        Object rule = config.getParams().get("rule");
        if (rule == null) {
            return Collections.emptyList();
        }
        return switch (rule.toString().trim()) {
            case "HIGH_VALUE_RISK_OFFICER" -> List.of("risk_he");
            case "SECURITY_AUDITOR" -> List.of("sec_lin");
            default -> Collections.emptyList();
        };
    }

    private static String extractDeptCode(AssigneeResolveContext context, AssigneeConfig config) {
        if (!CollectionUtils.isEmpty(config.getValues())) {
            return config.getValues().get(0);
        }
        if (!CollectionUtils.isEmpty(context.getFormData()) && context.getFormData().get("dept") != null) {
            return context.getFormData().get("dept").toString();
        }
        return null;
    }
}
