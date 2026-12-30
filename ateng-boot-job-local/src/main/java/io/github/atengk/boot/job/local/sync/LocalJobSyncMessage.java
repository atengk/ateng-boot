package io.github.atengk.boot.job.local.sync;

import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.Duration;

/**
 * 轻量集群动态同步事件消息载荷
 * <p>
 * 仅携带纯文本/数值控制协议字段，严禁序列化 {@code Trigger}、Lambda 或 {@code JobHandler} 实例。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString
public class LocalJobSyncMessage {

    /**
     * 广播发起节点唯一标识
     */
    private String sourceNodeId;

    /**
     * 同步事件类型
     */
    private LocalJobSyncEventType eventType;

    /**
     * 目标受管任务唯一标识名称
     */
    private String jobName;

    /**
     * 更新后的 Cron 表达式（仅 {@code UPDATE_CRON} 时携带）
     */
    private String cron;

    /**
     * 更新后的固定频率毫秒数（仅 {@code UPDATE_FIXED_RATE} 时携带）
     */
    private Long fixedRateMillis;

    /**
     * 更新后的固定延迟毫秒数（仅 {@code UPDATE_FIXED_DELAY} 时携带）
     */
    private Long fixedDelayMillis;

    /**
     * 事件生成时间戳（毫秒），用于无共享仓储场景拦截乱序旧消息
     */
    private long eventTimestamp;

    public static LocalJobSyncMessage ofPause(String sourceNodeId, String jobName) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.PAUSE)
                .jobName(jobName)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }

    public static LocalJobSyncMessage ofResume(String sourceNodeId, String jobName) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.RESUME)
                .jobName(jobName)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }

    public static LocalJobSyncMessage ofUpdateCron(String sourceNodeId, String jobName, String cron) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.UPDATE_CRON)
                .jobName(jobName)
                .cron(cron)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }

    public static LocalJobSyncMessage ofUpdateFixedRate(String sourceNodeId, String jobName, Duration fixedRate) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.UPDATE_FIXED_RATE)
                .jobName(jobName)
                .fixedRateMillis(fixedRate != null ? fixedRate.toMillis() : null)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }

    public static LocalJobSyncMessage ofUpdateFixedDelay(String sourceNodeId, String jobName, Duration fixedDelay) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.UPDATE_FIXED_DELAY)
                .jobName(jobName)
                .fixedDelayMillis(fixedDelay != null ? fixedDelay.toMillis() : null)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }

    public static LocalJobSyncMessage ofRemove(String sourceNodeId, String jobName) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.REMOVE)
                .jobName(jobName)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }

    public static LocalJobSyncMessage ofReload(String sourceNodeId, String jobName) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.RELOAD)
                .jobName(jobName)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }

    public static LocalJobSyncMessage ofInterrupt(String sourceNodeId, String jobName) {
        return LocalJobSyncMessage.builder()
                .sourceNodeId(sourceNodeId)
                .eventType(LocalJobSyncEventType.INTERRUPT)
                .jobName(jobName)
                .eventTimestamp(System.currentTimeMillis())
                .build();
    }
}
