# Redis Context

`ateng-boot-redis` 负责 Redis 双核驱动基础设施（Spring Data Redis + Redisson 原生客户端）与企业级分布式协同能力的自动装配，涵盖零 `@class` RCE 免疫安全序列化与白名单类型信封、全能数据与脚本原语、六阶分布式锁与四阶确定性 AOP 治理链、1-RTT 连续令牌桶限流与可过期租约信号量、持有者令牌幂等状态机、多级缓存三防与布隆自愈过滤，以及非阻塞退避延时队列、Stream 可靠消息流、Pub/Sub 集群广播与可选低基数 Micrometer 度量。

## Language

### 双核底座、安全序列化与数据原语

**DualCoreClient**:
在共享同一套 Spring Boot 官方 `spring.data.redis.*`（含 `url` / 哨兵 / 集群 / `SslBundles` / 连接池）数据源配置的前提下，同时装配 `RedisTemplate`（负责通用 K-V、Pipeline、Stream、Pub/Sub 与缓存，辅以 Lettuce TCP KeepAlive 与可选连接池空闲校验治理）与 `RedissonClient`（负责分布式锁、信号量、1-RTT Lua 限流、布隆过滤与延时队列）的双核驱动协同架构，并由 `ManagedRedisMessageListenerContainer` 与 `RedisStaticFacadesLifecycle` 统一纳管有界线程池与容器销毁期静态门面对称复位。
_Avoid_: HybridClient, MultiClient, RedisRedissonBridge

**RedisSerializerFactory**:
纯净安全序列化器工厂，提供以 `StringRedisSerializer` 序列化键、以禁用 `@class` 默认多态且内置 JSR-310 日期与大整数精度保护的共享安全 `ObjectMapper`（`sharedSafeObjectMapper()`）序列化值的标准构建门面。
_Avoid_: RedisTemplateCustomizer, RedisConfig, JacksonRedisConfig

**SafeJsonJacksonCodec**:
面向 Redisson 专用的零 `@class` 多态安全 Jackson 编解码器（彻底关闭 `activateDefaultTyping`，根除反序列化 RCE 攻击面），支持纯 JSON 序列化与显式类型安全反序列化；默认全量替换 Redisson 原生 `JsonJacksonCodec`。
_Avoid_: PolymorphicRedissonCodec, UnsafeJsonCodec, DefaultRedissonCodec

**SafeCacheEnvelopeSerializer**:
面向 Spring Cache（`RedisCacheManager` / `DefaultTwoLevelCache`）与幂等结果重放（`REPLAY_RESULT`）的递归白名单类型信封序列化器，以纯净无 `@class` 的 `__atengType` + `__atengVal` / `__atengItems` / `__atengEntries` 信封（空值哨兵 `__atengNull`）携带包前缀白名单校验（内置 JDK 安全值/集合、`io.github.atengk.` 及自动探测的主启动包），彻底根治 POJO 与泛型 `List<VO>` 在 Redis L2 反序列化时退化为 `LinkedHashMap` 引发的 `ClassCastException` 且零 RCE 风险。
_Avoid_: TypedClassRedisSerializer, DefaultTypingCacheSerializer, ClassTagEnvelope

**RedisUtil**:
面向五大基础结构（String/Hash/List/Set/ZSet）与三大高级结构（Geo/BitMap/HyperLogLog）的统一操作门面，提供带长度上限保护的游标 `SCAN`（`scan` / `scanKeys` / `scanCursor`）、非阻塞 `UNLINK` 与模式安全清理（`unlink` / `deleteByPattern`）、Pipeline 批处理、`buildKey` 前缀辅助以及 `reset()` 容器复位能力。
_Avoid_: RedisHelper, CacheUtil, RedisManager, hDelete, sRemove, zRemove, lSize, sSize, reverseRangeWithScores, isKeyExists, setKeyExpire, getKeyExpire, deleteKey, deleteKeys, setVal, getVal

**RedisScriptExecutor**:
受管原子 Lua 脚本执行门面，基于 Core 有界 `ConcurrentLruCache` 缓存 SHA1 预编译脚本（防动态脚本 OOM），提供防路径穿越校验的 Classpath 加载、纯 UTF-8 字符串参数执行（`executeWithStringArgs` / `executeClasspathWithStringArgs`）、`TypeReference<T>` 强类型反序列化以及原生 `scriptLoad` 预热能力。
_Avoid_: LuaUtil, ScriptRunner, RedisLuaTemplate

