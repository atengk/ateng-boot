# 81. 单机定时任务全场景加固与韧性调度治理架构决策 (Standalone Local Job Full-Scenario Hardening and Resilient Scheduling Architecture)

## 背景与痛点

在 [ADR-0052](./0052-industrial-grade-standalone-local-job-and-scheduling-architecture.md) 中，团队正式确立了基于 Spring `ThreadPoolTaskScheduler`、Worker 执行线程池物理隔离、四阶重叠并发防卫（`OverlappingStrategy`）以及两级存储 SPI 的工业级单机定时任务底座 `ateng-boot-job-local`。然而，在纵深落地企业复杂生产环境、多租户 SaaS 架构与高并发集群部署时，暴露了以下六大核心架构短板与生产隐患：

1. **SaaS 多租户全模态隔离与全租户轮询调度缺失 (Multi-Tenant Execution Modes Gap)**：
   既有调度任务仅能在收到手动触发参数时被动提取 `tenantId`，缺乏统一的声明式多租户驱动模型。在 SaaS 系统中，定时任务往往需支持全局系统清理（`IGNORE` 忽略租户）、指定单租户核算（`PARAM`）、以及按租户独立循环批量生成账单/报表（`ITERATE` 全租户轮询）。当前缺乏遍历轮询驱动，且轮询中若某一租户发生异常，容易导致后续所有正常租户全部饥饿饿死。
2. **裸 Map 入参与 JSR-303 第一道防线缺失 (Raw Map Params & Missing Fail-Fast)**：
   `JobContext` 仅提供裸 `Map<String, Object>`，业务代码中充斥着手写类型转换与判空样板；当外部通过 REST/Actuator 传入非法入参时，缺乏第一道防线 JSR-303 注解格式校验，脏数据直接穿透至深层业务逻辑。
3. **秒级高频任务故障引发告警风暴打爆机器人 (Alert Storm & Bot Ban Vulnerability)**：
   既有 `LocalJobAlertListener` 针对每次任务失败或超时无条件直接向外部机器人 Webhook 发送报警。一旦秒级高频任务因下游数据库瞬时断连而持续抛错，数分钟内发出上千次通知，极易打爆企业微信、钉钉等群机器人导致被平台封禁，同时也严重干扰运维人员。
4. **轻量集群锁停留在单机内存与多 Pod 虚假防重隐患 (Cluster Lock Reality & Redis Integration Gap)**：
   既有 `LocalJobClusterLockProvider` 仅为单机 JVM 内存 `ConcurrentHashMap` 保底实现。在容器化与多 Pod 部署时，若未额外引入大型分布式调度中心，多实例依然会并发重复执行同一任务，引发数据脏写与重复扣款风险；缺乏原生低延迟、基于 Redis 的开箱即用轻量集群锁。
5. **云原生可观测性断层与 Prometheus 指标缺失 (Missing Micrometer & Cloud-Native Metrics)**：
   既有设计仅提供 `/actuator/localjobs` HTTP 巡检端点，未接入 Spring Boot Actuator Micrometer 度量采集。监控大盘（Prometheus/Grafana）无法观测单机任务的执行耗时直方图（P95/P99）、失败计数与并发丢弃率。
6. **门面对称性不足与样例工程 Controller 污染 (Template Asymmetry & Sample Controller Contamination)**：
   `LocalJobTemplate` 缺失 `exists(jobName)`、`isExecuting(jobName)` 状态查询，且无法在不启动调度的情况下校验 Cron 语法与预演未来触发时钟点；同时，样例工程 `ateng-boot-sample-job-local` 编写了 `JobSampleController`，违背了框架“非 Web 基础设施模块 Sample 零 Controller 污染”的一票否决红线。

---

## 核心架构与决策内容

经由严格技术推演与两轮 Grilling 深度质询，正式确立 **`ateng-boot-job-local` 全场景加固与韧性调度治理架构**：

```mermaid
flowchart TD
    subgraph ClientAndAnnotation["接入与声明层 (Annotation & Facade)"]
        direction TB
        ANNOTATION["声明式注解 (@LocalJob: tenantMode / cron / fixedRate / fixedDelay / strategy / timeout / retry / clusterLock)"]
        TEMPLATE["完备对称门面 (LocalJobTemplate: exists / isExecuting / isValidCron / getNextExecutionTimes / trigger / register / remove)"]
        ACTUATOR["运维管控端点 (/actuator/localjobs: 状态巡检 / 详情 / 立即触发 / 暂停恢复 / Cron预演)"]
    end

    subgraph CoreExecutionAndTenant["核心执行引擎与多租户驱动 (Core Engine & Multi-Tenant)"]
        direction TB
        METHOD_HANDLER["强类型反射处理器 (MethodInvokingJobHandler: 支持注入自定义 DTO + JSR-303 Fail-Fast)"]
        TENANT_ORCHESTRATOR["多租户全模态编排器 (JobTenantMode: IGNORE / PARAM / ITERATE)"]
        TENANT_PROVIDER_SPI["有效租户发现 SPI (TenantProvider: DefaultTenantProvider 保底)"]
        TENANT_FAIL_SAFE["租户隔离防护: 单租户异常不阻断后续租户 + 结果聚合汇总"]
    end

    subgraph DefenseAndResilience["生产韧性与集群防重 (Resilience & Cluster Lock)"]
        direction TB
        OVERLAPPING_GUARD["四阶重叠并发防卫 (DISCARD / QUEUE / CONCURRENT / INTERRUPT)"]
        WORKER_EXECUTOR["受管 Worker 线程池 + 超时强中断 + 指数退避重试"]
        MDC_TRACE["32位无锁 MDC traceId + 四维上下文跨线程透传 (AsyncContext.wrap)"]
        REDIS_LOCK["Redis 轻量集群互斥锁 (RedisJobClusterLockProvider: 原子 Lua 抢锁 + 租约防死锁 + 属主防误删)"]
        MEMORY_LOCK["内存单机互斥锁保底 (LocalJobClusterLockProvider)"]
    end

    subgraph ObservabilityAndAlert["告警防风暴与云原生指标 (Observability & Anti-Storm)"]
        direction TB
        ANTI_STORM["三阶告警防风暴聚合器 (AntiStormJobAlertAggregator: 首次即告警 -> 滑动静默窗口聚合 -> 自愈恢复闭环)"]
        ALERT_HANDLER["告警桥接 SPI (NotificationJobAlertHandler -> 企业微信 / 钉钉 / 飞书)"]
        METRICS_BINDER["Micrometer 指标采集器 (LocalJobMetricsBinder: execution / discarded / active)"]
    end

    ClientAndAnnotation --> CoreExecutionAndTenant
    CoreExecutionAndTenant --> DefenseAndResilience
    DefenseAndResilience --> ObservabilityAndAlert
```

