package io.github.atengk.boot.job.local.event;

import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;

/**
 * 轻量集群动态同步观测事件
 * <p>
 * 直接继承 {@link ApplicationEvent}（与任务业务执行事件 {@link JobEvent} 隔离），
 * 记录跨节点广播发布、消费落地、自过滤/乱序忽略与异常失败状态，供 Micrometer 低基数指标统计使用。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Getter
public class JobClusterSyncEvent extends ApplicationEvent {

    /**
     * 同步方向（PUBLISH / RECEIVE）
     */
    private final String direction;

    /**
     * 同步事件类型（报文解析失败时可为 null）
     */
    private final LocalJobSyncEventType eventType;

    /**
     * 处理结果（SUCCESS / FAILED / IGNORED）
     */
    private final String outcome;

    /**
     * 任务名称（解析失败时可为 null）
     */
    private final String jobName;

    /**
     * 广播来源节点标识
     */
    private final String sourceNodeId;

    /**
     * 附加状态或错误描述
     */
    private final String detail;

    /**
     * 事件发生时间戳
     */
    private final Instant eventTime;

    public JobClusterSyncEvent(Object source, String direction, LocalJobSyncEventType eventType,
                               String outcome, String jobName, String sourceNodeId, String detail) {
        super(source);
        this.direction = direction;
        this.eventType = eventType;
        this.outcome = outcome;
        this.jobName = jobName;
        this.sourceNodeId = sourceNodeId;
        this.detail = detail;
        this.eventTime = Instant.now();
    }
}
