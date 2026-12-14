package io.github.atengk.boot.workflow.model.graph;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 流程定义只读干跑预检结果
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GraphValidationResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 是否全部校验通过
     */
    private boolean valid;

    /**
     * 结构化错误诊断列表（无问题时为空列表）
     */
    @Builder.Default
    private List<GraphValidationIssue> issues = new ArrayList<>();

    /**
     * 构建校验通过结果
     *
     * @return 通过结果
     */
    public static GraphValidationResult ok() {
        return new GraphValidationResult(true, Collections.emptyList());
    }

    /**
     * 构建包含问题的校验结果
     *
     * @param issues 错误列表
     * @return 校验结果
     */
    public static GraphValidationResult of(List<GraphValidationIssue> issues) {
        List<GraphValidationIssue> safe = issues == null ? Collections.emptyList() : List.copyOf(issues);
        return new GraphValidationResult(safe.isEmpty(), safe);
    }
}
