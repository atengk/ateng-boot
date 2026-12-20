package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.workflow.enums.AssigneeType;

import java.util.List;

/**
 * 与具体业务组织表解耦的节点审批人与抄送人解析 SPI
 * <p>
 * 引擎默认原生求解 USERS / STARTER / FORM_FIELD / STARTER_SELECT；
 * 上层可通过实现本 SPI 求解 ROLES / DEPT_LEADER / REPORT_LINE / CUSTOM，
 * 或覆写 {@link #supports(AssigneeType)} 接管任意内置选人类型。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface WorkflowAssigneeResolver {

    /**
     * 声明是否显式接管（覆写）指定的内置选人类型（默认 false）
     *
     * @param assigneeType 选人类型
     * @return true 表示强制委派当前解析器处理该类型
     */
    default boolean supports(AssigneeType assigneeType) {
        return false;
    }

    /**
     * 解析当前节点所需的目标用户标识集合
     *
     * @param context 选人解析上下文
     * @return 有序用户标识列表（无匹配时返回空列表）
     */
    List<String> resolve(AssigneeResolveContext context);
}
