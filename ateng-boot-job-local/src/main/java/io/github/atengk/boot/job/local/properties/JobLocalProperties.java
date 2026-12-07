package io.github.atengk.boot.job.local.properties;

import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.ClusterLockType;
import io.github.atengk.boot.job.local.enums.ClusterSyncType;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;

/**
 * 单机定时任务核心配置属性
 *
 * @author Ateng
 * @since 2026-10-25
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ateng.boot.job.local")
public class JobLocalProperties {

    /**
     * 是否启用单机定时任务模块调度引擎（默认 true）
     */
    private boolean enabled = true;

    /**
     * 重启时是否优先尊重数据库中的持久化状态与 Cron 配置（默认 true）
     * <p>
     * 开启后，若任务在数据库/后台被暂停或修改了周期，重启时不会被代码中的静态注解覆盖。
     * </p>
     */
    private boolean preferDatabaseConfig = true;

    /**
     * 调度线程池核心大小（默认根据 CPU 核心数自适应，最小 4，生产高并发按需调优）
     */
    private int poolSize = Math.max(4, Runtime.getRuntime().availableProcessors());

    /**
     * 调度线程名称前缀（默认 ateng-job-local-）
     */
    private String threadNamePrefix = "ateng-job-local-";

    /**
     * 停机时等待运行中任务执行完成的最大优雅超时时长（默认 30s）
     */
    private Duration shutdownAwaitTerminationPeriod = Duration.ofSeconds(30);

    /**
     * 内存模式下每个任务保留的最大执行日志记录条数（默认 100 条，超出自动淘汰最老记录防 OOM）
     */
    private int inMemoryLogCapacity = 100;

    /**
     * 单次任务执行期间 {@code JobContext.log(...)} 允许收集的最大日志行数（默认 500 行，超出自动截断防单次执行堆 OOM）
     */
    private int maxLogLinesPerExecution = 500;

    /**
     * 单条任务日志允许保留的最大字符长度（默认 2000 字符，{@code <= 0} 表示不限制）
     */
    private int maxLogLineLength = 2000;

    /**
     * 历史执行日志的最大保留时长（默认 7 天）
     */
    private Duration logRetention = Duration.ofDays(7);

    /**
     * 执行记录写入路径触发过期日志清理的最小时间间隔（默认 1 小时；设为 {@code 0s} 或非正数则关闭写入热路径自动清理）
     */
    private Duration logCleanupInterval = Duration.ofHours(1);

    /**
     * 集群抢锁竞争跳过（{@code SKIPPED_CLUSTER_LOCKED}）时是否持久化执行记录（默认 false，降噪减压）
     */
    private boolean persistClusterLockedLog = false;

    /**
     * 是否允许从触发入参 {@code params} 显式覆写 {@code traceId}/{@code userId}/{@code tenantId} 上下文（默认 false）
     * <p>
     * 关闭时严禁外部入参覆写 {@code traceId}、{@code userId} 及调用方已绑定的租户上下文；
     * 对于 {@code JobTenantMode.PARAM} 仅在当前线程无租户上下文时采纳入参 {@code tenantId}。
     * </p>
     */
    private boolean allowContextOverrideFromParams = false;

    /**
     * Actuator 运维端点配置
     */
    @NestedConfigurationProperty
    private ActuatorProperties actuator = new ActuatorProperties();

    /**
     * 任务失败告警配置
     */
    @NestedConfigurationProperty
    private AlertProperties alert = new AlertProperties();

    /**
     * 集群互斥锁配置
     */
    @NestedConfigurationProperty
    private ClusterLockProperties clusterLock = new ClusterLockProperties();

    /**
     * 轻量集群动态同步配置
     */
    @NestedConfigurationProperty
    private ClusterSyncProperties clusterSync = new ClusterSyncProperties();

    /**
     * Micrometer 监控指标度量配置
     */
    @NestedConfigurationProperty
    private MetricsProperties metrics = new MetricsProperties();

    /**
     * Actuator 端点嵌套配置类
     */
    @Getter
    @Setter
    public static class ActuatorProperties {

        /**
         * 是否启用 /actuator/localjobs 运维管控端点（默认 true）
         */
        private boolean enabled = true;
    }

    /**
     * 告警属性嵌套配置类
     */
    @Getter
    @Setter
    public static class AlertProperties {

        /**
         * 是否启用任务执行失败或超时群告警推送（默认 false）
         */
        private boolean enabled = false;

        /**
         * 协同通知通道名称（可选，缺省由协同通知组件选用默认通道）
         */
        private String channel;

        /**
         * 三阶防风暴告警聚合器配置
         */
        @NestedConfigurationProperty
        private AntiStormProperties antiStorm = new AntiStormProperties();
    }

    /**
     * 三阶防风暴告警聚合配置类
     */
    @Getter
    @Setter
    public static class AntiStormProperties {

        /**
         * 是否启用告警防风暴聚合器（默认 true，当 alert.enabled=true 时生效，防止高频失败打爆机器人）
         */
        private boolean enabled = true;

        /**
         * 告警抑制滑动静默窗口时长（默认 5m，静默期间抑制重复告警并累计错误计数）
         */
        private Duration silenceWindow = Duration.ofMinutes(5);

        /**
         * 任务自愈成功后是否发送恢复通知（默认 true）
         */
        private boolean recoveryNotice = true;
    }

    /**
     * 集群互斥锁嵌套配置类
     */
    @Getter
    @Setter
    public static class ClusterLockProperties {

        /**
         * 是否启用集群互斥锁（默认 true）
         */
        private boolean enabled = true;

        /**
         * 集群锁存储类型（AUTO: 自动探测 Redis，有 Redis 用 Redis，无 Redis 自动降级为 local 单机内存；REDIS: 强制 Redis；LOCAL: 强制单机内存）
         */
        private ClusterLockType type = ClusterLockType.AUTO;

        /**
         * 集群互斥锁在 Redis 中的键名前缀（默认 ateng:job:lock:）
         */
        private String keyPrefix = "ateng:job:lock:";

        /**
         * 默认互斥锁防死锁租约超时时长（默认 5m，当任务未显式指定或指定 0 时生效）
         */
        private Duration defaultLeaseTime = Duration.ofMinutes(5);

        /**
         * 默认集群互斥锁最小持有时长（默认 0s，用于防御多节点毫秒级时钟漂移引发的重复调度）
         */
        private Duration defaultMinHoldTime = Duration.ZERO;

        /**
         * 集群互斥锁底层存储异常时的容错策略（默认 FAIL_CLOSED 跳过并触发失败告警）
         */
        private ClusterLockFailurePolicy failurePolicy = ClusterLockFailurePolicy.FAIL_CLOSED;
    }

    /**
     * 轻量集群动态同步嵌套配置类
     */
    @Getter
    @Setter
    public static class ClusterSyncProperties {

        /**
         * 是否启用轻量集群动态同步广播（默认 false，显式开启避免单机与离线环境主动订阅建连）
         */
        private boolean enabled = false;

        /**
         * 集群同步驱动类型（AUTO: 自动探测 Redis 并降级 Noop；REDIS: 强制 Redis 缺失依赖启动期快速失败；NONE: 强制关闭）
         */
        private ClusterSyncType type = ClusterSyncType.AUTO;

        /**
         * Redis Pub/Sub 集群同步广播频道主题名称（默认 ateng:job:local:sync）
         */
        private String topic = "ateng:job:local:sync";

        /**
         * 当前节点唯一标识（留空时自动生成 hostname + 随机后缀，避免同机多实例自过滤碰撞）
         */
        private String nodeId;

        /**
         * 同步消费端是否回查持久化仓储权威元数据后再应用（默认 true，对共享非内存仓储生效）
         */
        private boolean verifyFromRepository = true;
    }

    /**
     * Micrometer 监控指标度量配置类
     */
    @Getter
    @Setter
    public static class MetricsProperties {

        /**
         * 是否启用 Micrometer 监控指标采集与度量导出（默认 true，当类路径存在 MeterRegistry 时生效）
         */
        private boolean enabled = true;
    }
}
