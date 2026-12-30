# ADR-0125: Redis 安全序列化、并发协调、多级缓存与消息可靠性全面加固架构

- **状态 (Status)**: `Accepted`
- **日期 (Date)**: `2026-12-26`
- **关联模块 (Modules)**: `ateng-boot-redis`、`ateng-boot-samples/ateng-boot-sample-redis`（严格守护 `ateng-boot-satoken` / `ateng-boot-web` / `ateng-boot-observability` / `ateng-boot-ai` / `ateng-boot-social` / `ateng-boot-sample-smoke-test` 跨模块契约，零修改 `ateng-boot-core`）
- **演进溯源 (Extends / Relates to)**: 全面深化 [ADR-0022](./0022-dual-core-redis-and-distributed-coordination-architecture.md)、[ADR-0026](./0026-production-hardening-and-foundations-unification.md) 与 [ADR-0059](./0059-satoken-hierarchical-cache-multi-account-and-zero-trust-closed-loop-architecture.md)，对标 [ADR-0122](./0122-core-security-concurrency-and-reliability-hardening-architecture.md)、[ADR-0123](./0123-web-security-concurrency-protocol-and-governance-hardening-architecture.md) 与 [ADR-0124](./0124-mybatis-plus-security-concurrency-dialect-and-governance-hardening-architecture.md)。

---

## 1. 背景与痛点 (Context)

`ateng-boot-redis` 是全工程核心双核 Redis 基础设施与分布式协同底座，支撑 `satoken` 两级权限缓存、`web` 混合幂等与限流、`observability` 健康探针、`realtime`/`mail`/`notification`/`job-local` 集群广播及 `all` 全家桶。经对全部 56 个主干文件、配置属性、Spring Boot 3.3 / Redisson 3.44 底层行为与跨模块调用链进行逐文件深度审计，并结合真实物理 Redis 真机回归，暴露出四大维度共 33 项 P0 阻断级安全/并发/可靠性漏洞与 44 项 P1 治理隐患：

1. **反序列化 RCE、类型失真与底座装配隐患**：
   - `AtengRedisAutoConfiguration` 直接使用 Redisson 原生 `JsonJacksonCodec`（开启 Jackson `DefaultTyping` 写入 `@class`），引入多态反序列化 RCE 攻击面，且 `DeadLetterMessage` 同样携带 `@JsonTypeInfo(Id.CLASS)`；与此同时，`RedisCacheManager` 与 `DefaultTwoLevelCache` 的纯无类型 JSON 序列化器在 L2 读取 POJO 或泛型 `List<VO>` 时退化为 `LinkedHashMap`，引发运行时 `ClassCastException`；
   - `AtengRedisAutoConfiguration` 装配 Redisson 时忽略 `spring.data.redis.url`、`SslBundles`、哨兵密码与集群读模式/拓扑扫描配置；`RedisMessageListenerContainer` 未绑定有界线程池，沿用 `SimpleAsyncTaskExecutor` 每消息创建野线程；`RedisProperties` 缺少纯 Spring 原生 `Validator` 启动期校验；容器销毁期未对称复位静态门面引用；
   - `RedisUtil` 缺少 `UNLINK` 与非阻塞 `deleteByPattern`，`scanKeys` 无数量保护；`RedisScriptExecutor` 缓存无界且缺失路径穿越防卫与纯字符串参数重载；`RedisAtomicUtil` 混用 JSON 序列化器（导致双引号包裹数值与 `INCRBY` 冲突），Lua CAS 将 64 位雪花 ID 转为 IEEE-754 double 引发 53 位精度截断，滑动窗口使用本地 JVM 时钟且查询带写副作用，发号缺少时区绑定与按月/年 TTL 保护。
