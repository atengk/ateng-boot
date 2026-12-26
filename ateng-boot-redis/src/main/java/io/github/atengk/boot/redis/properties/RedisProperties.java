package io.github.atengk.boot.redis.properties;

import io.github.atengk.boot.redis.idempotent.enums.DuplicateStrategy;
import io.github.atengk.boot.redis.semaphore.enums.SemaphoreMode;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.core.Ordered;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Redis 增强基础设施与分布式协同配置属性
 * <p>
 * 实现 Spring 原生 {@link Validator} 契约，在配置属性绑定阶段直接执行启动期 Fail-Fast 参数校验，
 * 不依赖 {@code hibernate-validator}，保障全量超时、阈值、容量上限与模式配置的合法性。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.redis")
public class RedisProperties implements Validator {

    /**
     * 是否启用 Redis 增强基础设施自动装配
     */
    private boolean enabled = true;

    /**
     * 全局 Redis 键统一命名前缀（可选，留空则不附加前缀）
     */
    private String keyPrefix = "";

    /**
     * 分布式锁配置属性
     */
    @NestedConfigurationProperty
    private LockProperties lock = new LockProperties();

    /**
     * 延时队列配置属性
     */
    @NestedConfigurationProperty
    private DelayQueueProperties delayQueue = new DelayQueueProperties();

    /**
     * 主题广播消息配置属性
     */
    @NestedConfigurationProperty
    private PubSubProperties pubSub = new PubSubProperties();

    /**
     * Spring Cache 缓存增强配置属性
     */
    @NestedConfigurationProperty
    private CacheProperties cache = new CacheProperties();

    /**
     * Redisson 专属扩展配置
     */
    @NestedConfigurationProperty
    private RedissonProperties redisson = new RedissonProperties();

    /**
     * 分布式布隆过滤器全局治理配置
     */
    @NestedConfigurationProperty
    private BloomProperties bloom = new BloomProperties();

    /**
     * 分布式布隆过滤器配置映射（key 为过滤器名称，如 blacklist、orderFilter 等）
     */
    private Map<String, BloomFilterConfig> bloomFilters = new HashMap<>();

    /**
     * 内存+Redis 两级缓存配置属性
     */
    @NestedConfigurationProperty
    private TwoLevelCacheProperties twoLevel = new TwoLevelCacheProperties();

    /**
     * 分布式防重幂等配置属性
     */
    @NestedConfigurationProperty
    private IdempotentProperties idempotent = new IdempotentProperties();

    /**
     * Redis Stream 流式消息队列配置属性
     */
    @NestedConfigurationProperty
    private StreamProperties stream = new StreamProperties();

    /**
     * 分布式信号量配置属性
     */
    @NestedConfigurationProperty
    private SemaphoreProperties semaphore = new SemaphoreProperties();

    /**
     * 分布式限流配置属性
     */
    @NestedConfigurationProperty
    private RateLimitProperties ratelimit = new RateLimitProperties();

    /**
     * Lettuce 客户端连接保活与连接池校验配置属性
     */
    @NestedConfigurationProperty
    private LettuceProperties lettuce = new LettuceProperties();

    /**
     * 受管 Lua 脚本执行器配置属性
     */
    @NestedConfigurationProperty
    private ScriptProperties script = new ScriptProperties();

    /**
     * 低基数 Micrometer 指标采集配置属性
     */
    @NestedConfigurationProperty
    private MetricsProperties metrics = new MetricsProperties();

    // ==================== 1. 分布式锁配置 ====================

    /**
     * 分布式锁配置详情
     */
    @Data
    public static class LockProperties {

        /**
         * 默认分布式锁切面优先级（严格外包 Spring {@code @Transactional}）
         */
        public static final int DEFAULT_ASPECT_ORDER = Ordered.HIGHEST_PRECEDENCE + 400;

        /**
         * 是否启用声明式分布式锁 AOP 切面
         */
        private boolean enabled = true;

        /**
         * 默认获取锁等待超时时长（获取锁最大阻塞等待时长，默认 3s）
         */
        private Duration waitTime = Duration.ofSeconds(3);

        /**
         * 默认持锁租约超时时长（-1ms 表示启用 Redisson 看门狗 Watchdog 自动续期，默认 -1ms）
         */
        private Duration leaseTime = Duration.ofMillis(-1);

        /**
         * 分布式锁统一键名前缀（默认 "lock:"）
         */
        private String prefix = "lock:";

        /**
         * 慢锁告警阈值（支持 3s、3000ms 等标准 Duration 格式，默认 3000ms），持锁执行时间超过该阈值时自动记录 WARN 日志
         */
        private Duration slowThreshold = Duration.ofMillis(3000L);

        /**
         * 分布式锁 Redisson 看门狗超时覆盖时长（可选；未配置时回落至 ateng.boot.redis.redisson.lock-watchdog-timeout，默认为空）
         */
        private Duration watchdogTimeout;

        /**
         * 声明式分布式锁切面执行优先级（数值越小越早进入、越晚释放，默认 HIGHEST_PRECEDENCE + 400）
         */
        private int aspectOrder = DEFAULT_ASPECT_ORDER;

        /**
         * MultiLock 单次联锁允许的最大键数量上限（默认 64，防止海量键拖垮连接池与看门狗调度）
         */
        private int maxMultiLockKeys = 64;
    }

    // ==================== 2. 延时队列配置 ====================

    /**
     * 延时队列配置详情
     */
    @Data
    public static class DelayQueueProperties {

        /**
         * 是否启用延时队列支持与生命周期消费者调度器
         */
        private boolean enabled = true;

        /**
         * 延时消费失败最大重试次数（默认 3 次）
         */
        private int retryTimes = 3;

        /**
         * 延时消费失败重试基础等待间隔（默认 3 秒；启用非阻塞重入队时按指数退避倍增）
         */
        private Duration retryDelay = Duration.ofSeconds(3);

        /**
         * 指数退避重试最大间隔上限（默认 5 分钟）
         */
        private Duration maxRetryDelay = Duration.ofMinutes(5);

        /**
         * 消费失败重试是否采用非阻塞重入队指数退避（默认 true，消除队头阻塞与停机丢消息；false 退回本地线程休眠）
         */
        private boolean requeueOnRetry = true;

        /**
         * 是否在消费重试耗尽后自动投递至死信队列（默认 true）
         */
        private boolean deadLetterEnabled = true;

        /**
         * 死信队列名称后缀（默认 ":dlq"）
         */
        private String deadLetterSuffix = ":dlq";