### 1. SaaS 多租户全模态隔离与 Fail-Safe 遍历驱动架构
- **三阶多租户调度模态 (`JobTenantMode`)**：
  - `IGNORE`（默认）：忽略租户隔离，以全局视角执行系统级维护或跨租户聚合批处理；
  - `PARAM`：从触发参数中提取 `tenantId`，仅针对指定单租户执行；
  - `ITERATE`：调度触发时，自动通过 `TenantProvider` SPI 检索系统中所有有效租户清单，并依次切换 `TenantContextHolder` 隔离执行。
- **Fail-Safe 遍历与结果聚合**：在 `ITERATE` 模式下，单租户执行失败仅记录日志与失败指标，绝对不阻断后续其他正常租户的调度；最终在 `JobResult` 中聚合返回全量租户的执行统计摘要（如 `完成 10/10 租户调度，成功 9，失败 1`）。
- **`TenantProvider` 防崩溃保底**：框架提供默认 `DefaultTenantProvider`，当容器内未注册自定义租户仓储 Bean 时，安全回退到当前上下文租户或默认租户，并打印 WARN 日志引导，杜绝启动或执行崩溃。

### 2. 强类型入参 DTO 绑定与 JSR-303 双防校验
- **方法参数直接注入 DTO**：`MethodInvokingJobHandler` 增强反射参数解析能力。除了支持注入 `JobContext` 外，允许直接声明自定义参数对象（如 `public JobResult myJob(OrderCleanupParam param, JobContext context)`）；
- **参数反序列化与 JSR-303 格式校验**：利用 Core 模块 `JsonUtil` 将传入的 `Map` 或 JSON 字符串安全反序列化为目标 DTO，并立即通过 `ValidatorUtil.validate(dto)` 执行 Fail-Fast 校验，不符合规则立即阻断并记录失败结果；
- **编程式 Context 绑定**：`JobContext` 补齐泛型便捷方法 `<T> T bind(Class<T> targetClass)`，便于无侵入编程式获取校验后强类型对象。

### 3. 三阶告警防风暴聚合与自愈恢复闭环
- **`AntiStormJobAlertAggregator` 状态机**：
  1. **首发告警 (Immediate Alert)**：任务在健康状态下首次发生执行失败或超时熔断时，立即向群机器人发送告警通知；
  2. **静默窗口期聚合 (Sliding Window Suppression)**：在可配置的静默窗口内（默认 5 分钟），后续失败不再频繁打扰，而是在内存原子计数器中累计错误次数，并持续采样保留最新错误消息与异常堆栈；
  3. **自愈恢复通知 (Self-Healing Recovery Notice)**：当任务在连续失败后首次执行成功时，自动向群机器人推送绿色自愈恢复通知（附带本次故障期间累计失败次数与故障持续时长），实现运维闭环。

### 4. 基于 Spring `StringRedisTemplate` 与原子 Lua 脚本的轻量集群锁
- **纯原生零依赖扩展**：在类路径检测到 `StringRedisTemplate` 且启用集群锁时，自动装配 `RedisJobClusterLockProvider`，彻底解决多 Pod 部署下的重复执行竞态；
- **原子 Lua 脚本防死锁与防误删**：
  - 加锁：采用 `SET key nodeOwner PX leaseTime NX`，获得携带业务租约的安全锁；
  - 释放锁：采用原子 Lua 脚本安全核对属主：
    ```lua
    if redis.call('get', KEYS[1]) == ARGV[1] then
        return redis.call('del', KEYS[1])
    else
        return 0
    end
    ```
    彻底防止由于任务执行耗时超出租约、锁被其他节点接管后被当前节点误释放的重大事故。

### 5. 完备对称门面与 Cron 校验时序预演
- **对称状态判定**：`LocalJobTemplate` 补齐 `boolean exists(String jobName)` 与 `boolean isExecuting(String jobName)`；
- **Cron 语法校验与预演**：
  - `boolean isValidCron(String cronExpression)`：依托 Spring 6 原生 `CronExpression` 进行语法正确性验证；
  - `List<Instant> getNextExecutionTimes(String cronExpression, int count)`：预演计算未来 N 次触发时间；
- **Actuator 管控端点对齐**：`/actuator/localjobs` 端点同步暴露 Cron 校验与预演能力。

### 6. 云原生 Micrometer 指标采集器
- **零侵入自动装配**：当引入 `MeterRegistry` 且 `ateng.boot.job.local.metrics.enabled=true` 时，自动装配 `LocalJobMetricsBinder`；
- **三维核心度量**：
  - `ateng.job.local.execution`（Timer）：记录执行耗时与频次，打上 `jobName`、`status`、`triggerType` 标签；
  - `ateng.job.local.discarded`（Counter）：记录因重叠并发丢弃（`DISCARD`）或集群抢锁失败（`SKIPPED_CLUSTER_LOCKED`）的跳过次数；
  - `ateng.job.local.active`（Gauge）：实时度量当前正在执行中的 Worker 任务总数。

