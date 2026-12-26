# ADR-0129: LocalJob 并发安全、分布式韧性、协作式中止与可观测性全面加固架构决策

- **状态**：`Accepted`
- **日期**：`2026-12-26`
- **关联模块**：`ateng-boot-job-local` / `ateng-boot-samples/ateng-boot-sample-job-local` / `ateng-boot-core` / `ateng-boot-redis` / `ateng-boot-notification`
- **前置演进**：[ADR-0052](./0052-industrial-grade-standalone-local-job-and-scheduling-architecture.md)、[ADR-0081](./0081-standalone-local-job-full-scenario-hardening-and-resilient-scheduling-architecture.md)

---

## 1. 背景与痛点

`ateng-boot-job-local` 是全框架面向单体多实例与轻量微服务多副本的无中心（Zero-Coordinator）定时调度基础设施底座。对全模块 70 余个核心源码类、自动装配顺序及多中间件边界开展深度代码审计后，系统性暴露出以下生产隐患与高频能力缺口：

1. **并发状态机与线程池安全隐患**：
   - `ScheduledJobTask` 仅通过单一 `volatile Thread executingThread` 跟踪执行线程，在 `OverlappingStrategy.CONCURRENT` 多实例并发执行或 `ITERATE` 多租户并行遍历时，后续实例会覆盖前序线程句柄导致中断遗漏；且超时看门狗中断与 Worker 结束归还线程池之间存在无锁窗口竞态，极高负载下迟到的 `Thread.interrupt()` 可能误杀池中下一个无关任务；
   - `Worker` 执行池队列饱和抛出 `TaskRejectedException` 时未广播独立丢弃事件，导致调度静默丢失且监控盲区；
   - `ITERATE` 多租户轮询未对 `TenantProvider.getTenantIds()` 去重、未对聚合日志与错误列表施加全局上限（千租户下存在堆 OOM 风险）、`TenantProvider` 自身异常未落盘审计与触发告警，且并发等待使用不可中断的 `CompletableFuture.join()` 导致主动中断/停机排空无法及时唤醒；
   - `LocalJobRegistry` 在 `remove()`/`reload()` 覆盖正在运行的任务时直接将其从注册表移除，导致 `getActiveExecutionCount()` 与停机排空漏算在途孤儿任务；停机排空与 `destroy()` 未采用协作式信号且缺少单调时钟保底。
2. **跨模块自动装配冲突与分布式锁/同步韧性隐患**：
   - `AtengJobLocalAutoConfiguration` 与 `ateng-boot-redis` 同时声明 `RedisMessageListenerContainer` Bean，在同时引入两个 Starter 时存在 Bean 抢占与 `NoUniqueBeanDefinitionException` 冲突风险；同时监听容器未绑定独立受管守护线程池，且未在解码前限制 Pub/Sub 报文大小；
   - `JdbcJobClusterLockProvider` 未在独立短事务（`PROPAGATION_REQUIRES_NEW`）中执行抢锁与续期 SQL，一旦被包裹在外层业务事务中：外层回滚将导致线上集群锁记录被一起回滚丢锁，而并发抢锁触发主键冲突（`DuplicateKeyException`）在 PostgreSQL 下会直接毒化外层事务状态；此外未显式传入 UTC `Calendar`、`lock_owner` 超长拼接可能超出 `VARCHAR(128)`、`namespace:jobName` 超长可能超出 `VARCHAR(200)`；
   - `RedisJobClusterLockProvider` 在 `keyPrefix` 缺少尾冒号时键名拼接粘连，亚毫秒正值 `Duration` 向下取整为 `0ms` 导致 `PEXPIRE` 语义失效，`renew()` 吞咽异常后上层无法区分“锁已易主（`NOT_HELD`）”与“存储通信故障（`ERROR`）”；
   - `alert.anti-storm.store-type=AUTO` 在 `cluster-lock.enabled=false` 时仍误判为集群模式接入 Redis；`InMemoryJobAlertStateStore` 与 `lastAppliedSyncTimestampMap` 无界增长存在长期运行内存泄漏风险；`InMemoryJobLogStorageProvider.saveLog` 存在非原子竞态且过期清理后残留空桶。