        /**
         * 死信队列最大保留条数上限（默认 10,000 条，0 表示不限，防止故障期死信打爆 Redis 内存）
         */
        private int dlqMaxSize = 10_000;

        /**
         * 死信消息最大允许受控重放次数（默认 3 次，防止毒丸死信反复重放形成雪崩）
         */
        private int maxReplayAttempts = 3;

        /**
         * 是否通过内部信封透传四维上下文（默认 false 保持纯净载荷；开启后遵循 Core MessageContextPropagator Fail-Closed 安全规则）
         */
        private boolean propagateContext = false;

        /**
         * 优雅停机排空在途消费任务的最大等待超时（默认 15s）
         */
        private Duration shutdownTimeout = Duration.ofSeconds(15);

        /**
         * 按 taskId 逻辑取消任务的墓碑键保留时长（默认 7 天，须大于业务最大延时时长以防过早回收）
         */
        private Duration cancelTombstoneTtl = Duration.ofDays(7);
    }

    // ==================== 3. Pub/Sub 广播配置 ====================

    /**
     * 主题广播消息配置详情
     */
    @Data
    public static class PubSubProperties {

        /**
         * 是否启用主题广播发布与监听容器
         */
        private boolean enabled = true;

        /**
         * 是否对发布与订阅频道自动应用全局 {@code key-prefix}（默认 true，与 TwoLevelCache 对齐防多环境串台；可通过注解 {@code rawTopic=true} 逐点豁免）
         */
        private boolean applyKeyPrefix = true;

        /**
         * 受管消息监听容器调度线程池并发线程数（默认 4，彻底替代无界野线程 SimpleAsyncTaskExecutor）
         */
        private int concurrency = 4;

        /**
         * 受管消息监听容器调度线程池有界队列容量（默认 1024）
         */
        private int queueCapacity = 1024;

        /**
         * 发布广播消息时是否默认忽略本实例自身发出的回环消息（默认 false；配合信封或显式 {@code publishWithEnvelope} 使用）
         */
        private boolean ignoreSelf = false;

        /**
         * 优雅停机排空超时时长（默认 15s）
         */
        private Duration shutdownTimeout = Duration.ofSeconds(15);
    }

    // ==================== 4. Spring Cache 与防卫缓存配置 ====================

    /**
     * Spring Cache 缓存增强配置详情
     */
    @Data
    public static class CacheProperties {

        /**
         * 是否启用 RedisCacheManager 与 RedisCacheTemplate 定制装配
         */
        private boolean enabled = true;

        /**
         * 默认缓存过期时间（默认 30 分钟）
         */
        private Duration defaultTtl = Duration.ofMinutes(30);

        /**
         * 是否缓存空对象防穿透（默认 true）
         */
        private boolean cacheNullValues = true;

        /**
         * 空对象防穿透独立短过期时间（默认 5 分钟，避免脏数据长期常驻）
         */
        private Duration nullTtl = Duration.ofMinutes(5);

        /**
         * 是否启用 TTL 随机抖动防雪崩（默认 true）
         */
        private boolean jitterEnabled = true;

        /**
         * 随机抖动最大时长（默认 60 秒，在基准 TTL 上随机上浮 0 ~ maxJitter）
         */
        private Duration maxJitter = Duration.ofSeconds(60);

        /**
         * 针对特定 cacheName 的独立过期时间配置（如 userCache: 10m, dictCache: 2h）
         */
        private Map<String, Duration> expires = new HashMap<>();

        /**
         * 缓存防击穿分布式互斥锁获取等待超时时长（默认 3 秒）
         */
        private Duration lockWaitTime = Duration.ofSeconds(3);

        /**
         * 是否为 Spring Cache（RedisCacheManager / TwoLevelCache）启用白名单递归安全类型信封（默认 true，根治 POJO/List<VO> L2 反序列化 ClassCastException）
         */
        private boolean typeEnvelopeEnabled = true;

        /**
         * 安全缓存信封额外允许反序列化的业务包前缀白名单（自动内置 JDK 安全值/集合类型、io.github.atengk. 及自动探测的主启动包）
         */
        private List<String> allowedTypePackages = new ArrayList<>();

        /**
         * {@code RedisCacheTemplate.batchGetOrLoad} 单次批量查询允许的最大键数量上限（默认 200）
         */
        private int maxBatchKeys = 200;

        /**
         * {@code RedisCacheTemplate.batchGetOrLoad} 缺失键联锁回源的分片切片大小（默认 32，防止单把超大 MultiLock 阻塞与看门狗雪崩）
         */
        private int batchLockSliceSize = 32;
    }

    // ==================== 5. Redisson 扩展配置 ====================

    /**
     * Redisson 扩展配置详情
     */
    @Data
    public static class RedissonProperties {

        /**
         * 自定义 Redisson 外部配置文件路径（如 classpath:redisson.yaml），配置后优先采用此文件
         */
        private String config;

        /**
         * Redisson 通用线程池大小（0 表示采用 Redisson 默认值 2 * CPU 核心数）
         */
        private int threads = 0;

        /**
         * Redisson Netty 线程池大小（0 表示采用 Redisson 默认值 2 * CPU 核心数）
         */
        private int nettyThreads = 0;

        /**
         * TCP 连接心跳保活检测间隔（默认 30s），定期发送 PING 命令防御云原生 NAT 网关或负载均衡静默切断连接
         */
        private Duration pingConnectionInterval = Duration.ofSeconds(30);

        /**
         * 主连接池最大连接数（单机 connectionPoolSize / 集群与哨兵 masterConnectionPoolSize，默认 64）
         */
        private int connectionPoolSize = 64;

        /**
         * 主连接池最小空闲连接数（单机 connectionMinimumIdleSize / 集群与哨兵 masterConnectionMinimumIdleSize，默认 16）
         */
        private int connectionMinimumIdleSize = 16;

        /**
         * 集群与哨兵从节点连接池最大连接数（0 表示沿用 Redisson 默认值 64）
         */
        private int slaveConnectionPoolSize = 0;

        /**
         * 集群与哨兵从节点连接池最小空闲连接数（0 表示沿用 Redisson 默认值 24）
         */
        private int slaveConnectionMinimumIdleSize = 0;

        /**
         * 集群与哨兵订阅连接池最大连接数（0 表示沿用 Redisson 默认值 50）
         */
        private int subscriptionConnectionPoolSize = 0;