2. **分布式锁、幂等、信号量与限流并发正确性漏洞**：
   - 四大 AOP 切面缺少显式 `@Order` 契约，在叠加 `@Transactional` 时可能出现“先放锁后提交事务”脏读灾难，且 SpEL 解析缺乏统一防 DoS 护栏、条件控制与降级机制；
   - `DistributedLockTemplate` 缺失 `FENCED`（单调令牌防脑裂）与 `SPIN` 模式，MultiLock 解锁遇单锁异常会中断其余锁释放；
   - `RedisIdempotentTemplate` 仅用 `RBucket.setIfAbsent("TRYING")` 且异常/完成直接 `delete`/`set` 无持有者令牌校验，导致长耗时请求超时后误删后续正常请求的幂等锁；缺少两阶段独立 `lockExpire`、`REPLAY_RESULT` 安全结果重放与超长键 SHA-256 折叠；
   - `RedisSemaphoreTemplate` 默认使用永久计数的 `RSemaphore`（节点宕机后许可永久泄漏死锁），且缺失声明式 `@RedisSemaphore` 与动态 `reducePermits`；
   - `RedisRateLimiterClient` 底层 `RRateLimiter.trySetRate` 在键已存在时静默返回 `false` 导致动态限流参数永不生效，且拒流路径频繁写盘续期，缺少 1-RTT 原子结果模型（`RateLimitResult`）、阻塞等待上限与声明式 `@RedisRateLimit` / 静态门面 `RedisRateLimiterUtil`。
3. **多级缓存与布隆过滤器高并发及集群隐患**：
   - `RedisCacheTemplate` 存在无本地单飞保护、整批大 Key 单把超大 `MultiLock`、批量写入共享固定 Jitter 引发同时过期雪崩及缺少事务感知 `evictAfterCommit` 问题；
   - `DefaultTwoLevelCache` L2 命中回填 L1 时直接赋满额 L1 TTL（可能超过 L2 剩余寿命引发脏读）、分隔符 `:` 在 `clear()` 时存在 `user:*` 误杀 `user:role:*` 风险、Cluster 模式下 `clear()` 单连接 `SCAN` 遗漏其余分片且缺少可变对象防御拷贝选项；`TwoLevelCacheManager` 动态 `cacheName` 无上限；`ConcurrentLruMemoryCache` 未收敛至 Core `ConcurrentLruCache`；
   - `RedisBloomFilter` 每次 `add` 都触发全位图 O(N) `BITCOUNT` 造成 CPU 雪崩，重复 `getBloomFilter()` 引发冗余 `HGETALL`，缺少原生切片批量写入、`expire` 与双槽原子 `rebuild`；真机回归进一步暴露 Redisson `tryInit` 失败及跨节点 `rebuild` 扩容后缓存句柄内部旧 `size`/`hashIterations` 字段触发 `"Bloom filter config has been changed"` 持续报错。
4. **延时队列、Stream 与 Pub/Sub 异步可靠性和生命周期缺陷**：
   - 三大 `Bootstrap` 容器的 `SmartLifecycle` 生命周期状态不一致（`running` 初始值与 `start/stop` 不可重启，`ChannelTopicBootstrap.destroy()` 反向激活 `@Lazy` 容器）；
   - `DelayedQueueBootstrap` 消费重试默认在工作线程 `Thread.sleep` 引发严重队头阻塞与停机丢消息，缺少 O(1) 撤单、`offerAfterCommit`、`dlqMaxSize` 上限与重放失败回补；
   - `RedisStreamTemplate` 缺少 `XADD MAXLEN ~` 定长裁剪、`sendAfterCommit`、`deleteConsumer` 与 `XINFO` 运维原语；`StreamBootstrap` 消费入站 `X-Ignore-Tenant: true` 缺少 Fail-Closed 防卫，PEL 毒丸无 `maxDeliveryCount` 熔断会在节点间无限循环认领，`replayDeadLetters` 遇队头超限毒丸发生死循环阻塞，且真机测试暴露 `NOGROUP` 自愈建组成功后未复位指数退避导致消费者休眠 30 秒；
   - `RedisMessagePublisher` 与 `@ChannelTopicListener` 未对齐全局 `key-prefix`、发送 JSON 字符串带双引号与接收端裸文本不对称、`unsubscribe(channel, null)` 存在误杀全频道所有监听器的灾难隐患，且缺少 `ignoreSelf`、`SubscriptionHandle` 与 `PubSubFailureHandler` SPI。

