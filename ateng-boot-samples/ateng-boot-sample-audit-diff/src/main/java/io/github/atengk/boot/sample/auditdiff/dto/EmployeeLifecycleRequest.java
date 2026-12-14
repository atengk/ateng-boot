package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 员工档案单边创建或删除审计请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class EmployeeLifecycleRequest {

    /**
     * 员工主键 ID
     */
    @NotBlank(message = "员工主键不能为空")
    private String employeeId = "EMP-2002";

    /**
     * 员工姓名
     */
    @NotBlank(message = "员工姓名不能为空")
    private String name = "王磊";

    /**
     * 所属部门编码
     */
    @NotBlank(message = "部门编码不能为空")
    private String deptCode = "D001";

    /**
     * 手机号
     */
    @NotBlank(message = "手机号不能为空")
    private String mobile = "13700008888";

    /**
     * 是否模拟删除（false 表示新增 INSERT 单边展开，true 表示删除 DELETE 单边展开）
     */
    private boolean deleteMode = false;
}