        /**
         * 集群与哨兵读路由模式（MASTER / SLAVE / MASTER_SLAVE，默认 null 保留 Redisson 原生策略，生产强一致场景建议配置 MASTER）
         */
        private String readMode;

        /**
         * 集群/哨兵拓扑刷新扫描间隔（默认 null 保留 Redisson 原生 2s）
         */
        private Duration scanInterval;

        /**
         * SSL 连接是否校验服务端主机名端点标识（默认 null 保留 Redisson 原生设置）
         */
        private Boolean sslEnableEndpointIdentification;

        /**
         * 是否允许 Redisson 使用开启 {@code @class} 默认多态的原生 {@code JsonJacksonCodec}（默认 false 严守零 RCE 安全边界）
         */
        private boolean allowPolymorphicCodec = false;

        /**
         * 命令重试次数（默认 3 次）
         */
        private int retryAttempts = 3;

        /**
         * 命令重试间隔时间（默认 1500ms）
         */
        private Duration retryInterval = Duration.ofMillis(1500);

        /**
         * Redisson 分布式锁看门狗默认续期检查超时时长（默认 30s）
         */
        private Duration lockWatchdogTimeout = Duration.ofSeconds(30);
    }

    // ==================== 6. 布隆过滤器配置 ====================

    /**
     * 分布式布隆过滤器全局治理配置
     */
    @Data
    public static class BloomProperties {

        /**
         * 容量使用率告警阈值（范围 (0, 1]，默认 0.8 即 80%）
         */
        private double warnThreshold = 0.8;

        /**
         * 写入计数采样周期（每写入 N 次触发一次容量水位采样检测，默认 1000 次，杜绝每次 add 触发全位图 O(N) BITCOUNT 雪崩）
         */
        private int warnCheckIntervalOps = 1000;

        /**
         * 容量超限告警日志冷却时间窗（默认 5 分钟，杜绝超限后刷屏日志风暴）
         */
        private Duration warnCooldown = Duration.ofMinutes(5);

        /**
         * 启动期声明式布隆过滤器预热失败时是否快速失败阻断启动（默认 false 容错告警）
         */
        private boolean failFastOnStartup = false;
    }

    /**
     * 分布式布隆过滤器单个实例配置详情
     */
    @Data
    public static class BloomFilterConfig {

        /**
         * 预计插入元素总量（默认 100,000）
         */
        private long expectedInsertions = 100_000L;

        /**
         * 期望误判率（默认 0.01 即 1%，取值范围 (0, 1)）
         */
        private double falseProbability = 0.01;

        /**
         * 可选布隆过滤器存活过期时长（null 表示永不过期）
         */
        private Duration ttl;
    }

    // ==================== 7. 两级缓存配置 ====================

    /**
     * 内存+Redis 两级缓存配置详情
     */
    @Data
    public static class TwoLevelCacheProperties {

        /**
         * 是否启用两级缓存 (L1 Caffeine/LRU + L2 Redis)
         */
        private boolean enabled = false;

        /**
         * 跨节点缓存失效广播主题（默认 "ateng:cache:evict:topic"）
         */
        private String topic = "ateng:cache:evict:topic";

        /**
         * L2 Redis 缓存空间与业务键的分隔符（默认 "::"，对齐 Spring Cache 规范彻底杜绝 "user" 误删 "user:role"；历史存量可显式配回 ":"）
         */
        private String keySeparator = "::";

        /**
         * 动态创建的 cacheName 最大空间数量上限（默认 256，防止恶意或误传动态 cacheName 撑爆内存）
         */
        private int maxCaches = 256;

        /**
         * L1 本地内存缓存配置
         */
        @NestedConfigurationProperty
        private L1Properties l1 = new L1Properties();

        /**
         * L2 分布式 Redis 缓存配置
         */
        @NestedConfigurationProperty
        private L2Properties l2 = new L2Properties();

        /**
         * L1 本地内存缓存配置详情
         */
        @Data
        public static class L1Properties {

            /**
             * L1 本地内存缓存默认最大条数（默认 10,000 条，严格防 OOM）
             */
            private long defaultMaxSize = 10_000L;

            /**
             * L1 本地内存缓存默认写入后过期时长（默认 5 分钟）
             */
            private Duration defaultTtl = Duration.ofMinutes(5);

            /**
             * L1 命中返回及写入时是否对可变对象执行纯内存防御拷贝（默认 false 保极致纳秒吞吐；若业务原地修改缓存返回值可设为 true）
             */
            private boolean defensiveCopy = false;

            /**
             * L2 命中回填 L1 时是否按 L2 剩余 PTTL 动态裁剪 L1 条目过期时长（默认 true，消除 L1 超期脏读）
             */
            private boolean syncL2Ttl = true;

            /**
             * 针对特定 cacheName 的 L1 最大条数映射
             */
            private Map<String, Long> maxSizes = new HashMap<>();

            /**
             * 针对特定 cacheName 的 L1 写入后过期时长映射
             */
            private Map<String, Duration> ttls = new HashMap<>();

            /**
             * 兼容历史 {@code expires} 配置别名，自动合并写入 {@link #ttls}
             *
             * @param expires 历史过期时间映射
             */
            public void setExpires(Map<String, Duration> expires) {
                if (expires != null && !expires.isEmpty()) {
                    this.ttls.putAll(expires);
                }
            }
        }

        /**
         * L2 分布式 Redis 缓存配置详情
         */
        @Data
        public static class L2Properties {

            /**
             * L2 分布式缓存默认过期时长（默认 30 分钟）
             */
            private Duration defaultTtl = Duration.ofMinutes(30);

            /**
             * 是否缓存空对象防穿透（默认 true）
             */
            private boolean cacheNullValues = true;

            /**
             * 空对象防穿透独立短过期时间（默认 5 分钟）
             */
            private Duration nullTtl = Duration.ofMinutes(5);

            /**
             * 是否启用 TTL 随机抖动防雪崩（默认 true）
             */
            private boolean jitterEnabled = true;

            /**
             * 随机抖动最大时长（默认 60 秒）
             */
            private Duration maxJitter = Duration.ofSeconds(60);

            /**
             * 针对特定 cacheName 的 L2 独立过期时间映射
             */
            private Map<String, Duration> ttls = new HashMap<>();

            /**
             * 兼容历史 {@code expires} 配置别名，自动合并写入 {@link #ttls}
             *
             * @param expires 历史过期时间映射
             */
            public void setExpires(Map<String, Duration> expires) {
                if (expires != null && !expires.isEmpty()) {
                    this.ttls.putAll(expires);
                }
            }
        }
    }

