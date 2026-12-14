package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffIgnore;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 员工档案主领域模型（演示类级标签、字典译文、Core PII 脱敏、BigDecimal 数值判等、局部日期格式、嵌套下钻及噪音排除）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "EMPLOYEE", name = "员工档案")
public class EmployeeProfile {

    /**
     * 主键标识
     */
    private String id;

    /**
     * 员工姓名
     */
    @DiffField(label = "姓名", order = 1)
    private String name;

    /**
     * 所属部门编码
     */
    @DiffField(label = "所属部门", dictType = "DEPT", order = 2)
    private String deptCode;

    /**
     * 绑定手机号（复用 Core @FieldSensitive 自动脱敏）
     */
    @FieldSensitive(SensitiveType.MOBILE_PHONE)
    @DiffField(label = "手机号", order = 3)
    private String mobile;

    /**
     * 月薪（自动按数值语义 BigDecimal.compareTo 判等）
     */
    @DiffField(label = "月薪", order = 4)
    private BigDecimal monthlySalary;

    /**
     * 入职日期（字段级自定义日期格式）
     */
    @DiffField(label = "入职日期", datePattern = "yyyy/MM/dd", order = 5)
    private LocalDate hireDate;

    /**
     * 办公地址嵌套对象（显式开启 nested=true 递归下钻）
     */
    @DiffField(label = "办公地址", nested = true, order = 6)
    private EmployeeAddress address;

    /**
     * 内部临时备注（@DiffIgnore 排除）
     */
    @DiffIgnore
    private String internalNote;

    /**
     * 更新时间（默认技术噪音字段基线自动排除）
     */
    private LocalDateTime updateTime;
}