---

## 2. 决策内容与落地设计 (Decision)

### 2.1 四阶确定性 AOP 治理链与双核安全序列化架构

```mermaid
flowchart TD
    subgraph AOP["四阶确定性 AOP 治理链（严格外包 Spring @Transactional）"]
        direction LR
        O1["+200 @RedisRateLimit<br/>1-RTT 连续令牌桶拦截"] --> O2["+300 @RedisIdempotent<br/>Owner-Token Lua CAS 三态"]
        O2 --> O3["+350 @RedisSemaphore<br/>EXPIRABLE 租约并发槽位"]
        O3 --> O4["+400 @DistributedLock<br/>六阶锁 + 慢锁审计"]
        O4 --> TX["@Transactional<br/>数据库事务边界"]
    end

    subgraph SecurityCodec["零 @class RCE 免疫序列化双轨底座"]
        direction LR
        C1["SafeJsonJacksonCodec<br/>Redisson 专用 · 禁用 DefaultTyping"]
        C2["SafeCacheEnvelopeSerializer<br/>白名单递归信封 · 根治 POJO/List L2 ClassCastException"]
        C3["StringCodec / StringRedisSerializer<br/>Atomic / Delay / Stream / Idempotent 纯文本原语"]
    end

    subgraph Runtime["双核运行时与低基数可观测闭环"]
        direction LR
        R1["RedisProperties (Spring Validator)<br/>启动期零依赖 Fail-Fast 校验"]
        R2["ManagedRedisMessageListenerContainer<br/>有界受管守护线程池"]
        R3["RedisStaticFacadesLifecycle<br/>9 大静态门面初始化与 DisposableBean 复位"]
        R4["RedisMetricsRecorder / RedisMetrics<br/>可选低基数 Micrometer 指标"]
    end

    AOP --> SecurityCodec --> Runtime
```

- **零 `@class` 安全序列化双轨制**：
  - 新增 `SafeJsonJacksonCodec` 默认替换 Redisson 原生 `JsonJacksonCodec`，严禁 `activateDefaultTyping`（仅当显式配置 `redisson.allow-polymorphic-codec=true` 才允许回退历史多态模式并输出安全告警）；
  - 新增 `SafeCacheEnvelopeSerializer` 赋能 `RedisCacheManager`、`DefaultTwoLevelCache` 与幂等 `REPLAY_RESULT`：以 `__atengType` + 递归容器元素信封记录类型，反序列化前强制核验白名单包前缀（内置 JDK 安全值/集合、`io.github.atengk.`、自动探测的主启动包与用户扩展 `cache.allowed-type-packages`），彻底根治泛型 `List<VO>` / POJO 在 Redis L2 退化为 `LinkedHashMap` 的 `ClassCastException`，同时保持 100% 免疫 Gadget RCE。
- **底座治理与原生原语加固**：
  - `RedisProperties` 实现纯 Spring 原生 `org.springframework.validation.Validator` 校验全部 13 个子属性组；`AtengRedisAutoConfiguration` 完整解析 `spring.data.redis.url` / 哨兵密码 / 集群读模式与拓扑扫描 / `SslBundles`，以 `ManagedRedisMessageListenerContainer` 替换无界 `SimpleAsyncTaskExecutor`，并通过 `RedisStaticFacadesLifecycle` 统一初始化与在 `destroy()` 对称 `reset()` 全部 9 大静态门面；
  - 新增可选零依赖 SPI `RedisMetricsRecorder` 与条件装配实现 `RedisMetrics`（`ateng.redis.*` 9 大子系统低基数指标，零 key/userId 高基数标签）；
  - `RedisUtil` 补齐 `unlink`、`deleteByPattern` 与有界 `scanKeys`；`RedisScriptExecutor` 切换 Core `ConcurrentLruCache` 有界缓存（`script.max-cache-size=1024`）、拦截 `..` 路径穿越并补齐 `executeWithStringArgs` / `executeClasspathWithStringArgs`；`RedisAtomicUtil` 全量收敛 `StringRedisSerializer` 纯十进制字符串、精确字符串 CAS（支持 `KEEPTTL` 与 64 位雪花 ID 无损）、东八区跨日/月/年自适应 TTL 发号与服务端时钟 `TIME` + 无写副作用 `ZCOUNT` 滑动窗口。