    // ==================== 8. 分布式防重幂等配置 ====================

    /**
     * 分布式防重幂等配置详情
     */
    @Data
    public static class IdempotentProperties {

        /**
         * 默认防重幂等切面优先级（位于限流之后、信号量与锁及事务之前）
         */
        public static final int DEFAULT_ASPECT_ORDER = Ordered.HIGHEST_PRECEDENCE + 300;

        /**
         * 是否启用分布式防重幂等切面与模板
         */
        private boolean enabled = true;

        /**
         * 防重幂等键统一前缀（默认 "idempotent:"）
         */
        private String prefix = "idempotent:";

        /**
         * 默认幂等凭证保留/终态防重时长（默认 10 分钟）
         */
        private Duration defaultExpire = Duration.ofMinutes(10);

        /**
         * 执行中占位锁独立超时时长（可选；未配置时继承 {@link #defaultExpire}，配置短时长如 30s 可防止业务卡死长期阻塞重试）
         */
        private Duration lockExpire;

        /**
         * 业务异常时是否默认自动删除防重 Key 以便上游重试（默认 true）
         */
        private boolean deleteOnFailure = true;

        /**
         * 重复请求默认拦截策略（默认 {@link DuplicateStrategy#THROW_EXCEPTION}）
         */
        private DuplicateStrategy duplicateStrategy = DuplicateStrategy.THROW_EXCEPTION;

        /**
         * 开启 {@link DuplicateStrategy#REPLAY_RESULT} 时允许缓存的单次结果最大字节体积（默认 64KB，超限降级仅记状态凭据防打爆 Redis）
         */
        private DataSize maxResultSize = DataSize.ofKilobytes(64);

        /**
         * 声明式幂等切面执行优先级（默认 HIGHEST_PRECEDENCE + 300）
         */
        private int aspectOrder = DEFAULT_ASPECT_ORDER;
    }

    // ==================== 9. Redis Stream 流式消息配置 ====================

    /**
     * Stream 消息队列配置详情
     */
    @Data
    public static class StreamProperties {

        /**
         * 是否启用 Redis Stream 流式消息支持与监听调度器
         */
        private boolean enabled = true;

        /**
         * 消费失败最大重试次数（默认 3 次）
         */
        private int retryTimes = 3;

        /**
         * 消费失败本地退避基础等待间隔（默认 500ms）
         */
        private Duration retryDelay = Duration.ofMillis(500);

        /**
         * 消费拉取阻塞超时时长（默认 2 秒）
         */
        private Duration pollTimeout = Duration.ofSeconds(2);

        /**
         * 单次拉取最大消息条数（默认 10 条）
         */
        private int batchSize = 10;

        /**
         * 消费重试耗尽后是否转入死信流（默认 true）
         */
        private boolean deadLetterEnabled = true;

        /**
         * 死信流统一后缀（默认 ":dlq"）
         */
        private String dlqSuffix = ":dlq";

        /**
         * 死信消息最大允许受控重放次数（默认 3 次，防止毒丸死信反复重放形成雪崩）
         */
        private int maxReplayAttempts = 3;

        /**
         * PEL 孤儿消息最大允许投递认领次数（默认 5 次，超过阈值直接熔断转入死信流防毒丸连环炸机）
         */
        private int maxDeliveryCount = 5;

        /**
         * PEL 孤儿消息最小闲置超时时长（默认 1 分钟，超时未确认将被自动认领自愈）
         */
        private Duration claimIdleTime = Duration.ofMinutes(1);

        /**
         * PEL 孤儿消息巡检周期（默认 10 秒）
         */
        private Duration claimCheckInterval = Duration.ofSeconds(10);

        /**
         * 单次认领 PEL 孤儿消息最大条数（默认 20 条）
         */
        private int claimBatchSize = 20;

        /**
         * 主业务流写入时的近似裁剪上限（默认 0 表示不裁剪；配置正数启用 {@code XADD MAXLEN ~}）
         */
        private long maxLen = 0L;

        /**
         * 死信流写入时的近似裁剪上限（默认 10,000 条，0 表示不限，防死信撑爆 Redis 内存）
         */
        private long dlqMaxLen = 10_000L;

        /**
         * 自动创建消费组时的默认起始读取偏移量（"0" 从头消费 / "$" 仅消费新消息，默认 "0"）
         */
        private String startOffset = "0";

        /**
         * 容器优雅停机时是否自动清理无待决消息（pending=0）的临时消费者元数据（默认 true，防止滚动发版堆积僵尸 Consumer）
         */
        private boolean cleanupConsumerOnShutdown = true;

        /**
         * 优雅停机排空超时时长（默认 15s）
         */
        private Duration shutdownTimeout = Duration.ofSeconds(15);

        /**
         * 实例标识（用于隔离不同节点消费者命名，默认自动感知 K8s HOSTNAME 或生成无锁 UUID）
         */
        private String instanceId;
    }

    // ==================== 10. 分布式信号量配置 ====================

    /**
     * 分布式信号量配置详情
     */
    @Data
    public static class SemaphoreProperties {

        /**
         * 信号量默认键名前缀常量
         */
        public static final String DEFAULT_PREFIX = "semaphore:";

        /**
         * 默认声明式信号量切面优先级（位于幂等之后、分布式锁与事务之前）
         */
        public static final int DEFAULT_ASPECT_ORDER = Ordered.HIGHEST_PRECEDENCE + 350;

        /**
         * 是否启用分布式信号量模板与声明式切面（默认 true）
         */
        private boolean enabled = true;

        /**
         * 分布式信号量键名前缀（默认 "semaphore:"）
         */
        private String prefix = DEFAULT_PREFIX;

        /**
         * 信号量底层模式（默认 {@link SemaphoreMode#EXPIRABLE} 租约型，彻底防节点宕机永久死锁）
         */
        private SemaphoreMode mode = SemaphoreMode.EXPIRABLE;

        /**
         * 租约模式下单次许可默认存活租约时长（默认 30s，宕机超期后自动回收归还）
         */
        private Duration defaultLeaseTime = Duration.ofSeconds(30);

        /**
         * 动态信号量键空闲过期 TTL（默认 24 小时，设为 0s 关闭，防止按租户/任务动态生成的信号量长期泄露内存）
         */
        private Duration idleTtl = Duration.ofHours(24);

        /**
         * 声明式信号量切面执行优先级（默认 HIGHEST_PRECEDENCE + 350）
         */
        private int aspectOrder = DEFAULT_ASPECT_ORDER;
    }

