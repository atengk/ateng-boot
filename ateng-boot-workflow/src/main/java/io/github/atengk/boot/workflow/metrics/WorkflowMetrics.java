package io.github.atengk.boot.workflow.metrics;

import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Objects;

/**
 * 基于 Micrometer 的低基数工作流引擎指标度量实现
 * <p>
 * 对外暴露计数器 {@value #INSTANCES_STARTED_METRIC}、{@value #INSTANCES_COMPLETED_METRIC}、
 * {@value #TASK_ACTIONS_METRIC} 与 {@value #LOCK_CONFLICTS_METRIC}；
 * 时序标签严格收敛于低基数枚举维度 {@value #TAG_STATUS} 与 {@value #TAG_ACTION}，
 * 严禁输出租户、实例或节点标识，防止指标基数爆炸。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class WorkflowMetrics implements WorkflowMetricsRecorder {

    /**
     * 流程实例发起总次数指标名
     */
    public static final String INSTANCES_STARTED_METRIC = "ateng.workflow.instances.started";

    /**
     * 流程实例归档完成总次数指标名
     */
    public static final String INSTANCES_COMPLETED_METRIC = "ateng.workflow.instances.completed";

    /**
     * 流程与任务关键流转动作总次数指标名
     */
    public static final String TASK_ACTIONS_METRIC = "ateng.workflow.tasks.actions";

    /**
     * 流程实例并发短锁冲突总次数指标名
     */
    public static final String LOCK_CONFLICTS_METRIC = "ateng.workflow.lock.conflicts";

    /**
     * 终态状态低基数标签键
     */
    public static final String TAG_STATUS = "status";

    /**
     * 流转动作低基数标签键
     */
    public static final String TAG_ACTION = "action";

    private final MeterRegistry meterRegistry;
    private final Counter instancesStartedCounter;
    private final Counter lockConflictsCounter;

    /**
     * 构造工作流低基数 Micrometer 指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心
     */
    public WorkflowMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
        this.instancesStartedCounter = Counter.builder(INSTANCES_STARTED_METRIC)
                .description("工作流实例发起次数统计")
                .register(meterRegistry);
        this.lockConflictsCounter = Counter.builder(LOCK_CONFLICTS_METRIC)
                .description("工作流实例并发锁冲突次数统计")
                .register(meterRegistry);
    }

    @Override
    public void recordInstanceStarted() {
        instancesStartedCounter.increment();
    }

    @Override
    public void recordInstanceCompleted(ProcessInstanceStatus finalStatus) {
        String statusTag = finalStatus != null ? finalStatus.getCode() : "UNKNOWN";
        Counter.builder(INSTANCES_COMPLETED_METRIC)
                .description("工作流实例归档完成次数统计")
                .tags(TAG_STATUS, statusTag)
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordTaskAction(WorkflowActionType actionType) {
        String actionTag = actionType != null ? actionType.getCode() : "UNKNOWN";
        Counter.builder(TASK_ACTIONS_METRIC)
                .description("工作流关键流转动作次数统计")
                .tags(TAG_ACTION, actionTag)
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordLockConflict() {
        lockConflictsCounter.increment();
    }
}
