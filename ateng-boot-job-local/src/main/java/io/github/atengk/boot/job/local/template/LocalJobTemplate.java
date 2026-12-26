package io.github.atengk.boot.job.local.template;

import io.github.atengk.boot.job.local.handler.JobHandler;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.model.LocalJobRuntimeInfo;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 单机定时任务统一操作门面接口
 * <p>
 * 提供对单机受管任务的动态增删、启停、周期变更、手动触发与状态巡检等完备对称操作。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
public interface LocalJobTemplate {

    /**
     * 暂停指定任务的周期性调度
     *
     * @param jobName 任务名称
     * @return 是否暂停成功（任务不存在返回 false）
     */
    boolean pause(String jobName);

    /**
     * 恢复指定任务的周期性调度
     *
     * @param jobName 任务名称
     * @return 是否恢复成功（任务不存在或未处于 PAUSED 状态返回 false）
     */
    boolean resume(String jobName);

    /**
     * 手动立即触发执行一次指定任务（无传参）
     *
     * @param jobName 任务名称
     * @return 执行产物结果
     */
    default JobResult trigger(String jobName) {
        return trigger(jobName, Collections.emptyMap());
    }

    /**
     * 手动立即触发执行一次指定任务（携带自定义业务参数）
     *
     * @param jobName 任务名称
     * @param params  本次调度的自定义业务参数
     * @return 执行产物结果
     */
    JobResult trigger(String jobName, Map<String, Object> params);

    /**
     * 异步触发执行一次指定任务（无传参）
     *
     * @param jobName 任务名称
     * @return 异步执行结果 Future（任务不存在时返回已完成失败结果）
     */
    default CompletableFuture<JobResult> triggerAsync(String jobName) {
        return triggerAsync(jobName, Collections.emptyMap());
    }

    /**
     * 异步触发执行一次指定任务（携带自定义业务参数，委托受管 Worker 池并完整透传四维上下文）
     *
     * @param jobName 任务名称
     * @param params  本次调度的自定义业务参数
     * @return 异步执行结果 Future（Worker 满队拒绝时同步抛出 TaskRejectedException）
     */
    CompletableFuture<JobResult> triggerAsync(String jobName, Map<String, Object> params);

    /**
     * 获取当前定时任务引擎节点的统一运行态自省快照
     *
     * @return 节点运行态快照对象
     */
    LocalJobRuntimeInfo getRuntimeInfo();

    /**
     * 动态修改指定任务的 Cron 周期表达式并立即重新调度
     *
     * @param jobName        任务名称
     * @param cronExpression 新的标准 Cron 表达式
     * @return 是否更新并重新调度成功
     */
    boolean updateCron(String jobName, String cronExpression);

    /**
     * 动态修改指定任务的固定频率调度周期并立即重新调度
     *
     * @param jobName      任务名称
     * @param newFixedRate 新的固定频率时长
     * @return 是否更新并重新调度成功
     */
    boolean updateFixedRate(String jobName, Duration newFixedRate);

    /**
     * 动态修改指定任务的固定延迟调度周期并立即重新调度
     *
     * @param jobName       任务名称
     * @param newFixedDelay 新的固定延迟时长
     * @return 是否更新并重新调度成功
     */
    boolean updateFixedDelay(String jobName, Duration newFixedDelay);

    /**
     * 编程式注册一个受管任务
     *
     * @param definition 任务定义元数据
     * @param handler    任务执行处理器
     * @return 是否注册成功
     */
    boolean register(JobDefinition definition, JobHandler handler);

    /**
     * 极简便捷注册一个 Cron 任务
     *
     * @param jobName  任务名称
     * @param cron     Cron 表达式
     * @param runnable 任务逻辑
     * @return 是否注册成功
     */
    boolean registerCron(String jobName, String cron, Runnable runnable);

    /**
     * 极简便捷注册一个固定频率调度任务
     *
     * @param jobName   任务名称
     * @param fixedRate 固定频率时长
     * @param runnable  任务逻辑
     * @return 是否注册成功
     */
    boolean registerFixedRate(String jobName, Duration fixedRate, Runnable runnable);

    /**
     * 极简便捷注册一个固定延迟调度任务
     *
     * @param jobName    任务名称
     * @param fixedDelay 固定延迟时长
     * @param runnable   任务逻辑
     * @return 是否注册成功
     */
    boolean registerFixedDelay(String jobName, Duration fixedDelay, Runnable runnable);

    /**
     * 极简便捷注册一个纯手动触发任务（不挂载周期调度，仅通过 {@link #trigger} / {@link #triggerAsync} 或 Actuator 手动执行）
     *
     * @param jobName  任务名称
     * @param runnable 任务逻辑
     * @return 是否注册成功
     */
    default boolean registerManual(String jobName, Runnable runnable) {
        if (runnable == null) {
            throw new IllegalArgumentException("runnable must not be null");
        }
        return registerManual(jobName, context -> {
            runnable.run();
            return null;
        });
    }

