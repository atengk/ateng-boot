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
import org.springframework.scheduling.support.CronExpression;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 单机定时任务核心配置属性
 *
 * @author Ateng
 * @since 2026-10-25
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ateng.boot.job.local")
public class JobLocalProperties implements Validator {

    /**
     * ANSI SQL 安全锁表名正则白名单（支持单段表名或单层 schema.table，总长 {@code <= 128}）
     */
    public static final Pattern SAFE_JDBC_TABLE_NAME_PATTERN =
            Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,63}(\\.[A-Za-z_][A-Za-z0-9_]{0,63})?$");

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
     * 任务失败重试抗风暴治理配置
     */
    @NestedConfigurationProperty
    private RetryProperties retry = new RetryProperties();

    /**
     * 云原生健康探针配置（/actuator/health）
     */
    @NestedConfigurationProperty
    private HealthProperties health = new HealthProperties();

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
         * 是否将软性慢任务预警（{@code JobSlowEvent}）接入防风暴告警通道（默认 true，仅在 alert.enabled=true 时生效）
         */
        private boolean slowAlertEnabled = true;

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

        /**
         * 同步消费端允许接收的单条消息体最大体积（默认 64KB，强类型 DataSize，防异常大报文触发堆 OOM）
         */
        private DataSize maxMessageBytes = DataSize.ofKilobytes(64);

        /**
         * 远端 {@code INTERRUPT} 瞬态止血指令的最大允许滞留时效（默认 60s，超出视为陈旧指令静默忽略）
         */
        private Duration interruptMaxAge = Duration.ofSeconds(60);

        /**
         * Redis Pub/Sub 专有监听容器核心线程数（默认 2，杜绝默认 SimpleAsyncTaskExecutor 创建无界野线程）
         */
        private int listenerCorePoolSize = 2;

        /**
         * Redis Pub/Sub 专有监听容器最大线程数（默认 4）
         */
        private int listenerMaxPoolSize = 4;

        /**
         * Redis Pub/Sub 专有监听容器有界阻塞队列容量（默认 512）
         */
        private int listenerQueueCapacity = 512;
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
     * 任务失败重试抗风暴治理配置类
     */
    @Getter
    @Setter
    public static class RetryProperties {

        /**
         * 指数退避乘子（默认 2.0，必须 >= 1.0）
         */
        private double multiplier = 2.0d;

        /**
         * 单次退避等待最大时长上限（默认 60s，必须 > 0）
         */
        private Duration maxDelay = Duration.ofSeconds(60);

        /**
         * 是否启用 Equal Jitter 随机抖动防多节点重试风暴共振（默认 true）
         */
        private boolean jitter = true;

        /**
         * 遇到不可自愈致命异常（复用 Core {@code FatalExceptionClassifier}）时是否立即短路停止重试（默认 false，保持向后兼容）
         */
        private boolean skipFatalExceptions = false;
    }

    /**
     * 云原生健康探针配置类
     */
    @Getter
    @Setter
    public static class HealthProperties {

        /**
         * 是否注册 {@code LocalJobHealthIndicator} 至 {@code /actuator/health}（默认 true）
         */
        private boolean enabled = true;

        /**
         * 外部中间件依赖探活结果防刷缓存时长（默认 10s，设为 0s 关闭缓存每次实时探测）
         */
        private Duration cacheTtl = Duration.ofSeconds(10);

        /**
         * 当启用 Redis/JDBC 集群锁或 Redis 同步时是否主动执行轻量连通性探活（默认 true）
         */
        private boolean probeDependencies = true;

        /**
         * 单次外部依赖探活最大等待超时时长（默认 1s）
         */
        private Duration probeTimeout = Duration.ofSeconds(1);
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
         * 覆写单次执行软性慢任务预警阈值（若与 timeout 共存，必须严格小于 timeout）
         */
        private Duration slowThreshold;

        /**
         * 覆写失败最大重试次数
         */
        private Integer maxRetries;

        /**
         * 覆写失败重试退避间隔
         */
        private Duration retryInterval;

        /**
         * 覆写失败重试退避乘子（必须 >= 1.0）
         */
        private Double retryMultiplier;

        /**
         * 覆写失败重试最大退避上限（必须 > 0）
         */
        private Duration maxRetryDelay;

        /**
         * 覆写失败重试 Equal Jitter 抖动开关
         */
        private Boolean retryJitter;

        /**
         * 覆写致命异常短路重试开关
         */
        private Boolean retrySkipFatalExceptions;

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

    @Override
    public boolean supports(Class<?> clazz) {
        return JobLocalProperties.class.isAssignableFrom(clazz);
    }

    /**
     * 启动期纯 Spring 原生强校验（仅严格校验已启用组件段，杜绝非法阈值或畸形标识符带病启动）
     */
    @Override
    public void validate(Object target, Errors errors) {
        JobLocalProperties props = (JobLocalProperties) target;
        if (!props.isEnabled()) {
            return;
        }

        // 1. 顶层核心调度池与日志有界护栏校验
        if (props.getPoolSize() < 1) {
            errors.rejectValue("poolSize", "job.local.poolSize.invalid", "ateng.boot.job.local.pool-size 必须 >= 1");
        }
        if (props.getShutdownAwaitTerminationPeriod() == null || props.getShutdownAwaitTerminationPeriod().isNegative()) {
            errors.rejectValue("shutdownAwaitTerminationPeriod", "job.local.shutdownAwaitTerminationPeriod.invalid",
                    "ateng.boot.job.local.shutdown-await-termination-period 必须为非负时长");
        }
        if (props.getInMemoryLogCapacity() < 1) {
            errors.rejectValue("inMemoryLogCapacity", "job.local.inMemoryLogCapacity.invalid",
                    "ateng.boot.job.local.in-memory-log-capacity 必须 >= 1");
        }
        if (props.getMaxLogLinesPerExecution() < 1) {
            errors.rejectValue("maxLogLinesPerExecution", "job.local.maxLogLinesPerExecution.invalid",
                    "ateng.boot.job.local.max-log-lines-per-execution 必须 >= 1");
        }
        if (props.getLogRetention() == null || props.getLogRetention().isNegative()) {
            errors.rejectValue("logRetention", "job.local.logRetention.invalid",
                    "ateng.boot.job.local.log-retention 必须为非负时长");
        }
        if (props.getLogCleanupInterval() != null && props.getLogCleanupInterval().isNegative()) {
            errors.rejectValue("logCleanupInterval", "job.local.logCleanupInterval.invalid",
                    "ateng.boot.job.local.log-cleanup-interval 必须为非负时长");
        }
        validateZoneId(props.getZone(), "zone", errors);

        // 2. Worker 执行池配置校验
        validateWorker(props.getWorker(), errors);

        // 3. 重试引擎配置校验
        validateRetry(props.getRetry(), errors);

        // 4. 活跃集群互斥锁配置校验
        validateClusterLock(props.getClusterLock(), errors);

        // 5. 活跃集群动态同步配置校验
        validateClusterSync(props.getClusterSync(), errors);

        // 6. 活跃告警防风暴配置校验
        validateAlert(props.getAlert(), errors);

        // 7. 活跃健康探针配置校验
        validateHealth(props.getHealth(), errors);

        // 8. 按任务名 YAML 覆写配置校验
        validateJobOverrides(props.getJobs(), props.getClusterLock(), errors);
    }

    private void validateWorker(WorkerProperties w, Errors errors) {
        if (w == null) {
            return;
        }
        if (w.getCorePoolSize() < 0) {
            errors.rejectValue("worker.corePoolSize", "job.local.worker.corePoolSize.invalid",
                    "ateng.boot.job.local.worker.core-pool-size 必须 >= 0");
        }
        if (w.getMaxPoolSize() < 0) {
            errors.rejectValue("worker.maxPoolSize", "job.local.worker.maxPoolSize.invalid",
                    "ateng.boot.job.local.worker.max-pool-size 必须 >= 0");
        }
        if (w.getCorePoolSize() > 0 && w.getMaxPoolSize() > 0 && w.getMaxPoolSize() < w.getCorePoolSize()) {
            errors.rejectValue("worker.maxPoolSize", "job.local.worker.maxPoolSize.ltCore",
                    "ateng.boot.job.local.worker.max-pool-size 必须 >= core-pool-size");
        }
        if (w.getQueueCapacity() < 0) {
            errors.rejectValue("worker.queueCapacity", "job.local.worker.queueCapacity.invalid",
                    "ateng.boot.job.local.worker.queue-capacity 必须 >= 0");
        }
        if (w.getKeepAlive() != null && w.getKeepAlive().isNegative()) {
            errors.rejectValue("worker.keepAlive", "job.local.worker.keepAlive.invalid",
                    "ateng.boot.job.local.worker.keep-alive 必须为非负时长");
        }
        if (w.getConcurrencyLimit() == 0 || w.getConcurrencyLimit() < -1) {
            errors.rejectValue("worker.concurrencyLimit", "job.local.worker.concurrencyLimit.invalid",
                    "ateng.boot.job.local.worker.concurrency-limit 必须为 -1（不限）或 >= 1");
        }
    }

    private void validateRetry(RetryProperties r, Errors errors) {
        if (r == null) {
            return;
        }
        if (Double.isNaN(r.getMultiplier()) || Double.isInfinite(r.getMultiplier()) || r.getMultiplier() < 1.0d) {
            errors.rejectValue("retry.multiplier", "job.local.retry.multiplier.invalid",
                    "ateng.boot.job.local.retry.multiplier 必须 >= 1.0");
        }
        if (r.getMaxDelay() == null || r.getMaxDelay().isZero() || r.getMaxDelay().isNegative()) {
            errors.rejectValue("retry.maxDelay", "job.local.retry.maxDelay.invalid",
                    "ateng.boot.job.local.retry.max-delay 必须为正时长");
        }
    }

    private void validateClusterLock(ClusterLockProperties cl, Errors errors) {
        if (cl == null || !cl.isEnabled()) {
            return;
        }
        if (cl.getDefaultLeaseTime() == null || cl.getDefaultLeaseTime().isZero() || cl.getDefaultLeaseTime().isNegative()) {
            errors.rejectValue("clusterLock.defaultLeaseTime", "job.local.clusterLock.defaultLeaseTime.invalid",
                    "ateng.boot.job.local.cluster-lock.default-lease-time 必须为正时长");
        }
        if (cl.getDefaultMinHoldTime() != null && cl.getDefaultMinHoldTime().isNegative()) {
            errors.rejectValue("clusterLock.defaultMinHoldTime", "job.local.clusterLock.defaultMinHoldTime.invalid",
                    "ateng.boot.job.local.cluster-lock.default-min-hold-time 必须为非负时长");
        }
        if (cl.getDefaultLeaseTime() != null && cl.getDefaultMinHoldTime() != null
                && !cl.getDefaultLeaseTime().isZero() && !cl.getDefaultLeaseTime().isNegative()
                && cl.getDefaultMinHoldTime().compareTo(cl.getDefaultLeaseTime()) > 0) {
            errors.rejectValue("clusterLock.defaultMinHoldTime", "job.local.clusterLock.defaultMinHoldTime.gtLease",
                    "ateng.boot.job.local.cluster-lock.default-min-hold-time 不能大于 default-lease-time");
        }
        if (cl.getMaxRenewDuration() != null && cl.getMaxRenewDuration().isNegative()) {
            errors.rejectValue("clusterLock.maxRenewDuration", "job.local.clusterLock.maxRenewDuration.invalid",
                    "ateng.boot.job.local.cluster-lock.max-renew-duration 必须为非负时长");
        }
        if (cl.getType() == ClusterLockType.JDBC && cl.getJdbc() != null) {
            String tableName = cl.getJdbc().getTableName();
            if (!StringUtils.hasText(tableName)
                    || tableName.trim().length() > 128
                    || !SAFE_JDBC_TABLE_NAME_PATTERN.matcher(tableName.trim()).matches()) {
                errors.rejectValue("clusterLock.jdbc.tableName", "job.local.clusterLock.jdbc.tableName.invalid",
                        "ateng.boot.job.local.cluster-lock.jdbc.table-name 必须为合法 ANSI SQL 表名（支持单层 schema.table 且 <= 128 字符）");
            }
        }
    }

    private void validateClusterSync(ClusterSyncProperties cs, Errors errors) {
        if (cs == null || !cs.isEnabled() || cs.getType() == ClusterSyncType.NONE) {
            return;
        }
        if (cs.getMaxMessageBytes() == null
                || cs.getMaxMessageBytes().toBytes() < 256
                || cs.getMaxMessageBytes().toBytes() > Integer.MAX_VALUE) {
            errors.rejectValue("clusterSync.maxMessageBytes", "job.local.clusterSync.maxMessageBytes.invalid",
                    "ateng.boot.job.local.cluster-sync.max-message-bytes 必须 >= 256B 且 <= 2GB");
        }
        if (cs.getInterruptMaxAge() == null || cs.getInterruptMaxAge().isNegative()) {
            errors.rejectValue("clusterSync.interruptMaxAge", "job.local.clusterSync.interruptMaxAge.invalid",
                    "ateng.boot.job.local.cluster-sync.interrupt-max-age 必须为非负时长");
        }
        if (cs.getListenerCorePoolSize() < 1) {
            errors.rejectValue("clusterSync.listenerCorePoolSize", "job.local.clusterSync.listenerCorePoolSize.invalid",
                    "ateng.boot.job.local.cluster-sync.listener-core-pool-size 必须 >= 1");
        }
        if (cs.getListenerMaxPoolSize() < cs.getListenerCorePoolSize()) {
            errors.rejectValue("clusterSync.listenerMaxPoolSize", "job.local.clusterSync.listenerMaxPoolSize.invalid",
                    "ateng.boot.job.local.cluster-sync.listener-max-pool-size 必须 >= listener-core-pool-size");
        }
        if (cs.getListenerQueueCapacity() < 1) {
            errors.rejectValue("clusterSync.listenerQueueCapacity", "job.local.clusterSync.listenerQueueCapacity.invalid",
                    "ateng.boot.job.local.cluster-sync.listener-queue-capacity 必须 >= 1");
        }
    }

    private void validateAlert(AlertProperties alertProps, Errors errors) {
        if (alertProps == null || !alertProps.isEnabled()) {
            return;
        }
        AntiStormProperties antiStorm = alertProps.getAntiStorm();
        if (antiStorm != null && antiStorm.isEnabled()) {
            if (antiStorm.getSilenceWindow() == null
                    || antiStorm.getSilenceWindow().isZero()
                    || antiStorm.getSilenceWindow().isNegative()) {
                errors.rejectValue("alert.antiStorm.silenceWindow", "job.local.alert.antiStorm.silenceWindow.invalid",
                        "ateng.boot.job.local.alert.anti-storm.silence-window 必须为正时长");
            }
        }
    }

    private void validateHealth(HealthProperties healthProps, Errors errors) {
        if (healthProps == null || !healthProps.isEnabled()) {
            return;
        }
        if (healthProps.getCacheTtl() != null && healthProps.getCacheTtl().isNegative()) {
            errors.rejectValue("health.cacheTtl", "job.local.health.cacheTtl.invalid",
                    "ateng.boot.job.local.health.cache-ttl 必须为非负时长");
        }
        if (healthProps.getProbeTimeout() == null
                || healthProps.getProbeTimeout().isZero()
                || healthProps.getProbeTimeout().isNegative()) {
            errors.rejectValue("health.probeTimeout", "job.local.health.probeTimeout.invalid",
                    "ateng.boot.job.local.health.probe-timeout 必须为正时长");
        }
    }

    private void validateJobOverrides(Map<String, JobOverrideProperties> jobOverrides,
                                      ClusterLockProperties clusterLock,
                                      Errors errors) {
        if (jobOverrides == null || jobOverrides.isEmpty()) {
            return;
        }
        Duration globalLease = (clusterLock != null && clusterLock.getDefaultLeaseTime() != null)
                ? clusterLock.getDefaultLeaseTime()
                : Duration.ofMinutes(5);
        for (Map.Entry<String, JobOverrideProperties> entry : jobOverrides.entrySet()) {
            String jobName = entry.getKey();
            JobOverrideProperties ov = entry.getValue();
            if (ov == null) {
                continue;
            }
            String fieldPrefix = "jobs[" + jobName + "]";
            int triggerCount = 0;
            if (StringUtils.hasText(ov.getCron())) {
                triggerCount++;
                if (!CronExpression.isValidExpression(ov.getCron().trim())) {
                    errors.rejectValue(fieldPrefix + ".cron", "job.local.jobs.cron.invalid",
                            "任务 [" + jobName + "] 覆写的 Cron 表达式非法: " + ov.getCron());
                }
            }
            if (ov.getFixedRate() != null) {
                triggerCount++;
                if (ov.getFixedRate().isZero() || ov.getFixedRate().isNegative()) {
                    errors.rejectValue(fieldPrefix + ".fixedRate", "job.local.jobs.fixedRate.invalid",
                            "任务 [" + jobName + "] 覆写的 fixed-rate 必须为正时长");
                }
            }
            if (ov.getFixedDelay() != null) {
                triggerCount++;
                if (ov.getFixedDelay().isZero() || ov.getFixedDelay().isNegative()) {
                    errors.rejectValue(fieldPrefix + ".fixedDelay", "job.local.jobs.fixedDelay.invalid",
                            "任务 [" + jobName + "] 覆写的 fixed-delay 必须为正时长");
                }
            }
            if (triggerCount > 1) {
                errors.rejectValue(fieldPrefix, "job.local.jobs.trigger.conflict",
                        "任务 [" + jobName + "] 不能同时覆写多个触发源（cron / fixedRate / fixedDelay 互斥）");
            }
            if (ov.getInitialDelay() != null && ov.getInitialDelay().isNegative()) {
                errors.rejectValue(fieldPrefix + ".initialDelay", "job.local.jobs.initialDelay.invalid",
                        "任务 [" + jobName + "] 覆写的 initial-delay 必须为非负时长");
            }
            validateZoneId(ov.getZone(), fieldPrefix + ".zone", errors);
            if (ov.getTimeout() != null && (ov.getTimeout().isZero() || ov.getTimeout().isNegative())) {
                errors.rejectValue(fieldPrefix + ".timeout", "job.local.jobs.timeout.invalid",
                        "任务 [" + jobName + "] 覆写的 timeout 必须为正时长");
            }
            if (ov.getSlowThreshold() != null && (ov.getSlowThreshold().isZero() || ov.getSlowThreshold().isNegative())) {
                errors.rejectValue(fieldPrefix + ".slowThreshold", "job.local.jobs.slowThreshold.invalid",
                        "任务 [" + jobName + "] 覆写的 slow-threshold 必须为正时长");
            }
            if (ov.getSlowThreshold() != null && ov.getTimeout() != null
                    && !ov.getSlowThreshold().isNegative() && !ov.getTimeout().isNegative()
                    && ov.getSlowThreshold().compareTo(ov.getTimeout()) >= 0) {
                errors.rejectValue(fieldPrefix + ".slowThreshold", "job.local.jobs.slowThreshold.gteTimeout",
                        "任务 [" + jobName + "] 覆写的 slow-threshold 必须严格小于 timeout");
            }
            if (ov.getMaxRetries() != null && ov.getMaxRetries() < 0) {
                errors.rejectValue(fieldPrefix + ".maxRetries", "job.local.jobs.maxRetries.invalid",
                        "任务 [" + jobName + "] 覆写的 max-retries 必须 >= 0");
            }
            if (ov.getRetryInterval() != null && ov.getRetryInterval().isNegative()) {
                errors.rejectValue(fieldPrefix + ".retryInterval", "job.local.jobs.retryInterval.invalid",
                        "任务 [" + jobName + "] 覆写的 retry-interval 必须为非负时长");
            }
            if (ov.getRetryMultiplier() != null
                    && (Double.isNaN(ov.getRetryMultiplier()) || Double.isInfinite(ov.getRetryMultiplier()) || ov.getRetryMultiplier() < 1.0d)) {
                errors.rejectValue(fieldPrefix + ".retryMultiplier", "job.local.jobs.retryMultiplier.invalid",
                        "任务 [" + jobName + "] 覆写的 retry-multiplier 必须 >= 1.0");
            }
            if (ov.getMaxRetryDelay() != null && (ov.getMaxRetryDelay().isZero() || ov.getMaxRetryDelay().isNegative())) {
                errors.rejectValue(fieldPrefix + ".maxRetryDelay", "job.local.jobs.maxRetryDelay.invalid",
                        "任务 [" + jobName + "] 覆写的 max-retry-delay 必须为正时长");
            }
            if (ov.getClusterLockLeaseTime() != null
                    && (ov.getClusterLockLeaseTime().isZero() || ov.getClusterLockLeaseTime().isNegative())) {
                errors.rejectValue(fieldPrefix + ".clusterLockLeaseTime", "job.local.jobs.clusterLockLeaseTime.invalid",
                        "任务 [" + jobName + "] 覆写的 cluster-lock-lease-time 必须为正时长");
            }
            if (ov.getClusterLockMinHoldTime() != null && ov.getClusterLockMinHoldTime().isNegative()) {
                errors.rejectValue(fieldPrefix + ".clusterLockMinHoldTime", "job.local.jobs.clusterLockMinHoldTime.invalid",
                        "任务 [" + jobName + "] 覆写的 cluster-lock-min-hold-time 必须为非负时长");
            }
            Duration effectiveLease = ov.getClusterLockLeaseTime() != null ? ov.getClusterLockLeaseTime() : globalLease;
            if (ov.getClusterLockMinHoldTime() != null && effectiveLease != null
                    && !effectiveLease.isZero() && !effectiveLease.isNegative()
                    && ov.getClusterLockMinHoldTime().compareTo(effectiveLease) > 0) {
                errors.rejectValue(fieldPrefix + ".clusterLockMinHoldTime", "job.local.jobs.clusterLockMinHoldTime.gtLease",
                        "任务 [" + jobName + "] 覆写的 cluster-lock-min-hold-time 不能大于租约时长");
            }
        }
    }

    private void validateZoneId(String rawZone, String field, Errors errors) {
        if (!StringUtils.hasText(rawZone)) {
            return;
        }
        try {
            ZoneId.of(rawZone.trim());
        } catch (Exception ex) {
            errors.rejectValue(field, "job.local.zone.invalid", "非法时区标识 [" + rawZone + "]: " + ex.getMessage());
        }
    }
}