### 7. 纯净场景组件重构与无意义 Controller 清除
- **样例工程 100% 纯净化**：彻底删除 `JobSampleController`，杜绝非 Web 底座的 Controller 污染；
- **真实业务场景组件驱动**：在 `ateng-boot-sample-job-local` 中实装：
  - `DailyReconciliationScenarioJob`（每日健康对账批处理，Cron + 结构化日志 + 强类型 JobResult）；
  - `OrderTimeoutCancelScenarioJob`（超时订单自动关单，FixedDelay + 硬超时中断 + 指数退避重试）；
  - `MultiTenantBillingScenarioJob`（SaaS 多租户账单轮询，TenantMode.ITERATE + 租户隔离 + 聚合统计）；
  - `SystemMetricsSamplingScenarioJob`（系统心跳采样，FixedRate + Micrometer 指标采集）；
  - `TypedParamArchivingScenarioJob`（定时归档批处理，强类型 DTO 注入 + JSR-303 Fail-Fast 校验）；
  - `ClusterDeduplicationScenarioJob`（轻量集群互斥防重，Redis/内存集群锁防死锁租约）。
- **Actuator 端到端集成测试**：通过 Spring Boot 原生 Actuator 端点验证管控功能，保障 100% 离线自洽。

---

## 结论与影响

1. **生产成熟度跃迁**：彻底补齐多租户、强类型 DTO、告警防风暴、Redis 集群锁与 Micrometer 指标 5 大高频场景，使 `ateng-boot-job-local` 成为真正可替代轻量 XXL-Job/ShedLock 的单机与轻量集群全能底座；
2. **零破坏性升级**：所有新增特性（`tenantMode`、强类型入参、防风暴聚合、Redis 锁）均为纯向后兼容设计，未破坏现有 API 与注解定义；
3. **红线 100% 合规**：全面满足框架代码成熟度九道防线与防御性设计规范。

---

## 增量演进附录：对齐通用 Sample-First 规范与多 Controller 演进 (2026-11-11)

### 1. 废止旧“样例零 Controller”陈旧条款
在仓库最新确立的权威标准 [documentation-specification.md](../agents/documentation-specification.md)（第 3.1 节与第 12 项自检红线）中，规范要求全仓库所有样例工程必须统一引入 `ateng-boot-web` 底座，并将被动监听类组件（MQ/Stream 消费者、定时任务等）通过多个高内聚领域 `@RestController` 暴露“生产投递/手动触发端”与“状态查询/运维端”，以保障开箱即用的 Web/cURL 体验。本决议正式废止本文第 7 节中“非 Web 模块 Sample 零 Controller”的陈旧陈述。

### 2. 三大高内聚领域 Controller 架构
在 `ateng-boot-sample-job-local` 中落地三大高内聚领域控制器（路由统一遵循 `/sample/job-local/<feature>/<action>`，出参显式包装强类型 `Result<T>`）：
- **LocalJobScheduleController (`/sample/job-local/schedule`)**：聚焦任务调度的主动触发、强类型 DTO 入参绑定与 JSR-303 Fail-Fast 校验、SaaS 多租户 ITERATE 轮询与 Fail-Safe 容错、以及集群防重互斥锁抢占验证；
- **LocalJobManageController (`/sample/job-local/manage`)**：聚焦任务运行时的生命周期动态管控（暂停、恢复、Cron/频率/延迟周期动态重置、运行时编程式注册与注销移除）；
- **LocalJobAuditController (`/sample/job-local/audit`)**：聚焦任务全量清单巡检、单任务详情查询、最近执行历史审计日志回查、Cron 表达式语法校验与时钟预演、以及有界日志滚动清理防 OOM。

### 3. 双模联调与离线自洽不变量
- 样例工程引入 `spring-boot-starter-data-redis`，`application.yml` 默认配置 `ateng.boot.job.local.cluster-lock.type: LOCAL`，确保 CI 与无外部中间件环境下 100% 离线自洽；
- 提供 `application-local.example.yml` 大写占位符模板，激活 `local` profile 即可无缝切换直连真实 Redis，验证原生原子 Lua 锁与租约生命周期。

---

## 增量演进附录二：切面拦截责任链、两级超时降级、防时钟漂移锁与虚拟线程防 Pinning 加固 (2026-11-19)

### 1. 三阶段任务切面责任链拦截器 (`LocalJobInterceptor`)
- 对标同族分布式调度模块 `ateng-boot-job-xxl` 与 `ateng-boot-job-snail`，新增支持 `Ordered` 排序的 `LocalJobInterceptor` SPI，提供 `preHandle(JobContext)`、`postHandle(JobContext, JobResult)` 与 `afterCompletion(JobContext, JobResult, Throwable)` 三个生命周期扩展点；
- 责任链统一在整次调度外层（抢占重叠并发锁与集群锁之后、进入单次或全租户遍历之前）执行一次，避免多租户放大全局拦截开销；当 `preHandle` 返回 `false` 时，记录 `DISCARDED`、发布携带 `DiscardReason.INTERCEPTOR_REJECTED` 的 `JobDiscardedEvent` 并逆序触发已通过拦截器的 `afterCompletion`。

### 2. 硬超时熔断两级降级补偿体系 (`fallbackMethod` + `LocalJobTimeoutFallbackHandler`)
- `@LocalJob` 与 `JobDefinition` 新增 `fallbackMethod` 属性（默认 `""`），并引入全局 `@ConditionalOnMissingBean` 的 `LocalJobTimeoutFallbackHandler` SPI；
- 当任务发生硬超时强中断且重试耗尽后，调度引擎依然广播 `JobTimeoutEvent` 并记录 `TIMEOUT` 状态以保障可观测性不丢失；随后优先反射调用同 Bean 上的 `fallbackMethod`（支持 `(JobContext, Throwable)`、`(JobContext)` 或无参签名），若未配置则委托全局 `LocalJobTimeoutFallbackHandler` Bean 执行补偿并返回降级 `JobResult`（若均未配置，则保持向外抛出 `JobTimeoutException` 的向后兼容行为）。