**RedisAtomicUtil**:
分布式原子计数与业务发号门面，全量采用 `StringRedisSerializer` 纯十进制字符串与 Redis 服务端权威时钟 `TIME`，提供毫秒精度递增递减、精确十进制字符串比较且支持 `KEEPTTL` 的 `compareAndSet`（杜绝 IEEE-754 double 53 位截断 64 位雪花 ID）、`getAndSet` 对称更新、东八区按日/按月/按年自重置流水号生成及零写副作用 `ZCOUNT` 滑动窗口频控原语。
_Avoid_: CounterUtil, RedisCounter, AtomicSequence

### 分布式并发、幂等与流控治理

**DistributedLock**:
声明式分布式锁注解，标注于业务方法上，支持 SpEL 动态键、多键联锁（MultiLock）、条件开关（`condition`）与同类降级方法（`fallbackMethod`），支持六阶加锁模式以及看门狗自动续期与超时快速失败契约。
_Avoid_: RedissonLock, RedisLock, LockAnnotation, SyncLock

**LockMode**:
分布式锁六阶加锁模式强类型枚举，涵盖 `REENTRANT`（可重入排他锁）、`FAIR`（公平排队锁）、`READ`（共享读锁）、`WRITE`（排他写锁）、`FENCED`（单调递增 Fencing Token 栅栏锁，防 GC 停顿脑裂脏写）与 `SPIN`（短临界区无 Pub/Sub 自旋锁）。
_Avoid_: RedisLockType, SyncMode, LockStrategy

**DistributedLockAspect**:
驱动 `@DistributedLock` 的 AOP 环绕切面（默认优先级 `Ordered.HIGHEST_PRECEDENCE + 400`，严格外包 `@Transactional`），基于统一安全 SpEL 基类 `RedisAspectSupport` 求值并全量委托 `DistributedLockTemplate` 统一执行加锁、持锁人校验安全释放与慢锁审计。
_Avoid_: LockInterceptor, DistributedLockHandler, RedissonLockAspect

**DistributedLockTemplate**:
编程式分布式锁受管执行模板，提供支持受检/非受检异常无损穿透的函数式闭包、`executeFenced` 栅栏锁单调令牌执行、`Duration` 强类型重载、去重排序防死锁与数量上限守卫的 MultiLock、争锁超时 `fallback` 降级、非阻塞 `tryExecute`、`isLocked`/`remainTimeToLive`/`forceUnlock` 运维诊断、`finally` 逐锁隔离释放与慢锁审计。
_Avoid_: LockExecutor, RedissonTemplate, DistributedLockManager

**RedisLockUtil**:
编程式分布式锁的全局静态操作门面，底层委托受管单例 `DistributedLockTemplate`，供静态上下文免注入安全执行加锁、栅栏锁与状态诊断闭包。
_Avoid_: LockUtil, RedissonUtil, DistributedLockHelper

**RedisIdempotent**:
面向非 Web 业务链路（MQ 消费、定时调度、内部服务调用）的声明式分布式防重幂等注解（切面默认优先级 `Ordered.HIGHEST_PRECEDENCE + 300`），支持 SpEL 动态唯一键、两阶段独立 `lockExpire` / `expire`、多租户隔离（`tenantIsolated`）、条件开关（`condition`）、降级方法（`fallbackMethod`）与重复策略（`strategy`）。
_Avoid_: BizIdempotent, AntiDuplicate, DeduplicateAnnotation

**DuplicateStrategy**:
分布式防重幂等命中重复请求时的三态处理策略强类型枚举，涵盖 `THROW_EXCEPTION`（默认，立即抛出 `IdempotentException`）、`RETURN_NULL_ON_SUCCESS`（对已完成请求静默返回 `null`）与 `REPLAY_RESULT`（对已完成请求经 `SafeCacheEnvelopeSerializer` 安全重放首次结果且受 `maxResultSize` 体积上限保护）。
_Avoid_: IdempotentAction, DuplicatePolicy, ReplayMode

**RedisIdempotentTemplate**:
非 Web 业务级分布式防重幂等受管执行模板，基于持有者令牌（`ownerToken`）与 1-RTT Lua CAS 原子脚本驱动 `TRYING -> SUCCESS / FAILED` 三态状态机，杜绝超期跨线程误删，支持两阶段 TTL、64 字符超长键 SHA-256 折叠与 `DuplicateStrategy` 三态治理。
_Avoid_: IdempotentExecutor, DeduplicateTemplate, AntiReplayManager