### 2.2 六阶锁、持有者令牌幂等、租约信号量与 1-RTT 连续令牌桶

- **统一安全 AOP 基座 (`RedisAspectSupport`) 与四阶有序链**：统一复用 Core `SpelUtil` 反 DoS 求值（内建 `#tenantId`/`#userId` 上下文变量）、`condition` 条件开关与同类 `fallbackMethod`（支持无参/同参/尾参异常签名），明确切面序 `+200 @RedisRateLimit -> +300 @RedisIdempotent -> +350 @RedisSemaphore -> +400 @DistributedLock -> @Transactional`。
- **六阶分布式锁 (`LockMode` / `DistributedLockTemplate`)**：扩展 `LockMode.FENCED`（`executeFenced` 透出单调递增 Fencing Token 防脑裂）与 `LockMode.SPIN`（短临界区自旋锁），补齐 `Duration` 重载、`isLocked`/`remainTimeToLive`/`forceUnlock` 运维原语、MultiLock 字典序去重 + `maxMultiLockKeys`（默认 64）上限 + 逐锁独立 `try/catch` 释放。
- **持有者令牌幂等 (`RedisIdempotentTemplate` / `DuplicateStrategy`)**：以 1-RTT Lua `ACQUIRE_OR_INSPECT` / `CAS_TRANSITION` / `CAS_DELETE` 强绑定每次调用唯一 `ownerToken`，根治超时误删并发灾难；引入两阶段独立 `lockExpire` + `expire`、超长键 64 字符 SHA-256 折叠，支持 `THROW_EXCEPTION` / `RETURN_NULL_ON_SUCCESS` / `REPLAY_RESULT`（经 `SafeCacheEnvelopeSerializer` 落盘且受 `maxResultSize=64KB` 防护）。
- **租约信号量 (`@RedisSemaphore` / `SemaphoreMode`)**：默认切换 `SemaphoreMode.EXPIRABLE`（基于 Redisson `RPermitExpirableSemaphore`，单次许可绑定 `defaultLeaseTime=30s`，宕机自动归还防死锁），保留 `CLASSIC` 兼容模式；补齐 `@RedisSemaphore` 切面、`reducePermits` 缩容与空闲 `idleTtl=24h` 防泄漏。
- **1-RTT 连续令牌桶 (`RedisRateLimiterClient` / `@RedisRateLimit` / `RedisRateLimiterUtil`)**：全面替换旧 `RRateLimiter` 为单 Key Hash 连续令牌桶 Lua 脚本（服务端 `TIME` 权威时钟 + 请求携带最新速率/窗口热生效 + 拒流零写放大 + 自适应空闲 TTL + `RateLimitResult` 精确五元组），绑定 `ratelimit:` 模块前缀与 `maxAcquireWait=30s` 阻塞上限，补齐 `@RedisRateLimit` 与 `RedisRateLimiterUtil`。

### 2.3 多级缓存防卫与布隆过滤器集群自愈

