package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 事务提交后异步留痕与异常回滚零幻影对照请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class TransactionalAuditRequest {

    /**
     * 员工主键 ID
     */
    @NotBlank(message = "员工主键不能为空")
    private String employeeId = "EMP-TX-01";

    /**
     * 变更后姓名
     */
    @NotBlank(message = "新姓名不能为空")
    private String newName = "陈晓（事务验证）";

    /**
     * 变更后部门编码
     */
    @NotBlank(message = "新部门编码不能为空")
    private String newDeptCode = "D002";

    /**
     * 是否在 diffAndRecord 调用之后主动抛出运行时异常触发事务回滚
     */
    private boolean simulateRollback = false;
}
