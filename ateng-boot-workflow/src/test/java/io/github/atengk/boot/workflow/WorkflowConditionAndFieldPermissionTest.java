package io.github.atengk.boot.workflow;

import io.github.atengk.boot.core.util.JsonUtil;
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
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.spi.ConditionEvaluationContext;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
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

    @Test
    void shouldRoundTripWorkflowEdgePropertiesAndStayBackwardCompatible() {
        WorkflowEdge defaultEdge = WorkflowEdge.builder()
                .edgeId("e_default")
                .sourceNodeId("start")
                .targetNodeId("end")
                .build();
        assertThat(defaultEdge.getProperties()).isNotNull().isEmpty();

        Map<String, Object> edgeProps = new LinkedHashMap<>();
        edgeProps.put("pointsList", List.of(
                Map.of("x", 120, "y", 200),
                Map.of("x", 280, "y", 200),
                Map.of("x", 280, "y", 340)
        ));
        edgeProps.put("labelOffset", Map.of("dx", 12, "dy", -8));
        edgeProps.put("lineColor", "#1677ff");

        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").build(),
                        WorkflowNode.builder().nodeId("end").build()
                ))
                .edges(List.of(WorkflowEdge.builder()
                        .edgeId("e1")
                        .sourceNodeId("start")
                        .targetNodeId("end")
                        .properties(edgeProps)
                        .build()))
                .build();

        String json = JsonUtil.toJsonString(graph);
        ProcessGraph deserialized = JsonUtil.parseObject(json, ProcessGraph.class);
        assertThat(deserialized).isNotNull();
        assertThat(deserialized.getEdges()).hasSize(1);
        WorkflowEdge restoredEdge = deserialized.getEdges().get(0);
        assertThat(restoredEdge.getProperties()).containsEntry("lineColor", "#1677ff");
        assertThat(restoredEdge.getProperties().get("pointsList")).isInstanceOf(List.class);
        assertThat((List<?>) restoredEdge.getProperties().get("pointsList")).hasSize(3);
        assertThat(restoredEdge.getProperties().get("labelOffset")).isEqualTo(Map.of("dx", 12, "dy", -8));

        // 验证 JsonUtil.deepClone 深度隔离
        ProcessGraph cloned = JsonUtil.deepClone(graph);
        ((Map<String, Object>) cloned.getEdges().get(0).getProperties()).put("lineColor", "#ff0000");
        assertThat(graph.getEdges().get(0).getProperties()).containsEntry("lineColor", "#1677ff");

        // 验证不含 properties 的旧版 JSON 仍能反序列化并得到默认空 Map
        String legacyEdgeJson = "{\"edgeId\":\"e_old\",\"sourceNodeId\":\"start\",\"targetNodeId\":\"end\"}";
        WorkflowEdge legacyEdge = JsonUtil.parseObject(legacyEdgeJson, WorkflowEdge.class);
        assertThat(legacyEdge).isNotNull();
        assertThat(legacyEdge.getProperties()).isNotNull().isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldEnforceCollectionReadonlyWithNumericDriftAndRowSnapshot() {
        FieldPermissionGuard guard = new FieldPermissionGuard();
        ProcessDefinitionVersion version = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("approve_node", Map.of(
                        "items.unitPrice", FieldPermission.READONLY,
                        "items.memo", FieldPermission.EDITABLE,
                        "items.amount", FieldPermission.REQUIRED
                )))
                .build();

        Map<String, Object> existing = Map.of("items", List.of(
                Map.of("itemName", "机票", "unitPrice", new BigDecimal("1000.00"), "amount", 2000, "memo", "旧备注"),
                Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000, "memo", "差旅标准内")
        ));

        // 1. 数值类型漂移同值回传（1000.0 / 500）放行；省略 memo（整行快照生效）则清空 memo；省略 unitPrice 自动回填原值
        Map<String, Object> validMerged = guard.applyAndValidate(
                version, "approve_node", existing,
                Map.of("items", List.of(
                        Map.of("itemName", "机票", "unitPrice", 1000.0D, "amount", 2000),
                        Map.of("itemName", "酒店", "amount", 1000, "memo", "已核实")
                )),
                FieldPermissionMode.REJECT);
        List<Map<String, Object>> validRows = (List<Map<String, Object>>) validMerged.get("items");
        assertThat(validRows).hasSize(2);
        assertThat(validRows.get(0)).doesNotContainKey("memo");
        assertThat((BigDecimal) validRows.get(0).get("unitPrice")).isEqualByComparingTo("1000.00");
        assertThat(validRows.get(1).get("unitPrice")).isEqualTo(500);
        assertThat(validRows.get(1).get("memo")).isEqualTo("已核实");

        // 2. 拒绝把 String("1000") 误判等于 Number(1000)
        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "approve_node", existing,
                Map.of("items", List.of(
                        Map.of("itemName", "机票", "unitPrice", "1000.00", "amount", 2000),
                        Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000)
                )),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        // 3. 修改既有行 READONLY 子列：REJECT 抛 65022，IGNORE 静默剥离并回填原行值
        Map<String, Object> tamperedDelta = Map.of("items", List.of(
                Map.of("itemName", "机票", "unitPrice", 0.01, "amount", 2000),
                Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000)
        ));
        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "approve_node", existing, tamperedDelta, FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        Map<String, Object> ignoredMerged = guard.applyAndValidate(
                version, "approve_node", existing, tamperedDelta, FieldPermissionMode.IGNORE);
        List<Map<String, Object>> ignoredRows = (List<Map<String, Object>>) ignoredMerged.get("items");
        assertThat((BigDecimal) ignoredRows.get(0).get("unitPrice")).isEqualByComparingTo("1000.00");

        // 4. 删除第 0 行导致第 1 行错位（500 != 1000）按索引对齐拦截或恢复原值
        Map<String, Object> deleteFirstRow = Map.of("items", List.of(
                Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000)
        ));
        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "approve_node", existing, deleteFirstRow, FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldPreventHiddenOracleSideChannelAndGuardNewRows() {
        FieldPermissionGuard guard = new FieldPermissionGuard();
        ProcessDefinitionVersion version = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("audit_node", Map.of(
                        "items.unitPrice", FieldPermission.READONLY,
                        "items.secretNote", FieldPermission.HIDDEN,
                        "items.amount", FieldPermission.REQUIRED
                )))
                .build();

        Map<String, Object> existing = Map.of("items", List.of(
                Map.of("itemName", "服务器", "unitPrice", 8000, "amount", 8000, "secretNote", "底价6500")
        ));

        // 1. HIDDEN 防猜值侧信道：既有行即便提交完全相同的原值（或 null）也必须抛 65022
        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "audit_node", existing,
                Map.of("items", List.of(Map.of("itemName", "服务器", "amount", 8000, "secretNote", "底价6500"))),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        Map<String, Object> nullHiddenRow = new LinkedHashMap<>();
        nullHiddenRow.put("itemName", "服务器");
        nullHiddenRow.put("amount", 8000);
        nullHiddenRow.put("secretNote", null);
        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "audit_node", existing,
                Map.of("items", List.of(nullHiddenRow)),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        // IGNORE 模式下剥离篡改/猜值的 secretNote 并回填既有原值
        Map<String, Object> ignoredExisting = guard.applyAndValidate(
                version, "audit_node", existing,
                Map.of("items", List.of(Map.of("itemName", "服务器", "amount", 8000, "secretNote", "猜错"))),
                FieldPermissionMode.IGNORE);
        List<Map<String, Object>> ignoredRows = (List<Map<String, Object>>) ignoredExisting.get("items");
        assertThat(ignoredRows.get(0)).containsEntry("secretNote", "底价6500");

        // 2. 新增行携带 READONLY 空占位 (null / "") 放行并剥离；携带 0 / false 真实值拦截
        Map<String, Object> newRowPlaceholder = new LinkedHashMap<>();
        newRowPlaceholder.put("itemName", "配件");
        newRowPlaceholder.put("unitPrice", null);
        newRowPlaceholder.put("amount", 300);

        Map<String, Object> newRowBlank = new LinkedHashMap<>();
        newRowBlank.put("itemName", "线材");
        newRowBlank.put("unitPrice", "  ");
        newRowBlank.put("amount", 100);

        Map<String, Object> mergedWithPlaceholders = guard.applyAndValidate(
                version, "audit_node", existing,
                Map.of("items", List.of(
                        Map.of("itemName", "服务器", "amount", 8000),
                        newRowPlaceholder,
                        newRowBlank
                )),
                FieldPermissionMode.REJECT);
        List<Map<String, Object>> mergedList = (List<Map<String, Object>>) mergedWithPlaceholders.get("items");
        assertThat(mergedList).hasSize(3);
        assertThat(mergedList.get(0)).containsEntry("secretNote", "底价6500").containsEntry("unitPrice", 8000);
        assertThat(mergedList.get(1)).doesNotContainKey("unitPrice");
        assertThat(mergedList.get(2)).doesNotContainKey("unitPrice");

        for (Object forbiddenNewVal : List.of(0, false, 120)) {
            assertThatThrownBy(() -> guard.applyAndValidate(
                    version, "audit_node", existing,
                    Map.of("items", List.of(
                            Map.of("itemName", "服务器", "amount", 8000),
                            Map.of("itemName", "配件", "unitPrice", forbiddenNewVal, "amount", 300)
                    )),
                    FieldPermissionMode.REJECT))
                    .isInstanceOf(WorkflowException.class)
                    .extracting(ex -> ((WorkflowException) ex).getCode())
                    .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());
        }

        // 新增行出现 HIDDEN 键（哪怕 null）立即拦截
        Map<String, Object> newRowWithHiddenNull = new LinkedHashMap<>();
        newRowWithHiddenNull.put("itemName", "配件");
        newRowWithHiddenNull.put("amount", 300);
        newRowWithHiddenNull.put("secretNote", null);
        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "audit_node", existing,
                Map.of("items", List.of(
                        Map.of("itemName", "服务器", "amount", 8000),
                        newRowWithHiddenNull
                )),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        // IGNORE 模式下新增行携带 0 与 secretNote 均被剥离
        Map<String, Object> ignoredNewRow = guard.applyAndValidate(
                version, "audit_node", existing,
                Map.of("items", List.of(
                        Map.of("itemName", "服务器", "amount", 8000),
                        Map.of("itemName", "配件", "unitPrice", 0, "secretNote", "hack", "amount", 300)
                )),
                FieldPermissionMode.IGNORE);
        List<Map<String, Object>> ignoredNewRows = (List<Map<String, Object>>) ignoredNewRow.get("items");
        assertThat(ignoredNewRows.get(1)).doesNotContainKeys("unitPrice", "secretNote");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldSupportNestedMapPatchMergeAndRequiredBoundaries() {
        FieldPermissionGuard guard = new FieldPermissionGuard();
        ProcessDefinitionVersion version = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("step", Map.of(
                        "detail.amount", FieldPermission.READONLY,
                        "detail.secretTag", FieldPermission.HIDDEN,
                        "detail.reason", FieldPermission.REQUIRED,
                        "items.amount", FieldPermission.REQUIRED
                )))
                .build();

        // 1. 嵌套 Map 遵循 Patch 增量合并（未提及的 EDITABLE 与受保护字段全部保留）
        Map<String, Object> existing = Map.of(
                "detail", Map.of("amount", 500, "secretTag", "VIP", "reason", "旧事由", "note", "未改动备注")
        );
        Map<String, Object> patched = guard.applyAndValidate(
                version, "step", existing,
                Map.of("detail", Map.of("reason", "新事由", "amount", 500.0)),
                FieldPermissionMode.REJECT);
        Map<String, Object> detail = (Map<String, Object>) patched.get("detail");
        assertThat(detail).containsEntry("reason", "新事由")
                .containsEntry("note", "未改动备注")
                .containsEntry("secretTag", "VIP")
                .containsEntry("amount", 500);

        // 嵌套 Map 修改 READONLY 或传 HIDDEN 被拒
        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "step", existing,
                Map.of("detail", Map.of("amount", 600)),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "step", existing,
                Map.of("detail", Map.of("secretTag", "VIP")),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        // 2. 无 Schema 边界：空 List / 空 Map / null 不单独报错；非空缺失必报 65023
        Map<String, Object> emptyPassed = guard.applyAndValidate(
                version, "step",
                Map.of("detail", Map.of(), "items", List.of()),
                Collections.emptyMap(),
                FieldPermissionMode.REJECT);
        assertThat(emptyPassed).containsKeys("detail", "items");

        assertThatThrownBy(() -> guard.applyAndValidate(
                version, "step",
                Map.of("detail", Map.of("amount", 100), "items", List.of(Map.of("itemName", "缺金额"))),
                Collections.emptyMap(),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());

        // 顶层同时声明 REQUIRED 且集合为空时由顶层拦截 65023
        ProcessDefinitionVersion topRequiredVer = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("step", Map.of(
                        "items", FieldPermission.REQUIRED,
                        "items.amount", FieldPermission.REQUIRED
                )))
                .build();
        assertThatThrownBy(() -> guard.applyAndValidate(
                topRequiredVer, "step",
                Map.of("items", List.of()),
                Collections.emptyMap(),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldEnforceTopLevelPrecedenceTypeConfusionAndMalformedKeys() {
        FieldPermissionGuard guard = new FieldPermissionGuard();

        // 1. 顶层 READONLY 优先于子列 EDITABLE 与 REQUIRED，防止死锁
        ProcessDefinitionVersion topReadonlyVer = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("lock_node", Map.of(
                        "items", FieldPermission.READONLY,
                        "items.remark", FieldPermission.EDITABLE,
                        "items.amount", FieldPermission.REQUIRED
                )))
                .build();
        Map<String, Object> existingMissingChild = Map.of("items", List.of(Map.of("remark", "初始")));
        Map<String, Object> okWhenTopReadonly = guard.applyAndValidate(
                topReadonlyVer, "lock_node", existingMissingChild, Collections.emptyMap(), FieldPermissionMode.REJECT);
        assertThat(okWhenTopReadonly.get("items")).isEqualTo(List.of(Map.of("remark", "初始")));

        assertThatThrownBy(() -> guard.applyAndValidate(
                topReadonlyVer, "lock_node", existingMissingChild,
                Map.of("items", List.of(Map.of("remark", "篡改"))),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        // 2. 容器类型混淆攻击（标量覆写、非空受保护容器置 null、List 含非 Map 元素、反向容器）
        ProcessDefinitionVersion protectedVer = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("guard", Map.of(
                        "items.unitPrice", FieldPermission.READONLY,
                        "detail.secret", FieldPermission.HIDDEN,
                        "reqItems.amount", FieldPermission.REQUIRED
                )))
                .build();
        Map<String, Object> nonEmptyExisting = Map.of(
                "items", List.of(Map.of("unitPrice", 100)),
                "detail", Map.of("secret", "S")
        );

        Map<String, Object> nullifyItems = new LinkedHashMap<>();
        nullifyItems.put("items", null);
        List<Map<String, Object>> confusionPayloads = List.of(
                nullifyItems,
                Map.of("items", "scalar_hack"),
                Map.of("items", Map.of("unitPrice", 200)),
                Map.of("items", Arrays.asList((Object) null)),
                Map.of("detail", List.of(Map.of("secret", "x")))
        );
        for (Map<String, Object> badPayload : confusionPayloads) {
            assertThatThrownBy(() -> guard.applyAndValidate(
                    protectedVer, "guard", nonEmptyExisting, badPayload, FieldPermissionMode.REJECT))
                    .isInstanceOf(WorkflowException.class)
                    .extracting(ex -> ((WorkflowException) ex).getCode())
                    .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

            // IGNORE 模式下保留原有受保护数据
            Map<String, Object> preserved = guard.applyAndValidate(
                    protectedVer, "guard", nonEmptyExisting, badPayload, FieldPermissionMode.IGNORE);
            assertThat(((List<Map<String, Object>>) preserved.get("items")).get(0)).containsEntry("unitPrice", 100);
            assertThat((Map<String, Object>) preserved.get("detail")).containsEntry("secret", "S");
        }

        // 仅含 REQUIRED 子列时提交标量或非 Map 行元素报 65023
        assertThatThrownBy(() -> guard.applyAndValidate(
                protectedVer, "guard", nonEmptyExisting,
                Map.of("reqItems", "not_a_list"), FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());

        assertThatThrownBy(() -> guard.applyAndValidate(
                protectedVer, "guard", nonEmptyExisting,
                Map.of("reqItems", Arrays.asList("bad_elem")), FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());

        // 3. 3+ 级与畸形点键回退字面量匹配，顶层字面量含点键向后兼容
        ProcessDefinitionVersion literalKeyVer = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("lit", Map.of(
                        "a.b.c", FieldPermission.READONLY,
                        ".leading", FieldPermission.REQUIRED,
                        "trailing.", FieldPermission.REQUIRED,
                        "flat.key", FieldPermission.REQUIRED
                )))
                .build();
        assertThatThrownBy(() -> guard.applyAndValidate(
                literalKeyVer, "lit", Map.of(), Map.of("a.b.c", 1), FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());
        assertThatThrownBy(() -> guard.applyAndValidate(
                literalKeyVer, "lit", Map.of(), Map.of(".leading", "ok"), FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());
        assertThatThrownBy(() -> guard.applyAndValidate(
                literalKeyVer, "lit", Map.of(), Map.of(".leading", "ok", "trailing.", "ok", "flat.key", "  "),
                FieldPermissionMode.REJECT))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());
        Map<String, Object> literalOk = guard.applyAndValidate(
                literalKeyVer, "lit", Map.of(), Map.of(".leading", "ok", "trailing.", "ok", "flat.key", "yes"),
                FieldPermissionMode.REJECT);
        assertThat(literalOk).containsEntry("flat.key", "yes");
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldNonDestructivelyStripHiddenFieldsAcrossTopCollectionAndNestedMap() {
        FieldPermissionGuard guard = new FieldPermissionGuard();
        Map<String, FieldPermission> perms = Map.of(
                "topSecret", FieldPermission.HIDDEN,
                "secretGroup", FieldPermission.HIDDEN,
                "items.secretCost", FieldPermission.HIDDEN,
                "items.unitPrice", FieldPermission.READONLY,
                "detail.internalTag", FieldPermission.HIDDEN
        );
        ProcessDefinitionVersion version = ProcessDefinitionVersion.builder()
                .fieldPermissions(Map.of("node_view", perms))
                .build();

        // 使用不可变 Map.of / List.of 构造入参，验证非破坏性与不可变容器兼容性
        Map<String, Object> immutableForm = Map.of(
                "topSecret", "TOP",
                "secretGroup", Map.of("a", 1),
                "amount", 5000,
                "items", List.of(
                        Map.of("name", "显示器", "unitPrice", 2000, "secretCost", 1300),
                        Map.of("name", "主机", "unitPrice", 3000, "secretCost", 2100)
                ),
                "detail", Map.of("purpose", "办公", "internalTag", "CONFIDENTIAL")
        );

        Map<String, Object> stripped = guard.stripHiddenFields(version, "node_view", immutableForm);
        assertThat(stripped).doesNotContainKeys("topSecret", "secretGroup");
        assertThat(stripped).containsEntry("amount", 5000);
        List<Map<String, Object>> strippedItems = (List<Map<String, Object>>) stripped.get("items");
        assertThat(strippedItems).hasSize(2);
        assertThat(strippedItems.get(0)).containsEntry("unitPrice", 2000).doesNotContainKey("secretCost");
        assertThat(strippedItems.get(1)).containsEntry("unitPrice", 3000).doesNotContainKey("secretCost");
        assertThat((Map<String, Object>) stripped.get("detail"))
                .containsEntry("purpose", "办公")
                .doesNotContainKey("internalTag");

        // 原入参 100% 保持原样未被篡改
        assertThat(immutableForm).containsKey("topSecret");
        assertThat(((List<Map<String, Object>>) immutableForm.get("items")).get(0)).containsKey("secretCost");

        // 空输入与重载验证
        assertThat(guard.stripHiddenFields(perms, null)).isEmpty();
        assertThat(guard.stripHiddenFields(Collections.emptyMap(), immutableForm))
                .containsEntry("topSecret", "TOP")
                .isNotSameAs(immutableForm);
    }
}