### 3. 防跨节点时钟漂移最小锁持有时间 (`clusterLockMinHoldTime`) 与集群锁对称 SPI
- 针对多 Pod 容器环境下极短耗时任务（如 5ms）立即释放集群锁后因节点间毫秒级 NTP 时钟偏移引发的重复执行痛点，在 `@LocalJob`、`JobDefinition` 与 `ClusterLockProperties` 中引入 `clusterLockMinHoldTime`（默认 `0s`）；
- `JobLockHandle` 记录锁获取时间戳 `acquiredAt`，`JobClusterLockProvider` 新增非阻塞重载 `unlock(JobLockHandle handle, Duration minHoldTime)`：当实际耗时小于 `minHoldTime` 时严禁 `Thread.sleep` 阻塞 Worker 线程，而是非阻塞地将锁剩余有效期收缩更新为 `minHoldTime - elapsed`（Redis 端采用原子 Lua 比对 `owner` 后执行 `PEXPIRE`，内存锁直接更新 `leaseExpireAt`）；
- `JobClusterLockProvider` SPI 补齐 `boolean renew(JobLockHandle handle, Duration leaseTime)`（Redis 原子 Lua 续期）与 `boolean isLocked(String jobName)` 对称方法。

### 4. SaaS 多租户信号量受管并发遍历 (`tenantConcurrency`)
- `@LocalJob` 与 `JobDefinition` 新增 `int tenantConcurrency() default 1`；
- 当 `tenantConcurrency > 1` 且处于 `JobTenantMode.ITERATE` 时，依托受管 `localJobWorkerExecutor`、`Semaphore` 信号量背压限流与 `AsyncContext.wrap` 四维上下文隔离并行遍历各有效租户，并维持单租户 Fail-Safe 容错与汇总统计。

### 5. 元数据仓储周期更新对称闭环、`nextExecutionTime` 实时计算与虚拟线程防 Pinning
- `JobMetadataRepository` 与 `InMemoryJobMetadataRepository` 补齐 `updateFixedRate` 与 `updateFixedDelay` 接口，并在 `LocalJobRegistry` 中闭环调用；
- `ScheduledJobTask.toJobInfo()` 为处于 `RUNNING` 状态的任务实时计算并填充 `nextExecutionTime`；
- 清零 `InMemoryJobLogStorageProvider` 与 `AntiStormJobAlertAggregator` 中的 `synchronized` 关键字，全面切换为 `ReentrantLock`（遵循 `isHeldByCurrentThread()` + `finally` 释放范式）；
- `JobLocalProperties` 与 `JobContext` 新增单次执行最大日志行数 `maxLogLinesPerExecution`（默认 `500`）与强类型 `Duration logRetention = Duration.ofDays(7)`（保留 `@Deprecated logRetentionDays` 向后兼容并在写入时惰性清理过期记录）。
  > **演进注记（#1137）**：`JobLocalProperties` 中的 `@Deprecated` 旧整型配置 `logRetentionDays` 及其联动追踪状态已净切移除，统一收口为强类型 `Duration logRetention`。

---

## 增量演进附录三：轻量 Redis Pub/Sub 集群动态同步 SPI、任务级并发隔离与生产韧性修补 (2026-12-07)

针对 Issue `#1206` 核查发现的多副本集群动态调度不同步、并发生命周期变更缺乏任务级锁、`params` 上下文注入安全隐患、执行日志热路径写放大及 `REDIS` 锁策略缺失等问题，坚持**零 Redisson 强依赖**与 **100% 向后兼容**原则，经由两轮设计前沿质询达成并固化以下 7 项增强架构决策：

### 1. 轻量集群动态同步 SPI 与显式装配拓扑 (`LocalJobClusterSyncProvider`)
- **纯原生零 Redisson 同步通道**：新增 `LocalJobClusterSyncProvider` SPI，默认提供基于 Spring 原生 `StringRedisTemplate#convertAndSend` + `RedisMessageListenerContainer` 的 `RedisLocalJobClusterSyncProvider`，以及零开销保底实现 `NoopLocalJobClusterSyncProvider`；
- **显式开启 (Opt-in) 防误建连边界**：由于容器引入 `spring-boot-starter-data-redis` 时（如 `ateng-boot-all` 或双模 Sample 工程）Spring Boot 会默认装配指向本地 `localhost:6379` 的 `RedisConnectionFactory` 与 `StringRedisTemplate`，而 `RedisMessageListenerContainer` 会在启动阶段主动建立 `SUBSCRIBE` 长连接；因此新增 `ateng.boot.job.local.cluster-sync` 配置组，其中 `enabled` 默认 **`false`**，`type` 支持 `ClusterSyncType`（`AUTO` / `REDIS` / `NONE`，默认 `AUTO`）：
  - `enabled = false` 或 `type = NONE`：统一装配 `NoopLocalJobClusterSyncProvider`，保证单机应用与离线 CI 零后台 Redis 连接噪声；
  - `enabled = true` 且 `type = AUTO`：类路径及容器均具备 `StringRedisTemplate` 与 `RedisConnectionFactory` 时装配 `RedisLocalJobClusterSyncProvider`，缺失时平滑降级 `Noop`；
  - `enabled = true` 且 `type = REDIS`：若容器缺失 `StringRedisTemplate` 或 `RedisConnectionFactory`，启动期立即抛出 `IllegalStateException` **Fail-Fast** 阻断启动；