- **编程式三防缓存 (`RedisCacheTemplate`)**：引入进程内无锁 `CompletableFuture` Single-Flight 合并热点回源；`batchGetOrLoad` 实施 `maxBatchKeys=200` 护栏、按 `batchLockSliceSize=32` 分片加锁与逐锁安全释放、逐键独立 Jitter TTL 防雪崩；补齐事务感知 `evictAfterCommit` / `batchEvictAfterCommit`。
- **L1+L2 两级缓存 (`DefaultTwoLevelCache` / `TwoLevelCacheManager`)**：L1 退化实现复用 Core `ConcurrentLruCache` 并支持按条目独立 TTL；L2 命中回填 L1 默认启用 `syncL2Ttl=true` 按剩余 `PTTL` 动态裁剪防脏读；默认采用 `::` 键分隔符根除前缀误删（支持配置回 `:` 兼容存量）；Cluster 模式下遍历全部主节点执行 `SCAN+UNLINK`；提供可选 `l1.defensiveCopy`（基于 Core `JsonUtil.deepClone`）与 `maxCaches=256` / `removeCache` 防爆。
- **分布式布隆过滤器 (`RedisBloomFilter`)**：有界 `ConcurrentLruCache` 缓存 `RBloomFilter` 句柄；写入按 `warnCheckIntervalOps=1000` 采样检测容量并绑定 `warnCooldown=5m` 防 `BITCOUNT` 雪崩与日志风暴；`addAll` 切换原生切片批量接口；新增 `expire` 与零停机双槽原子 `rebuild`（临时键灌数 + `RENAME`）；**针对 Redisson `tryInit` 失败字段残留及跨节点 `rebuild` 后引发的 `"Bloom filter config has been changed"`，在 `tryInit` 返回 `false` 时立即失效句柄并在读写路径自动驱逐陈旧句柄透明重载重试 1 次**，实现全集群无缝平滑扩容。

### 2.4 延时队列、Stream 与 Pub/Sub 异步可靠闭环

- **严格 `SmartLifecycle` 契约**：三大 `Bootstrap` 统一以 `running=false` 初始化、在 `afterSingletonsInstantiated` 仅收集元数据并校验参数、`start()` 拉起守护线程且支持 `stop()` 后重启；`ChannelTopicBootstrap.destroy()` 在无已注册监听器时绝不反向激活 `@Lazy` 容器。
- **非阻塞延时队列 (`RedisDelayedQueue` / `DelayedQueueBootstrap`)**：全量 `StringCodec.INSTANCE` 消除 `@class`；新增 `offer(queue, taskId, msg, delay)`、`offerBatch`、`offerAfterCommit` 与 O(1) 墓碑 `cancelByTaskId`（`cancelTombstoneTtl=7d`）；消费重试默认采用非阻塞重新入队指数退避（`requeueOnRetry=true`、`maxRetryDelay=5m`）消除队头阻塞，停机未完成在途任务自动重入队兜底；DLQ 支持 `dlqMaxSize=10000` 上限裁剪、1-RTT `RList.range` 检视与重放失败回补；按需通过 `propagateContext=true` 激活 Fail-Closed 四维上下文。
- **可靠 Stream 消息流 (`RedisStreamTemplate` / `StreamBootstrap`)**：`send` 支持 `XADD MAXLEN ~` 近似裁剪与 `sendAfterCommit`，注入四维上下文复用 Core `MessageContextPropagator`（不覆盖业务同名字段）且消费端默认 Fail-Closed 拦截未授权 `X-Ignore-Tenant: true`；支持 `autoAck=false` 注入幂等 `StreamAcknowledgment`；PEL 后台按 `claimCheckInterval` 巡检分流，`deliveryCount >= maxDeliveryCount` 毒丸直接封送死信并 `XACK`；`replayDeadLetters` 采用游标推进跳过超限毒丸防队头死锁；`NOGROUP` 消费组自愈建组成功后立即复位轮询退避避免休眠失联；支持 `deleteConsumer`/`info`/`groups`/`consumers` 与 `cleanupConsumerOnShutdown=true` 自动清理空载临时消费者。
- **Pub/Sub 集群广播 (`RedisMessagePublisher` / `ChannelTopicBootstrap`)**：默认 `applyKeyPrefix=true` 对齐全局前缀（支持 `publishRaw`/`subscribeRaw` 与 `@ChannelTopicListener(rawTopic=true)` 逐点豁免）；修复 `String` JSON 引号收发对称解码；支持 `publishAfterCommit`、`publishWithEnvelope` + `ignoreSelf` 防本机回环、`subscribeManaged` 返回 `AutoCloseable` `SubscriptionHandle`、`PubSubFailureHandler` 失败隔离 SPI 及强制 `Assert.notNull(listener)` 阻断误杀全频道监听。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