    // ==================== 11. 分布式限流配置 ====================

    /**
     * 分布式令牌桶限流配置详情
     */
    @Data
    public static class RateLimitProperties {

        /**
         * 限流默认键名前缀常量
         */
        public static final String DEFAULT_PREFIX = "ratelimit:";

        /**
         * 默认声明式限流切面优先级（最先进入，拦截恶意流量不占锁与事务）
         */
        public static final int DEFAULT_ASPECT_ORDER = Ordered.HIGHEST_PRECEDENCE + 200;

        /**
         * 是否启用分布式限流客户端与声明式切面（默认 true）
         */
        private boolean enabled = true;

        /**
         * 分布式限流统一模块前缀（默认 "ratelimit:"，可设为空字符串兼容历史无前缀键）
         */
        private String prefix = DEFAULT_PREFIX;

        /**
         * 限流键族显式固定空闲过期时长；
         * 默认 null 表示启用自适应策略 {@code max(window * 2, minIdleTtl)}；
         * 设为 {@code 0s}（{@link Duration#ZERO}）或负值表示关闭自动过期（保持 {@code ttl = -1}）
         */
        private Duration idleTtl;

        /**
         * 自适应空闲过期策略下的最小保底 TTL（默认 60s，防止极短窗口下令牌桶元数据频繁重建抖动；
         * 设为 {@code 0s} 时退化为纯 {@code window * 2}）
         */
        private Duration minIdleTtl = Duration.ofSeconds(60);

        /**
         * 阻塞式 {@code acquire} 许可等待的最大兜底超时时长（默认 30s，防止线程无界挂起）
         */
        private Duration maxAcquireWait = Duration.ofSeconds(30);

        /**
         * 声明式限流切面执行优先级（默认 HIGHEST_PRECEDENCE + 200）
         */
        private int aspectOrder = DEFAULT_ASPECT_ORDER;
    }

    // ==================== 12. Lettuce 保活与池化配置 ====================

    /**
     * Lettuce 客户端连接保活与空闲连接校验配置详情
     */
    @Data
    public static class LettuceProperties {

        /**
         * 是否启用 TCP KeepAlive 保活探测（默认 true，防御跨网 NAT 网关或负载均衡静默切断空闲连接）
         */
        private boolean keepAliveEnabled = true;

        /**
         * 连接空闲多长时间后开始发送 TCP KeepAlive 探测包（默认 30s）
         */
        private Duration keepAliveIdle = Duration.ofSeconds(30);

        /**
         * 两次 TCP KeepAlive 探测包之间的发送间隔（默认 10s）
         */
        private Duration keepAliveInterval = Duration.ofSeconds(10);

        /**
         * 连续多少次 TCP KeepAlive 探测无响应后判定连接断开（默认 3）
         */
        private int keepAliveCount = 3;

        /**
         * 新建或激活物理连接前是否先执行 PING 握手探测（默认 null 保留 Lettuce 6.x 原生 true 默认值；显式设为 false/true 时按配置覆盖）
         */
        private Boolean pingBeforeActivateConnection;

        /**
         * 是否开启 LettuceConnectionFactory 借用前连接校验（默认 null 保持 Spring 原生 false，避免每次同步取连接触发 PING RTT；显式配置时生效）
         */
        private Boolean validateConnection;

        /**
         * 是否开启 LettuceConnectionFactory 共享单物理连接（默认 null 保持 Spring 原生 true；多连接池并发借还时可按需设为 false）
         */
        private Boolean shareNativeConnection;

        /**
         * Lettuce 连接池空闲校验配置（仅当类路径引入 commons-pool2 且启用连接池时生效）
         */
        @NestedConfigurationProperty
        private PoolProperties pool = new PoolProperties();

        /**
         * Lettuce 连接池空闲连接探测与驱逐配置详情
         */
        @Data
        public static class PoolProperties {

            /**
             * 空闲连接后台巡检时是否执行有效校验（默认 true，配合 time-between-eviction-runs 及时清理死链）
             */
            private boolean testWhileIdle = true;

            /**
             * 借出连接时是否同步校验（默认 false，避免高并发场景下额外 PING 开销）
             */
            private boolean testOnBorrow = false;

            /**
             * 空闲连接在池中可保持空闲的最短时间，超过该时长可被驱逐（默认 60s）
             */
            private Duration minEvictableIdleTime = Duration.ofSeconds(60);

            /**
             * 空闲连接驱逐线程巡检周期兜底值（默认 30s；仅当原生 spring.data.redis.lettuce.pool.time-between-eviction-runs 未配置时生效）
             */
            private Duration timeBetweenEvictionRuns = Duration.ofSeconds(30);
        }
    }

    // ==================== 13. Lua 脚本与指标配置 ====================

    /**
     * 受管 Lua 脚本执行器配置详情
     */
    @Data
    public static class ScriptProperties {

        /**
         * 预编译 Lua 脚本有界 LRU 缓存最大条目容量（默认 1024，防止动态拼装脚本撑爆堆内存）
         */
        private int maxCacheSize = 1024;
    }

    /**
     * Redis 低基数 Micrometer 指标采集配置详情
     */
    @Data
    public static class MetricsProperties {

        /**
         * 是否启用可选低基数 Micrometer 指标采集（默认 true，仅当类路径存在 MeterRegistry Bean 时自动激活）
         */
        private boolean enabled = true;
    }

    // ==================== 全局键前缀幂等合成规则 ====================

    /**
     * 规范化键名前缀，去除首尾空白并确保非空前缀以英文冒号结尾
     *
     * @param prefix 原始前缀
     * @return 规范化后的前缀；为空或全空白时返回空字符串
     */
    public static String normalizePrefix(String prefix) {
        if (!StringUtils.hasText(prefix)) {
            return "";
        }
        String trimmed = prefix.trim();
        return trimmed.endsWith(":") ? trimmed : trimmed + ":";
    }

    /**
     * 构建受管全局键名，自动规范化 keyPrefix 并幂等避免重复拼接
     *
     * @param rawKey 原始键名
     * @return 附加 keyPrefix 后的最终键名；入参为 null 时返回 null
     */
    public String buildKey(String rawKey) {
        return buildKey(null, rawKey);
    }

