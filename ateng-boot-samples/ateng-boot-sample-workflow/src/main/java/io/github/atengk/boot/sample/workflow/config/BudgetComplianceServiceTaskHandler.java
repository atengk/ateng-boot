package io.github.atengk.boot.sample.workflow.config;

import io.github.atengk.boot.workflow.spi.ServiceTaskContext;
import io.github.atengk.boot.workflow.spi.WorkflowServiceTaskHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 费用报销预算合规自动预检节点处理器 ({@code SERVICE_TASK} SPI 示例)
 * <p>
 * 依据报销金额与所属部门计算预算风险等级与路由渠道标记，并合并写入流程引擎受保护的
 * {@code variables} 路由域（外部单据表单提交无法篡改该计算结果）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
public class BudgetComplianceServiceTaskHandler implements WorkflowServiceTaskHandler {

    /**
     * 在流程图中声明的白名单处理器键
     */
    public static final String HANDLER_KEY = "budgetComplianceCheck";

    private static final BigDecimal HIGH_AMOUNT_THRESHOLD = new BigDecimal("10000");

    @Override
    public String getHandlerKey() {
        return HANDLER_KEY;
    }

    @Override
    public Map<String, Object> execute(ServiceTaskContext context) {
        BigDecimal amount = BigDecimal.ZERO;
        String dept = "GENERAL";
        if (context != null && !CollectionUtils.isEmpty(context.getFormData())) {
            Object rawAmount = context.getFormData().get("amount");
            if (rawAmount != null) {
                amount = new BigDecimal(rawAmount.toString().trim());
            }
            Object rawDept = context.getFormData().get("dept");
            if (rawDept != null) {
                dept = rawDept.toString().trim();
            }
        }

        boolean highAmount = amount.compareTo(HIGH_AMOUNT_THRESHOLD) >= 0;
        Map<String, Object> outputVars = new LinkedHashMap<>();
        outputVars.put("budgetChecked", Boolean.TRUE);
        outputVars.put("checkedDept", dept);
        outputVars.put("riskLevel", highAmount ? "HIGH" : "NORMAL");
        outputVars.put("auditChannel", highAmount ? "PARALLEL_FINANCE_LEGAL" : "FAST_TRACK");
        return outputVars;
    }
}
