package io.github.atengk.boot.sample.workflow.vo;

import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 费用报销预设工作流一键初始化与发布结果视图
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExpenseFlowBootstrapVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 流程主模板详情
     */
    private ProcessDefinitionVO definition;

    /**
     * 最新发布的不可变版本快照详情
     */
    private ProcessDefinitionVersionVO publishedVersion;
}
