package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 员工办公地址嵌套子对象模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EmployeeAddress {

    /**
     * 所在城市
     */
    @DiffField(label = "办公城市", order = 1)
    private String city;

    /**
     * 办公楼宇
     */
    @DiffField(label = "办公楼宇", order = 2)
    private String building;
}