3. **运维可观测性、重试灵活性与易用性缺口**：
   - `@LocalJob` 仅标注 `@Target(ElementType.METHOD)` 不支持组合元注解，`clusterLockLeaseTime` 硬编码默认 `"5m"` 遮蔽了全局 `cluster-lock.default-lease-time`，且 `MethodInvokingJobHandler` / `LocalJobTimeoutFallbackSupport` 在 JDK 动态代理下存在方法反射调用失败风险；
   - 缺少“预警不强杀”的软慢任务阈值（`slowThreshold` / `JobSlowEvent`）、运行中任务协作式人工中止（`LocalJobTemplate.interrupt` + `JobContext.isCancelled()` + 跨节点 `INTERRUPT` 广播）、动态纯手动注册（`registerManual`）、SLF4J 占位符 `context.log(format, args)` 以及可配重试乘子/封顶/抖动/致命异常短路；
   - 缺少 `/actuator/health` 专属防刷健康探针（`LocalJobHealthIndicator`），`LocalJobEndpoint` 未支持动态周期更新/主动中止且在同步触发超时或重载异常时直接裸抛 HTTP 500；`JobClusterLockRenewFailedEvent` 未接入告警监听，且若预警类事件与真实失败共用防风暴桶会引发假“故障自愈”通知及压制真实故障告警；通知 Markdown 卡片缺少异常文本注入转义与长度截断；`JobLocalProperties` 缺少启动期纯 Spring 原生配置校验。

---

## 2. 核心决策与落地设计

在严守 ADR-0081 确立的**无中心轻量定位**（不引入 MapReduce 分片、DAG 编排、历史 Misfire 补跑或内嵌控制台 UI）、**零新增必选第三方依赖**与**100% 源码及二进制向后兼容**前提下，落地以下五大加固与增强体系：

### 2.1 并发执行状态机重构与协作式取消契约
- **按执行隔离句柄与单次尝试防误杀守卫**：将 `ScheduledJobTask` 原单一 `executingThread` 替换为 `Set<ExecutionHandle>`（`ReentrantLock` 保护活跃线程集合、取消标志、取消原因与结束态），并在 Worker 同步/异步超时路径引入 `AttemptGuard`（`ReentrantLock` 原子仲裁看门狗中断与 Worker 离场清场顺序），彻底消除迟到看门狗误杀池内下一任务的竞态以及 `CONCURRENT`/`ITERATE` 多线程句柄覆盖缺陷。
- **协作式取消信号与跨节点 `INTERRUPT` 广播**：
  - `JobContext` 新增 `isCancelled()`、`getCancelReason()`、1-based `getAttempt()` 与 SLF4J 占位符 `log(String format, Object... args)`，同时对 `logs` 列表做防御性可变副本并修正 `bind(Class<T>)` 宽泛原始类型短路误判；
  - `LocalJobTemplate` 补齐 `interrupt(String jobName)` 与 `registerManual(String, Runnable/JobHandler)`；主动中止任务时置位协作取消信号、中断该任务全部在途执行实例并落 `CANCELLED` 审计终态（**绝不广播 `JobFailedEvent` 避免运维操作误发群告警**），集群同步开启时广播 `LocalJobSyncEventType.INTERRUPT`，消费端跳过 `verifyFromRepository`、不污染状态变更时间戳表并按 `interrupt-max-age`（默认 `60s`）丢弃陈旧中断消息；
  - `LocalJobRegistry` 引入孤儿活跃任务追踪集合，确保 `remove()`/`reload()` 期间仍在途的旧任务被纳入 `getActiveExecutionCount()` 与停机排空；停机排空向所有活跃执行广播 `SHUTDOWN` 协作信号并基于 `System.nanoTime()` 单调时钟等待 `shutdown-await-termination-period`，不再粗暴打断收尾事务。
- **饱和拒单可观测与 `ITERATE` 多租户加固**：`DiscardReason` 新增 `WORKER_POOL_SATURATED` 并在 Worker 满队拒单时完整落盘与发布事件/指标；`ITERATE` 模式新增租户有序去重、`TenantProvider` 异常捕获落盘告警、聚合日志按 `max-log-lines-per-execution` 硬封顶与错误摘要 50 条截断防 OOM，并将并行等待切换为可中断 `Future.get()` 及周期性失锁校验。