- **频道协议与节点标识防碰撞**：默认广播频道 `topic = "ateng:job:local:sync"`；支持可选配置 `node-id`，缺省自动生成 `<hostname>:<8位随机UUID>`，彻底杜绝同宿主机部署多实例时因共享 `hostname` 导致自过滤误吞邻居节点广播；
- **发布 Fail-Open 与消费异常隔离**：本机 `taskMap` 与持久化写入成功后，若向 Redis Pub/Sub 发布事件发生网络异常，仅记录 `ERROR` 日志并累加失败指标，**严禁回滚**本机与持久化变更，调用方法仍返回 `true`；订阅回调最外层统一 `catch (Throwable)` 隔离畸形报文与回调异常，防止单条错误消息中断监听线程。

### 2. 固定 64 条带任务级 `ReentrantLock`、纯本地应用与自适应仓储仲裁
- **虚拟线程友好固定条带锁**：在 `LocalJobRegistry` 引入固定 64 条带 `ReentrantLock` 数组按 `jobName` 哈希路由，串行化同一任务的全部生命周期与调度变更操作（`register`、`pause`、`resume`、`updateCron`、`updateFixedRate`、`updateFixedDelay`、`remove`、`reload` 及同步回调），兼顾 JDK 21+ 虚拟线程防 Carrier Pinning、消除动态移锁竞态及防范高频增删动态任务导致的锁表内存泄漏；
- **纯本地应用路径防回环**：同步消费者严格调用纯本地方法（`applyLocal*`：仅更新本机 `taskMap`、触发器定义与 `ScheduledFuture`），严禁二次写入 `JobMetadataRepository` 或触发二次广播，并在消费入口前置 `sourceNodeId` 自过滤；
- **自适应仓储仲裁 (`verify-from-repository`)**：新增 `ateng.boot.job.local.cluster-sync.verify-from-repository`（默认 **`true`**）。当容器中的 `JobMetadataRepository` 为非默认内存仓储（即 `!(repo instanceof InMemoryJobMetadataRepository)`）且开启回查时，消费端先回查仓储权威定义再走 `applyLocal*` 全量对齐本机状态（若仓储记录已不存在则执行 `applyLocalRemove`），根治 Pub/Sub 乱序与节点启动竞态；当使用默认单机内存仓储 `InMemoryJobMetadataRepository` 时，跳过回查直接应用消息载荷，并依据消息内单调递增 `eventTimestamp` 拦截乱序旧消息。

### 3. 显式 `RELOAD(jobName)` 门面、`LocalJobDynamicReloadHandler` 与 Actuator 对齐
- **受控事件集合**：`LocalJobSyncEventType` 覆盖 `PAUSE`、`RESUME`、`UPDATE_CRON`、`UPDATE_FIXED_RATE`、`UPDATE_FIXED_DELAY`、`REMOVE` 及动态任务重建事件 `RELOAD(jobName)`；严禁默认广播单次 `trigger` 执行指令，严禁跨节点序列化 `Trigger`、Lambda 或 `JobHandler` 实例；
- **显式触发 `reload(String jobName)`**：在 `LocalJobTemplate` 与 `LocalJobRegistry` 新增对称方法 `boolean reload(String jobName)`——先在任务条带锁内调用本机 `LocalJobDynamicReloadHandler` 完成注册/替换/移除，再广播 `RELOAD(jobName)`；启动期 `@LocalJob` 注解扫描与常规编程式 `register*` 均**不**自动广播 `RELOAD`，彻底避免 $N$ 节点启动期产生 $N^2$ 广播风暴；
- **声明式返回值回调 SPI**：新增函数式扩展点 `LocalJobDynamicReloadHandler`，签名为 `Optional<LocalJobRegistration> reload(String jobName)`（`LocalJobRegistration` 为封装 `JobDefinition` 与 `JobHandler` 的不可变值对象）。返回非空时由 `LocalJobRegistry` 在条带锁内统一原子完成“不存在则注册、已存在则替换定义与处理器并按状态重调度”，返回 `Optional.empty()` 时自动执行 `applyLocalRemove` 注销任务，避免回调内部反调门面引发二次广播或锁重入耦合；当容器未注册 `LocalJobDynamicReloadHandler` Bean 时，本机调用 `reload` 记录 `WARN`、返回 `false` 且不发广播，远端节点收到 `RELOAD` 时记录 `WARN` 并安全忽略；
- **Actuator 端点对称对齐**：`LocalJobEndpoint`（`/actuator/localjobs`）在 `POST /actuator/localjobs/{jobName}` 中新增 `action = "reload"` 委托 `jobTemplate.reload(jobName)`，并在 `GET /actuator/localjobs` 响应中补充只读 `clusterSync` 运行态摘要（`enabled`、`provider`、`topic`、`nodeId`）。

### 4. 入参 `params` 上下文覆写安全防卫 (`allowContextOverrideFromParams`)
- **彻底根治 `"null"` 注入缺陷**：`ScheduledJobTask` 提取 `params` 中的 `traceId`、`userId` 与 `tenantId` 时，严格过滤 `null` 与空白字符串，杜绝 `{"userId": null}` 经 `String.valueOf` 被写入字面量 `"null"`；
- **默认禁止外部覆写并兼容 `JobTenantMode.PARAM`**：新增 `ateng.boot.job.local.allow-context-override-from-params`（默认 **`false`**）：
  - 为 `false` 时：彻底禁止 `params` 覆写 `traceId` 与 `userId`（`traceId` 恒生成 32 位无锁 UUID，`userId` 沿用调用方已认证上下文或回退 `"SYSTEM"`）；对于显式声明 `JobTenantMode.PARAM` 的任务，仅当调用方当前线程 `TenantContextHolder` 为空时方采纳非空 `params["tenantId"]`，**严禁外部入参覆写调用方已绑定的租户上下文**；非 `PARAM` 模式完全忽略 `params["tenantId"]`；
  - 为 `true` 时：允许非空非空白的 `params` 字段显式覆写 `traceId`、`userId` 与 `tenantId`。