**RedisIdempotentUtil**:
分布式业务防重幂等的全局静态操作门面，底层委托受管单例 `RedisIdempotentTemplate`。
_Avoid_: IdempotentHelper, DeduplicateUtil

**RedisSemaphore**:
声明式分布式信号量并发度治理注解（切面默认优先级 `Ordered.HIGHEST_PRECEDENCE + 350`），用于限制全集群同时执行重型任务（批量导出、模型推理、外部慢接口）的在途并发槽位，支持 SpEL 动态键、租约超时（`leaseTime`）、模式覆盖（`mode`）、条件开关（`condition`）与同类降级（`fallbackMethod`）。
_Avoid_: ConcurrencyLimit, PermitLimit, SemaphoreGuard

**SemaphoreMode**:
分布式信号量底层运行模式强类型枚举，涵盖 `EXPIRABLE`（默认，基于 Redisson `RPermitExpirableSemaphore`，单次许可绑定租约 TTL，节点宕机自动归还防永久死锁）与 `CLASSIC`（经典持久计数 `RSemaphore`，需确保显式释放）。
_Avoid_: SemaphoreType, PermitPolicy, LeaseMode

**RedisSemaphoreTemplate**:
分布式在途并发度（In-Flight Concurrency）受管执行模板，默认采用 `SemaphoreMode.EXPIRABLE` 租约信号量并兼容 `CLASSIC` 模式，提供单/多许可原子获取与 `finally` 精确归还、争用超时降级、动态 `resetPermits` / `addPermits` / `reducePermits` 扩缩容与空闲 `idleTtl` 防内存泄漏。
_Avoid_: SemaphoreExecutor, ConcurrencyLimiter, PermitManager

**RedisSemaphoreUtil**:
分布式受管信号量的全局静态操作门面，底层委托受管单例 `RedisSemaphoreTemplate`。
_Avoid_: SemaphoreHelper, PermitUtil

**RedisRateLimit**:
声明式业务方法级分布式令牌桶限流注解（切面默认优先级 `Ordered.HIGHEST_PRECEDENCE + 200`，居于四阶 AOP 治理链最外层），支持 SpEL 复合维度键、`rate` / `interval` / `permits` / `timeout` 强类型表达、条件开关（`condition`）与降级方法（`fallbackMethod`）。
_Avoid_: MethodRateLimit, RedisThrottle, TokenBucketLimit

**RateLimitResult**:
分布式连续令牌桶限流 1-RTT Lua 原子判定结果不可变 Record，完整透出放行状态（`acquired`）、扣减后剩余令牌数（`remaining`）、窗口容量上限（`limit`）、被拒后精确重试等待毫秒（`retryAfterMillis`）及预计回满时间戳（`resetEpochMillis`）。
_Avoid_: LimitOutcome, TokenBucketResponse, ThrottleStatus

**RedisRateLimiterClient**:
业务级分布式平滑限流客户端，底层采用 1-RTT 单 Key Hash 连续令牌桶 Lua 引擎与服务端权威时钟 `TIME`，支持模块前缀隔离（默认 `ratelimit:`）、速率与窗口热变更即时生效、拒流零写放大、自适应空闲 TTL 自动回收、有界 `maxAcquireWait` 阻塞上限防挂起，并保留原生 `getRateLimiter` 逃生舱。
_Avoid_: RedisLimiter, RateLimitService, TokenBucketClient

**RedisRateLimiterUtil**:
业务级分布式令牌桶限流的全局静态操作门面，底层委托受管单例 `RedisRateLimiterClient`，提供 `tryAcquire`、`tryAcquireWithResult`、`execute`、`getAvailablePermits`、`updateRate` 与 `reset` 一站式静态调用。
_Avoid_: RateLimitHelper, LimiterUtil, StaticRateLimiter

**LettuceProperties**:
定义于 `RedisProperties.LettuceProperties`（前缀 `ateng.boot.redis.lettuce`）的 Lettuce 客户端连接保活与池化校验强类型配置属性组，统管 TCP KeepAlive、激活前探测、连接工厂校验选项与 `commons-pool2` 空闲校验策略。
_Avoid_: LettuceConfig, LettucePoolProperties