### 2.2 集群互斥锁、Pub/Sub 同步与跨模块自动装配零冲突加固
- **JDBC 独立短事务与跨库防卫**：`JdbcJobClusterLockProvider` 增加可选 `PlatformTransactionManager` 构造重载，将全部锁 SQL 包裹于 `TransactionDefinition.PROPAGATION_REQUIRES_NEW` 独立短事务中执行，彻底隔绝外层事务回滚丢锁与 PostgreSQL `DuplicateKeyException` 外层事务毒化；所有时间戳显式绑定 UTC `Calendar`；`lock_owner` 保尾 UUID 严格截断至 `<= 128` 字符；超长 `namespace:jobName`（`> 200`）自动 SHA-256 折叠为精确 `200` 字符安全写入 `VARCHAR(200)`；表名采用与 `JobLocalProperties` 共享的严格正则 `^[A-Za-z_][A-Za-z0-9_]{0,63}(\.[A-Za-z_][A-Za-z0-9_]{0,63})?$` 校验。
- **Redis 锁精度、续期因果分级与探活**：`RedisJobClusterLockProvider` 归一化 `keyPrefix` 尾冒号并将亚毫秒正值租约钳制为 `>= 1ms`；`JobClusterLockProvider` 新增默认方法 `renewWithResult(...)`（区分 `RENEWED`/`NOT_HELD`/`ERROR` 并完整保留 `cause`）与 `checkHealth()`（Redis 执行 `PING`、JDBC 执行 `SELECT 1`），`LocalJobClusterLockProvider` 补齐步进惰性过期清理。
- **跨模块自动装配零冲突与报文防卫**：将 `AtengRedisAutoConfiguration` 与 `AtengNotificationAutoConfiguration` 的 `@AutoConfigureAfter` 提升至顶层 `@AutoConfiguration` 类；`localJobClusterSyncRedisMessageListenerContainer` 显式标记 `autowireCandidate = false` 彻底消除与 `ateng-boot-redis` 的容器冲突，并为其装配专属有界守护线程池（`listener-core-pool-size` / `listener-max-pool-size` / `listener-queue-capacity`）、`errorHandler` 与确定性销毁；`RedisLocalJobClusterSyncProvider` 在 UTF-8/JSON 解码前强制执行 `max-message-bytes`（默认 `64KB`）体积防卫；`lastAppliedSyncTimestampMap` 收敛至 Core 有界 `ConcurrentLruCache(4096)`；`InMemoryJobLogStorageProvider` 改用 `compute(...)` 原子写入并在过期清理时移除空桶。

### 2.3 配置强校验、注解/代理兼容与可配退避重试
- **纯 Spring 原生 `Validator` 配置校验**：`JobLocalProperties` 实现 `org.springframework.validation.Validator`（零新增 Bean Validation 依赖），按活跃配置段执行启动期 Fail-Fast 校验（校验池大小、时区、时间间隔非负、重启策略、`slowThreshold < timeout`、仅在 `JDBC` 激活时校验表名、仅在 `cluster-sync.enabled=true` 时校验监听池与报文上限等），同时保持 `enabled=false` 时全部豁免。
- **组合元注解与 JDK 动态代理兼容**：`@LocalJob` 扩展 `@Target({METHOD, ANNOTATION_TYPE})`、将 `clusterLockLeaseTime` 默认改为空串以真正继承 `cluster-lock.default-lease-time`、新增 `slowThreshold` 属性；扫描器跳过桥接/合成方法、拒绝同方法配置多个冲突触发器、移除了 `afterSingletonsInstantiated()` 的异常吞咽实现一致 Fail-Fast；`MethodInvokingJobHandler` 与 `LocalJobTimeoutFallbackSupport` 统一改用 `AopUtils.selectInvocableMethod` 完美兼容 JDK 动态代理并保留事务/安全切面；动态 `updateFixedRate`/`updateFixedDelay` 与远端同步不再错误重放启动期 `initialDelay`。
- **可配退避抖动与致命异常短路**：新增 `RetryProperties`（`multiplier=2.0`、`max-delay=60s`、`jitter=true`、`skip-fatal-exceptions=false`）及 `jobs.<jobName>.retry-*` 任务级覆写，开启 `skip-fatal-exceptions` 时经 Core `FatalExceptionClassifier` 自动跳过不可恢复异常重试；全模块统一穿透 `VirtualMachineError` 与 `LinkageError` 绝不吞咽 JVM 致命错误。

