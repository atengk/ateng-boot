package io.github.atengk.boot.workflow.model.graph;

import io.github.atengk.boot.workflow.enums.ConditionLogic;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 零反射结构化条件逻辑树组模型
 * 支持有限深度递归嵌套的 AND / OR / NOT 布尔组合
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConditionGroup implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 逻辑组合运算符（默认 AND）
     */
    @Builder.Default
    private ConditionLogic logic = ConditionLogic.AND;

    /**
     * 当前组内的原子条件规则列表
     */
    @Builder.Default
    private List<ConditionRule> rules = new ArrayList<>();

    /**
     * 嵌套子条件组列表
     */
    @Builder.Default
    private List<ConditionGroup> children = new ArrayList<>();
}
