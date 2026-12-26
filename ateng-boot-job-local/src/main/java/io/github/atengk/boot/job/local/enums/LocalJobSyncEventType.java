package io.github.atengk.boot.job.local.enums;

/**
 * 轻量集群动态同步广播事件类型枚举
 *
 * @author Ateng
 * @since 2026-12-07
 */
public enum LocalJobSyncEventType {

    /**
     * 暂停受管定时任务周期调度
     */
    PAUSE,

    /**
     * 恢复受管定时任务周期调度
     */
    RESUME,

    /**
     * 动态更新任务 Cron 调度表达式
     */
    UPDATE_CRON,

    /**
     * 动态更新任务固定频率调度周期
     */
    UPDATE_FIXED_RATE,

    /**
     * 动态更新任务固定延迟调度周期
     */
    UPDATE_FIXED_DELAY,

    /**
     * 注销并移除受管定时任务
     */
    REMOVE,

    /**
     * 按任务名称重建并重新加载动态受管任务
     */
    RELOAD,

    /**
     * 协作式取消并中断正在运行的在途受管任务实例（瞬态止血指令，不落元数据仓储）
     */
    INTERRUPT
}
