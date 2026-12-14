package io.github.atengk.boot.workflow.model.graph;

import io.github.atengk.boot.workflow.enums.FieldPermissionMode;
import io.github.atengk.boot.workflow.enums.WithdrawPolicy;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 流程定义全局治理策略配置模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessPolicy implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 发起人撤回权限策略（默认 BEFORE_FIRST_APPROVAL）
     */
    @Builder.Default
    private WithdrawPolicy withdrawPolicy = WithdrawPolicy.BEFORE_FIRST_APPROVAL;

    /**
     * 是否禁止同一租户、同一流程下重复发起同业务单据号（默认 false）
     */
    @Builder.Default
    private Boolean preventDuplicateActiveBusinessKey = Boolean.FALSE;

    /**
     * 流程级字段权限越权处置模式覆写（为 null 时回退全局配置）
     */
    private FieldPermissionMode fieldPermissionMode;
}