### 5. 日志热路径清理限流、抢锁噪声降噪与单行截断防 OOM
- **清理热路径 CAS 频控解耦**：新增 `ateng.boot.job.local.log-cleanup-interval`（`Duration`，默认 **`1h`**，`0s` 表示关闭写入路径自动清理）。`LocalJobRegistry` 维护全局 `AtomicLong lastCleanupEpochMs`（初值 `0`）进行无锁 CAS 频控，仅当距离上次清理间隔已达到 `logCleanupInterval` 时才调用一次 `logStorageProvider.cleanExpiredLogs(...)`，既保持首次执行兼容惰性清理语义，又消除高频任务每次执行同步触发全表条件删除的写放大；
- **抢锁跳过噪声默认免落盘**：新增 `ateng.boot.job.local.persist-cluster-locked-log`（默认 **`false`**）。多节点抢锁失败时仍照常更新内存 `lastStatus = "SKIPPED_CLUSTER_LOCKED"`、发布 `JobDiscardedEvent` 与累加 `ateng.job.local.discarded` 指标，但默认跳过 `JobLogStorageProvider.saveLog(...)` 持久化落盘；同时保留 `DISCARDED`（重叠丢弃与拦截器拒绝）日志记录以便问题排查；
- **单行日志长度截断**：在 `JobContext` 与 `JobLocalProperties` 新增 `max-log-line-length`（默认 **`2000`** 字符，`<= 0` 表示不限制），单行超出上限时自动截断并追加 `... [LINE_TRUNCATED]` 标记。

### 6. `preferDatabaseConfig = true` 全量在线可调字段仲裁与防反向覆写
- **内部可空感知合并，100% 向后兼容**：对外保持 `JobDefinition` 既有 getter（`isClusterLock()`、`getMaxRetries()`、`getTenantConcurrency()` 等）签名与默认值语义 100% 不变，内部补充基本类型字段显式赋值感知，防止仅持久化部分列（如单测仅构造 `status` 与 `fixedRate`）时反向误抹除注解配置；
- **全量保留持久化在线调优字段**：重启注册命中 `metadataRepository.findByJobName(jobName)` 时，不再局限于 5 个基础字段，而是全量合并 DB 中的 `status`、`triggerType`（并按生效 `triggerType` 互斥清空非当前触发类型的 `cron`/`fixedRate`/`fixedDelay`）、`cron`/`fixedRate`/`fixedDelay`、`initialDelay`、`description`、`strategy`、`timeout`、`maxRetries`、`retryInterval`、`clusterLock`、`clusterLockLeaseTime`、`clusterLockMinHoldTime`、`fallbackMethod`、`tenantConcurrency` 与 `tenantMode`（仓储未设值或非空约束缺失项回退注解静态配置）；
- **禁止静默反向覆写仓储**：当 `preferDatabaseConfig = true` 且持久化记录已存在时，**不再调用 `metadataRepository.save(definition)`**，仅在仓储无该任务记录时执行初始化落库。

### 7. `REDIS` 集群锁启动期 Fail-Fast、`JobLockHandle` 错误态与低基数可观测闭环
- **启动期强约束 Fail-Fast**：当 `ateng.boot.job.local.cluster-lock.enabled = true` 且显式指定 `type = REDIS` 但容器缺失 `StringRedisTemplate` 时，自动装配在启动期直接抛出 `IllegalStateException` 快速失败，不再静默降级为单机 `LocalJobClusterLockProvider`；
- **`JobLockHandle` 存储异常错误态区分**：在不破坏 `JobClusterLockProvider` 接口签名的前提下，于 `JobLockHandle` 新增错误态工厂 `JobLockHandle.error(lockKey, cause)`、`isError()` 与 `getError()`，使 `RedisJobClusterLockProvider` 捕获 Redis 连接或命令异常时能够显式区分“正常锁竞争被他人持有”与“底层锁存储异常”；
- **`ClusterLockFailurePolicy` 可配容错与防风暴告警联动**：新增 `ateng.boot.job.local.cluster-lock.failure-policy`（默认 **`FAIL_CLOSED`**）：
  - **`FAIL_CLOSED`（默认）**：跳过业务执行防止重复跑批，记录 `lastStatus = "CLUSTER_LOCK_ERROR"` 与失败审计记录，并**仅发布 `JobFailedEvent`**（自动复用 `AntiStormJobAlertAggregator` 三阶防风暴告警与自愈恢复闭环，不重复发布 `JobDiscardedEvent` 避免指标双重计数），返回 `JobResult.failure(...)`；
  - **`FAIL_OPEN`（可选）**：打印 `ERROR` 级别故障日志并计数错误指标后，放行本次本地执行；
- **低基数 Micrometer 指标扩展**：`LocalJobMetricsBinder` 新增两条低基数 Counter：`ateng.job.local.cluster.lock.error`（标签：`jobName`、`policy=FAIL_CLOSED|FAIL_OPEN`，覆盖两种容错模式消除监控盲区）与 `ateng.job.local.cluster.sync`（标签：`direction=PUBLISH|RECEIVE`、`eventType`、`outcome=SUCCESS|FAILED|IGNORED`）。

---

## 增量演进附录四：单体与微服务通用企业级调度增强与上游集成契约 (2026-12-16)

> **决策状态**：`Accepted`（经两轮 `/grill-with-docs` 深度质询定稿，已于 `#1256` 完成编码与全量测试验收落地；所有新增配置与接口严守 100% 向后兼容）。

面向“单体多实例与微服务多副本共用的常规企业级定时任务”落地诉求，在不引入独立调度中心（Zero-Coordinator）前提下，针对跨服务共享中间件串扰、多环境配置外置、容器化时区偏差、长任务丢锁与调度池饥饿、无 Redis 多实例防重、异步手动运维、集群防风暴失真以及上游平台（如 `ateng-solid-ext-job-local`）无缝集成痛点，确立以下 6 项演进架构决策：

