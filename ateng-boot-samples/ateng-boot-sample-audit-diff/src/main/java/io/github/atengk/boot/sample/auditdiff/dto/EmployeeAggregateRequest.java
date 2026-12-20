package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/**
 * 员工档案主子表多源聚合变更请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class EmployeeAggregateRequest {

    /**
     * 员工主键 ID
     */
    @NotBlank(message = "员工主键不能为空")
    private String employeeId = "EMP-1001";

    /**
     * 变更后姓名
     */
    @NotBlank(message = "员工姓名不能为空")
    private String newName = "张明（技术总监）";

    /**
     * 变更后部门编码（例如 D002）
     */
    @NotBlank(message = "所属部门编码不能为空")
    private String newDeptCode = "D002";

    /**
     * 变更后手机号（将自动触发防线 1 PII 脱敏）
     */
    @NotBlank(message = "手机号不能为空")
    private String newMobile = "13987654321";

    /**
     * 变更后月薪（用于验证 BigDecimal.compareTo 数值判等，如传入 15000.00 将忽略标度差异）
     */
    @NotNull(message = "月薪不能为空")
    @DecimalMin(value = "0.0", message = "月薪不能为负")
    private BigDecimal newSalary = new BigDecimal("18500.50");

    /**
     * 变更后办公城市
     */
    @NotBlank(message = "办公城市不能为空")
    private String newCity = "杭州";

    /**
     * 变更后分配角色编码列表（将通过 AuditDiffBuilder 聚合进同一条记录并用 ROLE 字典翻译）
     */
    @NotEmpty(message = "角色编码列表不能为空")
    private List<String> newRoleCodes = List.of("ADMIN", "AUDITOR");

    /**
     * 审批备注（可选，合入审计记录扩展元数据 extra）
     */
    private String approvalRemark = "年度晋升调薪与兼任审计权限";
}
