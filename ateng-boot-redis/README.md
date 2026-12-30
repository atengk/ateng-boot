# ateng-boot-redis 企业级双核 Redis 与分布式协同 Starter

[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.13-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![JDK](https://img.shields.io/badge/JDK-17%2B%20(21%20VT%20Ready)-blue.svg)](https://openjdk.org/)
[![Dual Core](https://img.shields.io/badge/Engine-Lettuce%20%2B%20Redisson-red.svg)](#2-双核架构安全序列化与核心不变量)
[![Serialization](https://img.shields.io/badge/Codec-Zero%20%40class%20%2B%20Safe%20Envelope-orange.svg)](#21-双核引擎与零-class-双轨安全序列化)

`ateng-boot-redis` 是面向生产环境的企业级 Redis 基础设施与分布式协同 Starter。基于 **Spring Data Redis (Lettuce) + Redisson** 双核原生融合架构，彻底消除 `@class` 多态反序列化 RCE 攻击面与网关空闲断连隐患；以白名单安全信封根治 POJO 与泛型 `List<VO>` 的 L2 `ClassCastException`；构建四阶确定性 AOP 治理链（`+200 @RedisRateLimit -> +300 @RedisIdempotent -> +350 @RedisSemaphore -> +400 @DistributedLock -> @Transactional`），一站式收敛基础数据结构、有界受管 Lua / 纯十进制原子原语、六阶分布式锁、持有者令牌幂等、默认租约信号量、1-RTT 连续令牌桶、三防与两级协同缓存、自愈布隆过滤、非阻塞退避延时队列、Stream 可靠消息流、Pub/Sub 集群广播及可选低基数 Micrometer 度量，全栈恪守 `Duration`/`DataSize` 强类型与虚拟线程防 Pinning 规范。

---

## 0. 特性与公共 API 全景速查矩阵

> 可在下表 30 秒内定位全部 13 个子域的核心门面、注解、SPI、配置项（`ateng.boot.redis.*`）与锚定验证源头（100% 对齐模块公共 API 与 [示例工程 README](../ateng-boot-samples/ateng-boot-sample-redis/README.md)）。

| 能力域 | 核心注解 / 受管组件 / SPI | 关键公共方法 / 配置属性（`ateng.boot.redis.*`） | 典型应用场景 | 锚定验证源头（`*Test` / Sample） |
| :--- | :--- | :--- | :--- | :--- |
| **基础数据与安全序列化** | `RedisTemplate<String, Object>`<br>`RedisUtil`<br>`RedisSerializerFactory`<br>`SafeJsonJacksonCodec`<br>`SafeCacheEnvelopeSerializer` | `RedisUtil`: `buildKey`、`hasKey`、`expire`、`getExpire`、`persist`、`delete`、`unlink`、`deleteByPattern`、`scan` / `scanKeys` / `scanCursor`、`set` / `get`、`hSet` / `hGet` / `hGetAll` / `hDel` / `hScan`、`lPush` / `lRange` / `lRem`、`sAdd` / `sMembers`、`zAdd` / `zIncrBy` / `zRevRangeWithScores`、`geoAdd`、`setBit`、`pfAdd`、`executePipelined`、`init` / `reset`；配置：`key-prefix`、`redisson.allow-polymorphic-codec`、`cache.type-envelope-enabled`、`cache.allowed-type-packages` | 零 `@class` 安全编码、泛型列表防 `ClassCastException`、购物车 Hash、热销榜 ZSet、非阻塞 `SCAN+UNLINK`、Pipeline 预热 | `RedisUtilTest`<br>`RedisSerializerFactoryTest`<br>`SafeCacheEnvelopeSerializerTest`<br>`RedisOpsAndScriptController` |
| **受管 Lua 与原子原语** | `RedisScriptExecutor`<br>`RedisAtomicUtil` | `RedisScriptExecutor`: `execute`、`execute(TypeReference)`、`executeWithStringArgs`、`executeClasspath`、`executeClasspathWithStringArgs`、`scriptLoad`、`getCacheSize`；`RedisAtomicUtil`: `set`、`get`、`increment` / `decrement`、`compareAndSet`（64 位无损精确字符串 + `KEEPTTL`）、`getAndSet`、`generateDailySeq`（支持自定义 `datePattern`/`ZoneId` 按日/月/年自适应 TTL）、`slidingWindowCheck`、`slidingWindowCheckWithRemaining`、`isAllowedBySlidingWindow`、`getSlidingWindowCount`、`init` / `reset`；配置：`script.max-cache-size` | 优惠券原子核销、防路径穿越有界 SHA1 缓存、纯字符串参数 Lua、东八区跨天流水号、服务端时钟 `TIME` 滑窗 | `RedisScriptExecutorTest`<br>`RedisAtomicUtilTest`<br>`RedisOpsAndScriptController` |
| **六阶分布式锁** | `@DistributedLock`<br>`DistributedLockAspect` (`+400`)<br>`DistributedLockTemplate`<br>`RedisLockUtil`<br>`LockMode` / `FencedLockFunction` | `@DistributedLock(key, keys, prefix, mode, waitTime, leaseTime, timeUnit, message, fallbackMethod, condition)`；`LockMode`: `REENTRANT` / `FAIR` / `READ` / `WRITE` / `FENCED` / `SPIN`；`execute`（含 `Duration` 重载、`fallback`、`List<String>` 联锁）、`executeFenced`、`tryExecute`、`isLocked`、`remainTimeToLive`、`forceUnlock`、`init` / `reset`；配置：`lock.enabled`、`lock.prefix`、`lock.wait-time`、`lock.lease-time`、`lock.slow-threshold`、`lock.watchdog-timeout`、`lock.aspect-order`、`lock.max-multi-lock-keys` | 秒杀防超卖、跨服务可重入结算、读写规则保护、栅栏锁 Fencing Token 防脑裂脏写、自旋锁、多 SKU 联锁、锁诊断 | `DistributedLockTemplateTest`<br>`DistributedLockAspectTest`<br>`RedisLockUtilTest`<br>`RedisLockController` |
| **持有者令牌防重幂等** | `@RedisIdempotent`<br>`RedisIdempotentAspect` (`+300`)<br>`RedisIdempotentTemplate`<br>`RedisIdempotentUtil`<br>`DuplicateStrategy` / `IdempotentStatus` | `@RedisIdempotent(key, prefix, expire, lockExpire, deleteOnFailure, onFailure, strategy, tenantIsolated, message, fallbackMethod, condition)`；`DuplicateStrategy`: `THROW_EXCEPTION` / `RETURN_NULL_ON_SUCCESS` / `REPLAY_RESULT`；`execute`、`tryAcquire`、`setSuccess`、`setFailed`、`delete`、`getStatus`、`isSuccess` / `isTrying` / `isFailed`、`getBucket`、`formatKey`、`init` / `reset`；配置：`idempotent.enabled`、`idempotent.prefix`、`idempotent.default-expire`、`idempotent.lock-expire`、`idempotent.delete-on-failure`、`idempotent.duplicate-strategy`、`idempotent.max-result-size`、`idempotent.aspect-order` | 支付回调防重、两阶段超时防卡死、`REPLAY_RESULT` 重复请求安全重放、Lua CAS 持有者令牌防误删、超长键 SHA-256 折叠 | `RedisIdempotentTemplateTest`<br>`RedisIdempotentAspectTest`<br>`RedisIdempotentUtilTest`<br>`RedisIdempotentController` |
| **租约信号量与 1-RTT 限流** | `@RedisSemaphore`<br>`RedisSemaphoreAspect` (`+350`)<br>`RedisSemaphoreTemplate` / `Util`<br>`SemaphoreMode`<br>`@RedisRateLimit`<br>`RedisRateLimitAspect` (`+200`)<br>`RedisRateLimiterClient` / `Util`<br>`RateLimitResult` | `SemaphoreMode`: `EXPIRABLE`（默认租约防死锁） / `CLASSIC`；`execute`、`tryAcquire`、`release`、`trySetPermits`、`addPermits`、`reducePermits`、`resetPermits`、`availablePermits`、`delete`、`getExpirableSemaphore`、`getSemaphore`、`init` / `reset`；`RedisRateLimiterClient`/`Util`: `tryAcquire`、`tryAcquireWithResult` -> `RateLimitResult(acquired, remaining, limit, retryAfterMillis, resetEpochMillis)`、`acquire`、`execute`、`getAvailablePermits`、`updateRate`、`reset`、`delete`、`getRateLimiter`、`init` / `reset`；配置：`semaphore.*`、`ratelimit.*` | 外部征信通道租约型并发隔离、动态扩缩容、1-RTT 连续令牌桶方法/网关限流（热变更即时生效）、短信滑窗防刷 | `RedisSemaphoreTemplateTest`<br>`RedisRateLimiterClientTest`<br>`RedisTrafficController` |
| **非阻塞退避延时队列** | `RedisDelayedQueue`<br>`RedisDelayedQueueUtil`<br>`@DelayedQueueListener`<br>`DelayedQueueBootstrap`<br>`DelayedQueueFailureHandler`<br>`DeadLetterMessage` | `offer`、`offer(queue, taskId, msg, delay)`、`offerBatch`、`offerAfterCommit`、`cancelByTaskId`、`isTaskCancelled`、`poll`、`take`、`peek`、`remove`、`size` / `delayedSize`、`getDeadLetterSize`、`pollDeadLetter`、`peekDeadLetters`（1-RTT `range`）、`replayDeadLetter` / `replayDeadLetters`（失败回补）、`clear` / `clearDeadLetterQueue`、`destroy`、`init` / `reset`；配置：`delay-queue.*`（含 `requeue-on-retry`、`max-retry-delay`、`dlq-max-size`、`propagate-context`、`cancel-tombstone-ttl`、`shutdown-timeout`） | 订单超时关单、O(1) 墓碑提前撤单、非阻塞指数退避重试防队头阻塞、事务提交后投递、有界 DLQ 检视与受控重放 | `RedisDelayedQueueTest`<br>`DelayedQueueBootstrapTest`<br>`RedisDelayQueueController` |
| **Stream 可靠流消息** | `RedisStreamTemplate`<br>`RedisStreamUtil`<br>`@RedisStreamListener`<br>`StreamAcknowledgment`<br>`StreamBootstrap`<br>`StreamFailureHandler`<br>`StreamDeadLetterMessage` | `send`、`send(stream, payload, maxLen, approximate)`、`sendAfterCommit`、`createGroup` / `destroyGroup`、`deleteConsumer`、`info` / `groups` / `consumers`、`acknowledge`、`read`、`pendingSummary` / `pending`、`claim` / `claimPendingMessages` / `inspectAndClaimPendingMessages`、`size` / `trim`、`peekDeadLetters`、`replayDeadLetter` / `replayDeadLetters`（游标防阻塞）、`clearDeadLetters`、`init` / `reset`；配置：`stream.*`（含 `retry-delay`、`dead-letter-enabled`、`max-delivery-count`、`claim-check-interval`、`max-len`、`dlq-max-len`、`start-offset`、`cleanup-consumer-on-shutdown`、`shutdown-timeout`、`instance-id`） | 订单流削峰解耦、Fail-Closed 四维上下文透传、手动 `StreamAcknowledgment`、PEL 毒丸熔断、`NOGROUP` 自愈复位、停机清理僵尸消费者 | `RedisStreamTemplateTest`<br>`RedisStreamUtilTest`<br>`StreamBootstrapTest`<br>`RedisStreamController` |
| **Pub/Sub 主题广播** | `RedisMessagePublisher`<br>`SubscriptionHandle`<br>`@ChannelTopicListener`<br>`ChannelTopicBootstrap`<br>`PubSubFailureHandler`<br>`LoggingPubSubFailureHandler` | `publish`、`publishRaw`、`publishAfterCommit`、`publishWithEnvelope`、`subscribe` / `subscribeChannel` / `subscribeManaged` / `subscribeRaw`、`unsubscribe(topic, listener)`、`getListenerContainer`；`@ChannelTopicListener(value / topics / topic / patterns, concurrency, rawTopic, ignoreSelf)`；配置：`pub-sub.enabled`、`pub-sub.apply-key-prefix`、`pub-sub.concurrency`、`pub-sub.queue-capacity`、`pub-sub.ignore-self`、`pub-sub.shutdown-timeout` | 全站公告广播、通配配置刷新、`ignoreSelf` 防本机自回环、`AutoCloseable` 幂等退订、失败隔离 SPI | `RedisMessagePublisherTest`<br>`ChannelTopicBootstrapTest`<br>`RedisPubSubController` |
| **单级 / 三防 / 两级缓存** | `RedisCacheManager`<br>`RedisCacheTemplate`<br>`JitterTtlFunction`<br>`TwoLevelCacheManager`<br>`TwoLevelCache` / `DefaultTwoLevelCache`<br>`ConcurrentLruMemoryCache`<br>`CaffeineL1MemoryCache` | `RedisCacheTemplate`: `getOrLoad`（进程内单飞 + 分布式 DCL）、`batchGetOrLoad`（分片锁 + 逐键 Jitter）、`put` / `evict` / `batchEvict` / `evictAfterCommit` / `batchEvictAfterCommit` / `hasKey`；`TwoLevelCacheManager`: `removeCache`、`maxCaches`；`TwoLevelCache`: `put(k, v, ttl)`、`evictLocal`、`clearLocal`、`get(k, type)`；配置：`cache.*`（含 `type-envelope-enabled`、`max-batch-keys`、`batch-lock-slice-size`）、`two-level.*`（含 `key-separator`、`max-caches`、`l1.defensive-copy`、`l1.sync-l2-ttl`） | 字典泛型列表缓存、防击穿/穿透/雪崩/N+1、L2 剩余 PTTL 裁剪回填 L1、集群主节点 `SCAN+UNLINK` 清空与广播失效 | `JitterTtlFunctionTest`<br>`RedisCacheTemplateTest`<br>`TwoLevelCacheManagerTest`<br>`TwoLevelCacheTest`<br>`ConcurrentLruMemoryCacheTest`<br>`L1MemoryCacheFactoryTest`<br>`RedisCacheController` |
| **分布式布隆过滤器** | `RedisBloomFilter`<br>`RedisBloomUtil`<br>`BloomFilterBootstrap` | `tryInit`、`add` / `addAll`（原生切片批量）、`contains` / `containsAll`、`count`、`getExpectedInsertions`、`getFalseProbability`、`getUsageRate`、`isOverCapacity`、`isExists`、`expire`、`rebuild`（双槽临时键 `RENAME` 原子切换）、`delete`、`buildKey`、`init` / `reset`；配置：`bloom.warn-threshold`、`bloom.warn-check-interval-ops`、`bloom.warn-cooldown`、`bloom.fail-fast-on-startup`、`bloom-filters.<name>.*` | 黑名单海量拦截、写入采样防 `BITCOUNT` 雪崩、零中断双槽扩容重建与跨节点配置变更透明句柄重载自愈 | `RedisBloomFilterTest`<br>`RedisCacheController` |
| **双核装配、保活校验与低基数指标** | `AtengRedisAutoConfiguration`<br>`RedisProperties` (`Validator`)<br>`ManagedRedisMessageListenerContainer`<br>`RedisStaticFacadesLifecycle`<br>`RedisMetricsConfiguration`<br>`RedisMetricsRecorder` / `RedisMetrics` | 启动期纯 Spring `Validator` 零依赖校验；Redisson `url`/哨兵/集群/`SslBundles` 全适配；容器销毁期 9 大静态门面 `DisposableBean` 对称复位；`ateng.redis.*` 9 大子系统低基数 Micrometer 指标；配置：`enabled`、`lettuce.*`、`redisson.*`、`metrics.enabled` | 跨网 TCP KeepAlive、可选 `commons-pool2` 校验、有界监听池防野线程、可选 Prometheus 低基数指标采集 | `AtengRedisAutoConfigurationTest`<br>`RedisPropertiesTest`<br>`RedisMetricsTest`<br>`SampleRedisIntegrationTest` |

---

## 1. 模块定位与快速起步

### 1.1 模块定位

- **核心底座依赖**：依赖 `ateng-boot-core`，复用全局安全异常体系（`BusinessException` / `IdempotentException` / `CommonResultCode`）、有界无锁缓存（`ConcurrentLruCache`）、反 DoS SpEL（`SpelUtil`）、分片切片（`BatchSliceUtil`）、默认 Fail-Closed 消息上下文传播（`MessageContextPropagator`）与深拷贝原语（`JsonUtil.deepClone`）。
- **双核零侵入融合**：共享 Spring Boot 原生 `spring.data.redis.*`（含 `url` / 单机 / 哨兵 / 集群 / SSL 与 `SslBundles`）同时装配 `RedisTemplate` 与 `RedissonClient`（均标注 `@ConditionalOnMissingBean`），默认关闭 Redisson `@class` 多态序列化并接入有界 `ManagedRedisMessageListenerContainer`。
- **防御性自动装配与生命周期对称**：[`AtengRedisAutoConfiguration`](./src/main/java/io/github/atengk/boot/redis/autoconfigure/AtengRedisAutoConfiguration.java) 标注 `@AutoConfigureAfter(AtengCoreAutoConfiguration.class)` 与 `@AutoConfigureBefore({RedisAutoConfiguration.class, CacheAutoConfiguration.class})`，通过 `RedisStaticFacadesLifecycle` 在容器就绪后统一绑定全部 **9 大静态门面** 并在容器关闭时对称 `reset()` 杜绝测试与热重启跨上下文引用泄漏。

### 1.2 Maven 引入坐标

**方式一：通过 `ateng-boot-bom` 统一纳管版本（推荐）**

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.github.atengk</groupId>
            <artifactId>ateng-boot-bom</artifactId>
            <version>1.2.2</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-redis</artifactId>
    </dependency>
    <!-- 可选：开启两级缓存高性能 Caffeine L1 时引入（缺类时自动降级为 Core ConcurrentLruCache） -->
    <dependency>
        <groupId>com.github.ben-manes.caffeine</groupId>
        <artifactId>caffeine</artifactId>
    </dependency>
    <!-- 可选：开启 Lettuce 连接池空闲校验治理时引入 -->
    <dependency>
        <groupId>org.apache.commons</groupId>
        <artifactId>commons-pool2</artifactId>
    </dependency>
    <!-- 可选：采集 ateng.redis.* 低基数 Micrometer 指标时引入（引入 ateng-boot-observability 时自动具备） -->
    <dependency>
        <groupId>io.micrometer</groupId>
        <artifactId>micrometer-core</artifactId>
    </dependency>
</dependencies>
```

**方式二：独立显式版本号引入**

```xml
<dependencies>
    <dependency>
        <groupId>io.github.atengk</groupId>
        <artifactId>ateng-boot-redis</artifactId>
        <version>1.2.2</version>
    </dependency>
</dependencies>
```

### 1.3 最小可用配置与极简实战代码

只需配置标准 `spring.data.redis.*` 连接参数（按需附加 `ateng.boot.redis.key-prefix`），即可零样板代码直接注入并调用基础操作、六阶分布式锁与三防缓存：

```yaml
spring:
  data:
    redis:
      host: 127.0.0.1
      port: 6379
      database: 0
      timeout: 3000ms

ateng:
  boot:
    redis:
      key-prefix: demo
```

```java
// 1:1 提取自 StockDeductScenarioService：声明式可重入锁防超卖（@DistributedLock）
@DistributedLock(key = "'product:' + #request.productId", waitTime = 3000, leaseTime = 5000, mode = LockMode.REENTRANT)
public StockDeductResultVO deductStock(StockDeductRequest request) {
    Long productId = request.getProductId();
    int count = request.getCount();
    Integer currentStock = stockTable.get(productId);
    if (currentStock == null) {
        throw new BusinessException("商品不存在: " + productId);
    }
    if (currentStock < count) {
        throw new BusinessException("库存不足，当前库存: " + currentStock + ", 拟扣减: " + count);
    }
    int remaining = currentStock - count;
    stockTable.put(productId, remaining);
    return StockDeductResultVO.builder()
            .productId(productId)
            .remainingStock(remaining)
            .success(true)
            .message("库存扣减成功")
            .build();
}
```

---

## 2. 双核架构、安全序列化与核心不变量

### 2.1 双核引擎与零 `@class` 双轨安全序列化

```mermaid
flowchart TD
    CFG["spring.data.redis.* (url / 单机 / 哨兵 / 集群 / SslBundles)"] --> L["Spring Data Redis (Lettuce)<br/>RedisTemplate / CacheManager / Stream / PubSub / Atomic / Lua"]
    CFG --> R["Redisson (Netty Pool)<br/>RLock / RFencedLock / RPermitExpirableSemaphore / Lua RateLimit / RBloomFilter / RDelayedQueue"]
    L --> S1["SafeCacheEnvelopeSerializer<br/>白名单递归信封 (__atengType) · 根治 POJO/List L2 ClassCastException"]
    L --> S2["StringRedisSerializer<br/>Key / Atomic / Stream 纯十进制与 UTF-8 原语"]
    R --> S3["SafeJsonJacksonCodec<br/>禁用 DefaultTyping · 零 @class RCE 免疫"]
    R --> S4["StringCodec.INSTANCE<br/>DelayQueue / Idempotent / Lua 参数纯文本协议"]
```

- **彻底消灭 `@class` 反序列化 RCE**：Redisson 默认切换 `SafeJsonJacksonCodec`（严禁 `activateDefaultTyping`），延时队列与幂等状态机统一采用 `StringCodec.INSTANCE` + 显式反序列化，仅在显式声明 `redisson.allow-polymorphic-codec=true` 时才兼容旧版多态存储；
- **彻底根治 Spring Cache L2 `ClassCastException`**：`RedisCacheManager`、`DefaultTwoLevelCache` 与幂等 `REPLAY_RESULT` 统一通过 `SafeCacheEnvelopeSerializer` 编码递归白名单信封（自动放行 JDK 安全值/集合、`io.github.atengk.`、`@SpringBootApplication` 启动根包及用户扩展 `cache.allowed-type-packages`），保障缓存 POJO 与泛型 `List<VO>` 跨节点读取 100% 精确还原真实类型。

### 2.2 四阶确定性 AOP 治理链

当同一业务方法同时标注多个分布式治理注解及 Spring `@Transactional` 时，框架按以下显式 `@Order` 优先级从外向内包裹执行，确保“拒流/防重不占锁，锁彻底覆盖数据库事务提交”：

| 执行顺序 | 切面 Bean | 默认 `@Order` | 覆写配置项 | 核心职责 |
| :---: | :--- | :---: | :--- | :--- |
| **1** | `RedisRateLimitAspect` (`@RedisRateLimit`) | `HIGHEST_PRECEDENCE + 200` | `ateng.boot.redis.ratelimit.aspect-order` | 最外层 1-RTT 连续令牌桶削峰拦截，被拒流量不消耗后续锁与事务连接 |
| **2** | `RedisIdempotentAspect` (`@RedisIdempotent`) | `HIGHEST_PRECEDENCE + 300` | `ateng.boot.redis.idempotent.aspect-order` | 持有者令牌 Lua CAS 防重与结果重放，拦阻并发与历史重放 |
| **3** | `RedisSemaphoreAspect` (`@RedisSemaphore`) | `HIGHEST_PRECEDENCE + 350` | `ateng.boot.redis.semaphore.aspect-order` | 全集群在途并发度租约槽位治理，防止重任务打垮下游 |
| **4** | `DistributedLockAspect` (`@DistributedLock`) | `HIGHEST_PRECEDENCE + 400` | `ateng.boot.redis.lock.aspect-order` | 细粒度资源互斥锁，**严格外包 `@Transactional`（`LOWEST_PRECEDENCE`）**，杜绝“先放锁后提交”脏读 |

### 2.3 全局键前缀 `key-prefix` 幂等合成规范与生效范围

[`RedisProperties.buildKey(modulePrefix, rawKey)`](./src/main/java/io/github/atengk/boot/redis/properties/RedisProperties.java) 严格执行 **幂等去重解析（Idempotent Key Prefix Resolution）**：自动规范化末尾英文冒号 `:`，若业务键已携带全局前缀 `key-prefix` 或模块前缀（`lock:`、`idempotent:`、`semaphore:`、`ratelimit:`、`bloom:`），自动剥离避免拼出 `sample:sample:` 或 `sample:lock:lock:`。

| 组件 / 入口 | 是否自动挂载全局 `key-prefix` | 二级模块前缀来源 | 配置 `key-prefix: sample`、业务入参 `<k>` 时最终物理 Key |
| :--- | :--- | :--- | :--- |
| **`RedisUtil` 原生数据操作** (`set` / `hSet` / `zAdd` / `scan` / `unlink`) | ❌ 保留调用方原始键 | 无（按需显式调用 `RedisUtil.buildKey(k)`） | `<k>`（显式调用 `RedisUtil.buildKey(k)` 时为 `sample:<k>`） |
| **`RedisAtomicUtil`** (`incr` / `compareAndSet` / `slidingWindowCheck` / `generateDailySeq`) | ✅ 全量方法通过 `formatKey` 自动挂载 | 无 | `sample:<k>` |
| **`RedisScriptExecutor`** (`execute` / `executeWithStringArgs` / `executeClasspath`) | ❌ 保持传入 `keys` 列表原样 | 由业务显式传入 | `<k>`（透传脚本 `KEYS[i]`） |
| **`@DistributedLock` / `DistributedLockTemplate` / `RedisLockUtil`** | ✅ 自动挂载 | `lock.prefix`（默认 `lock:`）或注解 `prefix` | `sample:lock:<k>` |
| **`@RedisIdempotent` / `RedisIdempotentTemplate` / `RedisIdempotentUtil`** | ✅ 自动挂载 | `idempotent.prefix`（默认 `idempotent:`） | `sample:idempotent:<k>`（超 64 字符自动 SHA-256 折叠） |
| **`@RedisSemaphore` / `RedisSemaphoreTemplate` / `RedisSemaphoreUtil`** | ✅ 自动挂载 | `semaphore.prefix`（默认 `semaphore:`） | `sample:semaphore:<k>` |
| **`@RedisRateLimit` / `RedisRateLimiterClient` / `RedisRateLimiterUtil`** | ✅ 自动挂载 | `ratelimit.prefix`（默认 `ratelimit:`，可设 `""` 兼容存量） | `sample:ratelimit:<k>` |
| **`RedisBloomFilter` / `RedisBloomUtil`** (`tryInit` / `add` / `contains` / `rebuild`) | ✅ 自动挂载 | 固定二级前缀 `bloom:` | `sample:bloom:<filterName>` |
| **`RedisDelayedQueue` / `RedisDelayedQueueUtil`** | ✅ 全队列通过 `resolveQueueName` 自动挂载 | 死信追加 `delay-queue.dead-letter-suffix`（默认 `:dlq`） | `sample:<queueName>`（死信：`sample:<queueName>:dlq`；撤单墓碑：`sample:<queueName>:cancel:<taskId>`） |
| **`RedisStreamTemplate` / `RedisStreamUtil`** | ✅ 主流与死信流通过 `formatStreamKey` 自动挂载 | 死信流追加 `stream.dlq-suffix`（默认 `:dlq`） | `sample:<stream>`（死信：`sample:<stream>:dlq`） |
| **`RedisMessagePublisher` / `@ChannelTopicListener`** | ✅ 默认受 `pub-sub.apply-key-prefix=true` 管控 | 无（可通过 `publishRaw`/`subscribeRaw` 或 `rawTopic=true` 逐点豁免） | `sample:<topic>`（豁免时为 `<topic>`） |
| **`RedisCacheManager`** (`@Cacheable` 等) | ✅ `key-prefix` 非空时自动挂载 | Spring Cache 规范 `cacheName::` | `sample:<cacheName>::<key>`（未配 `key-prefix` 时为 `<cacheName>::<key>`） |
| **`RedisCacheTemplate`** (`getOrLoad` / `batchGetOrLoad`) | ✅ 自动挂载 | 防击穿互斥锁固定二级前缀 `lock:cache:` | 数据键 `sample:<k>`；互斥锁 `sample:lock:cache:<k>` |
| **`TwoLevelCacheManager` / `DefaultTwoLevelCache`** | ✅ L2 数据键与跨节点广播 `topic` 均自动挂载 | `two-level.key-separator`（默认 `::`，可配置回 `:` 兼容存量） | L2 键 `sample:<cacheName>::<key>`；广播频道 `sample:<topic>` |

### 2.4 跨组件上下文传播分级与 Fail-Closed 防线

| 上下文维度 | Redis Stream (`RedisStreamTemplate` + `StreamBootstrap`) | 延时队列 (`DelayedQueueBootstrap`) | Pub/Sub (`ChannelTopicBootstrap`) |
| :--- | :--- | :--- | :--- |
| **跨节点透传维度** | **默认全四维透传（复用 Core `MessageContextPropagator` + 兼容历史 `__ateng_*`）**：发送端不覆写业务已有 `traceId`/`timestamp` 字段；消费端剥离系统元字段后绑定 POJO | **默认纯净载荷**：不序列化用户/租户身份；按需开启 `delay-queue.propagate-context=true` 时经内部信封携带四维头 | **纯净业务载荷**：不将用户登录态或租户身份序列化至广播载荷 |
| **入站安全与线程隔离** | 入站 `X-Ignore-Tenant: true` 默认 **Fail-Closed 拦截**（受 `ateng.boot.core.context.allow-inbound-ignore-tenant=false` 管控）；`finally` 无条件执行 `RedisConsumptionContext.clearAll()` 全量清场 | 开启透传时同样遵循 **Fail-Closed**；默认关闭时每次消费前清场并生成独立隔离 `traceId`，`finally` 全量清理 | 消费前清理历史残余上下文并生成独立隔离 `traceId`，`finally` 全量清理 |

---

## 3. 基础数据操作与受管 Lua / 原子原语

对应示例控制器：[`RedisOpsAndScriptController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisOpsAndScriptController.java) & [`ScriptExecutionScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/ScriptExecutionScenarioService.java)

> 将 `RedisUtil` 多数据结构操作与非阻塞 `UNLINK` 清理、有界防穿越 `RedisScriptExecutor` 与纯十进制精确字符串 `RedisAtomicUtil` 收敛于基础数据层。

### 3.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      enabled: true
      key-prefix: sample
      script:
        # 预编译 Lua 脚本有界 LRU 缓存上限（防动态脚本撑爆堆内存）
        max-cache-size: 1024
```

### 3.2 1:1 真实 Sample 核心代码

**1）Classpath 优惠券原子扣减脚本 (`scripts/coupon_deduct.lua`)**

```lua
-- scripts/coupon_deduct.lua
local key = KEYS[1]
local deduct = tonumber(ARGV[1])
local raw = redis.call('get', key)
local current = 0
if raw then
    if type(raw) == 'string' then
        raw = string.gsub(raw, '^"*(.-)"*$', '%1')
    end
    current = tonumber(raw) or 0
end

if current >= deduct then
    local remaining = current - deduct
    redis.call('set', key, tostring(remaining))
    return remaining
else
    return -1
end
```

**2）基础操作、非阻塞模式清理、纯字符串参数 Lua 与前缀对齐 CAS（截取自真实 Sample）**

```java
// 1. 购物车 Hash、热销榜 ZSet、安全 SCAN 与非阻塞 SCAN+UNLINK 清理（RedisOpsAndScriptController）
RedisUtil.hSet(CART_PREFIX + request.getUserId(), request.getSkuId(), item);
Double newScore = RedisUtil.zIncrBy(RANK_KEY, member, request.getDeltaScore());
Set<ZSetOperations.TypedTuple<Object>> tupleSet = RedisUtil.zRevRangeWithScores(RANK_KEY, 0, limit - 1);
long deleted = scriptExecutionScenarioService.deleteByPattern(pattern, count);

// 2. Classpath Lua 核销与纯字符串参数执行（避免 JSON 序列化为字符串参数套双引号破坏 tonumber）
Long remaining = scriptExecutionScenarioService.executeClasspathScript(
        "scripts/coupon_deduct.lua", Long.class, List.of(couponKey), request.getDeductCount());

String echoed = scriptExecutionScenarioService.executeInlineWithStringArgs(
        "return ARGV[1]", String.class, List.of(key), payload);

// 3. 精确十进制字符串 CAS（64 位雪花 ID 无损 + KEEPTTL）与东八区跨天流水号（RedisOpsAndScriptController）
boolean success = scriptExecutionScenarioService.compareAndSet(
        request.getKey(), request.getExpect(), request.getUpdate());
Long currentVal = scriptExecutionScenarioService.getAtomicLong(request.getKey());
String fullOrderNo = scriptExecutionScenarioService.generateDailyOrderNo(prefix, width);
```

### 3.3 核心机制与边界防御

- **禁绝 `KEYS *` 与阻塞大 `DEL`**：`RedisUtil.scanKeys` / `deleteByPattern` 基于 `ScanOptions` 游标分批遍历，批量删键优先走非阻塞 `UNLINK` 异步释放大 Key 内存；
- **防路径穿越与有界脚本缓存**：`RedisScriptExecutor` 底层使用 Core `ConcurrentLruCache` 替代无界 `ConcurrentHashMap`，并显式拦截含 `..` 的恶意 Classpath 路径；`executeWithStringArgs` / `executeClasspathWithStringArgs` 强制使用 `StringRedisSerializer` 传参杜绝 JSON 双引号干扰；
- **64 位雪花无损 CAS 与服务端权威时钟**：`RedisAtomicUtil` 全量使用 `StringRedisSerializer` 纯十进制字符串，Lua CAS 按精确字符串比对并保留 `KEEPTTL`（彻底消除 Lua double 53 位精度截断）；按日/月/年发号显式绑定东八区（`GMT+8`）并自适应 2 天 / 62 天 / 400 天安全保留 TTL；滑动窗口采用 Redis 服务端 `TIME` 消除节点时钟漂移，计数查询走无写副作用 `ZCOUNT`。

### 3.4 预期控制台呈现

```text
INFO  [           main] [a1b2c3d4...] a.b.s.r.s.ScriptExecutionScenarioService : [ScriptExecution] 执行受管 Classpath Lua 脚本: path=scripts/coupon_deduct.lua, keys=[sample:coupon:stock:COUPON_NEW_USER]
INFO  [           main] [a1b2c3d4...] a.b.s.r.s.ScriptExecutionScenarioService : [ScriptExecution] 执行纯字符串参数 Lua 脚本: keys=[sample:script:echo]
INFO  [           main] [a1b2c3d4...] a.b.s.r.s.ScriptExecutionScenarioService : [ScriptExecution] 非阻塞模式清理完成: pattern=sample:temp:clean:*, count=50, deleted=2
INFO  [           main] [NO-TRACE]    a.b.s.r.s.ScriptExecutionScenarioService : [ScriptExecution] CAS 执行结果: key=atomic:cas:order1001, expect=10, update=20, success=true
```

---

## 4. 六阶一体化分布式锁

对应示例控制器：[`RedisLockController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisLockController.java) & [`StockDeductScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/StockDeductScenarioService.java) & [`OrderSettlementService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/OrderSettlementService.java)

> 统一声明式 `@DistributedLock`、编程式 `DistributedLockTemplate` 与静态门面 `RedisLockUtil`，全面覆盖 **可重入 / 公平 / 读 / 写 / 栅栏（Fenced）/ 自旋（Spin）** 六阶锁模式、MultiLock 联锁、争锁降级与运维状态探针。

### 4.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      key-prefix: sample
      redisson:
        lock-watchdog-timeout: 30s
      lock:
        enabled: true
        prefix: "lock:"
        wait-time: 3s
        # -1ms 代表激活 Redisson 看门狗自动续期
        lease-time: -1ms
        slow-threshold: 3000ms
        watchdog-timeout: 30s
        # 严格外包 @Transactional（默认 HIGHEST_PRECEDENCE + 400）
        aspect-order: -2147483248
        # MultiLock 单次最大联锁键数上限
        max-multi-lock-keys: 64
```

### 4.2 1:1 真实 Sample 核心代码

```java
// 1. 跨 Bean 可重入结算锁（OrderSettlementService -> StockDeductScenarioService）
@DistributedLock(key = "'product:' + #request.productId", waitTime = 3000, leaseTime = 5000, mode = LockMode.REENTRANT)
public OrderSettleVO settleOrder(OrderSettleRequest request) {
    StockDeductResultVO deductResult = stockDeductScenarioService.deductStock(
            StockDeductRequest.builder()
                    .productId(request.getProductId())
                    .count(request.getQuantity())
                    .build());
    return OrderSettleVO.builder()
            .orderId(request.getOrderId())
            .productId(request.getProductId())
            .remainingStock(deductResult.getRemainingStock())
            .status("SETTLED")
            .build();
}

// 2. 栅栏锁受保护写入（LockMode.FENCED：透出严格单调递增 Fencing Token 防 GC 停顿脑裂脏写）
public FencedLockResultVO executeFencedWrite(String resourceId) {
    String key = "fenced:" + resourceId;
    return distributedLockTemplate.executeFenced(
            key,
            Duration.ofSeconds(3),
            Duration.ofSeconds(5),
            token -> FencedLockResultVO.builder()
                    .resourceId(resourceId)
                    .fencingToken(token)
                    .message("栅栏锁受保护写入成功，下游存储可校验 token 单调性防过期写覆盖")
                    .build(),
            null
    );
}

// 3. 短临界区自旋锁（LockMode.SPIN）与运行态锁诊断探针（StockDeductScenarioService）
@DistributedLock(key = "'spin:' + #resourceId", waitTime = 1000, leaseTime = 3000, mode = LockMode.SPIN)
public StaticLockVO executeSpinCheck(String resourceId) {
    return StaticLockVO.builder()
            .resourceId(resourceId)
            .locked(true)
            .message("自旋锁短临界区校验成功")
            .build();
}

public LockStatusVO getLockStatus(String resourceId) {
    String key = "product:" + resourceId;
    boolean locked = distributedLockTemplate.isLocked(key);
    Duration remainTtl = distributedLockTemplate.remainTimeToLive(key);
    return LockStatusVO.builder()
            .resourceId(resourceId)
            .locked(locked)
            .remainTimeToLiveMs(remainTtl != null ? remainTtl.toMillis() : -2L)
            .build();
}
```

### 4.3 核心机制与边界防御

- **防脑裂栅栏令牌 (`LockMode.FENCED`)**：基于 Redisson `RFencedLock.tryLockAndGetToken`，每次成功加锁颁发全集群严格单调递增 `Long token`；下游数据库可通过 `WHERE fencing_token < :token` 彻底阻断 Full GC 导致的过期持锁者脏写覆盖；
- **MultiLock 排序防死锁与逐锁隔离释放**：多键联锁自动去重并按字典序升序排序加锁，强制受 `lock.max-multi-lock-keys`（默认 64）约束；`finally` 中对每把子锁单独包裹 `isHeldByCurrentThread()` + `try/catch` 释放，杜绝单锁异常导致其余锁泄漏；
- **声明式条件与降级**：`@DistributedLock` 支持 `condition` SpEL 条件开关与 `fallbackMethod` 同类降级方法（支持无参、同参、同参+尾参 `Throwable` 三种签名），并通过 `RedisAspectSupport` 统一启用 Core `SpelUtil` 反 DoS 防护。

### 4.4 预期控制台呈现

```text
INFO  [           main] [aa41bf6f...] i.g.a.b.s.r.s.OrderSettlementService     : [OrderSettle] 跨 Bean 重入扣减库存成功: orderId=ORD_SETTLE_2001, remainingStock=95
INFO  [           main] [4549c0dd...] i.g.a.b.s.r.s.StockDeductScenarioService : [StockDeduct] 获取栅栏锁成功，颁发单调 Fencing Token: key=fenced:sync:report:001, token=1
INFO  [           main] [4549c0dd...] i.g.a.b.s.r.s.StockDeductScenarioService : [StockDeduct] 自旋锁获取成功: resourceId=sync:report:001
```

---

## 5. 轻量可靠延时队列与 O(1) 撤单重放

对应示例控制器：[`RedisDelayQueueController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisDelayQueueController.java) & [`OrderDelayScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/OrderDelayScenarioService.java) & [`SampleDelayedQueueFailureHandler`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/handler/SampleDelayedQueueFailureHandler.java)

> 全量采用 `StringCodec.INSTANCE` 消除 `@class` 多态污染，内置非阻塞重新入队指数退避重试、O(1) 墓碑撤单、事务感知投递、有界 DLQ 1-RTT 检视与失败回补受控重放。

### 5.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      key-prefix: sample
      delay-queue:
        enabled: true
        retry-times: 3
        retry-delay: 3s
        # 非阻塞指数退避重试（默认 true 消除队头阻塞，最大间隔上限 5m）
        requeue-on-retry: true
        max-retry-delay: 5m
        dead-letter-enabled: true
        dead-letter-suffix: ":dlq"
        # 死信队列上限（防止故障期撑爆 Redis 内存）
        dlq-max-size: 10000
        max-replay-attempts: 3
        # 按 taskId 逻辑撤单墓碑保留时长（须大于业务最大延时时长）
        cancel-tombstone-ttl: 7d
        # 默认 false 保持纯净载荷；按需开启 Fail-Closed 四维上下文信封透传
        propagate-context: false
        shutdown-timeout: 15s
```

### 5.2 1:1 真实 Sample 核心代码

```java
// 1. 支持可选 taskId 投递、事务提交后投递与 O(1) 墓碑撤单（OrderDelayScenarioService）
public void sendOrderCancelTask(String orderId, Duration delay, String reason, String taskId) {
    String effectiveReason = StringUtils.hasText(reason) ? reason : "订单未支付超时自动取消";
    OrderDelayPayload payload = new OrderDelayPayload(orderId, effectiveReason, System.currentTimeMillis());
    if (StringUtils.hasText(taskId)) {
        redisDelayedQueue.offer(QUEUE_ORDER_CANCEL, taskId, payload, delay);
    } else {
        redisDelayedQueue.offer(QUEUE_ORDER_CANCEL, payload, delay);
    }
}

public void sendOrderCancelTaskAfterCommit(String orderId, Duration delay, String reason) {
    String effectiveReason = StringUtils.hasText(reason) ? reason : "订单未支付超时自动取消";
    OrderDelayPayload payload = new OrderDelayPayload(orderId, effectiveReason, System.currentTimeMillis());
    redisDelayedQueue.offerAfterCommit(QUEUE_ORDER_CANCEL, payload, delay);
}

public boolean cancelOrderTask(String taskId) {
    return redisDelayedQueue.cancelByTaskId(QUEUE_ORDER_CANCEL, taskId);
}

// 2. 声明式监听消费与 DLQ 1-RTT 检视/受控重放（OrderDelayScenarioService）
@DelayedQueueListener(queue = QUEUE_ORDER_CANCEL, concurrency = 1)
public void onOrderCancel(OrderDelayPayload payload) {
    if (payload != null && payload.getOrderId() != null && payload.getOrderId().contains("POISON")) {
        throw new BusinessException("毒丸订单触发模拟异常: orderId=" + payload.getOrderId());
    }
    consumedOrders.add(payload);
    latch.countDown();
}

public List<DeadLetterMessage<OrderDelayPayload>> peekCancelOrderDeadLetters(int limit) {
    return redisDelayedQueue.peekDeadLetters(QUEUE_ORDER_CANCEL, limit, OrderDelayPayload.class);
}

public int replayCancelOrderDeadLetters(int maxCount, Duration delay) {
    return redisDelayedQueue.replayDeadLetters(QUEUE_ORDER_CANCEL, maxCount, delay);
}
```

### 5.3 核心机制与边界防御

- **非阻塞指数退避重试与停机防丢**：默认 `requeue-on-retry=true`，失败任务不再在工作线程内 `Thread.sleep` 阻塞后续正常消息，而是按 $delay \times 2^{retryCount}$ 封顶 `max-retry-delay` 重新投递回延时队列；若停机中断尚未完成重试或在途投递，框架兜底安全回推队列；
- **O(1) 墓碑逻辑撤单**：投递时绑定 `taskId`，用户提前支付后调用 `cancelByTaskId` 仅以 O(1) 写入短键墓碑（替代高成本 O(N) 扫描移除），消息到期拉出时 `DelayedQueueBootstrap` 消费墓碑并静默跳过；
- **1-RTT 死信检视与失败回补**：`peekDeadLetters` 采用 `RList.range(0, limit - 1)` 单次网络往返读取，`dlq-max-size` 自动裁剪旧死信防内存溢出；`replayDeadLetter` 遇重新入队异常自动将死信回补至 DLQ 防止死信凭空丢失。

### 5.4 预期控制台呈现

```text
INFO  [           main] [a2d4c6e8...] i.g.a.b.s.r.s.OrderDelayScenarioService  : [OrderDelay] O(1) 墓碑撤单: queue=sample:order:cancel, taskId=TASK_REVOKE_001
ERROR [:order:cancel-1] [4bb57393...] i.g.a.b.s.r.s.OrderDelayScenarioService  : [OrderDelay] 声明式监听捕获毒丸订单，抛出异常触发重试: orderId=POISON_ORD_CTRL_002
WARN  [:order:cancel-1] [4bb57393...] b.s.r.h.SampleDelayedQueueFailureHandler : [DelayedQueueAlert] 捕获延时任务重试耗尽告警: queue=sample:order:cancel, retryCount=3, error=毒丸订单触发模拟异常: orderId=POISON_ORD_CTRL_002
```

---

## 6. Redis 5.0+ Stream 可靠流消息与自愈引擎

对应示例控制器：[`RedisStreamController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisStreamController.java) & [`StreamEventScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/StreamEventScenarioService.java) & [`SampleStreamFailureHandler`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/handler/SampleStreamFailureHandler.java)

> 依托 Redis 5.0+ Stream 消费组语义，集成近似定长 `XADD MAXLEN ~`、Fail-Closed 四维上下文透传、手动 `StreamAcknowledgment`、PEL 毒丸熔断、`NOGROUP` 自愈复位、游标防阻塞死信重放与停机空载消费者清理。

### 6.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      stream:
        enabled: true
        retry-times: 3
        retry-delay: 500ms
        poll-timeout: 2s
        batch-size: 10
        dead-letter-enabled: true
        dlq-suffix: ":dlq"
        max-replay-attempts: 3
        # PEL 孤儿消息投递超限直接熔断送死信，防节点间连环炸机
        max-delivery-count: 5
        claim-idle-time: 1m
        claim-check-interval: 10s
        claim-batch-size: 20
        # 写入近似上限裁剪（0 表示不限）与死信流上限裁剪
        max-len: 0
        dlq-max-len: 10000
        start-offset: "0"
        cleanup-consumer-on-shutdown: true
        shutdown-timeout: 15s
        # 留空自动感知 K8s HOSTNAME 或生成无锁 UUID
        instance-id:
```

### 6.2 1:1 真实 Sample 核心代码

```java
// 1. 模板 / 静态 / 事务提交后投递与声明式消费组监听（StreamEventScenarioService）
public RecordId sendOrderEvent(OrderStreamEvent event) {
    return redisStreamTemplate.send(STREAM_ORDER_EVENTS, event);
}

public void sendOrderEventAfterCommit(OrderStreamEvent event) {
    redisStreamTemplate.sendAfterCommit(STREAM_ORDER_EVENTS, event);
}

@RedisStreamListener(stream = STREAM_ORDER_EVENTS, group = GROUP_ORDER_PROCESSOR, concurrency = 1, autoAck = true)
public void onOrderEvent(OrderStreamEvent event) {
    if (event != null && event.getOrderId() != null && event.getOrderId().contains("POISON")) {
        throw new BusinessException("Stream 流事件毒丸订单触发模拟异常: orderId=" + event.getOrderId());
    }
    receivedEvents.add(event);
    latch.countDown();
}

// 2. 运维概览 (XINFO GROUPS)、僵尸消费者清理 (DELCONSUMER)、PEL 认领与受控死信重放（StreamEventScenarioService）
public StreamInfoVO getStreamInfo() {
    Long length = redisStreamTemplate.size(STREAM_ORDER_EVENTS);
    List<String> groupNames = new ArrayList<>();
    try {
        StreamInfo.XInfoGroups groups = redisStreamTemplate.groups(STREAM_ORDER_EVENTS);
        if (groups != null) {
            for (StreamInfo.XInfoGroup group : groups) {
                groupNames.add(group.groupName());
            }
        }
    } catch (Exception ex) {
        log.debug("[StreamEvent] 读取 XINFO GROUPS 跳过: {}", ex.getMessage());
    }
    return StreamInfoVO.builder()
            .stream(STREAM_ORDER_EVENTS)
            .length(length != null ? length : 0L)
            .groupNames(groupNames)
            .build();
}

public boolean deleteConsumer(String consumerName) {
    return redisStreamTemplate.deleteConsumer(STREAM_ORDER_EVENTS, GROUP_ORDER_PROCESSOR, consumerName);
}

public List<MapRecord<String, Object, Object>> claimPendingMessages(String newConsumer, Duration minIdleTime, int count) {
    return redisStreamTemplate.claimPendingMessages(
            STREAM_ORDER_EVENTS, GROUP_ORDER_PROCESSOR, newConsumer, minIdleTime, count);
}

public int replayDeadLetters(int count) {
    return redisStreamTemplate.replayDeadLetters(STREAM_ORDER_EVENTS, count);
}
```

### 6.3 核心机制与边界防御

- **Fail-Closed 四维上下文透传与手动确认**：发送端复用 Core `MessageContextPropagator` 并兼容历史 `__ateng_*` 元字段（`putIfAbsent` 绝不覆写业务字段）；消费端默认阻断未授权入站 `X-Ignore-Tenant: true`；当 `@RedisStreamListener(autoAck = false)` 时可在监听方法参数中直接声明 `StreamAcknowledgment ack` 实现幂等单次手动 `XACK`；
- **PEL 毒丸熔断与 `NOGROUP` 自愈瞬时恢复**：后台按 `claim-check-interval` 巡检 PEL，`inspectAndClaimPendingMessages` 将 `deliveryCount >= maxDeliveryCount` 的超限毒丸直接转入死信并 `XACK`；遇到外部删除流触发 `NOGROUP` 时穿透因果链自动幂等重建消费组并立即复位轮询退避，避免消费者进入长休眠；
- **游标防阻塞重放与僵尸消费者治理**：`replayDeadLetters` 使用 `Range.rightUnbounded(Range.Bound.exclusive(lastId))` 推进游标，自动跳过队头已达 `max-replay-attempts` 上限的死信避免阻塞后续正常死信；停机阶段若消费者 `pending == 0` 自动执行 `XGROUP DELCONSUMER` 防止滚动发版堆积僵尸元数据。

### 6.4 预期控制台呈现

```text
INFO  [           main] [d45e5b12...] i.g.a.b.s.r.s.StreamEventScenarioService : [StreamEvent] 模板门面投递订单流事件: stream=stream:order:events, event=OrderStreamEvent(orderId=ORD_STREAM_CTRL_001, amount=199.99, eventType=ORDER_CREATED)
INFO  [der_processor-1] [d45e5b12...] i.g.a.b.s.r.s.StreamEventScenarioService : [StreamEvent] 监听到消费组流事件: orderId=ORD_STREAM_CTRL_001, eventType=ORDER_CREATED, amount=199.99
INFO  [           main] [88c74fcd...] i.g.a.b.s.r.s.StreamEventScenarioService : [StreamEvent] 清理消费组消费者: stream=stream:order:events, group=group:order:processor, consumer=orphan-recover-worker, removed=true
```

---

## 7. 持有者令牌分布式防重幂等

对应示例控制器：[`RedisIdempotentController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisIdempotentController.java) & [`IdempotentScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/IdempotentScenarioService.java)

> 声明式 `@RedisIdempotent`（切面 `+300`）+ 编程式 `RedisIdempotentTemplate` + 静态门面 `RedisIdempotentUtil`，基于 1-RTT Lua CAS 持有者令牌（`ownerToken`）与两阶段独立超时驱动 `TRYING -> SUCCESS / FAILED` 三态状态机，支持安全结果重放。

### 7.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      idempotent:
        enabled: true
        prefix: "idempotent:"
        # 终态幂等凭证保留时长
        default-expire: 10m
        # 执行中占位锁独立超时（可选；短时长如 30s 防业务僵死长期阻塞重试）
        lock-expire: 30s
        delete-on-failure: true
        # 重复请求默认拦截策略：THROW_EXCEPTION / RETURN_NULL_ON_SUCCESS / REPLAY_RESULT
        duplicate-strategy: THROW_EXCEPTION
        # REPLAY_RESULT 缓存单次结果最大体积上限（超限降级仅记状态防打爆 Redis）
        max-result-size: 64KB
        aspect-order: -2147483348
```

### 7.2 1:1 真实 Sample 核心代码

```java
// 1. 声明式支付回调防重与异常自动释放（IdempotentScenarioService）
@RedisIdempotent(
        key = "'idemp:pay:' + #request.paymentNo",
        expire = "60s",
        deleteOnFailure = true,
        message = "支付回调正在处理中或已处理完成，请勿重复通知"
)
public PaymentCallbackVO handlePaymentCallback(PaymentCallbackRequest request) {
    successProcessCount.incrementAndGet();
    return PaymentCallbackVO.builder()
            .paymentNo(request.getPaymentNo())
            .orderId(request.getOrderId())
            .processed(true)
            .message("支付回调处理成功，账务已入账")
            .build();
}

// 2. DuplicateStrategy.REPLAY_RESULT + 两阶段 lockExpire/expire 安全结果重放（IdempotentScenarioService）
@RedisIdempotent(
        key = "'idemp:replay:' + #request.paymentNo",
        lockExpire = "10s",
        expire = "60s",
        strategy = DuplicateStrategy.REPLAY_RESULT
)
public PaymentCallbackVO handlePaymentReplay(PaymentCallbackRequest request) {
    int seq = successProcessCount.incrementAndGet();
    return PaymentCallbackVO.builder()
            .paymentNo(request.getPaymentNo())
            .orderId(request.getOrderId())
            .processed(true)
            .message("首次入账成功（执行序号 #" + seq + "，后续重复请求将安全重放本结果）")
            .build();
}
```

### 7.3 核心机制与边界防御

- **持有者令牌 1-RTT Lua CAS 防跨线程误删**：抢占时写入 `TRYING:<ownerToken>`；成功流转 `SUCCESS` / `SUCCESS_RESULT` 或失败删除均通过 Lua 脚本核对当前值是否完全等于本线程持有的 `TRYING:<ownerToken>`，彻底杜绝请求 A 超时后误删请求 B 正在执行中的幂等锁；
- **两阶段 TTL 与三态重复策略**：`lockExpire` 管控执行期占位锁寿命，`expire` 管控终态防重凭证寿命；`REPLAY_RESULT` 经由 `SafeCacheEnvelopeSerializer` 序列化落盘且受 `max-result-size`（默认 `64KB`）保护，重复提交时无需重跑业务直接返回首次安全 VO；
- **键清洗与防超长折叠**：自动清洗控制字符，业务键超过 64 字符时自动折叠为确定性 SHA-256 摘要，杜绝畸形超长 Key 污染 Redis 内存；支持 `tenantIsolated = true` 叠加租户逻辑隔离。

### 7.4 预期控制台呈现

```text
INFO  [           main] [fab95055...] i.g.a.b.s.r.s.IdempotentScenarioService  : [IdempotentScenario] 首次执行 REPLAY_RESULT 支付入账: paymentNo=PAY_REPLAY_2001, execSeq=1
WARN  [           main] [NO-TRACE]    i.g.a.b.r.i.RedisIdempotentTemplate      : [RedisIdempotent] 重复操作已被拦截: key=idempotent:idemp:order:ORD_IDEMP_001
```

---

## 8. 租约信号量并发治理与 1-RTT 连续令牌桶限流

对应示例控制器：[`RedisTrafficController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisTrafficController.java) & [`SemaphoreThrottlingScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/SemaphoreThrottlingScenarioService.java)

> 收敛默认 `EXPIRABLE` 租约信号量（`@RedisSemaphore` / `RedisSemaphoreTemplate` / `RedisSemaphoreUtil`）、1-RTT 单 Key Hash 连续令牌桶（`@RedisRateLimit` / `RedisRateLimiterClient` / `RedisRateLimiterUtil` / `RateLimitResult`）与服务端时钟滑动窗口三大流量防线。

### 8.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      semaphore:
        enabled: true
        prefix: "semaphore:"
        # 默认 EXPIRABLE 租约型防宕机死锁（历史兼容可配 CLASSIC）
        mode: EXPIRABLE
        default-lease-time: 30s
        idle-ttl: 24h
        aspect-order: -2147483298
      ratelimit:
        enabled: true
        prefix: "ratelimit:"
        # 默认 null 采用自适应 max(window * 2, min-idle-ttl)；设 0s 关闭过期
        idle-ttl:
        min-idle-ttl: 60s
        # 阻塞式 acquire 最大等待上限，防线程无界挂起
        max-acquire-wait: 30s
        aspect-order: -2147483448
```

### 8.2 1:1 真实 Sample 核心代码

```java
// 1. 声明式租约型信号量 @RedisSemaphore + ADR-0012 内存真明文与出站 @FieldSensitive 脱敏（SemaphoreThrottlingScenarioService）
@RedisSemaphore(
        name = "'sem:decl:credit-eval'",
        totalPermits = 10,
        waitTimeout = "500ms",
        leaseTime = "30s",
        mode = SemaphoreMode.EXPIRABLE,
        fallbackMethod = "checkCreditDeclarativeFallback"
)
public CreditCheckVO checkCreditDeclarative(CreditCheckRequest request) {
    // 内存中保持原始明文身份证号，由 CreditCheckVO.@FieldSensitive(SensitiveType.ID_CARD) 在 JSON 序列化出站自动脱敏
    log.info("[SemaphoreThrottling] 声明式 @RedisSemaphore 获取租约许可成功: customerName={}, idCard={}",
            request.getCustomerName(), DesensitizeUtil.idCard(request.getIdCard()));
    return CreditCheckVO.builder()
            .idCard(request.getIdCard())
            .customerName(request.getCustomerName())
            .creditScore(790)
            .fallback(false)
            .message("声明式租约信号量征信评估成功")
            .build();
}

// 2. 1-RTT 连续令牌桶精确结果与声明式 @RedisRateLimit 方法限流（RedisTrafficController / SemaphoreThrottlingScenarioService）
RateLimitResult result = redisRateLimiterClient.tryAcquireWithResult(
        request.getApiKey(), request.getRate(), Duration.ofSeconds(request.getIntervalSeconds()));

@RedisRateLimit(key = "'decl:' + #apiKey", rate = 10, interval = "1s", permits = 1, fallbackMethod = "checkDeclarativeRateLimitFallback")
public RateLimitResultVO checkDeclarativeRateLimit(String apiKey) {
    long remaining = RedisRateLimiterUtil.getAvailablePermits("decl:" + apiKey);
    return RateLimitResultVO.builder().key("decl:" + apiKey).allowed(true).remainingPermits(remaining).limit(10L).retryAfterMs(0L).build();
}
```

### 8.3 核心机制与边界防御

- **租约型信号量防宕机永久死锁**：默认采用 `SemaphoreMode.EXPIRABLE`（Redisson `RPermitExpirableSemaphore`），每个获颁许可附带独立 `permitId` 与租约 `leaseTime`（默认 `30s`），正常执行在 `finally` 中按 `permitId` 精确归还，节点意外崩溃超期后 Redis 自动回收许可；支持 `reducePermits` 动态缩容与 `idle-ttl` 自动回收冷键；
- **1-RTT 单 Key Hash 连续令牌桶 Lua 引擎**：彻底替换旧 `RRateLimiter`；单次 `EVALSHA` 使用 Redis 服务端权威时钟 `TIME` 原子完成连续补桶、扣减与自适应 `PEXPIRE`；速率/窗口变更随请求即时生效；拒流路径零写放大且不延长空闲 TTL，精准返回 `RateLimitResult`（含 `retryAfterMillis` 与 `resetEpochMillis`）；阻塞 `acquire` 强制受 `max-acquire-wait` 上限保护。

### 8.4 预期控制台呈现

```text
INFO  [           main] [0abde074...] s.r.s.SemaphoreThrottlingScenarioService : [SemaphoreThrottling] 声明式 @RedisSemaphore 获取租约许可成功: customerName=张三, idCard=110101********2345
WARN  [           main] [NO-TRACE]    s.r.s.SemaphoreThrottlingScenarioService : [Semaphore] 获取信号量许可证超时，触发兜底降级响应: service=timeout-gateway
```

---

## 9. Pub/Sub 集群广播与防回环引擎

对应示例控制器：[`RedisPubSubController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisPubSubController.java) & [`NoticeBroadcastScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/NoticeBroadcastScenarioService.java)

> 声明式 `@ChannelTopicListener` + 编程式 `RedisMessagePublisher`，由有界受管 `ManagedRedisMessageListenerContainer` 驱动，支持全局键前缀对齐、来源信封防本机自回环、`AutoCloseable` 幂等退订与失败隔离 SPI。

### 9.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      enabled: true
      pub-sub:
        enabled: true
        # 默认 true 对齐全局 key-prefix 防多环境频道串台（可单点 rawTopic=true 豁免）
        apply-key-prefix: true
        # 有界受管容器调度池（替代无界 SimpleAsyncTaskExecutor）
        concurrency: 4
        queue-capacity: 1024
        ignore-self: false
        shutdown-timeout: 15s
```

### 9.2 1:1 真实 Sample 核心代码

```java
// NoticeBroadcastScenarioService：事务提交后广播、来源信封防自回环与通配模式监听
public void publishNoticeAfterCommit(NoticeBroadcastPayload notice) {
    redisMessagePublisher.publishAfterCommit(TOPIC_NOTICE_BROADCAST, notice);
}

public Long publishNoticeIgnoreSelf(NoticeBroadcastPayload notice) {
    return redisMessagePublisher.publishWithEnvelope(TOPIC_NOTICE_IGNORE_SELF, notice);
}

@ChannelTopicListener(topics = TOPIC_NOTICE_IGNORE_SELF, ignoreSelf = true)
public void onIgnoreSelfNotice(NoticeBroadcastPayload notice) {
    receivedIgnoreSelfNotices.add(notice);
}

@ChannelTopicListener(patterns = PATTERN_SYSTEM_EVENT, concurrency = 1)
public void onSystemEvent(String eventData, String channel) {
    receivedSystemEvents.add(channel + "=" + eventData);
    eventLatch.countDown();
}
```

### 9.3 核心机制与边界防御

- **全局前缀对齐与精准豁免**：默认开启 `apply-key-prefix=true` 防止共享同一 Redis 的多套环境广播串台；跨环境共享公共频道时可走 `publishRaw`/`subscribeRaw` 或在注解标注 `@ChannelTopicListener(rawTopic = true)`；
- **防自回环、引号对称解码与安全退订**：`publishWithEnvelope` 附带本机 `instanceId` 信封，消费侧配置 `ignoreSelf = true` 自动忽略自身节点发出的回环广播；纯 `String` 收发双向自动清洗 Jackson JSON 首尾引号并兼容裸文本；`subscribeManaged(...)` 返回 `AutoCloseable` 的 `SubscriptionHandle` 支持幂等退订，且 `unsubscribe(channel, null)` 强制 Fail-Fast 阻断误杀全频道所有监听；
- **失败隔离与懒加载保护**：反序列化或消费异常路由至 `PubSubFailureHandler` SPI（默认 `LoggingPubSubFailureHandler`）；无任何 `@ChannelTopicListener` 时容器销毁绝不反向激活 `@Lazy` 监听容器。

### 9.4 预期控制台呈现

```text
INFO  [           main] [cb61c712...] a.b.s.r.s.NoticeBroadcastScenarioService : [NoticeBroadcast] 携带来源信封广播发布: topic=sample:notice:ignore-self, noticeId=NOT_CTRL_001
INFO  [ice_broadcast-1] [9a3e71b4...] a.b.s.r.s.NoticeBroadcastScenarioService : [NoticeBroadcast] 声明式接收系统公告广播: noticeId=NOT_CTRL_001, title=全站停机维护公告
```

---

## 10. 多级缓存防卫体系与自愈布隆过滤器

对应示例控制器：[`RedisCacheController`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/controller/RedisCacheController.java) & [`CacheScenarioService`](../ateng-boot-samples/ateng-boot-sample-redis/src/main/java/io/github/atengk/boot/sample/redis/service/CacheScenarioService.java)

> 统一收敛 **单级 `RedisCacheManager`（支持泛型 `List<VO>` 白名单信封）+ 编程式三防单飞 `RedisCacheTemplate` + L1/L2 两级缓存 `TwoLevelCacheManager` + 采样防雪崩与双槽自愈 `RedisBloomFilter`**。

### 10.1 局部专属 YAML 配置

```yaml
ateng:
  boot:
    redis:
      key-prefix: sample
      cache:
        enabled: true
        default-ttl: 30m
        cache-null-values: true
        null-ttl: 5m
        jitter-enabled: true
        max-jitter: 60s
        lock-wait-time: 3s
        type-envelope-enabled: true
        allowed-type-packages: []
        max-batch-keys: 200
        batch-lock-slice-size: 32
        expires:
          sys-dict: 2h
      two-level:
        enabled: true
        topic: "ateng:cache:evict:topic"
        key-separator: "::"
        max-caches: 256
        l1:
          default-max-size: 10000
          default-ttl: 5m
          defensive-copy: false
          sync-l2-ttl: true
          ttls:
            user-profile: 10m
        l2:
          default-ttl: 30m
          cache-null-values: true
          null-ttl: 5m
          jitter-enabled: true
          max-jitter: 60s
      bloom:
        warn-threshold: 0.8
        warn-check-interval-ops: 1000
        warn-cooldown: 5m
        fail-fast-on-startup: false
      bloom-filters:
        user-blacklist:
          expected-insertions: 50000
          false-probability: 0.01
```

### 10.2 1:1 真实 Sample 核心代码

```java
// 1. 单级泛型 List<SysDictVO> 缓存（验证 SafeCacheEnvelopeSerializer 零 @class 精确反序列化）
@Cacheable(cacheNames = "sys-dict", key = "'list:' + #group", cacheManager = "redisCacheManager")
public List<SysDictVO> getSysDictList(String group) {
    dbQueryCount.incrementAndGet();
    return List.of(
            SysDictVO.builder().dictCode(group + "_1").dictName("分组项1_" + group).dictValue("1").sortOrder(1).build(),
            SysDictVO.builder().dictCode(group + "_2").dictName("分组项2_" + group).dictValue("2").sortOrder(2).build()
    );
}

// 2. RedisCacheTemplate 三防单飞、分片批量防 N+1 与事务提交后驱逐（CacheScenarioService）
public ProductVO getProduct(Long productId) {
    return redisCacheTemplate.getOrLoad("product:" + productId, ProductVO.class, key -> MOCK_PRODUCT_DB.get(productId));
}

public void evictProductAfterCommit(Long productId) {
    redisCacheTemplate.evictAfterCommit("product:" + productId);
}

// 3. L1 + L2 两级缓存（TwoLevelCacheManager）与布隆过滤器双槽原子重建（CacheScenarioService）
@Cacheable(cacheNames = "user-profile", key = "#userId")
public UserProfileVO getUserProfileVO(Long userId) {
    dbQueryCount.incrementAndGet();
    return UserProfileVO.builder().userId(userId).username("user_" + userId).membershipTier("VIP").points(1000).build();
}

public long rebuildBlacklist(List<String> seedUserIds) {
    return redisBloomFilter.rebuild("user-blacklist", 100_000L, 0.01, seedUserIds);
}
```

### 10.3 核心机制与边界防御

- **`RedisCacheTemplate` 单飞、分片联锁与事务同步**：热点未命中先在进程内经无锁 `CompletableFuture` Single-Flight 合并同键并发请求再竞争分布式 DCL 锁；`batchGetOrLoad` 受 `max-batch-keys` 上限约束并按 `batch-lock-slice-size` 分片上锁、逐键施加独立随机 Jitter 防雪崩；`evictAfterCommit` / `batchEvictAfterCommit` 确保仅在数据库事务提交后淘汰缓存，防止未提交前并发读回填旧脏数据；
- **`DefaultTwoLevelCache` 防脏读、防误删与集群清空**：L2 命中回填 L1 默认开启 `sync-l2-ttl=true`，动态读取 Redis `PTTL` 裁剪 L1 条目过期时长避免超期脏读；默认 `::` 分隔符彻底消灭 `user:*` 误杀 `user:role:*`；Cluster 模式下遍历全部主节点执行 `SCAN+UNLINK` 清空；L1 无 Caffeine 时平滑退化为复用 Core `ConcurrentLruCache` 的有界内存缓存，支持 `defensive-copy=true` 防原地篡改；
- **`RedisBloomFilter` 采样冷却、双槽原子重建与集群句柄透明自愈**：通过有界句柄缓存避免高频 `HGETALL`；写入每累计 `warn-check-interval-ops`（默认 1000 次）采样检测容量并受 `warn-cooldown`（默认 `5m`）保护，根除每次 `add` 全位图 `BITCOUNT` 雪崩；`rebuild` 通过临时键灌数 + `RENAME` 零停机切换，且全集群任意节点遇到远端 `rebuild` 引发的 `Bloom filter config has been changed` 时自动驱逐陈旧句柄透明重载重试 1 次。

### 10.4 预期控制台呈现

```text
INFO  [           main] [cba90b28...] i.g.a.b.s.r.c.RedisCacheController       : [RedisCacheController] 执行布隆过滤器双槽原子重建: seedCount=2
INFO  [           main] [cba90b28...] i.g.a.boot.redis.bloom.RedisBloomFilter  : 分布式布隆过滤器 [user-blacklist] 平滑重建切换成功: expectedInsertions=100000, falseProbability=0.01, loaded=2
INFO  [           main] [aa11e571...] i.g.a.b.s.r.s.CacheScenarioService       : [CacheScenario] 检测用户是否在布隆黑名单: userId=risk_rebuild_1, exists=true
```

---

## 11. 生产扩展接管与核心非功能边界

### 11.1 生产级 SPI 契约扩展点

下游业务仅需在 Spring 容器中声明对应接口的实现 Bean，即可无侵入接管终态失败告警、两级缓存引擎或自定义指标收集：

| SPI 接口 | 核心契约方法 | 触发时机与默认实现 |
| :--- | :--- | :--- |
| **`DelayedQueueFailureHandler`** | `void onFailed(DeadLetterMessage<?> deadLetterMessage, Throwable cause)` | 延时消息重试耗尽写入 DLQ 后触发（默认 `LoggingDelayedQueueFailureHandler`） |
| **`StreamFailureHandler`** | `void onFailure(StreamDeadLetterMessage)`<br>`default void onFailed(StreamDeadLetterMessage, Throwable cause)` | Stream 消息消费重试耗尽或 PEL 毒丸熔断写入 `:dlq` 后触发，优先调用双参 `onFailed` 透传原因链（默认 `LoggingStreamFailureHandler`） |
| **`PubSubFailureHandler`** | `void onFailure(String channel, String pattern, byte[] rawBody, Throwable cause)` | `@ChannelTopicListener` 消息反序列化或业务消费抛出异常时触发隔离回调（默认 `LoggingPubSubFailureHandler`） |
| **`TwoLevelCache`** | `put(key, value, ttl)`、`evictLocal(key)`、`clearLocal()`、`get(key, type)` | L1+L2 两级缓存扩展与跨节点剔除本地缓存协议（默认 `DefaultTwoLevelCache`） |
| **`RedisMetricsRecorder`** | `recordLock` / `recordIdempotent` / `recordRateLimit` / `recordSemaphore` / `recordCache` / `recordBloom` / `recordDelayQueue` / `recordStream` / `recordPubSub` | 各子域关键操作低基数度量上报（无 `MeterRegistry` 时默认零开销 `NOOP`，存在 `MeterRegistry` 且 `metrics.enabled=true` 时由 `RedisMetricsConfiguration` 自动装配 `RedisMetrics`） |

### 11.2 `@ConditionalOnMissingBean` 接管与九大静态门面生命周期

- **全组件可按需替换**：`RedissonClient`（或外部 `redisson.config` YAML）、`RedisTemplate<String, Object>`、`redisValueSerializer`、`SafeCacheEnvelopeSerializer`、`RedisCacheManager`、`TwoLevelCacheManager`、`RedisMessageListenerContainer` 与全部业务 `*Template` 均标注 `@ConditionalOnMissingBean`；
- **9 大静态门面对称初始化与复位**：`RedisStaticFacadesLifecycle` 实现 `SmartInitializingSingleton` 与 `DisposableBean`，容器就绪时统一绑定生效实例至 `RedisUtil`、`RedisAtomicUtil`、`RedisBloomUtil`、`RedisSemaphoreUtil`、`RedisLockUtil`、`RedisIdempotentUtil`、`RedisRateLimiterUtil`、`RedisStreamUtil` 与 `RedisDelayedQueueUtil`，容器销毁期对称调用全部 `reset()` 杜绝静态引用泄漏。

### 11.3 核心非功能边界与生产防线矩阵

| 风险类别 | 内置工程防线与边界机制 |
| :--- | :--- |
| **反序列化 RCE 与类型安全** | Redisson 默认 `SafeJsonJacksonCodec` 禁用 `DefaultTyping`；Spring Cache 与幂等重放采用白名单递归 `SafeCacheEnvelopeSerializer`，零 `@class` 且杜绝 POJO/`List<VO>` 反序列化 `ClassCastException` |
| **JDK 21+ 虚拟线程 Pinning** | 两级条带锁、监听容器与生命周期临界区 100% 采用 `ReentrantLock` + `isHeldByCurrentThread()`（缓存单飞采用无锁 `CompletableFuture`），彻底消除 `synchronized` 载体线程固定 |
| **阻塞主线程与大 Key 删改** | 禁绝 `KEYS *`；`RedisUtil` 与 `DefaultTwoLevelCache.clear()` 统一采用有界游标 `SCAN` 与非阻塞 `UNLINK`，Cluster 模式遍历全部主节点 |
| **无界野线程与队列 OOM** | `ManagedRedisMessageListenerContainer` 绑定有界守护线程池替代 `SimpleAsyncTaskExecutor`；`RedisScriptExecutor` 切换有界 `ConcurrentLruCache`；`TwoLevelCacheManager` 限制 `max-caches=256` |
| **云原生 NAT 空闲断连** | Redisson 默认 `pingConnectionInterval=30s` + `retryAttempts=3`；Lettuce 默认开启 TCP `KeepAliveOptions`（`30s/10s/3`），引入 `commons-pool2` 时自动开启 `testWhileIdle` |
| **异常因果链与低基数观测** | 全部底层 SDK 异常在门面边界统一转译为 `BusinessException`（幂等拦截抛出 `IdempotentException`）并 100% 保留 `cause`；`RedisMetrics` 严格禁止引入 `key`/`userId`/`orderId` 等高基数标签 |

---

## 12. 完整 YAML 配置属性清单

以下全量属性 100% 对应 [`RedisProperties`](./src/main/java/io/github/atengk/boot/redis/properties/RedisProperties.java) 中的强类型定义、默认值及纯 Spring `Validator` 启动期校验规则：

```yaml
ateng:
  boot:
    redis:
      # 是否启用 Redis 增强基础设施自动装配（默认 true）
      enabled: true
      # 全局 Redis 键统一命名前缀（默认空字符串）
      key-prefix: ""

      # 1. 分布式锁配置
      lock:
        enabled: true
        prefix: "lock:"
        wait-time: 3s
        lease-time: -1ms
        slow-threshold: 3000ms
        watchdog-timeout:
        aspect-order: -2147483248
        max-multi-lock-keys: 64

      # 2. 分布式信号量配置
      semaphore:
        enabled: true
        prefix: "semaphore:"
        mode: EXPIRABLE
        default-lease-time: 30s
        idle-ttl: 24h
        aspect-order: -2147483298

      # 3. 分布式防重幂等配置
      idempotent:
        enabled: true
        prefix: "idempotent:"
        default-expire: 10m
        lock-expire:
        delete-on-failure: true
        duplicate-strategy: THROW_EXCEPTION
        max-result-size: 64KB
        aspect-order: -2147483348

      # 4. 分布式令牌桶限流配置
      ratelimit:
        enabled: true
        prefix: "ratelimit:"
        idle-ttl:
        min-idle-ttl: 60s
        max-acquire-wait: 30s
        aspect-order: -2147483448

      # 5. 延时队列配置
      delay-queue:
        enabled: true
        retry-times: 3
        retry-delay: 3s
        max-retry-delay: 5m
        requeue-on-retry: true
        dead-letter-enabled: true
        dead-letter-suffix: ":dlq"
        dlq-max-size: 10000
        max-replay-attempts: 3
        propagate-context: false
        shutdown-timeout: 15s
        cancel-tombstone-ttl: 7d

      # 6. Stream 流式消息配置
      stream:
        enabled: true
        retry-times: 3
        retry-delay: 500ms
        poll-timeout: 2s
        batch-size: 10
        dead-letter-enabled: true
        dlq-suffix: ":dlq"
        max-replay-attempts: 3
        max-delivery-count: 5
        claim-idle-time: 1m
        claim-check-interval: 10s
        claim-batch-size: 20
        max-len: 0
        dlq-max-len: 10000
        start-offset: "0"
        cleanup-consumer-on-shutdown: true
        shutdown-timeout: 15s
        instance-id:

      # 7. Pub/Sub 主题广播配置
      pub-sub:
        enabled: true
        apply-key-prefix: true
        concurrency: 4
        queue-capacity: 1024
        ignore-self: false
        shutdown-timeout: 15s

      # 8. Spring Cache 与防卫模板共用配置
      cache:
        enabled: true
        default-ttl: 30m
        cache-null-values: true
        null-ttl: 5m
        jitter-enabled: true
        max-jitter: 60s
        lock-wait-time: 3s
        type-envelope-enabled: true
        allowed-type-packages: []
        max-batch-keys: 200
        batch-lock-slice-size: 32
        expires: {}

      # 9. L1 + L2 两级缓存配置（按需开启）
      two-level:
        enabled: false
        topic: "ateng:cache:evict:topic"
        key-separator: "::"
        max-caches: 256
        l1:
          default-max-size: 10000
          default-ttl: 5m
          defensive-copy: false
          sync-l2-ttl: true
          max-sizes: {}
          ttls: {}
        l2:
          default-ttl: 30m
          cache-null-values: true
          null-ttl: 5m
          jitter-enabled: true
          max-jitter: 60s
          ttls: {}

      # 10. 分布式布隆过滤器治理与预热映射
      bloom:
        warn-threshold: 0.8
        warn-check-interval-ops: 1000
        warn-cooldown: 5m
        fail-fast-on-startup: false
      bloom-filters: {}

      # 11. Redisson 底层扩展与连接保活配置
      redisson:
        config:
        threads: 0
        netty-threads: 0
        ping-connection-interval: 30s
        connection-pool-size: 64
        connection-minimum-idle-size: 16
        slave-connection-pool-size: 0
        slave-connection-minimum-idle-size: 0
        subscription-connection-pool-size: 0
        read-mode:
        scan-interval:
        ssl-enable-endpoint-identification:
        allow-polymorphic-codec: false
        retry-attempts: 3
        retry-interval: 1500ms
        lock-watchdog-timeout: 30s

      # 12. Lettuce 客户端保活与连接池空闲校验配置
      lettuce:
        keep-alive-enabled: true
        keep-alive-idle: 30s
        keep-alive-interval: 10s
        keep-alive-count: 3
        ping-before-activate-connection:
        validate-connection:
        share-native-connection:
        pool:
          test-while-idle: true
          test-on-borrow: false
          min-evictable-idle-time: 60s
          time-between-eviction-runs: 30s

      # 13. 受管 Lua 脚本与低基数 Micrometer 指标配置
      script:
        max-cache-size: 1024
      metrics:
        enabled: true
```

---

## 13. 相关文档与架构决策

- [体验沙箱工程 README](../ateng-boot-samples/ateng-boot-sample-redis/README.md) — `ateng-boot-sample-redis` 一键运行与 8 大控制器全量 cURL 验证清单
- [模块领域词汇表 CONTEXT.md](./CONTEXT.md) — `ateng-boot-redis` 核心受控概念与禁用反义词表
- [双核驱动与分布式协同架构 ADR-0022](../docs/adr/0022-dual-core-redis-and-distributed-coordination-architecture.md) — 双核驱动奠基架构决策
- [安全序列化、并发协调、多级缓存与消息可靠性全面加固架构 ADR-0125](../docs/adr/0125-redis-security-serialization-concurrency-cache-and-messaging-hardening-architecture.md) — 13 子域深度加固背景、权衡与迁移说明
