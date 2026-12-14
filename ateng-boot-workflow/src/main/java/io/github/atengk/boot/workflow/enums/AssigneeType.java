package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 节点审批人与抄送人选人来源枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum AssigneeType implements IBaseEnum<String> {

    /**
     * 指定用户列表（引擎内置求解）
     */
    USERS("USERS", "指定用户"),

    /**
     * 流程发起人本人（引擎内置求解）
     */
    STARTER("STARTER", "发起人本人"),

    /**
     * 从业务表单字段读取用户标识（引擎内置求解）
     */
    FORM_FIELD("FORM_FIELD", "表单内选人"),

    /**
     * 发起人发起时按节点自选（引擎内置求解）
     */
    STARTER_SELECT("STARTER_SELECT", "发起人自选"),

    /**
     * 指定角色编码（委派给 WorkflowAssigneeResolver SPI）
     */
    ROLES("ROLES", "指定角色"),

    /**
     * 部门负责人（委派给 WorkflowAssigneeResolver SPI）
     */
    DEPT_LEADER("DEPT_LEADER", "部门负责人"),

    /**
     * 多级汇报线主管（委派给 WorkflowAssigneeResolver SPI）
     */
    REPORT_LINE("REPORT_LINE", "多级汇报线"),

    /**
     * 自定义选人规则（委派给 WorkflowAssigneeResolver SPI）
     */
    CUSTOM("CUSTOM", "自定义选人");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static AssigneeType fromCode(String code) {
        return EnumUtil.fromCode(AssigneeType.class, code).orElse(null);
    }
}