    /**
     * 构建受管两级键名（全局 keyPrefix + 模块前缀 + 原始键名），自动规范化冒号并幂等防重
     *
     * @param modulePrefix 模块级前缀（可为空或省略尾部冒号）
     * @param rawKey       原始键名
     * @return 合成后的完整键名；入参 rawKey 为 null 时返回 null
     */
    public String buildKey(String modulePrefix, String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String global = normalizePrefix(this.keyPrefix);
        String module = normalizePrefix(modulePrefix);

        // 先剥离已存在的全局前缀，再判断是否已包含模块前缀，避免锁/布隆等二级前缀与缓存数据键混淆
        String effectiveKey = rawKey;
        if (!global.isEmpty() && effectiveKey.startsWith(global)) {
            effectiveKey = effectiveKey.substring(global.length());
            if (effectiveKey.isEmpty()) {
                return module.isEmpty() ? rawKey : global + module;
            }
        }
        if (!module.isEmpty() && effectiveKey.startsWith(module)) {
            return global + effectiveKey;
        }
        if ((!module.isEmpty() || !global.isEmpty()) && effectiveKey.startsWith(":")) {
            effectiveKey = effectiveKey.substring(1);
        }
        return global + module + effectiveKey;
    }

    // ==================== 纯 Spring 原生启动期属性校验 ====================

    @Override
    public boolean supports(Class<?> clazz) {
        return RedisProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        RedisProperties props = (RedisProperties) target;
        validateLock(props.lock, errors);
        validateRedisson(props.redisson, errors);
        validateLettuce(props.lettuce, errors);
        validateIdempotent(props.idempotent, errors);
        validateSemaphore(props.semaphore, errors);
        validateRateLimit(props.ratelimit, errors);
        validateCache(props.cache, errors);
        validateTwoLevel(props.twoLevel, errors);
        validateBloom(props.bloom, props.bloomFilters, errors);
        validateDelayQueue(props.delayQueue, errors);
        validateStream(props.stream, errors);
        validatePubSub(props.pubSub, errors);
        validateScript(props.script, errors);
    }

    private static void validateLock(LockProperties lp, Errors errors) {
        if (lp == null) {
            return;
        }
        rejectNegative(lp.getWaitTime(), "lock.waitTime", "分布式锁默认等待时长 waitTime 不能为负数", errors);
        rejectNegative(lp.getSlowThreshold(), "lock.slowThreshold", "慢锁告警阈值 slowThreshold 不能为负数", errors);
        if (lp.getWatchdogTimeout() != null && (lp.getWatchdogTimeout().isZero() || lp.getWatchdogTimeout().isNegative())) {
            errors.rejectValue("lock.watchdogTimeout", "positive.invalid",
                    "分布式锁看门狗超时 lock.watchdogTimeout 必须大于 0ms");
        }
        if (lp.getMaxMultiLockKeys() < 1) {
            errors.rejectValue("lock.maxMultiLockKeys", "min.invalid",
                    "MultiLock 最大联锁键数 maxMultiLockKeys 必须大于等于 1");
        }
    }

    private static void validateRedisson(RedissonProperties rp, Errors errors) {
        if (rp == null) {
            return;
        }
        if (rp.getThreads() < 0) {
            errors.rejectValue("redisson.threads", "min.invalid", "redisson.threads 不能为负数");
        }
        if (rp.getNettyThreads() < 0) {
            errors.rejectValue("redisson.nettyThreads", "min.invalid", "redisson.nettyThreads 不能为负数");
        }
        if (rp.getConnectionPoolSize() < 0) {
            errors.rejectValue("redisson.connectionPoolSize", "min.invalid", "redisson.connectionPoolSize 不能为负数");
        }
        if (rp.getConnectionMinimumIdleSize() < 0) {
            errors.rejectValue("redisson.connectionMinimumIdleSize", "min.invalid",
                    "redisson.connectionMinimumIdleSize 不能为负数");
        }
        if (rp.getConnectionPoolSize() > 0 && rp.getConnectionMinimumIdleSize() > rp.getConnectionPoolSize()) {
            errors.rejectValue("redisson.connectionMinimumIdleSize", "range.invalid",
                    "redisson.connectionMinimumIdleSize 不能大于 connectionPoolSize");
        }
        if (rp.getSlaveConnectionPoolSize() < 0) {
            errors.rejectValue("redisson.slaveConnectionPoolSize", "min.invalid",
                    "redisson.slaveConnectionPoolSize 不能为负数");
        }
        if (rp.getSlaveConnectionMinimumIdleSize() < 0) {
            errors.rejectValue("redisson.slaveConnectionMinimumIdleSize", "min.invalid",
                    "redisson.slaveConnectionMinimumIdleSize 不能为负数");
        }
        if (rp.getSlaveConnectionPoolSize() > 0
                && rp.getSlaveConnectionMinimumIdleSize() > rp.getSlaveConnectionPoolSize()) {
            errors.rejectValue("redisson.slaveConnectionMinimumIdleSize", "range.invalid",
                    "redisson.slaveConnectionMinimumIdleSize 不能大于 slaveConnectionPoolSize");
        }
        if (rp.getSubscriptionConnectionPoolSize() < 0) {
            errors.rejectValue("redisson.subscriptionConnectionPoolSize", "min.invalid",
                    "redisson.subscriptionConnectionPoolSize 不能为负数");
        }
        if (rp.getRetryAttempts() < 0) {
            errors.rejectValue("redisson.retryAttempts", "min.invalid", "redisson.retryAttempts 不能为负数");
        }
        rejectNegative(rp.getPingConnectionInterval(), "redisson.pingConnectionInterval",
                "redisson.pingConnectionInterval 不能为负数", errors);
        rejectNegative(rp.getRetryInterval(), "redisson.retryInterval",
                "redisson.retryInterval 不能为负数", errors);
        if (rp.getScanInterval() != null && (rp.getScanInterval().isZero() || rp.getScanInterval().isNegative())) {
            errors.rejectValue("redisson.scanInterval", "positive.invalid", "redisson.scanInterval 必须大于 0ms");
        }
        if (rp.getLockWatchdogTimeout() != null
                && (rp.getLockWatchdogTimeout().isZero() || rp.getLockWatchdogTimeout().isNegative())) {
            errors.rejectValue("redisson.lockWatchdogTimeout", "positive.invalid",
                    "redisson.lockWatchdogTimeout 必须大于 0ms");
        }
        if (StringUtils.hasText(rp.getReadMode())) {
            String upper = rp.getReadMode().trim().toUpperCase();
            if (!"MASTER".equals(upper) && !"SLAVE".equals(upper) && !"MASTER_SLAVE".equals(upper)) {
                errors.rejectValue("redisson.readMode", "enum.invalid",
                        "redisson.readMode 仅支持 MASTER / SLAVE / MASTER_SLAVE，当前值: " + rp.getReadMode());
            }
        }
    }

