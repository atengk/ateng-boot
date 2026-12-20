package io.github.atengk.boot.sample.workflow.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 低基数 Micrometer 工作流监控指标快照视图
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkflowMetricsSnapshotVO implements Serializable {

    private static final long serialVersionUID = 1L;

    private boolean meterRegistryPresent;
    private double instancesStarted;
    private double lockConflicts;
    @Builder.Default
    private Map<String, Double> completedByStatus = new LinkedHashMap<>();
    @Builder.Default
    private Map<String, Double> actionsByType = new LinkedHashMap<>();
}
