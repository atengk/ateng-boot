package io.github.atengk.boot.job.local.alert;

import java.time.Duration;
import java.time.Instant;

/**
 * 任务告警防风暴状态存储扩展 SPI
 * <p>
 * 支撑单机内存与多实例共享（如 Redis Lua 原子状态机）两种模式，
 * 使同一任务在微服务多实例或定时轮转故障期间避免告警轰炸，并保障故障自愈通知在集群内仅唯一发出一次。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public interface JobAlertStateStore {

    /**
     * 记录一次任务失败事件，并原子判定本次告警应当采取的动作
     *
     * @param jobName       任务名称
     * @param now           当前故障发生时间
     * @param silenceWindow 滑动静默窗口时长
     * @param errorMsg      本次异常消息摘要
     * @param throwable     本次异常堆栈对象（可空，仅内存存储保留引用）
     * @param traceId       链路追踪号
     * @return 原子判定后的告警动作决策快照
     */
    AlertDecision recordFailure(String jobName,
                                Instant now,
                                Duration silenceWindow,
                                String errorMsg,
                                Throwable throwable,
                                String traceId);

    /**
     * 任务成功恢复时原子消费并清理故障状态（仅允许单个调用方拿到非空恢复快照）
     *
     * @param jobName 任务名称
     * @return 若存在活跃故障状态则返回恢复前聚合快照，否则返回 {@code null}
     */
    RecoverySnapshot clearOnSuccess(String jobName);

    /**
     * 获取指定任务当前的故障抑制状态快照（健康状态返回 {@code null}）
     *
     * @param jobName 任务名称
     * @return 状态快照或 {@code null}
     */
    AntiStormJobAlertAggregator.JobAlertState getState(String jobName);

    /**
     * 强制重置指定任务的故障抑制状态
     *
     * @param jobName 任务名称
     */
    void reset(String jobName);

    /**
     * 清空本地可控范围的告警抑制状态
     */
    void clearAll();

    /**
     * 获取当前状态存储驱动名称标识（如 {@code LOCAL} / {@code REDIS} / {@code CUSTOM}）
     *
     * @return 驱动名称标识
     */
    default String getStoreName() {
        return "CUSTOM";
    }

    /**
     * 单次故障记录的防风暴原子决策动作
     */
    enum AlertAction {
        /**
         * 健康态转入故障态，首次故障立即发送告警
         */
        FIRST_STRIKE,
        /**
         * 持续故障跨过静默窗口期，发送阶段累计聚合提醒
         */
        PERIODIC_SUMMARY,
        /**
         * 处于静默窗口期内，抑制本次重复告警
         */
        SUPPRESSED
    }

    /**
     * 原子故障上报决策结果快照
     *
     * @param action           决策动作
     * @param failureCount     累计连续故障次数
     * @param firstFailureTime 首次故障时间
     * @param lastFailureTime  最近一次故障时间
     * @param lastAlertTime    最近一次实际放行告警时间
     * @param latestErrorMsg   最新错误消息
     * @param latestTraceId    最新链路追踪号
     */
    record AlertDecision(
            AlertAction action,
            int failureCount,
            Instant firstFailureTime,
            Instant lastFailureTime,
            Instant lastAlertTime,
            String latestErrorMsg,
            String latestTraceId
    ) {
    }

    /**
     * 故障自愈清理时原子摘取的故障摘要快照
     *
     * @param jobName          任务名称
     * @param firstFailureTime 首次故障时间
     * @param lastFailureTime  最近一次故障时间
     * @param lastAlertTime    最近一次告警放行时间
     * @param failureCount     故障期间累计异常总次数
     * @param latestErrorMsg   最后一条异常信息
     * @param latestTraceId    最后一次故障链路号
     */
    record RecoverySnapshot(
            String jobName,
            Instant firstFailureTime,
            Instant lastFailureTime,
            Instant lastAlertTime,
            int failureCount,
            String latestErrorMsg,
            String latestTraceId
    ) {
    }
}