**RateLimitProperties**:
定义于 `RedisProperties.RateLimitProperties`（前缀 `ateng.boot.redis.ratelimit`）的限流治理配置属性组，统管启用开关、模块前缀（`prefix`）、固定/自适应空闲过期时长（`idleTtl` / `minIdleTtl`）、阻塞等待上限（`maxAcquireWait`）与切面优先级（`aspectOrder`）。
_Avoid_: RedisRateLimiterConfig, RateLimitTtlProperties

### 多级缓存与布隆防卫

**JitterTtlFunction**:
缓存过期时间随机抖动计算函数，实现 Spring Data Redis `TtlFunction.getTimeToLive(key, value)` 契约，在基准 TTL 上叠加 `1ms ~ maxJitter` 动态随机偏移量以打散集中过期时刻、防御缓存雪崩，并对 `null` 与 `NullValue` 赋予独立短过期时间；在 `RedisCacheTemplate` 批量写回中亦配合对每键实时施加独立随机抖动。
_Avoid_: RandomTtlResolver, AvalancheProtector

**RedisCacheTemplate**:
全景缓存三防（防击穿、防穿透、防雪崩）编程式执行模板，提供进程内无锁 `CompletableFuture` Single-Flight + 分布式 DCL 互斥锁、按 `BatchSliceUtil` 切片与逐锁隔离释放的批量 MGET 防 N+1 回源、每键独立 Jitter TTL、短 TTL 空哨兵写入及事务感知 `evictAfterCommit` / `batchEvictAfterCommit`。
_Avoid_: CacheHelper, SafeCacheTemplate, RedisCacheExecutor

**TwoLevelCache**:
两级缓存核心门面与 SPI 契约，统一编排 L1 本地内存缓存（自适应优先采用 Caffeine，缺省平滑退化为复用 Core `ConcurrentLruCache` 的 `ConcurrentLruMemoryCache`）与 L2 Redis 分布式缓存（默认采用 `::` 分隔符与 `SafeCacheEnvelopeSerializer` 零 `@class` 白名单信封）、L2 剩余 PTTL 裁剪回填 L1、可选防御拷贝、跨节点失效广播协议与集群主节点安全 `SCAN+UNLINK` 清空。
_Avoid_: MultiLevelCache, HybridCache, DoubleCache

**TwoLevelCacheManager**:
Spring Cache 标准适配管理器，将 `@Cacheable`、`@CachePut`、`@CacheEvict` 无缝桥接至 `TwoLevelCache` 引擎，内置 `maxCaches` 动态空间上限守卫与对称 `removeCache` 注销能力。
_Avoid_: HybridCacheManager, MultiCacheManager, DualCacheManager

**CacheEvictMessage**:
两级缓存跨节点失效广播数据契约，封装目标 `cacheName`、缓存键、发起实例唯一 `instanceId` 与全量清空标记，从拓扑上阻断自重入回环。
_Avoid_: InvalidationPayload, EvictionEvent, CacheInvalidateCommand

**RedisBloomFilter**:
基于 Redisson `RBloomFilter` 封装的分布式布隆过滤器门面，提供有界句柄缓存、集群远端配置变更（`rebuild` 后）自动驱逐陈旧句柄透明重载自愈、按写入次数采样（`warnCheckIntervalOps`）与冷却窗（`warnCooldown`）防 `BITCOUNT` 雪崩水位预警、原生切片批量 `addAll`、存活过期 `expire` 与零中断临时键 `RENAME` 双槽原子重建 `rebuild`。
_Avoid_: BloomFilterUtil, RedissonBloom, RedisFilter

**RedisBloomUtil**:
分布式布隆过滤器的全局静态操作门面，底层委托受管单例 `RedisBloomFilter`。
_Avoid_: BloomHelper, StaticBloomFilter

### 分布式异步协同、广播与可观测性

**RedisDelayedQueue**:
基于 Redisson `RDelayedQueue` 与 `RBlockingQueue` 封装的分布式轻量延时任务门面，全量采用 `StringCodec.INSTANCE` 消除 `@class` 多态残留，提供单条/批量与事务感知 `offerAfterCommit` 投递、按 `taskId` 的 O(1) 墓碑逻辑撤单（`cancelByTaskId`）、1-RTT `RList.range` 非破坏检视死信、`dlqMaxSize` 上限裁剪及失败回补受控重放能力。
_Avoid_: DelayQueue, DelayedQueue, TimeoutQueue

