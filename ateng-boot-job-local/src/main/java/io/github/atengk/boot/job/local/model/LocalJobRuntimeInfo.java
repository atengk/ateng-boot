package io.github.atengk.boot.job.local.model;

import lombok.Builder;
import lombok.Getter;
import lombok.ToString;

/**
 * 任务引擎节点运行态不可变快照模型
 * <p>
 * 汇总当前实例节点标识、应用命名空间、生效时区、集群锁驱动与续期状态、
 * 集群动态同步运行态及 Worker 执行模式，供 Actuator 与上游管控平台统一自省消费。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Getter
@Builder
@ToString
public class LocalJobRuntimeInfo {

    /**
     * 统一实例节点标识
     */
    private final String nodeId;

    /**
     * 应用级命名空间（未启用或未解析到应用名时为空字符串）
     */
    private final String namespace;

    /**
     * 全局默认调度时区标识
     */
    private final String zone;

    /**
     * 是否启用集群互斥锁
     */
    private final boolean clusterLockEnabled;

    /**
     * 当前集群互斥锁驱动提供者名称（LOCAL / REDIS / JDBC / CUSTOM / NONE）
     */
    private final String clusterLockProvider;

    /**
     * 集群锁看门狗自动续期全局默认开关
     */
    private final boolean clusterLockAutoRenew;

    /**
     * 是否启用轻量集群动态同步
     */
    private final boolean clusterSyncEnabled;

    /**
     * 集群同步驱动提供者名称（REDIS / NOOP）
     */
    private final String clusterSyncProvider;

    /**
     * 集群同步广播频道主题（已含命名空间解析）
     */
    private final String clusterSyncTopic;

    /**
     * Worker 执行线程模式（AUTO / PLATFORM / VIRTUAL）
     */
    private final String workerMode;

    /**
     * 当前正在 Worker 线程池中活跃执行中的任务数
     */
    private final int activeExecutionCount;

    /**
     * 当前已注册纳管的任务总数
     */
    private final int registeredJobCount;
}
