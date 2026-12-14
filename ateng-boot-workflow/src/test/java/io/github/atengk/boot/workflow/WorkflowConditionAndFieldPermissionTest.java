package io.github.atengk.boot.workflow;

import io.github.atengk.boot.workflow.core.DefaultWorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.core.FieldPermissionGuard;
import io.github.atengk.boot.workflow.enums.ConditionLogic;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.FieldPermissionMode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.model.graph.ConditionGroup;
import io.github.atengk.boot.workflow.model.graph.ConditionRule;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.spi.ConditionEvaluationContext;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 双层条件求值器（DSL + Core SpelUtil）与表单字段权限守卫单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class WorkflowConditionAndFieldPermissionTest {

    @Test
    void shouldEvaluateStructureConditionTreeWithBigDecimalAndDotPath() {
        WorkflowProperties props = new WorkflowProperties();
        DefaultWorkflowConditionEvaluator evaluator = new DefaultWorkflowConditionEvaluator(props);

        ConditionGroup group = ConditionGroup.builder()
                .logic(ConditionLogic.AND)
                .rules(List.of(
                        ConditionRule.builder().fieldPath("form.detail.amount").operator(ConditionOperator.GT).value("999.99").build(),
                        ConditionRule.builder().fieldPath("vars.riskLevel").operator(ConditionOperator.IN).values(List.of("HIGH", "CRITICAL")).build(),
                        ConditionRule.builder().fieldPath("starter.id").operator(ConditionOperator.STARTS_WITH).value("emp_").build()
                ))
                .build();

        WorkflowEdge edge = WorkflowEdge.builder().edgeId("e1").conditionGroup(group).build();
        ConditionEvaluationContext ctx = ConditionEvaluationContext.builder()
                .tenantId("t1")
                .starterId("emp_1001")
                .edge(edge)
                .formData(Map.of("detail", Map.of("amount", new BigDecimal("1000.00"))))
                .variables(Map.of("riskLevel", "HIGH"))
                .build();

        assertThat(evaluator.evaluate(ctx)).isTrue();
    }

    @Test
    void shouldRejectSpelByDefaultAndEvaluateSafelyWhenEnabled() {
        WorkflowProperties disabledProps = new WorkflowProperties();
        DefaultWorkflowConditionEvaluator disabledEval = new DefaultWorkflowConditionEvaluator(disabledProps);
        WorkflowEdge spelEdge = WorkflowEdge.builder()
                .edgeId("e_spel")
                .spelExpression("form.days >= 3 && vars.approvedByHr == true")
                .build();
        ConditionEvaluationContext ctx = ConditionEvaluationContext.builder()
                .edge(spelEdge)
                .starterId("u1")
                .formData(Map.of("days", 5))
                .variables(Map.of("approvedByHr", true))
                .build();

        assertThatThrownBy(() -> disabledEval.evaluate(ctx))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.SPEL_DISABLED.getCode());

        WorkflowProperties enabledProps = new WorkflowProperties();
        enabledProps.getCondition().setSpelEnabled(true);
        DefaultWorkflowConditionEvaluator enabledEval = new DefaultWorkflowConditionEvaluator(enabledProps);
        assertThat(enabledEval.evaluate(ctx)).isTrue();

        WorkflowEdge maliciousEdge = WorkflowEdge.builder()
                .edgeId("e_bad")
                .spelExpression("T(java.lang.Runtime).getRuntime() != null")
                .build();
        ConditionEvaluationContext badCtx = ConditionEvaluationContext.builder()
                .edge(maliciousEdge)
                .formData(Map.of())
                .variables(Map.of())
                .build();
        assertThatThrownBy(() -> enabledEval.evaluate(badCtx))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.CONDITION_EVALUATION_FAILED.getCode());
    }

    @Test
    void shouldEnforceFieldPermissionsInRejectAndIgnoreModes() {
        FieldPermissionGuard guard = new FieldPermissionGuard();
        ProcessDefinitionVersion version = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of(
                        "approve_hr", Map.of(
                                "amount", FieldPermission.READONLY,
                                "salarySecret", FieldPermission.HIDDEN,
                                "hrOpinion", FieldPermission.REQUIRED,
                                "remark", FieldPermission.EDITABLE
                        )
                ))
                .build();

        Map<String, Object> existing = Map.of("amount", 5000, "salarySecret", "CONFIDENTIAL");

        assertThatThrownBy(() -> guard.applyAndValidate(
                version,
                "approve_hr",
                existing,
                Map.of("amount", 999999, "hrOpinion", "同意"),
                FieldPermissionMode.REJECT
        )).isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        Map<String, Object> ignoredResult = guard.applyAndValidate(
                version,
                "approve_hr",
                existing,
                Map.of("amount", 999999, "hrOpinion", "同意", "remark", "合规"),
                FieldPermissionMode.IGNORE
        );
        assertThat(ignoredResult.get("amount")).isEqualTo(5000);
        assertThat(ignoredResult.get("hrOpinion")).isEqualTo("同意");
        assertThat(ignoredResult.get("remark")).isEqualTo("合规");

        assertThatThrownBy(() -> guard.applyAndValidate(
                version,
                "approve_hr",
                existing,
                Map.of("remark", "缺必填"),
                FieldPermissionMode.REJECT
        )).isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());
    }

    @Test
    void shouldReturnFalseWhenOrderedOperatorsCompareNullValues() {
        WorkflowProperties props = new WorkflowProperties();
        DefaultWorkflowConditionEvaluator evaluator = new DefaultWorkflowConditionEvaluator(props);

        for (ConditionOperator op : List.of(
                ConditionOperator.GT, ConditionOperator.GE, ConditionOperator.LT, ConditionOperator.LE)) {
            WorkflowEdge missingActualEdge = WorkflowEdge.builder()
                    .edgeId("e_null_actual_" + op.name())
                    .conditionGroup(ConditionGroup.builder()
                            .rules(List.of(ConditionRule.builder()
                                    .fieldPath("form.amount")
                                    .operator(op)
                                    .value(1000)
                                    .build()))
                            .build())
                    .build();
            assertThat(evaluator.evaluate(ConditionEvaluationContext.builder()
                    .edge(missingActualEdge)
                    .formData(Map.of())
                    .variables(Map.of())
                    .build()))
                    .as("缺失字段执行 %s 不得误命中", op)
                    .isFalse();

            WorkflowEdge nullExpectedEdge = WorkflowEdge.builder()
                    .edgeId("e_null_expected_" + op.name())
                    .conditionGroup(ConditionGroup.builder()
                            .rules(List.of(ConditionRule.builder()
                                    .fieldPath("form.amount")
                                    .operator(op)
                                    .value(null)
                                    .build()))
                            .build())
                    .build();
            assertThat(evaluator.evaluate(ConditionEvaluationContext.builder()
                    .edge(nullExpectedEdge)
                    .formData(Map.of("amount", 500))
                    .variables(Map.of())
                    .build()))
                    .as("expected 为 null 时执行 %s 不得误命中", op)
                    .isFalse();

            assertThat(evaluator.evaluate(ConditionEvaluationContext.builder()
                    .edge(nullExpectedEdge)
                    .formData(Map.of())
                    .variables(Map.of())
                    .build()))
                    .as("双 null 执行 %s 不得误命中", op)
                    .isFalse();
        }

        WorkflowEdge isNullEdge = WorkflowEdge.builder()
                .edgeId("e_is_null")
                .conditionGroup(ConditionGroup.builder()
                        .rules(List.of(ConditionRule.builder()
                                .fieldPath("form.amount")
                                .operator(ConditionOperator.IS_NULL)
                                .build()))
                        .build())
                .build();
        assertThat(evaluator.evaluate(ConditionEvaluationContext.builder()
                .edge(isNullEdge)
                .formData(Map.of())
                .variables(Map.of())
                .build())).isTrue();
    }
}