    private static void validateLettuce(LettuceProperties lp, Errors errors) {
        if (lp == null) {
            return;
        }
        if (lp.isKeepAliveEnabled()) {
            rejectNonPositive(lp.getKeepAliveIdle(), "lettuce.keepAliveIdle",
                    "ateng.boot.redis.lettuce.keep-alive-idle 必须大于 0ms", errors);
            rejectNonPositive(lp.getKeepAliveInterval(), "lettuce.keepAliveInterval",
                    "ateng.boot.redis.lettuce.keep-alive-interval 必须大于 0ms", errors);
            if (lp.getKeepAliveCount() <= 0) {
                errors.rejectValue("lettuce.keepAliveCount", "positive.invalid",
                        "ateng.boot.redis.lettuce.keep-alive-count 必须大于 0");
            }
        }
        if (lp.getPool() != null) {
            rejectNegative(lp.getPool().getMinEvictableIdleTime(), "lettuce.pool.minEvictableIdleTime",
                    "lettuce.pool.minEvictableIdleTime 不能为负数", errors);
            rejectNegative(lp.getPool().getTimeBetweenEvictionRuns(), "lettuce.pool.timeBetweenEvictionRuns",
                    "lettuce.pool.timeBetweenEvictionRuns 不能为负数", errors);
        }
    }

    private static void validateIdempotent(IdempotentProperties ip, Errors errors) {
        if (ip == null) {
            return;
        }
        rejectNonPositive(ip.getDefaultExpire(), "idempotent.defaultExpire",
                "idempotent.defaultExpire 必须大于 0ms", errors);
        if (ip.getLockExpire() != null && (ip.getLockExpire().isZero() || ip.getLockExpire().isNegative())) {
            errors.rejectValue("idempotent.lockExpire", "positive.invalid",
                    "idempotent.lockExpire 必须大于 0ms");
        }
        if (ip.getMaxResultSize() != null && ip.getMaxResultSize().toBytes() <= 0L) {
            errors.rejectValue("idempotent.maxResultSize", "positive.invalid",
                    "idempotent.maxResultSize 必须大于 0 字节");
        }
    }

    private static void validateSemaphore(SemaphoreProperties sp, Errors errors) {
        if (sp == null) {
            return;
        }
        rejectNonPositive(sp.getDefaultLeaseTime(), "semaphore.defaultLeaseTime",
                "semaphore.defaultLeaseTime 必须大于 0ms", errors);
        rejectNegative(sp.getIdleTtl(), "semaphore.idleTtl", "semaphore.idleTtl 不能为负数", errors);
    }

    private static void validateRateLimit(RateLimitProperties rlp, Errors errors) {
        if (rlp == null) {
            return;
        }
        rejectNegative(rlp.getMinIdleTtl(), "ratelimit.minIdleTtl", "ratelimit.minIdleTtl 不能为负数", errors);
        rejectNonPositive(rlp.getMaxAcquireWait(), "ratelimit.maxAcquireWait",
                "ratelimit.maxAcquireWait 必须大于 0ms", errors);
    }

    private static void validateCache(CacheProperties cp, Errors errors) {
        if (cp == null) {
            return;
        }
        rejectNegative(cp.getDefaultTtl(), "cache.defaultTtl", "cache.defaultTtl 不能为负数", errors);
        rejectNonPositive(cp.getNullTtl(), "cache.nullTtl", "cache.nullTtl 必须大于 0ms", errors);
        rejectNegative(cp.getMaxJitter(), "cache.maxJitter", "cache.maxJitter 不能为负数", errors);
        rejectNegative(cp.getLockWaitTime(), "cache.lockWaitTime", "cache.lockWaitTime 不能为负数", errors);
        if (cp.getMaxBatchKeys() < 1) {
            errors.rejectValue("cache.maxBatchKeys", "min.invalid", "cache.maxBatchKeys 必须大于等于 1");
        }
        if (cp.getBatchLockSliceSize() < 1) {
            errors.rejectValue("cache.batchLockSliceSize", "min.invalid", "cache.batchLockSliceSize 必须大于等于 1");
        }
        if (cp.getExpires() != null) {
            for (Map.Entry<String, Duration> entry : cp.getExpires().entrySet()) {
                if (entry.getValue() != null && entry.getValue().isNegative()) {
                    errors.rejectValue("cache.expires", "negative.invalid",
                            "cache.expires[" + entry.getKey() + "] 不能为负数");
                }
            }
        }
    }

    private static void validateTwoLevel(TwoLevelCacheProperties tp, Errors errors) {
        if (tp == null) {
            return;
        }
        if (tp.getMaxCaches() < 1) {
            errors.rejectValue("twoLevel.maxCaches", "min.invalid", "twoLevel.maxCaches 必须大于等于 1");
        }
        if (!StringUtils.hasText(tp.getKeySeparator())) {
            errors.rejectValue("twoLevel.keySeparator", "blank.invalid", "twoLevel.keySeparator 不能为空");
        }
        if (tp.getL1() != null) {
            if (tp.getL1().getDefaultMaxSize() < 1) {
                errors.rejectValue("twoLevel.l1.defaultMaxSize", "min.invalid",
                        "twoLevel.l1.defaultMaxSize 必须大于等于 1");
            }
            rejectNegative(tp.getL1().getDefaultTtl(), "twoLevel.l1.defaultTtl",
                    "twoLevel.l1.defaultTtl 不能为负数", errors);
        }
        if (tp.getL2() != null) {
            rejectNegative(tp.getL2().getDefaultTtl(), "twoLevel.l2.defaultTtl",
                    "twoLevel.l2.defaultTtl 不能为负数", errors);
            rejectNonPositive(tp.getL2().getNullTtl(), "twoLevel.l2.nullTtl",
                    "twoLevel.l2.nullTtl 必须大于 0ms", errors);
            rejectNegative(tp.getL2().getMaxJitter(), "twoLevel.l2.maxJitter",
                    "twoLevel.l2.maxJitter 不能为负数", errors);
        }
    }