    /**
     * 极简便捷注册一个纯手动触发任务（支持注入 {@link io.github.atengk.boot.job.local.model.JobContext} 与返回自定义产物）
     *
     * @param jobName 任务名称
     * @param handler 任务执行处理器
     * @return 是否注册成功
     */
    default boolean registerManual(String jobName, JobHandler handler) {
        JobDefinition definition = JobDefinition.builder()
                .jobName(jobName)
                .triggerType(io.github.atengk.boot.job.local.enums.TriggerType.MANUAL)
                .enabled(true)
                .build();
        return register(definition, handler);
    }

    /**
     * 协作式取消并主动中断指定任务当前正在运行中的全部在途执行实例（开启集群同步时自动向集群广播 {@code INTERRUPT} 止血指令）
     *
     * @param jobName 任务名称
     * @return 若任务存在且成功发出中断信号（本机存在活跃执行或已广播集群中断）返回 true，否则返回 false
     */
    default boolean interrupt(String jobName) {
        return false;
    }

    /**
     * 注销并移除指定任务
     *
     * @param jobName 任务名称
     * @return 是否成功注销并移除
     */
    boolean remove(String jobName);

    /**
     * 按任务名称显式触发本地动态任务重建并向集群广播 {@code RELOAD} 事件
     * <p>
     * 委托已注册的 {@code LocalJobDynamicReloadHandler} 重新装载定义与处理器；
     * 若回调返回空则自动注销并移除任务；未注册回调 Bean 时返回 false。
     * </p>
     *
     * @param jobName 任务名称
     * @return 是否成功重建或同步下线
     */
    default boolean reload(String jobName) {
        return false;
    }

    /**
     * 获取单个任务的运行时状态详情
     *
     * @param jobName 任务名称
     * @return 任务详情（不存在返回 null）
     */
    JobInfo getJob(String jobName);

    /**
     * 列出所有受管定时任务信息清单
     *
     * @return 任务信息列表（保证非 null 空安全）
     */
    List<JobInfo> listJobs();

    /**
     * 获取指定任务最近的执行历史记录清单
     *
     * @param jobName 任务名称
     * @param limit   最大查询条数
     * @return 执行审计记录列表（保证非 null 空安全）
     */
    List<JobExecutionRecord> listRecentLogs(String jobName, int limit);

    /**
     * 获取指定任务最近的执行历史记录清单（默认最多返回 100 条）
     *
     * @param jobName 任务名称
     * @return 执行审计记录列表（保证非 null 空安全）
     */
    default List<JobExecutionRecord> listRecentLogs(String jobName) {
        return listRecentLogs(jobName, 100);
    }

    /**
     * 判断指定任务是否存在于调度注册表中
     *
     * @param jobName 任务名称
     * @return 是否存在
     */
    boolean exists(String jobName);

    /**
     * 判断指定任务当前是否正在 Worker 线程池中处于活跃执行状态
     *
     * @param jobName 任务名称
     * @return 是否正在执行中
     */
    boolean isExecuting(String jobName);

    /**
     * 判断指定任务当前是否正处于集群互斥锁有效持有状态
     *
     * @param jobName 任务名称
     * @return 是否正被集群锁锁定
     */
    boolean isClusterLocked(String jobName);

    /**
     * 校验 Cron 表达式语法是否合法（标准 Spring 6 位 Cron 格式）
     *
     * @param cronExpression Cron 表达式文本
     * @return 是否合法
     */
    boolean isValidCron(String cronExpression);

    /**
     * 计算并预演指定 Cron 表达式从当前时间开始的未来 N 次触发时间列表
     *
     * @param cronExpression Cron 表达式文本
     * @param count          计算预演的未来触发次数（必须大于 0）
     * @return 按时间正序排列的未来触发时间列表（保证非 null，非法 Cron 或 count <= 0 时保底返回空列表）
     */
    default List<Instant> getNextExecutionTimes(String cronExpression, int count) {
        return getNextExecutionTimes(cronExpression, count, Instant.now());
    }

    /**
     * 计算并预演指定 Cron 表达式从指定起始时钟点开始的未来 N 次触发时间列表
     *
     * @param cronExpression Cron 表达式文本
     * @param count          计算预演的未来触发次数（必须大于 0）
     * @param fromTime       计算起始时钟点（若为 null 自动使用当前时间）
     * @return 按时间正序排列的未来触发时间列表（保证非 null，非法 Cron 或 count <= 0 时保底返回空列表）
     */
    List<Instant> getNextExecutionTimes(String cronExpression, int count, Instant fromTime);

    /**
     * 计算并预演指定 Cron 表达式在指定时区下从指定起始时钟点开始的未来 N 次触发时间列表
     *
     * @param cronExpression Cron 表达式文本
     * @param count          计算预演的未来触发次数（必须大于 0）
     * @param fromTime       计算起始时钟点（若为 null 自动使用当前时间）
     * @param zoneId         目标时区（为 null 时沿用引擎默认时区）
     * @return 按时间正序排列的未来触发时间列表（保证非 null，非法 Cron 或 count <= 0 时保底返回空列表）
     */
    default List<Instant> getNextExecutionTimes(String cronExpression, int count, Instant fromTime, ZoneId zoneId) {
        return getNextExecutionTimes(cronExpression, count, fromTime);
    }

    /**
     * 滚动清理超出指定保留时长的历史执行记录
     *
     * @param retentionDuration 最长保留时长
     * @return 实际清理的记录条数
     */
    int cleanExpiredLogs(Duration retentionDuration);
}
