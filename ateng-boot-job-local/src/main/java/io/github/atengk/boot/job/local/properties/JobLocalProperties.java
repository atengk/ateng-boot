package io.github.atengk.boot.job.local.properties;

import io.github.atengk.boot.core.enums.AsyncExecutionMode;
import io.github.atengk.boot.core.enums.AsyncRejectedPolicy;
import io.github.atengk.boot.core.properties.AsyncPoolProperties;
import io.github.atengk.boot.job.local.enums.AlertStateStoreType;
import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.ClusterLockType;
import io.github.atengk.boot.job.local.enums.ClusterSyncType;
import io.github.atengk.boot.job.local.enums.OverlappingStrategy;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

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
     * 应用级命名空间（用于共享 Redis / JDBC 锁表下跨服务隔离、同应用多实例共享，缺省按 spring.application.name 推导）
     */
    private String namespace;

    /**
     * 未显式指定 namespace 时是否自动按 spring.application.name 隔离键空间与同步主题（默认 true）
     */
    private boolean isolateByApplicationName = true;

    /**
     * 全模块统一调度实例节点标识（留空自动生成 hostname:8位UUID，防止同宿主机多实例碰撞）
     */
    private String nodeId;

    /**
     * 全局默认调度时区标识（如 Asia/Shanghai，缺省留空沿用 JVM 系统默认时区）
     */
    private String zone;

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
     * 受管 Worker 执行线程池配置（支持平台线程池与 JDK 21+ 虚拟线程双模）
     */
    @NestedConfigurationProperty
    private WorkerProperties worker = new WorkerProperties();

    /**
     * 基于配置文件的按任务名称覆写配置（优先级：数据库持久化 > YAML jobs 覆写 > @LocalJob 注解 > 全局默认）
     */
    private Map<String, JobOverrideProperties> jobs = new LinkedHashMap<>();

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

        /**
         * 防风暴聚合状态存储驱动类型（AUTO / REDIS / LOCAL，默认 AUTO）
         */
        private AlertStateStoreType storeType = AlertStateStoreType.AUTO;

        /**
         * 分布式防风暴告警状态在 Redis 中的键名前缀（默认 ateng:job:alert:）
         */
        private String keyPrefix = "ateng:job:alert:";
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

        /**
         * 是否启用持锁长任务看门狗自动续期（默认 true）
         */
        private boolean autoRenew = true;

        /**
         * 看门狗自动续期的最长总持锁上限（默认 2h，设为 0s 或非正数表示不设上限）
         */
        private Duration maxRenewDuration = Duration.ofHours(2);

        /**
         * 自动续期失败或发生存储失锁时是否主动中断执行中的 Worker 线程（默认 false 保守不强杀）
         */
        private boolean interruptOnRenewFailure = false;

        /**
         * JDBC 轻量集群锁专有配置
         */
        @NestedConfigurationProperty
        private JdbcProperties jdbc = new JdbcProperties();
    }

    /**
     * JDBC 轻量集群互斥锁嵌套配置类
     */
    @Getter
    @Setter
    public static class JdbcProperties {

        /**
         * 纯 ANSI 集群互斥锁表名称（默认 ateng_job_lock）
         */
        private String tableName = "ateng_job_lock";

        /**
         * 是否在启动期自动幂等创建缺失的锁表（默认 false，严守生产 DBA 治理规范）
         */
        private boolean autoCreateTable = false;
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

    /**
     * 受管 Worker 执行线程池配置类
     */
    @Getter
    @Setter
    public static class WorkerProperties {

        /**
         * Worker 核心线程数（<= 0 时自动沿用顶层 poolSize）
         */
        private int corePoolSize = 0;

        /**
         * Worker 最大线程数（<= 0 时自动推导为有效核心线程数的 2 倍）
         */
        private int maxPoolSize = 0;

        /**
         * Worker 阻塞队列容量（默认 1000）
         */
        private int queueCapacity = 1000;

        /**
         * 空闲线程保活时长（默认 60s）
         */
        private Duration keepAlive = Duration.ofSeconds(60);

        /**
         * Worker 线程名前缀（默认 ateng-job-worker-）
         */
        private String threadNamePrefix = "ateng-job-worker-";

        /**
         * Worker 执行线程模型（AUTO 跟随 Spring 虚拟线程环境 / PLATFORM / VIRTUAL，默认 AUTO）
         */
        private AsyncExecutionMode mode = AsyncExecutionMode.AUTO;

        /**
         * 虚拟线程模式下的并发限流上限（默认 -1 表示不限制）
         */
        private int concurrencyLimit = -1;

        /**
         * 转换为 Core 底座通用执行池属性配置以复用 {@link io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory}
         *
         * @param fallbackCorePoolSize 顶层默认调度核心池大小
         * @param awaitTermination     优雅停机等待超时
         * @return AsyncPoolProperties
         */
        public AsyncPoolProperties toAsyncPoolProperties(int fallbackCorePoolSize, Duration awaitTermination) {
            int effectiveCore = this.corePoolSize > 0 ? this.corePoolSize : Math.max(1, fallbackCorePoolSize);
            int effectiveMax = this.maxPoolSize > 0 ? Math.max(effectiveCore, this.maxPoolSize) : effectiveCore * 2;
            AsyncPoolProperties pool = new AsyncPoolProperties();
            pool.setCorePoolSize(effectiveCore);
            pool.setMaxPoolSize(effectiveMax);
            pool.setQueueCapacity(this.queueCapacity > 0 ? this.queueCapacity : 1000);
            pool.setKeepAlive(this.keepAlive != null && !this.keepAlive.isNegative() ? this.keepAlive : Duration.ofSeconds(60));
            String prefix = (this.threadNamePrefix != null && !this.threadNamePrefix.isBlank())
                    ? this.threadNamePrefix.trim()
                    : "ateng-job-worker-";
            pool.setThreadNamePrefix(prefix);
            pool.setVirtualThreadNamePrefix(prefix);
            pool.setMode(this.mode != null ? this.mode : AsyncExecutionMode.AUTO);
            pool.setConcurrencyLimit(this.concurrencyLimit);
            pool.setWaitForTasksToCompleteOnShutdown(true);
            pool.setAwaitTermination(awaitTermination != null ? awaitTermination : Duration.ofSeconds(30));
            pool.setRejectedPolicy(AsyncRejectedPolicy.ABORT);
            return pool;
        }
    }

    /**
     * 基于配置文件的按任务名轻量覆写配置模型
     */
    @Getter
    @Setter
    public static class JobOverrideProperties {

        /**
         * 是否启用该任务周期自动调度（可空，未配沿用注解）
         */
        private Boolean enabled;

        /**
         * 覆写 Cron 表达式
         */
        private String cron;

        /**
         * 覆写固定频率调度间隔
         */
        private Duration fixedRate;

        /**
         * 覆写固定延迟调度间隔
         */
        private Duration fixedDelay;

        /**
         * 覆写首次调度延迟时长
         */
        private Duration initialDelay;

        /**
         * 覆写任务显式时区（如 Asia/Shanghai）
         */
        private String zone;

        /**
         * 覆写并发重叠防卫策略
         */
        private OverlappingStrategy strategy;

        /**
         * 覆写单次执行硬超时阈值
         */
        private Duration timeout;

        /**
         * 覆写失败最大重试次数
         */
        private Integer maxRetries;

        /**
         * 覆写失败重试退避间隔
         */
        private Duration retryInterval;

        /**
         * 覆写是否开启集群互斥锁
         */
        private Boolean clusterLock;

        /**
         * 覆写集群互斥锁租约时长
         */
        private Duration clusterLockLeaseTime;

        /**
         * 覆写集群互斥锁最小持有时长
         */
        private Duration clusterLockMinHoldTime;

        /**
         * 覆写集群互斥锁自动续期开关
         */
        private Boolean clusterLockAutoRenew;

        /**
         * 配置静态默认业务参数（与运行期 trigger(params) 浅合并，运行期覆盖默认）
         */
        private Map<String, Object> params;
    }
}