**DelayedQueueListener**:
声明式延时队列消费监听注解，由符合 `SmartLifecycle` 契约的受管守护线程池驱动，默认采用非阻塞重新入队指数退避重试（`requeueOnRetry=true`）消除队头阻塞，支持优雅停机在途任务防丢重入、按需开启 Fail-Closed 四维上下文透传（`propagateContext`）与连接断连指数退避。
_Avoid_: RedisDelayedConsumer, DelayMessageListener, QueueSubscriber

**DeadLetterMessage**:
延时队列死信结构化载荷契约（零 `@class` 纯 JSON + 忽略未知字段向后兼容），记录原始队列名、业务载荷、已重试次数、累计重放次数、失败时间、异常类型与错误明细，供死信审计与重放使用。
_Avoid_: BadMessage, PoisonMessage, FailedPayload

**DelayedQueueFailureHandler**:
延时队列终态消费失败处理扩展点（SPI），在重试耗尽转入死信队列后触发，供业务接管外部告警或持久化补偿。
_Avoid_: DelayErrorHandler, DeadLetterCallback, QueueFailureListener

**RedisDelayedQueueUtil**:
延时队列全局静态操作门面，底层委托受管单例 `RedisDelayedQueue`，对称覆盖投递、批量/事务后投递、O(1) 撤单、拉取、死信检视、受控重放与生命周期 `reset()`。
_Avoid_: DelayQueueUtil, StaticDelayQueue, DelayedQueueHelper

**DeadLetterReplay**:
死信受控重放标准机制，针对延时队列（`{queue}:dlq`）与 Stream 死信流（`${stream}:dlq`）中的死信记录，在严格校验 `replayCount < maxReplayAttempts` 防雪崩阈值的前提下，通过游标跳过超限毒丸并自增计数重新投递回原始业务通道；延时队列重放失败自动回补 DLQ，超过最大上限时强行熔断以阻断二次死信风暴。
_Avoid_: DeadLetterResend, RetryDeadLetter, ForceReplay

**PELOrphanClaiming**:
PEL 孤儿消息认领与毒丸熔断自愈机制，针对 Redis Stream 消费者突发崩溃后滞留在待决列表（Pending Entries List, PEL）中超时未确认的消息，由 `SmartLifecycle` 容器按 `claimCheckInterval` 后台巡检或通过 `inspectAndClaimPendingMessages` / `claimPendingMessages` 分流：未超 `maxDeliveryCount` 阈值者自动认领至健康消费者，超限毒丸直接熔断封送死信流并执行原 PEL `XACK` 防止节点间连环炸机。
_Avoid_: OrphanRescue, PendingSteal, StreamRebalance

**StreamAcknowledgment**:
面向 `@RedisStreamListener(autoAck = false)` 手动确认模式的幂等单次 `XACK` 句柄，由 `StreamBootstrap` 按方法参数类型自动注入，保证业务精准控制消息确认时机且重复调用安全幂等。
_Avoid_: StreamAckHandle, ManualStreamAck, RedisAckContext

**RedisStreamTemplate**:
基于 Redis 5.0+ Stream 封装的可靠流式消息与消费组运维门面，提供支持近似定长裁剪（`XADD MAXLEN ~`）与事务感知 `sendAfterCommit` 的消息追加、Core `MessageContextPropagator` 兼容四维上下文注入（不覆写业务字段）、幂等建组、`deleteConsumer` / `info` / `groups` / `consumers` 运维原语、PEL 毒丸分流认领及游标防阻塞死信重放。
_Avoid_: StreamManager, RedisStreamProducer, StreamClient

**RedisStreamUtil**:
Redis Stream 消息流的全局静态操作门面，底层委托受管单例 `RedisStreamTemplate`。
_Avoid_: StreamHelper, StaticStreamClient

**RedisStreamListener**:
基于 Redis Stream 消费组模型的声明式监听注解，由 K8s `HOSTNAME` 感知的受管守护线程池驱动，支持自动建组、自动或基于 `StreamAcknowledgment` 的手动 `XACK`、Fail-Closed 四维上下文激活、PEL 毒丸熔断与停机空载消费者自动清理（`cleanupConsumerOnShutdown`）。
_Avoid_: StreamConsumer, StreamMessageListener, RedisStreamHandler

**StreamDeadLetterMessage**:
Redis Stream 死信结构化载荷契约，封装原始流名、消费组、消费者标识、原始记录 ID、消息内容、重试次数、累计重放次数与终态异常信息。
_Avoid_: StreamBadRecord, PoisonStreamEntry

