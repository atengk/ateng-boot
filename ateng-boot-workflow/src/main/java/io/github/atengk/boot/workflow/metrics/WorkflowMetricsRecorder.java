package io.github.atengk.boot.workflow.metrics;

import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;

/**
 * 工作流引擎低基数度量指标记录器 SPI
 * <p>
 * 接口定义刻意保持零 Micrometer 类引用，保障缺省指标组件环境下的物理类加载安全；
 * 容器无 {@code MeterRegistry} 或关闭指标采集时平滑回退为 {@link #noop()}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface WorkflowMetricsRecorder {

    /**
     * 记录流程实例发起次数
     */
    void recordInstanceStarted();

    /**
     * 记录流程实例抵达终态次数
     *
     * @param finalStatus 实例终态
     */
    void recordInstanceCompleted(ProcessInstanceStatus finalStatus);

    /**
     * 记录任务或实例关键流转动作次数
     *
     * @param actionType 动作类型
     */
    void recordTaskAction(WorkflowActionType actionType);

    /**
     * 记录实例并发锁获取冲突/超时次数
     */
    void recordLockConflict();

    /**
     * 返回空操作（No-Op）度量指标记录器兜底实例
     *
     * @return 空操作记录器
     */
    static WorkflowMetricsRecorder noop() {
        return NoopWorkflowMetricsRecorder.INSTANCE;
    }

    /**
     * 无副作用兜底空实现
     */
    final class NoopWorkflowMetricsRecorder implements WorkflowMetricsRecorder {

        private static final NoopWorkflowMetricsRecorder INSTANCE = new NoopWorkflowMetricsRecorder();

        private NoopWorkflowMetricsRecorder() {
        }

        @Override
        public void recordInstanceStarted() {
        }

        @Override
        public void recordInstanceCompleted(ProcessInstanceStatus finalStatus) {
        }

        @Override
        public void recordTaskAction(WorkflowActionType actionType) {
        }

        @Override
        public void recordLockConflict() {
        }
    }
}
