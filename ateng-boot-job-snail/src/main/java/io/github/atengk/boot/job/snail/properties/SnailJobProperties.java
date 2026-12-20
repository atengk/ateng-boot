package io.github.atengk.boot.job.snail.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/**
 * SnailJob 分布式任务调度与分布式重试双擎配置属性
 *
 * <p>统一遵循框架强类型时间规范（{@link Duration}）与容量规范（{@link DataSize}），杜绝无量纲配置歧义。
 * 支持细粒度特性开关（{@code job.enabled}、{@code retry.enabled}、{@code openapi.enabled}），
 * 兼顾单机极速起步与分布式集群生产级安全治理。</p>
 *
 * @author Ateng
 * @since 2026-10-31
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.job.snail")
public class SnailJobProperties {

    /**
     * 是否启用 SnailJob 自动装配引擎
     */
    private boolean enabled = true;

    /**
     * SnailJob 服务端通信地址（支持 host:port 格式，集群节点支持逗号分隔；留空时不激活远程客户端与探针，建议生产集群配置 LB/Service 域名）
     */
    private String server = "";

    /**
     * 客户端命名组标识（留空时默认取 spring.application.name）
     */
    private String group = "";

    /**
     * SnailJob 命名空间唯一标识（留空时不覆盖原生 snail-job.namespace 与官方默认值 764d604ec6fc45f68cd92514c40e9e1a）
     */
    private String namespace = "";

    /**
     * SnailJob 客户端通信访问令牌（留空时不覆盖原生 snail-job.token 与官方默认值）
     */
    private String token = "";

    /**
     * 客户端本地 RPC 通信端口
     */
    private Integer port = 17889;

    /**
     * RPC 通信超时阈值
     */
    private Duration timeout = Duration.ofSeconds(10);

    /**
     * K8s 平滑停机最大排空等待时长（超限则强制销毁 Netty 物理通道）
     */
    private Duration drainTimeout = Duration.ofSeconds(30);

    /**
     * 本地硬看门狗默认超时阈值（超限强行 interrupt 工作线程，防无界挂起）
     */
    private Duration defaultJobTimeout = Duration.ofHours(1);

    /**
     * 本地硬看门狗中断后工作线程响应终止的宽限期（超限后触发紧急异步全局降级兜底）
     */
    private Duration watchdogGracePeriod = Duration.ofSeconds(2);

    /**
     * 是否开启 SLF4J 动态日志双写镜像（自动将任务中的 log.info 镜像推送到 SnailJob 服务端控制台）
     */
    private boolean logMirrorEnabled = true;

    /**
     * 是否将调度与重试方法提交至 Core 受管异步线程池设施执行
     */
    private boolean managedPoolEnabled = true;

    /**
     * 单次日志镜像或调度入参最大缓冲区容量（默认 1MB，防超大 payload 击穿 Netty 缓冲）
     */
    private DataSize maxPayloadSize = DataSize.ofMegabytes(1);

    /**
     * Actuator 健康探针结果缓存有效期（默认 10s，设为 0s 可禁用缓存实时探测）
     */
    private Duration healthCacheTtl = Duration.ofSeconds(10);

    /**
     * Actuator 健康探针单节点连接探测超时阈值（默认 800ms）
     */
    private Duration healthProbeTimeout = Duration.ofMillis(800);

    /**
     * 分布式任务调度专属配置
     */
    @NestedConfigurationProperty
    private JobProperties job = new JobProperties();

    /**
     * 分布式重试专属配置
     */
    @NestedConfigurationProperty
    private RetryProperties retry = new RetryProperties();

    /**
     * 分片批处理与流式消费默认配置
     */
    @NestedConfigurationProperty
    private BatchProperties batch = new BatchProperties();

    /**
     * SnailJob OpenAPI 编程式管理门面配置
     */
    @NestedConfigurationProperty
    private OpenApiProperties openapi = new OpenApiProperties();

    /**
     * 告警防风暴聚合配置
     */
    @NestedConfigurationProperty
    private AlertProperties alert = new AlertProperties();

    /**
     * 任务调度专属配置项
     */
    @Data
    public static class JobProperties {

        /**
         * 是否启用分布式任务调度功能
         */
        private boolean enabled = true;

        /**
         * 是否启用调度切面拦截（四维上下文 MDC traceId 注入、JSR-303 参数反序列化防卫与看门狗）
         */
        private boolean contextAspectEnabled = true;

        /**
         * 是否启用 SnailShardingBatchTemplate 大数据游标批处理门面
         */
        private boolean batchTemplateEnabled = true;

        /**
         * 是否启用 TenantJobTemplate 多租户隔离遍历执行门面
         */
        private boolean tenantTemplateEnabled = true;

        /**
         * 方法级本地退避重试默认间隔（当 {@code @AtengSnailJob#retryInterval()} 留空时生效，默认 1s）
         */
        private Duration defaultRetryInterval = Duration.ofSeconds(1);

        /**
         * 是否允许从任务调度入参提取上下文并覆盖当前线程上下文字段的总开关（默认 true；设为 false 可彻底禁用入参覆盖）
         */
        private boolean allowContextOverrideFromParams = true;

        /**
         * 是否允许从任务入参提取 {@code traceId} 写入 MDC（仅在总开关开启时生效，默认 true）
         */
        private boolean allowTraceIdFromParams = true;

        /**
         * 是否允许从任务入参提取 {@code userId}/{@code user} 覆盖操作人上下文（默认 false，防止入参伪造操作身份）
         */
        private boolean allowUserIdFromParams = false;

        /**
         * 是否允许在 {@code JobTenantMode.PARAM} 模式下从任务入参提取 {@code tenantId}（仅在总开关开启时生效，默认 true）
         */
        private boolean allowTenantIdFromParams = true;
    }

    /**
     * 分布式重试专属配置项
     */
    @Data
    public static class RetryProperties {

        /**
         * 是否启用分布式异常重试功能
         */
        private boolean enabled = true;

        /**
         * 是否启用重试切面拦截（四维现场快照封包、跨时间远程重放上下文还原与死信通道）
         */
        private boolean contextAspectEnabled = true;

        /**
         * 远程重试上下文快照持久化默认 TTL（默认 24 小时，兼顾 Redis 键回收与内存 LRU 淘汰）
         */
        private Duration contextTtl = Duration.ofHours(24);

        /**
         * 编程式重试默认最大本地尝试次数（包含首次执行，默认 3 次）
         */
        private int localMaxAttempts = 3;

        /**
         * 编程式重试默认本地退避间隔（默认 200ms）
         */
        private Duration localBackoff = Duration.ofMillis(200);

        /**
         * 单机内存重试上下文默认最大保留条目数（默认 10000，防止内存无界膨胀）
         */
        private int inMemoryMaxSize = 10000;
    }

    /**
     * 分片批处理与流式游标默认配置项
     */
    @Data
    public static class BatchProperties {

        /**
         * 默认分片拉取切片大小（默认 1000 条）
         */
        private int defaultBatchSize = 1000;

        /**
         * 默认分片并发消费最大并发度（默认 8，高并发场景下防数据库连接池打满）
         */
        private int defaultMaxConcurrency = 8;

        /**
         * 批处理进度日志打卡间隔条数（默认每 5000 条打印一次进度心跳，<= 0 关闭）
         */
        private int progressLogInterval = 5000;

        /**
         * 单次批处理允许收集保留的最大失败分片明细条目数（默认 500 条，防海量失败风暴引起 OOM）
         */
        private int maxFailedItems = 500;
    }

    /**
     * SnailJob OpenAPI 编程式管理配置项
     */
    @Data
    public static class OpenApiProperties {

        /**
         * 是否启用 OpenAPI 编程式管理门面
         */
        private boolean enabled = true;

        /**
         * SnailJob OpenAPI 服务端主机地址（留空时自动沿用 server 首节点主机）
         */
        private String host = "";

        /**
         * SnailJob 服务端 Web 端口号（官方默认 8080）
         */
        private int port = 8080;

        /**
         * 服务端 Web API 路由前缀（官方默认 snail-job）
         */
        private String prefix = "snail-job";

        /**
         * 是否通过 HTTPS 协议与 SnailJob OpenAPI 交互
         */
        private boolean https = false;

        /**
         * OpenAPI 网络交互单次请求超时阈值
         */
        private Duration timeout = Duration.ofSeconds(10);

        /**
         * OpenAPI 网络调用失败最大重试次数（包含首次执行）
         */
        private int maxRetries = 3;

        /**
         * OpenAPI 网络调用重试退避初始间隔
         */
        private Duration retryInterval = Duration.ofMillis(500);
    }

    /**
     * 告警防风暴聚合配置项
     */
    @Data
    public static class AlertProperties {

        /**
         * 是否启用三阶告警防风暴聚合（首发告警 -> 窗口聚合摘要 -> 成功自愈）
         */
        private boolean enabled = true;

        /**
         * 告警静默抑制窗口周期
         */
        private Duration suppressDuration = Duration.ofMinutes(5);

        /**
         * 触发告警摘要的连续失败次数阈值
         */
        private int suppressThreshold = 3;
    }
}