### 正向收益
1. **安全与数据正确性零妥协**：全栈彻底消灭 `@class` 反序列化 RCE 攻击面，以白名单安全信封根治 L2 泛型 `ClassCastException`，补齐入站 `X-Ignore-Tenant` Fail-Closed、持有者令牌 CAS 防误删、64 位雪花精确字符串 CAS 与 1-RTT 连续令牌桶热生效，全部 33 项 P0 缺陷清零；
2. **高并发与集群生产韧性跃升**：虚拟线程零 `synchronized` 临界区防 Pinning、默认租约信号量防宕机死锁、非阻塞延时重试消除队头阻塞、PEL 毒丸熔断防连环炸机、布隆过滤器采样防 `BITCOUNT` 雪崩及跨节点 `rebuild` 透明句柄自愈、`NOGROUP` 自愈瞬时恢复；
3. **100% 跨模块平滑兼容与双模真机验证**：零修改 `ateng-boot-core` 与下游模块，完整守护 `satoken` 权限缓存、`DefaultTwoLevelCache` 10 参构造器、`ConcurrentLruMemoryCache(long, Duration)` 与 9 大静态门面；通过离线全模块（`redis` 241 项、`satoken` 241 项、`sample-redis` 44 项、`sample-smoke-test` 4 项）与 `local` 真实物理 Redis（44 项）双模全绿验收。

### 妥协与迁移注意事项
1. **Redisson 默认关闭 `@class` 多态序列化**：默认切换 `SafeJsonJacksonCodec`；若历史 Redis 中已存在由旧版 Redisson `JsonJacksonCodec` 写入的强依赖 `@class` 复杂多态对象且尚未完成双读迁移，需临时显式开启 `ateng.boot.redis.redisson.allow-polymorphic-codec=true` 过渡；
2. **默认前缀与分隔符规范收紧**：
   - `RedisRateLimiterClient` 新增默认模块前缀 `ratelimit:`（历史依赖无前缀限流键可配置 `ateng.boot.redis.ratelimit.prefix=""`）；
   - `DefaultTwoLevelCache` 默认键分隔符对齐 Spring Cache 规范升级为 `::`（历史需复用单冒号旧键可配置 `ateng.boot.redis.two-level.key-separator=":"`）；
   - Pub/Sub 默认开启 `pub-sub.apply-key-prefix=true` 隔离多环境频道（跨环境共享公共频道可通过 `pub-sub.apply-key-prefix=false` 或注解 `rawTopic = true` / `publishRaw` 豁免）；
3. **信号量与延时重试默认模式升级**：信号量默认切换至 `SemaphoreMode.EXPIRABLE`（防宕机永久死锁；存量强依赖原生 `RSemaphore` 计数键可设 `ateng.boot.redis.semaphore.mode=CLASSIC`）；延时队列重试默认切换至 `requeue-on-retry=true` 非阻塞指数退避（如需沿用原线程本地休眠阻塞重试可设为 `false`）；
4. **白名单缓存信封扩展**：`SafeCacheEnvelopeSerializer` 已自动放行 JDK 安全类型、`io.github.atengk.` 及 `@SpringBootApplication` 启动类所在根包；若业务缓存了第三方自定义包名下的 POJO，需将该包前缀加入 `ateng.boot.redis.cache.allowed-type-packages`。