**StreamFailureHandler**:
Redis Stream 消费终态失败处理扩展点（SPI），提供函数式 `onFailure(StreamDeadLetterMessage)` 与默认双参 `onFailed(StreamDeadLetterMessage, Throwable cause)` 回调契约，在消费组重试耗尽或 PEL 毒丸熔断写入死信流（`${stream}:dlq`）后触发带原因链的告警或审计处理。
_Avoid_: StreamErrorHandler, StreamDeadLetterCallback

**RedisMessagePublisher**:
基于 Redis Pub/Sub 的集群广播发布与受管动态订阅客户端，支持全局 `key-prefix` 自动对齐与 `publishRaw` / `subscribeRaw` 豁免、事务感知 `publishAfterCommit`、来源信封广播 `publishWithEnvelope`（防自回环）、`String` JSON 引号对称解码、强类型 POJO 订阅与防 `null` 误杀全频道退订。
_Avoid_: TopicPublisher, RedisBroadcaster, EventSender

**SubscriptionHandle**:
`RedisMessagePublisher.subscribeManaged(...)` 返回的 `AutoCloseable` 幂等动态退订句柄，封装目标监听器与频道绑定状态，支持在 `try-with-resources` 或组件销毁期安全退订且避免重复注销副作用。
_Avoid_: PubSubTicket, ListenerRegistration, ChannelHandle

**PubSubFailureHandler**:
Redis Pub/Sub 消费与反序列化失败终态扩展点（SPI，默认实现 `LoggingPubSubFailureHandler`），在 `@ChannelTopicListener` 方法执行或消息解码失败时回调告警与审计，保障单条异常消息完全隔离不影响订阅容器运行。
_Avoid_: TopicErrorHandler, PubSubExceptionCallback, BroadcastFailureListener

**ChannelTopicListener**:
基于 Redis Pub/Sub 的声明式频道监听注解，支持精确主题、`${...}` 占位符与通配模式订阅、全局前缀逐点豁免（`rawTopic`）、同节点信封防自回环过滤（`ignoreSelf`）以及多参数强类型安全反序列化分发。
_Avoid_: RedisListener, TopicSubscriber, PubSubConsumer

**RedisMetricsRecorder**:
`ateng-boot-redis` 面向无 Micrometer 依赖解耦的零开销低基数指标记录 SPI（默认 `NOOP`；当类路径存在 `MeterRegistry` 且 `ateng.boot.redis.metrics.enabled=true` 时由 `RedisMetricsConfiguration` 自动装配 `RedisMetrics` 实现），统一采集 `ateng.redis.lock.*`、`idempotent.*`、`ratelimit.*`、`semaphore.*`、`cache.*`、`bloom.*`、`delay.*`、`stream.*` 与 `pubsub.*` 低基数指标，严禁引入 key/userId/orderId 等高基数标签。
_Avoid_: RedisStatsCollector, RedisPrometheusBinder, MetricReporter

### 全局键前缀、切面序与上下文治理

**IdempotentKeyPrefixResolution**:
全局键前缀幂等合成规则（由 `RedisProperties.buildKey(modulePrefix, rawKey)` 统一执行），先规范化全局 `key-prefix` 与二级模块前缀（`lock:`、`idempotent:`、`semaphore:`、`ratelimit:`、`bloom:` 等）末尾英文冒号，再按“先剥离已存在全局前缀、后校验已存在模块前缀”的幂等规则合成物理键，防止拼接出 `sample:sample:` 或 `sample:lock:lock:` 等冗余重复前缀。
_Avoid_: PrefixDoubleConcat, NaiveKeyPrefix, RawKeyPassthroughAll

**ContextPropagationTiers**:
跨组件上下文传播分级与 Fail-Closed 安全治理机制：Redis Stream（`RedisStreamTemplate` + `StreamBootstrap`）复用 Core `MessageContextPropagator` 并兼容历史 `__ateng_*` 元字段实现四维上下文跨节点透传，入站 `X-Ignore-Tenant: true` 默认 Fail-Closed 拦截防租户越权，反序列化前剥离系统元字段且于 `finally` 全量清场；延时队列默认保持纯净业务载荷（显式开启 `delay-queue.propagate-context=true` 时通过内部信封激活同样遵循 Fail-Closed），Pub/Sub 保持纯净载荷，二者均在消费侧前置清理残余上下文并注入独立隔离 `traceId`。
_Avoid_: GlobalContextSerialization, ThreadLocalLeakPropagation, UnscopedTraceSharing