    private static void validateBloom(BloomProperties bp, Map<String, BloomFilterConfig> filters, Errors errors) {
        if (bp != null) {
            if (bp.getWarnThreshold() <= 0.0 || bp.getWarnThreshold() > 1.0) {
                errors.rejectValue("bloom.warnThreshold", "range.invalid",
                        "bloom.warnThreshold 必须在 (0, 1] 范围内");
            }
            if (bp.getWarnCheckIntervalOps() < 1) {
                errors.rejectValue("bloom.warnCheckIntervalOps", "min.invalid",
                        "bloom.warnCheckIntervalOps 必须大于等于 1");
            }
            rejectNegative(bp.getWarnCooldown(), "bloom.warnCooldown", "bloom.warnCooldown 不能为负数", errors);
        }
        if (filters != null) {
            for (Map.Entry<String, BloomFilterConfig> entry : filters.entrySet()) {
                BloomFilterConfig cfg = entry.getValue();
                if (cfg == null) {
                    continue;
                }
                if (cfg.getExpectedInsertions() <= 0) {
                    errors.rejectValue("bloomFilters", "positive.invalid",
                            "bloomFilters[" + entry.getKey() + "].expectedInsertions 必须大于 0");
                }
                if (cfg.getFalseProbability() <= 0.0 || cfg.getFalseProbability() >= 1.0) {
                    errors.rejectValue("bloomFilters", "range.invalid",
                            "bloomFilters[" + entry.getKey() + "].falseProbability 必须在 (0, 1) 范围内");
                }
                if (cfg.getTtl() != null && (cfg.getTtl().isZero() || cfg.getTtl().isNegative())) {
                    errors.rejectValue("bloomFilters", "positive.invalid",
                            "bloomFilters[" + entry.getKey() + "].ttl 必须大于 0ms");
                }
            }
        }
    }

    private static void validateDelayQueue(DelayQueueProperties dqp, Errors errors) {
        if (dqp == null) {
            return;
        }
        if (dqp.getRetryTimes() < 0) {
            errors.rejectValue("delayQueue.retryTimes", "min.invalid", "delayQueue.retryTimes 不能为负数");
        }
        rejectNegative(dqp.getRetryDelay(), "delayQueue.retryDelay", "delayQueue.retryDelay 不能为负数", errors);
        rejectNegative(dqp.getMaxRetryDelay(), "delayQueue.maxRetryDelay", "delayQueue.maxRetryDelay 不能为负数", errors);
        if (dqp.getMaxReplayAttempts() < 1) {
            errors.rejectValue("delayQueue.maxReplayAttempts", "min.invalid",
                    "delayQueue.maxReplayAttempts 必须大于等于 1");
        }
        if (dqp.getDlqMaxSize() < 0) {
            errors.rejectValue("delayQueue.dlqMaxSize", "min.invalid", "delayQueue.dlqMaxSize 不能为负数");
        }
        rejectNegative(dqp.getShutdownTimeout(), "delayQueue.shutdownTimeout",
                "delayQueue.shutdownTimeout 不能为负数", errors);
        rejectNonPositive(dqp.getCancelTombstoneTtl(), "delayQueue.cancelTombstoneTtl",
                "delayQueue.cancelTombstoneTtl 必须大于 0ms", errors);
    }

    private static void validateStream(StreamProperties sp, Errors errors) {
        if (sp == null) {
            return;
        }
        if (sp.getRetryTimes() < 0) {
            errors.rejectValue("stream.retryTimes", "min.invalid", "stream.retryTimes 不能为负数");
        }
        rejectNegative(sp.getRetryDelay(), "stream.retryDelay", "stream.retryDelay 不能为负数", errors);
        rejectNonPositive(sp.getPollTimeout(), "stream.pollTimeout", "stream.pollTimeout 必须大于 0ms", errors);
        if (sp.getBatchSize() < 1) {
            errors.rejectValue("stream.batchSize", "min.invalid", "stream.batchSize 必须大于等于 1");
        }
        if (sp.getMaxReplayAttempts() < 1) {
            errors.rejectValue("stream.maxReplayAttempts", "min.invalid", "stream.maxReplayAttempts 必须大于等于 1");
        }
        if (sp.getMaxDeliveryCount() < 1) {
            errors.rejectValue("stream.maxDeliveryCount", "min.invalid", "stream.maxDeliveryCount 必须大于等于 1");
        }
        rejectNegative(sp.getClaimIdleTime(), "stream.claimIdleTime", "stream.claimIdleTime 不能为负数", errors);
        rejectNonPositive(sp.getClaimCheckInterval(), "stream.claimCheckInterval",
                "stream.claimCheckInterval 必须大于 0ms", errors);
        if (sp.getClaimBatchSize() < 1) {
            errors.rejectValue("stream.claimBatchSize", "min.invalid", "stream.claimBatchSize 必须大于等于 1");
        }
        if (sp.getMaxLen() < 0) {
            errors.rejectValue("stream.maxLen", "min.invalid", "stream.maxLen 不能为负数");
        }
        if (sp.getDlqMaxLen() < 0) {
            errors.rejectValue("stream.dlqMaxLen", "min.invalid", "stream.dlqMaxLen 不能为负数");
        }
        rejectNegative(sp.getShutdownTimeout(), "stream.shutdownTimeout", "stream.shutdownTimeout 不能为负数", errors);
    }

    private static void validatePubSub(PubSubProperties psp, Errors errors) {
        if (psp == null) {
            return;
        }
        if (psp.getConcurrency() < 1) {
            errors.rejectValue("pubSub.concurrency", "min.invalid", "pubSub.concurrency 必须大于等于 1");
        }
        if (psp.getQueueCapacity() < 0) {
            errors.rejectValue("pubSub.queueCapacity", "min.invalid", "pubSub.queueCapacity 不能为负数");
        }
        rejectNegative(psp.getShutdownTimeout(), "pubSub.shutdownTimeout", "pubSub.shutdownTimeout 不能为负数", errors);
    }

    private static void validateScript(ScriptProperties sp, Errors errors) {
        if (sp == null) {
            return;
        }
        if (sp.getMaxCacheSize() < 1) {
            errors.rejectValue("script.maxCacheSize", "min.invalid", "script.maxCacheSize 必须大于等于 1");
        }
    }

    private static void rejectNegative(Duration duration, String field, String message, Errors errors) {
        if (duration != null && duration.isNegative()) {
            errors.rejectValue(field, "negative.invalid", message);
        }
    }

    private static void rejectNonPositive(Duration duration, String field, String message, Errors errors) {
        if (duration != null && (duration.isZero() || duration.isNegative())) {
            errors.rejectValue(field, "positive.invalid", message);
        }
    }
}