### 2.4 软慢任务预警、隔离桶防风暴告警与全维可观测闭环
- **软慢任务预警**：新增 `JobSlowEvent`（`elapsedMs`、`slowThreshold`、`inFlight`），由非中断慢任务计时器在执行超阈值时发布，驱动 `ateng.job.local.slow` 指标与告警而不强杀长事务；`JobSuccessEvent` 兼容扩展 `retryCount` 用于重试指标度量。
- **防风暴三桶隔离与卡片注入清洗**：`LocalJobAlertListener` 补齐 `JobSlowEvent`（受 `alert.slow-alert-enabled` 控制）与 `JobClusterLockRenewFailedEvent` 监听并透传 `namespace`/`nodeId`；`AntiStormJobAlertAggregator` 将 `FAILED`/`TIMEOUT`（主桶）、`SLOW`（`jobName#SLOW`）、`LOCK_RENEW_FAILED`（`jobName#LOCK_RENEW`）彻底分桶隔离，杜绝预警类事件触发假 `RECOVERY` 通知或压制真实故障；`InMemoryJobAlertStateStore` 有界 4096 淘汰防内存泄漏，`RedisJobAlertStateStore` 截断超长 `errorMsg`/`traceId` 并防护 TTL 乘法溢出；`NotificationJobAlertHandler` 对异常文本执行反引号/换行转义与 1000 字符安全截断防 Markdown 卡片破坏。
- **健康探针、低基数指标与结构化 Actuator**：
  - 新增 `LocalJobHealthIndicator` 接入 `/actuator/health` 暴露 `localJob` 组件，实现 `DISABLED`/`OUT_OF_SERVICE`/`UP`/`UP(degraded)`/`DOWN` 状态机，并内置 `ReentrantLock` + 单调时钟 `health.cache-ttl`（默认 `10s`）缓存防刷与有界异步 `health.probe-timeout`（默认 `1s`）防悬挂；
  - `LocalJobMetricsBinder` 对 `discarded` 的 `reason` 实施严格低基数枚举白名单（未知归并 `OTHER`），并新增 `ateng.job.local.registered`、`ateng.job.local.slow` 与 `ateng.job.local.retry` 指标；
  - `LocalJobEndpoint` 新增 `interrupt`、`updateCron`、`updateFixedRate`、`updateFixedDelay` 操作（适配 Spring Boot Actuator 扁平 HTTP 参数并兼容 3 参 Java 重载，显式不提供高危 `remove`），并将同步 `trigger`/`reload`/周期更新异常全部结构化封装返回，杜绝裸 HTTP 500。

---

## 3. 后果与权衡

### 正向收益
1. **生产并发与跨中间件零缺陷**：根除看门狗迟到误杀池线程、`CONCURRENT`/`ITERATE` 句柄覆盖、Worker 饱和静默丢单、`ateng-boot-redis` Bean 冲突、JDBC 外层事务回滚丢锁及 PostgreSQL 主键冲突毒化外层事务、防风暴预警误恢复等高危隐患。
2. **四环境全真回归全绿**：`ateng-boot-job-local` 164 项单测与对抗性测试全绿；`ateng-boot-sample-job-local` 在**离线默认模式（15/15）**、**真实 Redis + MySQL（`local`，20/20）**、**真实 MySQL JDBC 主锁（`local,local-jdbc`，20/20）**与**真实 PostgreSQL JDBC 主锁（`local,local-jdbc,local-pg`，20/20）**全部四套环境下 100% 实测通过并清理现场零残留。
3. **零臃肿与强向后兼容**：零新增必选外部依赖，全链路使用 `ReentrantLock` 兼容 JDK 21+ 虚拟线程，保持既有外部扩展模块（如持久化控制台扩展）的公共 API、构造器与事件契约 100% 平滑兼容。

### 权衡与向后兼容说明
- `@LocalJob.clusterLockLeaseTime` 默认值由 `"5m"` 改为 `""` 后，未显式设置该注解属性的任务将自动遵循全局 `ateng.boot.job.local.cluster-lock.default-lease-time`（其默认值仍为 `5m`），因此默认运行行为完全一致，同时使全局配置真正具备生效能力。
- `LocalJobEndpoint` 新增的 `updateCron` / `updateFixedRate` / `updateFixedDelay` 同时接受扁平 HTTP 标量 JSON 字段（满足 Spring Boot Actuator Web 端点 `Map<String, String>` 映射约束）以及 Java 编程式 3 参 `params` Map，确保 HTTP 与编程调用双轨兼容。
- `retry.skip-fatal-exceptions` 默认保持 `false` 以完全兼容既有对非 `BusinessException` 运行时异常的重试语义，有严格快速止损需求的业务可按全局或任务级显式开启。
