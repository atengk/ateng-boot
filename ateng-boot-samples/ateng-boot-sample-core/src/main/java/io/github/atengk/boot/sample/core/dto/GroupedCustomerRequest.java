package io.github.atengk.boot.sample.core.dto;

import io.github.atengk.boot.core.validation.ValidationGroups;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Null;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 分组校验客户档案请求对象
 * 演示 {@link ValidationGroups.Create} 与 {@link ValidationGroups.Update} 在 Web 第一道防线的差异化约束
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroupedCustomerRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 客户主键（创建分组须为空，更新分组须非空）
     */
    @Null(groups = ValidationGroups.Create.class, message = "创建客户时主键 ID 必须为空")
    @NotNull(groups = ValidationGroups.Update.class, message = "更新客户时主键 ID 不能为空")
    private Long customerId;

    /**
     * 企业客户名称（所有分组均必填）
     */
    @NotBlank(message = "企业客户名称不能为空")
    private String customerName;
}
