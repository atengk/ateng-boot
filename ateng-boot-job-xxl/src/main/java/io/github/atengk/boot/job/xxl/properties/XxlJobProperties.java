package io.github.atengk.boot.job.xxl.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * XXL-Job 执行器生产级配置属性
 *
 * <p>定义 ateng-boot-job-xxl 自动装配、执行器通信、鉴权、日志治理与超时参数</p>
 *
 * @author Ateng
 * @since 2026-10-31
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.job.xxl")
public class XxlJobProperties {

    /**
     * 是否启用 XXL-Job 执行器自动装配
     */
    private boolean enabled = true;

    /**
     * 调度中心核心服务地址列表，多个地址以英文逗号分隔 (如 http://127.0.0.1:8080/xxl-job-admin)
     */
    private String adminAddresses;

    /**
     * 执行器与调度中心通讯交互鉴权访问令牌 (AccessToken)
     */
    private String accessToken;

    /**
     * 是否强制要求配置有效 AccessToken (默认 false；若为 true 且未配置令牌，应用启动时将快速失败拦截)
     */
    private boolean requireAccessToken = false;

    /**
     * 执行器应用名称 (AppName)，用于调度中心执行器管理与分组路由
     */
    private String appname = "xxl-job-executor-ateng";

    /**
     * 执行器注册地址，优先于 ip:port 格式使用 (适用于容器外网映射或反向代理域名)
     */
    private String address;

    /**
     * 执行器绑定与上报 IP 地址，未显式配置时将自动探测可用网卡或容器 IP
     */
    private String ip;

    /**
     * 执行器 Netty 监听端口
     */
    private int port = 9999;

    /**
     * 执行器运行期调度日志本地物理存储根目录
     */
    private String logPath = "logs/xxl-job/jobhandler";

    /**
     * 执行器日志本地清理保留天数，达到或超过该时限的历史日志将被后台线程自动淘汰
     */
    private int logRetentionDays = 30;

    /**
     * 执行器与调度中心网络 RPC 通信超时阈值
     */
    private Duration timeout = Duration.ofSeconds(30);

    /**
     * 是否启用 SLF4J 日志自动镜像至 XXL-Job 调度执行日志文件
     */
    private boolean logMirrorEnabled = true;

    /**
     * 是否启用调度任务执行切面 (自动注入 MDC traceId 与多租户上下文)
     */
    private boolean contextAspectEnabled = true;

    /**
     * 默认任务本地硬看门狗超时时限 (如未在注解或 Admin 显式指定时生效，默认 1 小时，防御无界悬挂)
     */
    private Duration defaultJobTimeout = Duration.ofHours(1);

    /**
     * 是否启用受管线程池执行模式 (为 true 时将调度方法提交至 Core 受管异步线程池执行)
     */
    private boolean managedPoolEnabled = false;

    /**
     * 执行器入站 CIDR 白名单网段列表 (支持单 IP 如 127.0.0.1 或 CIDR 掩码如 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16；为空时默认放行全部)
     */
    private java.util.List<String> cidrWhitelist = new java.util.ArrayList<>();

    /**
     * 容器平滑停机任务排空最大等待超时时限 (默认 30 秒)
     */
    private Duration drainTimeout = Duration.ofSeconds(30);

    /**
     * 端口冲突探测最大顺延重试步长 (默认最多尝试探测顺延 100 个端口)
     */
    private int portDetectionMaxRetry = 100;

    /**
     * 是否启用任务三阶告警防风暴与自愈通知 (默认 true)
     */
    private boolean alertEnabled = true;

    /**
     * 告警防风暴聚合抑制周期时限 (在此周期内的连续重复失败将被聚合为摘要通知，默认 5 分钟)
     */
    private Duration alertSuppressDuration = Duration.ofMinutes(5);

    /**
     * 告警防风暴聚合连续失败次数阈值 (连续失败达到该阈值时触发摘要通知，默认 10 次)
     */
    private int alertSuppressThreshold = 10;

    /**
     * 分片流式批处理默认单批条数 (默认 1000)
     */
    private int batchSize = 1000;

    /**
     * 分片流式批处理默认最大并发度 (默认 8)
     */
    private int batchMaxConcurrency = 8;

    /**
     * 分片流式批处理实时进度打卡步长间隔条数 (默认 5000)
     */
    private int progressLogInterval = 5000;

    /**
     * 是否开启 GLUE 在线脚本执行能力（默认 false 以防范 RCE 风险；确需控制台动态脚本能力可显式开启）
     */
    private boolean glueEnabled = false;

    /**
     * 是否允许从调度入参或方法参数提取上下文并覆盖当前线程上下文的总开关（默认 true；设为 false 时彻底阻断入参覆盖）
     */
    private boolean allowContextOverrideFromParams = true;

    /**
     * 是否允许从调度入参提取 {@code traceId} 写入 MDC（受总开关控制，默认 true）
     */
    private boolean allowTraceIdFromParams = true;

    /**
     * 是否允许从调度入参提取 {@code userId} / {@code user} 覆盖操作人上下文（默认 false，防止入参伪造操作身份）
     */
    private boolean allowUserIdFromParams = false;

    /**
     * 是否允许在 {@code JobTenantMode.PARAM} 模式下从调度入参或 DTO 提取 {@code tenantId}（受总开关控制，默认 true）
     */
    private boolean allowTenantIdFromParams = true;

    /**
     * 是否允许将无键名的纯文本单串入参（如 {@code "10001"}）兜底视作租户 ID（默认 false，防止 {@code "daily"} 等普通业务入参误污染租户）
     */
    private boolean allowBareTenantParam = false;

    /**
     * 内嵌 Netty 业务线程池核心线程数（默认 16，防止 core=0 退化为 2000 队列满才扩容）
     */
    private int bizThreadCorePoolSize = 16;

    /**
     * 内嵌 Netty 业务线程池最大线程数（默认 200）
     */
    private int bizThreadMaxPoolSize = 200;

    /**
     * 内嵌 Netty 业务线程池有界阻塞队列容量（默认 2000）
     */
    private int bizThreadQueueCapacity = 2000;

    /**
     * 内嵌 Netty 业务线程池空闲线程存活回收超时时长（默认 60s）
     */
    private Duration bizThreadKeepAlive = Duration.ofSeconds(60);

    /**
     * 是否允许内嵌 Netty 业务线程池核心线程在空闲后超时回收（默认 true，兼顾并发与低闲时内存占用）
     */
    private boolean bizThreadAllowCoreTimeout = true;

    /**
     * Micrometer 指标 {@code ateng.job.xxl.execution} 是否携带高基数 {@code tenant} 标签（默认 false 防时序基数爆炸）
     */
    private boolean metricsIncludeTenantTag = false;

    /**
     * Micrometer 本地 {@code Timer} 缓存最大条目上限（默认 1024，超限后聚合至 {@code _overflow_} 溢出桶）
     */
    private int metricsMaxCacheSize = 1024;

    /**
     * 是否装配 Actuator {@code /actuator/xxljobs} 运维管控端点（默认 true，随有效调度地址条件装配）
     */
    private boolean endpointEnabled = true;

    /**
     * 是否允许通过 {@code /actuator/xxljobs} 端点执行 pause / resume / trigger 等写操作（默认 false 防止未鉴权写风险）
     */
    private boolean endpointWriteEnabled = false;

}
