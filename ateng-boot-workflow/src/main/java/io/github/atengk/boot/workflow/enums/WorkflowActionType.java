package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 审批全生命周期操作审计动作类型枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum WorkflowActionType implements IBaseEnum<String> {

    START("START", "发起提交"),
    RESUBMIT("RESUBMIT", "发起人重提"),
    APPROVE("APPROVE", "同意"),
    REJECT("REJECT", "驳回终止"),
    RETURN("RETURN", "退回"),
    TRANSFER("TRANSFER", "转办"),
    WITHDRAW("WITHDRAW", "发起人撤回"),
    CC("CC", "抄送"),
    ADMIN_REASSIGN("ADMIN_REASSIGN", "管理员改派"),
    ADMIN_TERMINATE("ADMIN_TERMINATE", "管理员强终"),
    AUTO_PASS("AUTO_PASS", "空审批人自动通过"),
    AUTO_REJECT("AUTO_REJECT", "空审批人自动驳回"),
    SERVICE_EXEC("SERVICE_EXEC", "自动服务节点执行"),
    SYSTEM_CANCEL("SYSTEM_CANCEL", "系统取消");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static WorkflowActionType fromCode(String code) {
        return EnumUtil.fromCode(WorkflowActionType.class, code).orElse(null);
    }
}
