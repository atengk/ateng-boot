package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.auditdiff.enums.DiffScanMode;

/**
 * 员工简介 Java Record 领域模型（演示原生 Record 支持与 ANNOTATED_ONLY 扫描模式）
 *
 * @param employeeNo  员工工号（未标注 @DiffField，在 ANNOTATED_ONLY 模式下自动排除）
 * @param displayName 显示名称
 * @param bio         个人简介
 * @author Ateng
 * @since 2026-12-14
 */
@DiffObject(bizType = "EMPLOYEE_BRIEF", name = "员工摘要", scanMode = DiffScanMode.ANNOTATED_ONLY)
public record EmployeeBriefRecord(
        String employeeNo,
        @DiffField(label = "显示名", order = 1) String displayName,
        @DiffField(label = "个性签名", order = 2) String bio
) {
}