### 1. 模块定位与非目标边界（Zero-Coordinator）
- **核心定位**：`ateng-boot-job-local` 正式定位为**面向单体与微服务的无中心轻量定时调度底座**，聚焦覆盖企业日常 80% 常规周期任务与运维任务（多环境配置化、防重叠、防跨服务串锁、长任务自动续期、多租户隔离、可观测与防风暴告警）；
- **明确非目标（继续交由 `ateng-boot-job-xxl` / `ateng-boot-job-snail`）**：严守轻量底座边界，不做大数据静态/动态分片与 MapReduce、DAG 跨任务编排依赖、Misfire 历史失火批量回补、以及内嵌独立 Web 管理后台。

### 2. 双层正交身份治理（应用命名空间 `namespace` 与统一实例 `nodeId`）
针对“不同微服务共用同一套 Redis/锁表”与“同一应用在单体多活或微服务多副本（含同宿主机多进程）部署时必须共享锁并区分实例”的双重诉求，拆分为两层正交标识：
- **应用级命名空间（`namespace`）**：
  - 新增 `ateng.boot.job.local.namespace`（缺省空）与 `ateng.boot.job.local.isolate-by-application-name`（默认 **`true`**）；
  - 解析优先级：显式 `namespace` > 开启 `isolate-by-application-name` 时的 `spring.application.name` > 空字符串（未设置应用名的单机保持无前缀段）；
  - 隔离范围：仅在未显式覆写自定义锁前缀或广播频道时自动拼入命名空间（如 Redis 锁键 `ateng:job:lock:<namespace>:<jobName>`、Pub/Sub 主题 `ateng:job:local:sync:<namespace>`、防风暴 Redis 键 `ateng:job:alert:<namespace>:<jobName>`、JDBC 锁键 `<namespace>:<jobName>`），避免跨服务串锁与误广播；滚动升级期可通过设 `isolate-by-application-name=false` 平滑沿用旧键名。
- **实例级统一节点标识（`nodeId`）**：
  - 提升至顶层配置 `ateng.boot.job.local.node-id`（向后兼容保留 `cluster-sync.node-id` 兜底覆盖），缺省按 `<hostname>:<8位随机UUID>` 生成，彻底杜绝同宿主机部署多实例时发生标识碰撞；
  - 全模块单一真源复用：集群锁属主签名、Pub/Sub `sourceNodeId` 自过滤、审计记录 `JobExecutionRecord.nodeId` 与运行态快照保持 100% 一致。

### 3. 三层外部化配置仲裁与显式时区（`zone`）
- **三层配置仲裁顺序（由高到低）**：
  1. `JobMetadataRepository` 持久化记录（当 `prefer-database-config=true` 且仓储已存在记录，全量尊重后台在线调整）；
  2. YAML / Nacos 任务级轻量覆写 `ateng.boot.job.local.jobs.<jobName>.*`；
  3. `@LocalJob` 静态注解（接入 Spring `EmbeddedValueResolver` 全量解析 `${...}` 占位符）> 模块全局默认值。
- **YAML 任务级覆写契约**：支持按任务名外部化覆写 `enabled`、`cron`、`fixed-rate`、`fixed-delay`、`initial-delay`、`zone`、`strategy`、`timeout`、`max-retries`、`retry-interval`、`cluster-lock`、`cluster-lock-lease-time`、`cluster-lock-min-hold-time`、`cluster-lock-auto-renew` 与 `params`（`Map<String, Object>` 静态默认入参）；`defaultParams` 与运行期手动 `trigger(params)` 执行浅合并且运行期参数优先，保留上下文键仍严格受 `allowContextOverrideFromParams` 守卫。
- **显式时区支持（`zone`）**：新增全局 `ateng.boot.job.local.zone` 与单任务 `@LocalJob(zone = ...)`（支持 `${...}` 占位符），**缺省留空沿用 `ZoneId.systemDefault()`** 以确保既有单测与存量部署零破坏；显式配置后统一贯通 `CronTrigger`、`JobInfo.nextExecutionTime` 与 `LocalJobTemplate.getNextExecutionTimes(...)`（同步提供带 `ZoneId` 的重载方法）。

### 4. 集群锁 Watchdog 自动续期与调度/Worker 非阻塞解耦
- **集群锁看门狗自动续期（Watchdog）**：
  - 接通既有 `JobClusterLockProvider.renew(handle, leaseTime)` 原子 Lua 续期能力，新增全局 `ateng.boot.job.local.cluster-lock.auto-renew`（默认 **`true`**）与 `@LocalJob` / `JobDefinition` 单任务覆写（`JobDefinition` 维持可空 `Boolean` 与 `hasExplicit*()` 显式感知语义）；
  - 持锁执行期间通过 `localJobTaskScheduler` 按 `leaseTime / 3`（下限 `1s`）定期续期，任务结束/异常/中断时在 `finally` 中确定性取消续期定时器，再执行 `unlock(handle, minHoldTime)`；
  - 设立防僵尸占锁上限 `ateng.boot.job.local.cluster-lock.max-renew-duration`（默认 **`2h`**，`0s` 表示不限制；若任务配置的 `timeout` 更短则随超时熔断自然终止续期）；
  - 续期失败（如存储切主或长时间 GC 失锁）默认采取**保守不强杀策略**——记录 `ERROR` 日志、发布 `JobClusterLockRenewFailedEvent` 并累加低基数 Micrometer 指标 `ateng.job.local.cluster.lock.renew.failed`（避免暴力中断正在落库的半事务）；提供可选开关 `ateng.boot.job.local.cluster-lock.interrupt-on-renew-failure`（默认 **`false`**），供强一致性业务按需开启“失锁立即中断 Worker”。
