package io.github.atengk.boot.workflow.model.graph;

import io.github.atengk.boot.workflow.enums.AndSignRejectPolicy;
import io.github.atengk.boot.workflow.enums.AndSignThresholdType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 多人会签阈值与否决策略配置模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AndSignConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 会签通过阈值类型（默认 ALL 全票通过）
     */
    @Builder.Default
    private AndSignThresholdType thresholdType = AndSignThresholdType.ALL;

    /**
     * 阈值数值（PERCENTAGE 时取值 1~100；COUNT 时取值 >= 1；ALL 时忽略）
     */
    private Integer thresholdValue;

    /**
     * 会签否决触发策略（默认 IMPOSSIBLE_TO_PASS）
     */
    @Builder.Default
    private AndSignRejectPolicy rejectPolicy = AndSignRejectPolicy.IMPOSSIBLE_TO_PASS;
}