- **调度池与 Worker 池非阻塞解耦及虚拟线程适配**：
  - `CRON` 与 `FIXED_RATE` 触发时，`localJobTaskScheduler` 时钟线程仅负责极速分发、异步提交至 `localJobWorkerExecutor`，**不再在调度线程上阻塞等待 `future.get()`**，彻底消除少数长任务占满调度池导致同节点其余 Cron 饥饿延期的隐患；硬超时控制改由调度器挂载一次性延时看门狗对目标 Worker 线程发送 `interrupt()` 信号；
  - `FIXED_DELAY` 改为任务异步完成后的 `finally` 回调中按 `fixedDelay` 预约下次触发，兼顾调度池零阻塞与“上次完成到下次开始间隔”原生语义；`OverlappingStrategy` 四阶策略语义 100% 不变；
  - 新增 `ateng.boot.job.local.worker.*` 强类型配置（`core-pool-size`、`max-pool-size`、`queue-capacity`、`keep-alive`、`thread-name-prefix`、`mode = AUTO | PLATFORM | VIRTUAL`），复用 `ateng-boot-core` `AsyncExecutorFactory` 双模装配平台线程池或 JDK 21+ 虚拟线程执行器；`LocalJobRegistry` 构造依赖由 `ThreadPoolTaskExecutor` 放宽为 `AsyncTaskExecutor`（保留 Bean 名称 `localJobWorkerExecutor`，100% 兼容外部自定义覆盖）。

### 5. 纯 ANSI 可选 `JdbcJobClusterLockProvider`（无 Redis 兜底）
- **显式开启装配防误伤**：`ClusterLockType` 新增 `JDBC`；**`AUTO` 模式严格保持 `REDIS -> LOCAL` 探测顺序，绝不因容器存在 `DataSource` 就隐式启用 `JDBC`**（避免无锁表的常规工程或单测启动报错）；仅当显式配置 `ateng.boot.job.local.cluster-lock.type=JDBC` 时启用（缺 `JdbcTemplate` / `DataSource` 时启动期 Fail-Fast）；
- **纯 ANSI 零方言极简锁表**：在 `pom.xml` 可选引入 `spring-jdbc`（`<optional>true</optional>`）；锁表（默认 `ateng_job_lock`，表名可通过 `cluster-lock.jdbc.table-name` 配置）仅包含 `lock_key VARCHAR(200) PRIMARY KEY`（含 `namespace` 前缀）、`lock_owner VARCHAR(128) NOT NULL`、`acquired_at TIMESTAMP(3) NOT NULL`、`lease_expire_at TIMESTAMP(3) NOT NULL`；
- **跨库原子抢锁与安全建表**：优先 `UPDATE ... SET lock_owner = ?, acquired_at = ?, lease_expire_at = ? WHERE lock_key = ? AND lease_expire_at <= ?`，影响 0 行则执行 `INSERT` 并捕获主键冲突，原生实现 `unlock`、`unlock(minHoldTime)`、`renew` 与 `isLocked`；新增 `cluster-lock.jdbc.auto-create-table`（默认 **`false`**，生产严格遵循 DBA 建表与 Flyway 治理规范，仅本地开发或 H2 单测可显式开启）。

### 6. 高频运维补齐与上游管理端（如 `ateng-solid-ext-job-local`）零破坏集成契约
- **异步手动触发（`triggerAsync`）**：`LocalJobTemplate` 新增 `CompletableFuture<JobResult> triggerAsync(String jobName[, Map<String, Object> params])`（委托受管 Worker 池执行并经 `AsyncContext.wrap` 完整保留调用方操作人/租户/MDC；任务不存在立即返回已完成的失败 Future；满队拒绝抛出受控拒绝异常以便上游转业务错误码）；`LocalJobEndpoint`（`/actuator/localjobs/{jobName}`）同步新增 `action=triggerAsync`；
- **显式纯手动任务**：`@LocalJob` 新增 `boolean manual() default false`；仅当显式 `manual = true` 时允许省略 `cron`/`fixedRate`/`fixedDelay` 注册为 `TriggerType.MANUAL`（既支持后台手工运维/补账任务免写假 Cron，又保留“误漏周期配置启动期 Fail-Fast”的防呆护栏）；
- **多 Pod 共享防风暴告警（`JobAlertStateStore` SPI）**：抽取轻量 `JobAlertStateStore` SPI（内置本地内存实现与基于原生 `StringRedisTemplate` Lua 的分布式状态实现，自动带 `namespace` 隔离）；新增 `ateng.boot.job.local.alert.anti-storm.store-type`（`AUTO | REDIS | LOCAL`，默认 `AUTO`），在 `alert.enabled=true` 且启用 Redis 时自动实现多副本共享首发/静默计数/恢复状态，Redis 异常时 **Fail-Open 降级本地内存**，绝不吞掉故障告警；
- **面向 `ateng-solid-ext-job-local` 等上游系统的零破坏集成契约**：
  1. `JobClusterLockProvider` 新增 `default String getProviderName()`（内置分别返回 `"LOCAL"` / `"REDIS"` / `"JDBC"`，默认 `"CUSTOM"`），彻底淘汰上游按全限定类名硬编码探测锁类型的脆弱写法；
  2. `LocalJobTemplate` 新增 `LocalJobRuntimeInfo getRuntimeInfo()`，一次性交付统一 `nodeId`、`namespace`、`zone`、集群锁类型/自动续期状态、集群同步启用状态/驱动类型/主题及 Worker 模式，并同步输出于 `/actuator/localjobs`；
  3. `JobExecutionRecord` 增量补充 `nodeId` 与 `tenantId` 字段，`JobInfo` 补充 `zone` 与 `clusterLockAutoRenew`；`JobDefinition` 所有新增字段均保持可空与 `hasExplicit*()` 合并语义，严格保持 `LocalJobLifecycleManager.LIFECYCLE_PHASE` 不变，确保上游数据库仓储、异步微批日志与三段启停相序 **100% 零破坏兼容**。
