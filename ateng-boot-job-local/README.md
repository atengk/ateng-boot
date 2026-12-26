# ateng-boot-job-local 基础设施 Starter

> 面向单体多实例与微服务多副本的无中心企业级轻量定时调度基础设施 Starter，坚持纯原生零重型臃肿依赖设计。基于 Spring `ThreadPoolTaskScheduler` 时钟调度器与受管 Worker 执行池（支持 `PLATFORM` 线程池与 JDK 21+ `VIRTUAL` 虚拟线程）非阻塞物理隔离体系，提供声明式 `@LocalJob`（支持组合元注解、全量 `${...}` 占位符解析、显式 `zone` 时区、`manual = true` 纯手动触发、软慢任务预警 `slowThreshold`、YAML `jobs.<jobName>.*` 覆写与默认参数浅合并及 `preferDatabaseConfig` 三层配置仲裁）、应用级 `namespace` 与统一顶层 `nodeId` 双层正交身份治理、纯 Spring 原生 `Validator` 配置启动期 Fail-Fast 强校验、对称操作门面 `LocalJobTemplate`（同步/异步触发 `triggerAsync`、动态注册纯手动任务 `registerManual`、协作式运行中任务中止 `interrupt` 与节点运行态自省 `getRuntimeInfo`）、四阶重叠并发防卫（`OverlappingStrategy` 与按执行隔离的 `ExecutionHandle` / `AttemptGuard` 零误杀看门狗）、三阶段切面责任链拦截器（`LocalJobInterceptor`）、硬超时强中断熔断、可配乘子/封顶/抖动/致命异常短路的指数退避重试与两级降级补偿（`fallbackMethod` / `LocalJobTimeoutFallbackHandler`）、强类型 DTO 入参绑定与 JSR-303 Fail-Fast 防卫、SaaS 多租户去重与有界日志信号量受管并发遍历（`tenantConcurrency`）、可配单机/分布式隔离桶三阶防风暴告警聚合器（`JobAlertStateStore` SPI：有界内存条带锁 / Redis Lua Fail-Open，含 `SLOW` 与 `LOCK_RENEW_FAILED` 独立桶及 Markdown 注入清洗）、零臃肿 Redis/纯 ANSI 可选 JDBC（`PROPAGATION_REQUIRES_NEW` 独立事务 + UTC + 超长键 SHA-256 折叠）轻量集群互斥锁（支持 Watchdog 自动续期、最大持锁上限与失锁事件/指标、防时钟漂移最小持有与故障策略）、轻量 Redis Pub/Sub 集群动态同步（`RELOAD` / `INTERRUPT` 及消息体积与陈旧时长双防卫）、32 位无锁 MDC `traceId` 全链路追踪、有界环形淘汰防堆 OOM、云原生 Micrometer 低基数指标度量（含慢任务/重试/注册任务数）、`/actuator/health` 专属缓存防刷健康探针 `LocalJobHealthIndicator`、三大高内聚领域体验 Controller、`SmartLifecycle` 协作式优雅停机排空以及 `/actuator/localjobs` 结构化运维管控端点。

---

## 0. 特性与公共 API 全景速查矩阵 (维度零：100% 全覆盖)

| 特性分类 | 特性名称 | 核心门面 / 注解 / SPI | 关键配置项 (`ateng.boot.job.local.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (*Test / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **声明式调度** | 声明式任务注解与元注解 | `@LocalJob` | `enabled` | `@Target({METHOD, ANNOTATION_TYPE})` 标注于受管 Bean 方法或组合元注解，跳过桥接/合成方法并校验单一触发器 | `LocalJobSchedulingTest`<br>`LocalJobProductionHardeningTest` |
| **声明式调度** | 任务标识名称 | `@LocalJob.value` / `name` | - | `String name()`，任务唯一标识，缺省为空时自动推导为 `类名#方法名` | `LocalJobSchedulingTest`<br>`DailyReconciliationScenarioJob` |
| **声明式调度** | 标准 Cron 与占位符解析 | `@LocalJob.cron` | `jobs.<jobName>.cron` | 支持标准 6 位 Cron 及 Spring `${...}` 占位符解析（如 `${cron:0 0 2 * * ?}`） | `LocalJobConfigArbitrationAndZoneTest`<br>`DailyReconciliationScenarioJob` |
| **声明式调度** | 固定频率调度 | `@LocalJob.fixedRate` | - | `String fixedRate()`，强类型时间（如 `5s`），上次开始到本次开始的间隔 | `LocalJobSchedulingTest`<br>`SystemMetricsSamplingScenarioJob` |
| **声明式调度** | 固定延迟调度 | `@LocalJob.fixedDelay` | - | `String fixedDelay()`，强类型时间（如 `10s`），上次结束到本次开始的间隔 | `LocalJobSchedulingTest`<br>`OrderTimeoutCancelScenarioJob` |
| **声明式调度** | 初始启动延迟 | `@LocalJob.initialDelay` | - | `String initialDelay()`，强类型时间（如 `1h`），容器启动后的首次调度延迟 | `LocalJobSchedulingTest`<br>`OrderTimeoutCancelScenarioJob` |
| **声明式调度** | 并发重叠防卫策略 | `@LocalJob.strategy` | - | `OverlappingStrategy strategy()`，默认 `DISCARD`，支持 `QUEUE` / `CONCURRENT` / `INTERRUPT` | `LocalJobOverlappingAndFacadeTest`<br>`LocalJobProductionHardeningTest` |
| **声明式调度** | 单次执行硬超时阈值 | `@LocalJob.timeout` | `jobs.<jobName>.timeout` | `String timeout()`，单次执行超时强行中断阈值（如 `300ms`），缺省不限时 | `LocalJobTimeoutRetryAndMdcTest`<br>`OrderTimeoutCancelScenarioJob` |
| **声明式调度** | 软慢任务预警阈值 | `@LocalJob.slowThreshold` | `jobs.<jobName>.slow-threshold`<br>`alert.slow-alert-enabled` | `String slowThreshold()`，单次执行超阈值发 `JobSlowEvent` 与隔离桶 `SLOW` 告警而不强杀（须严格小于 `timeout`） | `LocalJobProductionHardeningTest`<br>`BatchSettlementSlowCancelScenarioJob` |
| **声明式调度** | 失败指数重试次数与退避治理 | `@LocalJob.maxRetries`<br>`@LocalJob.retryInterval` | `retry.multiplier`<br>`retry.max-delay`<br>`retry.jitter`<br>`retry.skip-fatal-exceptions`<br>`jobs.<jobName>.retry-*` | 默认 `multiplier=2.0`、`max-delay=60s`、`jitter=true`、`skip-fatal-exceptions=false`（可接入 Core `FatalExceptionClassifier` 短路致命异常） | `LocalJobProductionHardeningTest`<br>`OrderTimeoutCancelScenarioJob` |
| **声明式调度** | 超时方法级降级补偿 | `@LocalJob.fallbackMethod` | - | `String fallbackMethod()`，硬超时重试耗尽后经 `AopUtils.selectInvocableMethod` 兼容 JDK 动态代理调用同 Bean 兜底方法 | `LocalJobInterceptorAndFallbackTest`<br>`PaymentReconcileFallbackScenarioJob` |
| **声明式调度** | 轻量集群互斥防重 | `@LocalJob.clusterLock` | `cluster-lock.enabled`<br>`jobs.<jobName>.cluster-lock` | `boolean clusterLock()`，开启多节点集群互斥锁，抢锁失败安全跳过，默认 false | `LocalJobClusterLockTest`<br>`ClusterDeduplicationScenarioJob` |
| **声明式调度** | 集群互斥锁租约时长 | `@LocalJob.clusterLockLeaseTime` | `cluster-lock.default-lease-time`<br>`jobs.<jobName>.cluster-lock-lease-time` | `String clusterLockLeaseTime()`，默认 `""` 继承全局 `default-lease-time`（默认 `5m`），支持占位符 | `LocalJobProductionHardeningTest`<br>`ClusterDeduplicationScenarioJob` |
| **声明式调度** | 集群锁最小持有窗口 | `@LocalJob.clusterLockMinHoldTime` | `cluster-lock.default-min-hold-time`<br>`jobs.<jobName>.cluster-lock-min-hold-time` | `String clusterLockMinHoldTime()`，非阻塞收缩剩余租期防跨节点时钟漂移，默认空 | `LocalJobClusterLockTest`<br>`ClusterDeduplicationScenarioJob` |
| **声明式调度** | 看门狗锁自动续期开关 | `@LocalJob.clusterLockAutoRenew` | `cluster-lock.auto-renew`<br>`jobs.<jobName>.cluster-lock-auto-renew` | `String clusterLockAutoRenew()`（`""` 继承全局/`"true"`/`"false"`，支持占位符） | `LocalJobWatchdogAndAsyncTest`<br>`DailyReconciliationScenarioJob` |
| **声明式调度** | 显式调度时区 | `@LocalJob.zone` | `zone`<br>`jobs.<jobName>.zone` | `String zone()`（如 `Asia/Shanghai`，支持 `${...}`，留空沿用系统时区） | `LocalJobConfigArbitrationAndZoneTest`<br>`DailyReconciliationScenarioJob` |
| **声明式调度** | 纯手动运维任务标志 | `@LocalJob.manual` | - | `boolean manual()`，默认 false；显式为 true 时免写周期注册为 `TriggerType.MANUAL` | `LocalJobConfigArbitrationAndZoneTest`<br>`ManualOrderBackfillScenarioJob` |
| **声明式调度** | SaaS 多租户调度模态 | `@LocalJob.tenantMode` | - | `JobTenantMode tenantMode()`，默认 `IGNORE`，支持 `PARAM` 单租户与 `ITERATE` 全租户轮询 | `LocalJobMultiTenantTest`<br>`MultiTenantBillingScenarioJob` |
| **声明式调度** | 多租户受管并发度 | `@LocalJob.tenantConcurrency` | - | `int tenantConcurrency()`，`ITERATE` 下 `Semaphore` 并发度（默认 1，`<=0` 归一化为 1） | `LocalJobTenantConcurrencyTest`<br>`MultiTenantBillingScenarioJob` |
| **声明式调度** | 任务人读描述 | `@LocalJob.description` | - | `String description()`，任务中文业务说明，用于 Actuator 与看板展示 | `LocalJobActuatorAndEventTest`<br>`DailyReconciliationScenarioJob` |
| **声明式调度** | 任务静态启用开关 | `@LocalJob.enabled` | - | `boolean enabled()`，单任务静态启动开关，默认 true | `LocalJobSchedulingTest` |
| **身份隔离** | 双层正交身份与键空间隔离 | `JobIdentitySupport`<br>`LocalJobIdentity` | `namespace`<br>`isolate-by-application-name`<br>`node-id` | 解析 `namespace`（优先显式配置，次取 `spring.application.name`）隔离开关与全局唯一 `nodeId`（`<hostname>:<8位UUID>`） | `LocalJobEnterpriseEvolutionTest`<br>`SampleJobLocalIntegrationTest` |
| **调度引擎** | 非阻塞派发与 Worker 虚拟线程 | `AtengJobLocalAutoConfiguration` | `worker.core-pool-size`<br>`worker.max-pool-size`<br>`worker.queue-capacity`<br>`worker.mode` | `CRON`/`FIXED_RATE`/`FIXED_DELAY` 时钟线程极速派发不阻塞；`worker.mode` 支持 `AUTO` / `PLATFORM` / `VIRTUAL` | `LocalJobWatchdogAndAsyncTest`<br>`AtengJobLocalAutoConfigurationTest` |
| **操作门面** | 手动立即触发任务 | `LocalJobTemplate` | - | `JobResult trigger(String jobName)`，手动立即触发执行一次指定任务 | `LocalJobFacadeAndQueryTest`<br>`LocalJobScheduleController` |
| **操作门面** | 手动带参立即触发 | `LocalJobTemplate` | `jobs.<jobName>.params` | `JobResult trigger(String jobName, Map<String, Object> params)`，与 YAML 默认参数浅合并且运行期覆盖默认 | `LocalJobParamValidationTest`<br>`LocalJobScheduleController` |
| **操作门面** | 异步手动立即触发 | `LocalJobTemplate` | `worker.*` | `CompletableFuture<JobResult> triggerAsync(String jobName, [Map params])`，透传上下文，满队同步抛拒绝异常 | `LocalJobWatchdogAndAsyncTest`<br>`LocalJobScheduleController` |
| **操作门面** | 运行态节点自省快照 | `LocalJobTemplate`<br>`LocalJobRuntimeInfo` | - | `LocalJobRuntimeInfo getRuntimeInfo()`，一次输出 `nodeId`/`namespace`/`zone`/锁与同步驱动/`workerMode` | `LocalJobWatchdogAndAsyncTest`<br>`LocalJobAuditController` |
| **操作门面** | 暂停周期性调度 | `LocalJobTemplate` | - | `boolean pause(String jobName)`，暂停周期自动触发，状态置为 `PAUSED` | `LocalJobFacadeAndQueryTest`<br>`LocalJobManageController` |
| **操作门面** | 恢复周期性调度 | `LocalJobTemplate` | - | `boolean resume(String jobName)`，恢复暂停的任务，重新挂载至时钟调度池 | `LocalJobFacadeAndQueryTest`<br>`LocalJobManageController` |
| **操作门面** | 动态修改 Cron 周期 | `LocalJobTemplate` | - | `boolean updateCron(String jobName, String cronExpression)`，动态重置周期并重调度 | `LocalJobFacadeAndQueryTest`<br>`LocalJobManageController` |
| **操作门面** | 动态修改固定频率周期 | `LocalJobTemplate` | - | `boolean updateFixedRate(String jobName, Duration newFixedRate)`，修改频率并重调度 | `LocalJobFacadeAndQueryTest`<br>`LocalJobManageController` |
| **操作门面** | 动态修改固定延迟周期 | `LocalJobTemplate` | - | `boolean updateFixedDelay(String jobName, Duration newFixedDelay)`，修改延迟并重调度 | `LocalJobFacadeAndQueryTest`<br>`LocalJobManageController` |
| **操作门面** | 编程式注册通用任务 | `LocalJobTemplate` | - | `boolean register(JobDefinition definition, JobHandler handler)`，完整元数据注册 | `LocalJobFacadeAndQueryTest` |
| **操作门面** | 编程式极简注册 Cron | `LocalJobTemplate` | - | `boolean registerCron(String jobName, String cron, Runnable runnable)`，快捷注册 | `LocalJobFacadeAndQueryTest`<br>`LocalJobManageController` |
| **操作门面** | 编程式注册固定频率 | `LocalJobTemplate` | - | `boolean registerFixedRate(String jobName, Duration fixedRate, Runnable runnable)` | `LocalJobFacadeAndQueryTest` |
| **操作门面** | 编程式注册固定延迟 | `LocalJobTemplate` | - | `boolean registerFixedDelay(String jobName, Duration fixedDelay, Runnable runnable)` | `LocalJobFacadeAndQueryTest` |
| **操作门面** | 编程式注册纯手动任务 | `LocalJobTemplate` | - | `boolean registerManual(String jobName, Runnable / JobHandler)`，动态注册 `TriggerType.MANUAL` 任务 | `LocalJobManageController`<br>`SampleJobLocalIntegrationTest` |
| **操作门面** | 协作式中止运行中任务 | `LocalJobTemplate` | `cluster-sync.interrupt-max-age` | `boolean interrupt(String jobName)`，向本机全量运行实例发协作取消信号（落 `CANCELLED` 不误报警）并按需跨节点广播 `INTERRUPT` | `LocalJobProductionHardeningTest`<br>`LocalJobManageController` |
| **操作门面** | 注销并移除任务 | `LocalJobTemplate` | `cluster-sync.*` | `boolean remove(String jobName)`，停止调度、注销移除并纳入孤儿活跃任务追踪，按需向集群广播 `REMOVE` | `LocalJobFacadeAndQueryTest`<br>`LocalJobManageController` |
| **操作门面** | 按需重建与同步动态任务 | `LocalJobTemplate` | `cluster-sync.*` | `boolean reload(String jobName)`，回调重建（或返空下线）并显式向集群广播 `RELOAD` | `LocalJobClusterSyncTest`<br>`LocalJobManageController` |
| **操作门面** | 查询单任务运行状态 | `LocalJobTemplate` | - | `JobInfo getJob(String jobName)`，返回含真实 `nextExecutionTime` 等全量视图状态 | `LocalJobFacadeAndQueryTest`<br>`LocalJobAuditController` |
| **操作门面** | 巡检所有受管任务清单 | `LocalJobTemplate` | - | `List<JobInfo> listJobs()`，获取系统内全量任务运行时清单（非 null 空安全） | `LocalJobFacadeAndQueryTest`<br>`LocalJobAuditController` |
| **操作门面** | 查询最近执行审计日志 | `LocalJobTemplate` | - | `List<JobExecutionRecord> listRecentLogs(String jobName, [int limit])` | `LocalJobStorageAndLifecycleTest`<br>`LocalJobAuditController` |
| **操作门面** | 滚动清理过期历史日志 | `LocalJobTemplate` | `log-retention` | `int cleanExpiredLogs(Duration retentionDuration)`，清理过期历史记录 | `LocalJobStorageAndLifecycleTest`<br>`LocalJobAuditController` |
| **操作门面** | 判断任务是否存在 | `LocalJobTemplate` | - | `boolean exists(String jobName)`，判断指定任务是否已存在于调度注册表中 | `LocalJobFacadeAndQueryTest` |
| **操作门面** | 探测任务是否在执行中 | `LocalJobTemplate` | - | `boolean isExecuting(String jobName)`，判断任务当前是否处于 Worker 活跃运行中 | `LocalJobFacadeAndQueryTest` |
| **操作门面** | 探测集群互斥锁持有 | `LocalJobTemplate` | - | `boolean isClusterLocked(String jobName)`，探测任务锁当前是否处于持有（含最小窗口）状态 | `LocalJobClusterLockTest`<br>`LocalJobAuditController` |
| **操作门面** | Cron 语法合法性校验 | `LocalJobTemplate` | - | `boolean isValidCron(String cronExpression)`，校验 6 位标准 Cron 语法 | `LocalJobFacadeAndQueryTest`<br>`LocalJobAuditController` |
| **操作门面** | Cron 未来触发时序预演 | `LocalJobTemplate` | `zone` | `List<Instant> getNextExecutionTimes(String cron, int count, [Instant fromTime, ZoneId zone])` | `LocalJobConfigArbitrationAndZoneTest`<br>`LocalJobAuditController` |
| **上下文句柄** | 强类型入参 DTO 绑定 | `JobContext` | - | `<T> T bind(Class<T> targetClass)`，反序列化入参并触发 JSR-303 Fail-Fast 校验 | `LocalJobParamValidationTest`<br>`TypedParamArchivingScenarioJob` |
| **上下文句柄** | 结构化任务日志追加 | `JobContext` | `max-log-lines-per-execution`<br>`max-log-line-length` | `context.log(String message)` 与 `context.log(String format, Object... args)`（SLF4J `{}` 占位符，含行数与单行超长截断防堆膨胀） | `LocalJobHardeningAndSecurityTest`<br>`BatchSettlementSlowCancelScenarioJob` |
| **上下文句柄** | 协作式取消与重试轮次 | `JobContext` | - | `boolean isCancelled()`、`String getCancelReason()`、`int getAttempt()`（1-based），配合 `interrupt` / 失锁 / 停机安全退出 | `LocalJobProductionHardeningTest`<br>`BatchSettlementSlowCancelScenarioJob` |
| **上下文句柄** | 获取当前任务名称 | `JobContext` | - | `String getJobName()`，返回当前正在执行的任务唯一标识 | `LocalJobFacadeAndQueryTest` |
| **上下文句柄** | 获取链路追踪 ID | `JobContext` | - | `String getTraceId()`，返回自动生成的 32 位无锁全局链路追踪 MDC traceId | `LocalJobTimeoutRetryAndMdcTest`<br>`DailyReconciliationScenarioJob` |
| **上下文句柄** | 获取当前租户标识 | `JobContext` | - | `String getTenantId()`，返回当前调度的租户标识（非租户或 IGNORE 模态为 null） | `LocalJobMultiTenantTest`<br>`MultiTenantBillingScenarioJob` |
| **上下文句柄** | 获取任务启动时间 | `JobContext` | - | `Instant getFireTime()`，返回本次调度的实际触发启动时间戳 | `LocalJobFacadeAndQueryTest` |
| **上下文句柄** | 获取调度自定义参数 | `JobContext` | `allow-context-override-from-params` | `Map<String, Object> getParams()`，获取触发自定义参数（默认严禁入参覆写 `traceId`/`userId` 与已有租户） | `LocalJobHardeningAndSecurityTest`<br>`TypedParamArchivingScenarioJob` |
| **产物模型** | 成功结果快速构建 | `JobResult` | - | `JobResult.success(String message)` / `JobResult.success(String message, Object data)` | `LocalJobFacadeAndQueryTest`<br>`DailyReconciliationScenarioJob` |
| **产物模型** | 失败结果快速构建 | `JobResult` | - | `JobResult.failure(String message)`，构建显式失败产物（记录失败状态与告警） | `LocalJobFacadeAndQueryTest`<br>`MultiTenantBillingScenarioJob` |
| **多租户模态** | SaaS 租户隔离枚举 | `JobTenantMode` | - | `IGNORE`（忽略租户）、`PARAM`（入参指定租户）、`ITERATE`（全租户轮询遍历） | `LocalJobMultiTenantTest`<br>`MultiTenantBillingScenarioJob` |
| **多租户发现** | 租户发现服务 SPI | `TenantProvider` | - | `List<String> getTenantIds()`，为 `ITERATE` 模态提供活跃租户标识列表 | `LocalJobMultiTenantTest`<br>`SampleTenantProvider` |
| **切面拦截器** | 三阶段任务拦截器 SPI | `LocalJobInterceptor` | - | 继承 `Ordered`：`preHandle` / `postHandle`（正序）、`afterCompletion`（逆序），拒绝触发 `INTERCEPTOR_REJECTED` | `LocalJobInterceptorAndFallbackTest`<br>`SampleMaintenanceInterceptor` |
| **降级补偿** | 全局超时降级 SPI | `LocalJobTimeoutFallbackHandler` | - | `JobResult handleTimeoutFallback(JobContext context, JobTimeoutException exception)`，无 `fallbackMethod` 时兜底 | `LocalJobInterceptorAndFallbackTest`<br>`SampleGlobalTimeoutFallbackHandler` |
| **丢弃枚举** | 调度丢弃原因枚举 | `DiscardReason` | - | `OVERLAPPING_DISCARD`、`CLUSTER_LOCKED`、`INTERCEPTOR_REJECTED`、`WORKER_POOL_SATURATED`、`OTHER` | `LocalJobProductionHardeningTest`<br>`SampleJobLocalIntegrationTest` |
| **集群互斥** | 集群互斥锁 SPI 与驱动标识 | `JobClusterLockProvider` | `cluster-lock.*` | `tryLock` / `unlock(handle, [minHoldTime])` / `renew` / `renewWithResult` / `isLocked` / `checkHealth()` / `getProviderName()` | `LocalJobClusterLockTest`<br>`SampleJobLocalRealMiddlewareIntegrationTest` |
| **集群互斥** | 看门狗锁自动续期 | `ScheduledJobTask` | `cluster-lock.auto-renew`<br>`cluster-lock.max-renew-duration`<br>`cluster-lock.interrupt-on-renew-failure` | 持锁期间按 `leaseTime/3` 自动续期，触达 `maxRenewDuration` 或执行完即停，失锁发 `JobClusterLockRenewFailedEvent` 并触发告警/指标 | `LocalJobWatchdogAndAsyncTest`<br>`LocalJobConfigHealthAndAlertHardeningTest` |
| **集群互斥** | 锁持有句柄与错误分离 | `JobLockHandle` | - | 封装 `lockKey`、`lockOwner`、`leaseExpireAt`、`acquiredAt`、`isError()`、`getError()` 与 `JobLockHandle.error(...)` | `LocalJobClusterLockTest`<br>`RedisJobClusterLockProviderTest` |
| **集群互斥** | 锁存储异常容错策略 | `ClusterLockFailurePolicy` | `cluster-lock.failure-policy` | `FAIL_CLOSED`（默认跳过置 `CLUSTER_LOCK_ERROR` 并告警）/ `FAIL_OPEN`（记 ERROR 后放行执行） | `LocalJobHardeningAndSecurityTest` |
| **集群互斥** | Redis 轻量互斥锁实现 | `RedisJobClusterLockProvider`<br>`ClusterLockType` | `cluster-lock.type=AUTO / REDIS / LOCAL`<br>`cluster-lock.key-prefix` | `SET NX PX` 抢锁（亚毫秒正值钳制 ≥1ms）+ Lua 属主删锁与 `PEXPIRE` 收缩/续期脚本 + `PING` 健康探活；`getProviderName()` 返回 `"REDIS"` | `RedisJobClusterLockProviderTest`<br>`SampleJobLocalRealMiddlewareIntegrationTest` |
| **集群互斥** | 纯 ANSI 可选 JDBC 锁 | `JdbcJobClusterLockProvider`<br>`ClusterLockType.JDBC` | `cluster-lock.type=JDBC`<br>`cluster-lock.jdbc.*` | 基于标准 `ateng_job_lock` 表的无 Redis 双活锁；`PROPAGATION_REQUIRES_NEW` 独立事务 + UTC 时间戳 + `lock_owner ≤ 128` + 超长键 SHA-256 折叠为 200 字符 | `JdbcJobClusterLockProviderTest`<br>`SampleJobLocalRealMiddlewareIntegrationTest` |
| **集群同步** | 轻量集群动态同步 SPI | `LocalJobClusterSyncProvider` | `cluster-sync.*` | `publish` / `subscribe` / `getNodeId` / `isEnabled` / `getProviderName` / `getTopic` / `checkHealth()` | `LocalJobClusterSyncTest`<br>`LocalJobAuditController` |
| **集群同步** | Redis Pub/Sub 同步实现 | `RedisLocalJobClusterSyncProvider` | `cluster-sync.enabled=true`<br>`cluster-sync.type=AUTO/REDIS`<br>`cluster-sync.max-message-bytes`<br>`cluster-sync.listener-*` | 独立受管守护线程池 + `autowireCandidate=false` 防与 `ateng-boot-redis` Bean 冲突 + 解码前 64KB 报文上限 + `PING` 探活 | `RedisLocalJobClusterSyncProviderTest`<br>`SampleJobLocalRealMiddlewareIntegrationTest` |
| **集群同步** | 空实现集群同步保底 | `NoopLocalJobClusterSyncProvider` | `cluster-sync.enabled=false`<br>`cluster-sync.type=NONE` | 默认关闭模式或非强需求缺 Redis 时平滑降级零开销空同步提供者 | `RedisLocalJobClusterSyncProviderTest`<br>`SampleJobLocalIntegrationTest` |
| **集群同步** | 动态任务按需重建 SPI | `LocalJobDynamicReloadHandler`<br>`LocalJobRegistration` | `cluster-sync.verify-from-repository` | `Optional<LocalJobRegistration> reload(String jobName)`，支持动态新建、热替换与返空下线 | `LocalJobClusterSyncTest`<br>`SampleDynamicReportReloadHandler` |
| **集群同步** | 同步契约与驱动/事件枚举 | `LocalJobSyncMessage`<br>`ClusterSyncType`<br>`LocalJobSyncEventType` | `cluster-sync.type`<br>`cluster-sync.topic`<br>`cluster-sync.interrupt-max-age` | 驱动：`AUTO`/`REDIS`/`NONE`；事件：`PAUSE`/`RESUME`/`UPDATE_CRON`/`UPDATE_FIXED_RATE`/`UPDATE_FIXED_DELAY`/`REMOVE`/`RELOAD`/`INTERRUPT` | `LocalJobClusterSyncTest`<br>`LocalJobProductionHardeningTest` |
| **告警防风暴** | 三阶告警聚合器与隔离桶 | `AntiStormJobAlertAggregator` | `alert.anti-storm.*`<br>`alert.slow-alert-enabled` | `FAILED`/`TIMEOUT`、`#SLOW`、`#LOCK_RENEW` 三桶隔离防误恢复/防压制，首发即送、滑窗降噪、自愈恢复与 Markdown 注入清洗 | `AntiStormJobAlertAggregatorTest`<br>`LocalJobConfigHealthAndAlertHardeningTest` |
| **告警防风暴** | 分布式防风暴状态 SPI | `JobAlertStateStore`<br>`InMemoryJobAlertStateStore`<br>`RedisJobAlertStateStore`<br>`AlertStateStoreType` | `alert.anti-storm.store-type`<br>`alert.anti-storm.key-prefix` | 支持 `AUTO` / `REDIS` / `LOCAL`；内存状态表有界 4096 防 OOM，Redis Lua 字段截断防膨胀，故障 Fail-Open 降级本地 | `RedisJobAlertStateStoreTest`<br>`SampleJobLocalRealMiddlewareIntegrationTest` |
| **告警扩展** | 异常失败告警转发 SPI | `JobAlertHandler` | `alert.enabled`<br>`alert.channel` | `void handleAlert(JobAlertContext context)`，上下文含 `namespace`/`nodeId` 与 `SLOW`/`LOCK_RENEW_FAILED` 类型 | `LocalJobActuatorAndEventTest`<br>`SampleCustomJobAlertHandler` |
| **监控指标** | Micrometer 指标度量 | `LocalJobMetricsBinder` | `metrics.enabled` | 导出 Timer (`execution`)、Counter (`discarded` 严守低基数白名单、`slow`、`retry`、`cluster.lock.error`、`cluster.lock.renew.failed`、`cluster.sync`)、Gauge (`active`、`registered`) | `LocalJobMetricsTest`<br>`LocalJobConfigHealthAndAlertHardeningTest` |
| **领域事件** | 任务调度与集群观测事件 | `JobEvent` 族<br>`JobClusterSyncEvent` | - | `JobStartingEvent`、`JobSuccessEvent`（含 `retryCount`）、`JobFailedEvent`、`JobTimeoutEvent`、`JobSlowEvent`、`JobDiscardedEvent`、`JobClusterLockErrorEvent`、`JobClusterLockRenewFailedEvent`；`JobClusterSyncEvent` | `LocalJobActuatorAndEventTest`<br>`LocalJobProductionHardeningTest` |
| **健康探针** | Actuator 健康指标探针 | `LocalJobHealthIndicator` | `health.enabled`<br>`health.cache-ttl`<br>`health.probe-dependencies`<br>`health.probe-timeout` | 接入 `/actuator/health` 暴露 `localJob` 组件状态（`UP`/`OUT_OF_SERVICE`/`DOWN` 与 `degraded` 降级态），内置 `ReentrantLock` + `cacheTtl` 防刷缓存与有界异步探活 | `LocalJobConfigHealthAndAlertHardeningTest`<br>`SampleJobLocalIntegrationTest` |
| **审计模型** | 执行记录与任务信息视图模型 | `JobExecutionRecord`<br>`JobInfo` | `prefer-database-config` | 审计记录包含 `nodeId` / `tenantId` / `traceId`；`JobInfo` 暴露 `zone` / `slowThreshold` / `clusterLockAutoRenew`；全量三层仲裁合并 | `LocalJobConfigArbitrationAndZoneTest`<br>`SampleJobLocalIntegrationTest` |
| **存储扩展** | 任务元数据仓储 SPI | `JobMetadataRepository` | `prefer-database-config` | `save` / `findByJobName` / `update*` / `findAll` / `delete`；命中持久化记录时全量合并且不反向覆盖仓储 | `LocalJobStorageAndLifecycleTest`<br>`LocalJobHardeningAndSecurityTest` |
| **存储扩展** | 日志存储与防 OOM SPI | `JobLogStorageProvider` | `in-memory-log-capacity`<br>`max-log-lines-per-execution`<br>`max-log-line-length`<br>`log-retention`<br>`log-cleanup-interval`<br>`persist-cluster-locked-log` | `saveLog` / `listLogs` / `cleanExpiredLogs`（空桶自动回收），原子有界环形淘汰、写入清理 CAS 节流、单行截断与抢锁跳过降噪 | `LocalJobStorageAndLifecycleTest`<br>`LocalJobProductionHardeningTest` |
| **运维监控** | 任务管控 Actuator 端点 | `LocalJobEndpoint` | `actuator.enabled` | `/actuator/localjobs`，支持详情、带 `zone` 预演、`trigger`、`triggerAsync`、`pause`、`resume`、`reload`、`interrupt`、`updateCron`、`updateFixedRate`、`updateFixedDelay` 且结构化封装异常防 HTTP 500 | `LocalJobActuatorAndEventTest`<br>`SampleJobLocalIntegrationTest` |
| **运维体验端** | 调度触发控制器 | `LocalJobScheduleController` | - | `POST /sample/job-local/schedule/*`，支持即时/异步触发 `trigger-async`、手动补单 `manual-backfill`、批量清算 `batch-settlement`、归档、多租户、集群锁与降级 | `SampleJobLocalIntegrationTest`<br>`LocalJobScheduleController` |
| **运维体验端** | 生命周期管控控制器 | `LocalJobManageController` | - | `POST/DELETE /sample/job-local/manage/*`，支持启停、`interrupt` 主动中止、周期动态变更、Cron/手动注册注销、`reload` 重载与维护拦截开关 | `SampleJobLocalIntegrationTest`<br>`LocalJobManageController` |
| **运维体验端** | 状态巡检与审计控制器 | `LocalJobAuditController` | - | `GET/POST/DELETE /sample/job-local/audit/*`，支持全量巡检、详情、锁探测、`runtime-info`、`cluster-sync`、日志与带 `zone` 预演 | `SampleJobLocalIntegrationTest`<br>`LocalJobAuditController` |
| **生命周期** | 延迟就绪与协作式停机排空 | `LocalJobLifecycleManager` | `shutdown-await-termination-period` | Spring `SmartLifecycle` phase=`MAX-100`，容器就绪后激活，退出时发 `SHUTDOWN` 协作式取消信号并按单调时钟排空全部在途与已移除孤儿任务 | `LocalJobStorageAndLifecycleTest`<br>`LocalJobProductionHardeningTest` |
| **自动装配** | 模块核心自动装配与启动强校验 | `AtengJobLocalAutoConfiguration`<br>`JobLocalProperties` | `enabled`<br>`pool-size`<br>`thread-name-prefix` | 纯 Spring 原生 `Validator` 仅校验活跃配置段 Fail-Fast；延迟收集 SPI、`@AutoConfigureAfter` 排序及 `@ConditionalOnMissingBean` 守卫 | `AtengJobLocalAutoConfigurationTest`<br>`LocalJobConfigHealthAndAlertHardeningTest` |

---

## 1. 模块定位与快速起步 (维度一：极简三步起步)

`ateng-boot-job-local` 专为单体应用与轻量微服务架构打造，彻底消除对 XXL-JOB、PowerJob、Quartz 等沉重外部服务中心与持久化中间件的强依赖：

* **零膨胀原生内核**：100% 依托 Spring 6 原生 `ThreadPoolTaskScheduler`、JDK 17 LTS 并发原语与 Spring Boot 3.3.13，免除任何第三方调度框架侵入；
* **双层物理隔离防护**：调度引擎将“时钟推进唤醒”与“Worker 业务执行”实施物理线程池级彻底隔离，杜绝因单任务耗时阻塞影响全局任务调度；
* **全面的 Sample-First 体验端体系**：在样例工程中提供按领域拆分的 Schedule / Manage / Audit 三大高内聚 Controller，100% 返回强类型 `Result<T>`，提供开箱即用的 cURL 与 Web 调试交互；
* **多租户与微服务集群原生就绪**：内置 SaaS 多租户全模态编排、原生零臃肿 Redis 集群互斥锁、三阶防风暴告警聚合器与云原生 Micrometer 指标度量。

### Maven 坐标引入

在已导入 `ateng-boot-bom` 的工程中，直接引入 Starter 即可（免配 `<version>` 标签）：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-job-local</artifactId>
</dependency>
```

若独立引入（未使用 BOM 管控），请显式声明最新稳定版本号：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-job-local</artifactId>
    <version>1.2.2</version>
</dependency>
```

### 极简起步三步走

#### 步骤一：配置参数 (`application.yml`)

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
        pool-size: 5
        in-memory-log-capacity: 50
        log-retention: 7d
        shutdown-await-termination-period: 30s
        actuator:
          enabled: true
```

#### 步骤二：声明受管定时任务 (`DailyReconciliationScenarioJob.java`)

```java
package io.github.atengk.boot.sample.job.local.job;

import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class DailyReconciliationScenarioJob {

    private static final Logger log = LoggerFactory.getLogger(DailyReconciliationScenarioJob.class);

    @LocalJob(name = "dailyReconciliationJob", description = "每日定时财务对账 Cron 任务", cron = "0 0 2 * * ?")
    public JobResult executeDailyReconciliation(JobContext context) {
        context.log("开始执行对账数据巡检...");
        context.log("对账批次加载完成，匹配记录数: 1200 条");
        log.info("dailyReconciliationJob executed successfully, traceId={}", context.getTraceId());
        return JobResult.success("对账完成，匹配成功: 1200 条，异常 0 条");
    }
}
```

#### 步骤三：通过对偶门面或 HTTP 体验端即时触发

业务代码直接注入 `LocalJobTemplate` 或发起 HTTP 请求体验：

```bash
# 通过 Sample 领域控制器立即触发执行一次
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/dailyReconciliationJob"
```

---

## 2. 核心架构与设计不变量 (架构拓扑与双池物理隔离)

调度引擎恪守双层物理隔离与生产韧性防线设计：

```mermaid
flowchart TD
    subgraph ClockLayer["第一层：时钟调度推进池 (Clock Scheduler)"]
        direction TB
        SCHEDULER["ThreadPoolTaskScheduler<br>(ateng.boot.job.local.pool-size)<br>仅负责微秒级时钟触发与轮询推进"]
    end

    subgraph DefenseLayer["核心防卫层 (Guard & Concurrency Barrier)"]
        direction TB
        STRIPED_LOCK["细粒度条带锁 (Striped Lock)"]
        STRATEGY{"四阶重叠策略<br>OverlappingStrategy"}
        STRATEGY -->|DISCARD| SKIP["跳过本次调度 + 广播 JobDiscardedEvent"]
        STRATEGY -->|QUEUE| WAIT["等待前序执行完毕按序进入"]
        STRATEGY -->|CONCURRENT| PARALLEL["并行并发派发至 Worker"]
        STRATEGY -->|INTERRUPT| CANCEL["发出 Thread.interrupt() 信号"]
    end

    subgraph WorkerLayer["第二层：受管 Worker 业务执行池 (Worker Pool)"]
        direction TB
        WORKER["AsyncTaskExecutor (localJobWorkerExecutor)<br>双模支持 PLATFORM 线程池与 JDK 21+ VIRTUAL 虚拟线程"]
        MDC["32位无锁 MDC traceId + 四维上下文透传"]
        TIMEOUT["硬超时调度看门狗与线程中断熔断"]
        RETRY["自适应指数退避重试 (RetryUtil)"]
        CLUSTER_LOCK["集群互斥防重锁 (Redis / JDBC / 内存) + Watchdog 续期"]
    end

    subgraph ObservabilityLayer["可观测性与运维管控 (Observability & Ops)"]
        direction TB
        RING_LOG["有界环形淘汰日志队列 (防堆 OOM)"]
        ANTI_STORM["三阶防风暴告警聚合器"]
        METRICS["Micrometer 指标采集 (Timer / Counter / Gauge)"]
        CONTROLLERS["三大领域 Controller (/sample/job-local/*)"]
        ACTUATOR["Actuator 管控端点 (/actuator/localjobs)"]
    end

    ClockLayer --> DefenseLayer
    DefenseLayer --> WorkerLayer
    WorkerLayer --> ObservabilityLayer
```

---

## 3. 声明式定时调度套件 (Capability Domain: Declarative Scheduling)

本套件提供标准 Cron、固定频率（`fixedRate`）与固定延迟（`fixedDelay`）全场景声明式支持。

### 3.1 标准 Cron 定时财务对账 (Cron 调度与结构化日志)

适用于跨天、跨月对账及固定时刻数据汇算场景。

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
        pool-size: 5
```

#### 真实业务 Java 示例 (`DailyReconciliationScenarioJob.java`)

```java
@Component
public class DailyReconciliationScenarioJob {

    private static final Logger log = LoggerFactory.getLogger(DailyReconciliationScenarioJob.class);

    @LocalJob(name = "dailyReconciliationJob", description = "每日定时财务对账 Cron 任务", cron = "0 0 2 * * ?")
    public JobResult executeDailyReconciliation(JobContext context) {
        context.log("开始执行对账数据巡检...");
        context.log("对账批次加载完成，匹配记录数: 1200 条");
        log.info("dailyReconciliationJob executed successfully, traceId={}", context.getTraceId());
        return JobResult.success("对账完成，匹配成功: 1200 条，异常 0 条");
    }
}
```

#### 核心机制与边界防御说明
1. **标准 6 位 Cron 解析**：底层基于 Spring 6 `CronExpression` 进行严格校验与时钟推进，支持标准 Spring 定时格式（秒 分 时 日 月 周）；
2. **上下文现场日志与 MDC 追踪**：通过入参注入 `JobContext`，`context.log(...)` 收集的结构化日志自动关联生成的 32 位无锁 MDC `traceId`，并写入有界存储供回查；
3. **强类型结果反馈**：显式返回 `JobResult.success(...)` 或 `JobResult.failure(...)`，调度引擎据此统计执行终态并更新看板状态。

---

### 3.2 固定频率系统指标采样 (FixedRate 周期调度与自动包装)

适用于高频指标采样、轻量级心跳与队列状态周期检测。

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
        metrics:
          enabled: true
```

#### 真实业务 Java 示例 (`SystemMetricsSamplingScenarioJob.java`)

```java
@Component
public class SystemMetricsSamplingScenarioJob {

    private static final Logger log = LoggerFactory.getLogger(SystemMetricsSamplingScenarioJob.class);
    private final AtomicInteger sampleCounter = new AtomicInteger(0);

    @LocalJob(name = "systemMetricsSamplingJob", description = "系统指标周期性采样监控任务", fixedRate = "5s")
    public String executeMetricsSampling(JobContext context) {
        int count = sampleCounter.incrementAndGet();
        log.info("SystemMetricsSampling executed: count={}, traceId={}", count, context.getTraceId());
        return "指标采集正常，活跃线程数: 8, 内存占用: 24%";
    }
}
```

#### 核心机制与边界防御说明
1. **固定频率语义**：`fixedRate = "5s"` 表示**上次任务开始到本次任务开始**的固定间隔，无论上次是否长耗时，时钟调度器均按既定时间基准推进；
2. **非 JobResult 结果自适应包装**：方法返回值无论为 `String`、基本类型还是自定义 DTO，反射处理器均自动包装为 `JobResult.success(returnValue.toString())`，保证结果模型的统一归一化。

---

### 3.3 固定延迟订单超时关单 (FixedDelay 与初始启动延迟)

适用于前序任务处理量动态波动、必须等待前序彻底完成后再间隔固定时长的业务场景。

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
        shutdown-await-termination-period: 30s
```

#### 真实业务 Java 示例 (`OrderTimeoutCancelScenarioJob.java`)

```java
@Component
public class OrderTimeoutCancelScenarioJob {

    @LocalJob(
            name = "orderTimeoutCancelJob",
            description = "订单超时自动关单与库存回补任务",
            fixedDelay = "10s",
            initialDelay = "1h",
            timeout = "300ms",
            maxRetries = 2,
            retryInterval = "50ms"
    )
    public JobResult executeOrderTimeoutCancel(JobContext context) throws InterruptedException {
        // 扫描并批量关单，耗时超过 300ms 调度器自动发出 Thread.interrupt() 中断并按指数退避重试
        return JobResult.success("扫描并关闭超时订单: 5 笔");
    }
}
```

#### 核心机制与边界防御说明
1. **固定延迟语义**：`fixedDelay = "10s"` 表示**上次任务结束到本次任务开始**的严格等待间隔，彻底杜绝任务自我堆叠（在异步 Worker 模式下通过回调预约机制确保零阻塞调度线程）；
2. **初始启动延迟**：配置 `initialDelay = "1h"`（支持 `10s`、`5m`、`1h` 等强类型时间），应用刚启动时不立刻调度，等待容器预热与核心缓存就绪。

---

### 3.4 外部化三层配置仲裁、占位符、显式时区与纯手动任务 (`manual=true`)

面向多环境（开发 / 测试 / 生产）差异化调度周期、海外跨时区结算与仅人工/接口触发的运维补账任务，无需在代码中硬编码参数或填写“伪未来 Cron”。

#### 本节专属 YAML 配置片段 (`application.yml`)

```yaml
ateng:
  boot:
    job:
      local:
        zone: "Asia/Shanghai" # 全局默认调度时区，留空沿用 JVM SystemDefault
        jobs:
          # 注意：Map 键名须与 @LocalJob(name=...) / jobName 精确一致
          manualOrderBackfillJob:
            params:
              batchSize: 200
              source: "sample-yaml"
```

#### 真实业务 Java 示例 (`DailyReconciliationScenarioJob.java` 与 `ManualOrderBackfillScenarioJob.java`)

```java
@Component
public class DailyReconciliationScenarioJob {

    @LocalJob(
            name = "dailyReconciliationJob",
            description = "每日定时财务对账 Cron 任务",
            cron = "${sample.job.daily-reconcile-cron:0 0 2 * * ?}",
            zone = "Asia/Shanghai",
            clusterLockAutoRenew = "true"
    )
    public JobResult executeDailyReconciliation(JobContext context) {
        return JobResult.success("对账完成");
    }
}

@Component
public class ManualOrderBackfillScenarioJob {

    @LocalJob(
            name = "manualOrderBackfillJob",
            description = "纯手动历史订单补单重跑任务",
            manual = true,
            zone = "Asia/Shanghai",
            clusterLock = true
    )
    public JobResult executeBackfill(JobContext context) {
        Object bizDate = context.getParams().getOrDefault("bizDate", "TODAY");
        Object batchSize = context.getParams().getOrDefault("batchSize", 100);
        return JobResult.success("补单重跑完成: bizDate=" + bizDate + ", batchSize=" + batchSize);
    }
}
```

#### 核心机制与边界防御说明
1. **严格三层配置仲裁（高优先级向低优先级生效）**：`JobMetadataRepository` 持久化调优记录（当 `prefer-database-config=true` 且存在记录） > YAML 任务级覆写 `ateng.boot.job.local.jobs.<jobName>.*` > `@LocalJob`（全量经 Spring `EmbeddedValueResolver` 解析 `${...}` 占位符） > 全局默认值。
2. **`params` 浅合并契约**：YAML 中 `jobs.<jobName>.params` 作为静态默认业务参数，在运行期 `trigger(jobName, runtimeParams)` / `triggerAsync(...)` 时执行浅合并且运行期传参覆盖同名默认键，敏感上下文键仍受 `allow-context-override-from-params` 严格拦截。
3. **`manual = true` 防呆隔离**：仅当显式声明 `manual = true` 时允许不配周期表达并注册为 `TriggerType.MANUAL`（开机不调度，`nextExecutionTime` 为 `null`）；误漏周期字段的普通任务仍保持启动期 Fail-Fast。

---

## 4. 高可用并发协同与执行防卫套件 (Capability Domain: Concurrency & Resilience)

本套件专注于高并发、慢任务、脏参数与下游假死场景下的底层韧性防卫。

### 4.1 四阶重叠并发防卫策略 (`OverlappingStrategy`)

当任务单次执行耗时超过触发周期时，调度引擎依托细粒度条带锁实施防卫：

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
        pool-size: 5
```

#### 策略全景对照表

| 策略枚举 | 防卫行为 | 适用典型场景 | 底层实现原语 |
| :--- | :--- | :--- | :--- |
| **`DISCARD`**（默认） | 抢占条带锁失败时**立即安全跳过**，发布 `JobDiscardedEvent` 并累加度量计数 | 周期性报表聚合、防雪崩巡检、不可并发任务 | `lock.tryLock()` 失败即退出 |
| **`QUEUE`** | 后序调度在条带锁前排队等待，前序完成后按序进入 Worker 线程池顺序执行 | 顺序消息搬运、流水号增量滚动、账单平滑处理 | `lock.lock()` 顺序阻塞进入 |
| **`CONCURRENT`** | 绕过条带锁限制，允许多个周期在 Worker 线程池中**并行并发**执行 | 幂等日志清理、独立分片数据清洗、并行采集 | 无锁派发至 `WorkerExecutor` |
| **`INTERRUPT`** | 新周期到达时，主动向前序仍在执行的 Worker 线程发送 `Thread.interrupt()` 中断信号 | 时效性极强的心跳探针、旧数据刷新被新数据取代 | 跟踪前序 `Future` 发送中断 |

---

### 4.2 硬超时强中断熔断、指数退避重试与两级降级补偿

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
        alert:
          enabled: true
          channel: ops-robot
```

#### 真实业务 Java 示例：重试熔断 (`OrderTimeoutCancelScenarioJob.java`) 与超时降级 (`PaymentReconcileFallbackScenarioJob.java`)

```java
@LocalJob(
        name = "orderTimeoutCancelJob",
        fixedDelay = "10s",
        timeout = "300ms",     // 单次执行硬超时阈值，超时强行中断
        maxRetries = 2,        // 失败后自适应重试 2 次（累计最多执行 3 次）
        retryInterval = "50ms" // 初始重试退避间隔，联动 RetryUtil 指数退避
)
public JobResult executeOrderTimeoutCancel(JobContext context) throws InterruptedException {
    // 若下游 RPC 卡死超过 300ms，自动触发 JobTimeoutException 并自适应退避重试
    return JobResult.success("关单处理成功");
}

@Component
public class PaymentReconcileFallbackScenarioJob {

    @LocalJob(
            name = "paymentReconcileFallbackJob",
            description = "第三方支付对账硬超时熔断与降级补偿任务",
            fixedDelay = "1h",
            initialDelay = "1h",
            timeout = "100ms",
            fallbackMethod = "onReconcileTimeoutFallback"
    )
    public JobResult reconcilePaymentGateway(JobContext context) throws InterruptedException {
        context.log("开始拉取第三方支付渠道流水执行对账...");
        Object paramFlag = context.getParams().get("simulateTimeout");
        boolean shouldTimeout = simulateTimeout.get() || Boolean.parseBoolean(String.valueOf(paramFlag));
        if (shouldTimeout) {
            log.warn("paymentReconcileFallbackJob 模拟支付网关拉取耗时过长触发超时熔断...");
            Thread.sleep(400);
        }
        context.log("第三方支付对账完成，核销流水 320 笔");
        return JobResult.success("支付渠道对账完成，核销 320 笔");
    }

    public JobResult onReconcileTimeoutFallback(JobContext context, Throwable cause) {
        log.warn("paymentReconcileFallbackJob 超时触发降级补偿，已转入 T+1 异步补账队列: cause={}",
                cause != null ? cause.getMessage() : "unknown");
        return JobResult.success("支付网关超时已触发降级补偿，任务 [" + context.getJobName() + "] 已切入 T+1 异步补账队列");
    }
}
```

#### 全局超时降级 SPI 实现 (`SampleGlobalTimeoutFallbackHandler.java`)

当未在 `@LocalJob` 中声明方法级 `fallbackMethod` 时，可通过全局 `LocalJobTimeoutFallbackHandler` Bean 兜底：

```java
@Component
public class SampleGlobalTimeoutFallbackHandler implements LocalJobTimeoutFallbackHandler {

    private static final Logger log = LoggerFactory.getLogger(SampleGlobalTimeoutFallbackHandler.class);

    private final AtomicBoolean enabled = new AtomicBoolean(false);

    @Override
    public JobResult handleTimeoutFallback(JobContext context, JobTimeoutException exception) {
        boolean paramEnabled = context != null && context.getParams() != null
                && Boolean.parseBoolean(String.valueOf(context.getParams().get("enableGlobalFallback")));
        if (!enabled.get() && !paramEnabled) {
            throw exception;
        }
        log.warn("SampleGlobalTimeoutFallbackHandler 捕获任务 [{}] 全局超时降级: timeout={}",
                context.getJobName(), exception.getTimeout());
        return JobResult.failure("任务 [" + context.getJobName() + "] 超时已触发全局 SPI 降级兜底");
    }
}
```

#### 核心机制与边界防御说明
1. **确定性超时强中断、防误杀看门狗与可配抖动退避**：Worker 线程达到 `timeout` 后由按尝试隔离的 `AttemptGuard`（`ReentrantLock` 仲裁中断与归还线程池边界）精准触发 `Thread.interrupt()`，彻底根除超时看门狗迟到误杀池内下一任务的竞态；退避策略可通过 `ateng.boot.job.local.retry.*`（`multiplier=2.0`、`max-delay=60s`、`jitter=true`、`skip-fatal-exceptions=false`）及任务级 `jobs.<jobName>.retry-*` 覆写微调，并在 `JobContext.getAttempt()` 暴露当前 1-based 尝试序号；
2. **始终先记 `TIMEOUT` 再降级防漏报**：退避耗尽仍超时后，引擎**必定先置位 `TIMEOUT` 状态并广播 `JobTimeoutEvent`**（确保 `LocalJobMetricsBinder` 与防风暴告警不漏报），随后经 `AopUtils.selectInvocableMethod`（完整兼容 JDK 动态代理与事务切面）优先调用同 Bean `fallbackMethod`（支持 `(JobContext, Throwable)`、`(JobContext)`、`Throwable` 及无参 4 档签名），未声明则回调全局 `LocalJobTimeoutFallbackHandler` 并保存降级摘要后平滑返回；
3. **向后兼容与降级异常保全**：两者均未配置时保持向外抛出 `JobTimeoutException`；若降级方法自身抛异常，引擎仍强制写入 `TIMEOUT` 审计记录后保留因果链向外传播。

---

### 4.2.1 软慢任务预警 (`slowThreshold`) 与协作式运行中任务中止 (`interrupt`)

适用于长耗时清算/批处理任务需要“提前预警但不强杀”以及人工应急止血、多节点广播取消与优雅停机安全收口的场景。

#### 本节专属 YAML 配置片段 (`application.yml`)

```yaml
ateng:
  boot:
    job:
      local:
        retry:
          multiplier: 2.0               # 指数退避乘子（默认 2.0）
          max-delay: 60s                # 单次重试最大等待封顶（默认 60s）
          jitter: true                  # 是否启用随机抖动防集群重试惊群（默认 true）
          skip-fatal-exceptions: false  # 开启后经 Core FatalExceptionClassifier 对致命异常跳过重试
        alert:
          enabled: true
          slow-alert-enabled: true      # 慢任务软预警是否推送独立 #SLOW 告警桶（默认 true）
        cluster-sync:
          interrupt-max-age: 60s        # 跨节点 INTERRUPT 广播最大允许延迟，超龄陈旧消息自动丢弃
```

#### 真实业务 Java 示例 (`BatchSettlementSlowCancelScenarioJob.java`)

```java
@Component
public class BatchSettlementSlowCancelScenarioJob {

    @LocalJob(
            name = "batchSettlementSlowCancelJob",
            description = "商户周期批量清算与慢任务软预警及协作式中止任务",
            manual = true,
            slowThreshold = "120ms",
            timeout = "30s",
            maxRetries = 0
    )
    public JobResult executeBatchSettlement(JobContext context) throws InterruptedException {
        int batchCount = parseIntParam(context.getParams().get("batchCount"), 4);
        long stepDelayMs = parseLongParam(context.getParams().get("stepDelayMs"), 20L);
        completedBatchCount.set(0);
        lastCancelReason.set(null);

        context.log("开始执行商户周期批量清算: 总批次数={}, 单批耗时={}ms, attempt={}",
                batchCount, stepDelayMs, context.getAttempt());

        for (int i = 1; i <= batchCount; i++) {
            // 1. 协作式取消检查：响应运维主动 interrupt 或优雅停机信号
            if (context.isCancelled()) {
                String reason = context.getCancelReason();
                lastCancelReason.set(reason);
                context.log("检测到协作式中止信号 (reason={})，已安全停在第 {}/{} 批", reason, i - 1, batchCount);
                return JobResult.failure("协作式中止清算: 已完成 " + (i - 1) + "/" + batchCount + " 批, reason=" + reason);
            }
            if (stepDelayMs > 0) {
                try {
                    Thread.sleep(stepDelayMs);
                } catch (InterruptedException ie) {
                    if (context.isCancelled()) {
                        String reason = context.getCancelReason();
                        lastCancelReason.set(reason);
                        context.log("等待批次期间收到协作式中止信号 (reason={})，已完成 {}/{} 批", reason, i - 1, batchCount);
                    }
                    throw ie;
                }
            }
            completedBatchCount.incrementAndGet();
            context.log("清算第 {}/{} 批商户交易流水完成", i, batchCount);
        }
        return JobResult.success("商户批量清算完成，共处理 " + batchCount + " 个批次");
    }
}
```

#### 核心机制与边界防御说明
1. **软慢任务预警（不中断业务执行）**：配置 `slowThreshold`（启动期校验须严格小于 `timeout`）后，调度器挂接独立非中断计时器，超阈值时立即发布 `JobSlowEvent`、累加 `ateng.job.local.slow` 指标并投递至防风暴独立 `#SLOW` 告警桶（绝不触发假 `RECOVERY` 通知，也绝不压制真实 `FAILED`/`TIMEOUT` 故障告警）。
2. **多实例精确协作式中止 (`interrupt(jobName)`)**：`ScheduledJobTask` 以 `Set<ExecutionHandle>` 追踪每次执行的活跃线程集合（含 `CONCURRENT` 并发多实例与 `ITERATE` 多租户子线程）；调用 `localJobTemplate.interrupt(jobName)` 或 `POST /actuator/localjobs/{jobName}` (`action=interrupt`) 时同步置位 `context.isCancelled() == true`、中断全部在途线程、落 `CANCELLED` 审计终态且**不广播 `JobFailedEvent` 避免运维操作误发故障告警**，集群同步开启时自动向其余节点广播 `LocalJobSyncEventType.INTERRUPT`（消费端校验 `interrupt-max-age` 丢弃陈旧消息）。
3. **优雅停机协作排空与孤儿任务追踪**：停机时仅广播 `SHUTDOWN` 协作信号并按单调时钟等待 `shutdown-await-termination-period` 排空，绝不暴力打断正常收尾事务；`remove()`/`reload()` 替换期间仍在运行的旧任务自动迁入孤儿集合继续纳入活跃计数与停机排空等待。

---

### 4.3 强类型 DTO 入参绑定与 JSR-303 Fail-Fast 防卫

彻底告别 `Map<String, Object>` 裸参数与弱类型手动强转风险。

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
```

#### 业务 DTO 定义 (`ArchivingJobParam.java`)

```java
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ArchivingJobParam implements Serializable {

    @NotBlank(message = "业务表名不能为空")
    private String tableName;

    @Min(value = 1, message = "归档保留天数必须大于0")
    @Builder.Default
    private int retentionDays = 30;

    @Min(value = 1, message = "单批次处理容量必须大于0")
    @Builder.Default
    private int batchSize = 1000;

    private boolean dryRun;
}
```

#### 真实业务 Java 示例 (`TypedParamArchivingScenarioJob.java`)

```java
@Component
public class TypedParamArchivingScenarioJob {

    @LocalJob(name = "typedParamArchivingJob", description = "历史数据冷归档与压缩清理任务", fixedDelay = "1h", initialDelay = "1h")
    public JobResult executeArchiving(ArchivingJobParam param, JobContext context) {
        context.log("开始归档业务表 [" + param.getTableName() + "], 保留天数: " + param.getRetentionDays());
        return JobResult.success("表 [" + param.getTableName() + "] 历史记录归档完成");
    }
}
```

#### 核心机制与边界防御说明
1. **多参数签名智能分发**：调度处理器智能识别方法入参，支持 `(DTO, JobContext)`、`(JobContext, DTO)` 或单入参自适应注入；
2. **第一道防线 Fail-Fast 校验阻断**：当通过 Controller 或 Actuator 传入不符合 JSR-303 注解约束的参数时（如 `tableName` 为空或 `retentionDays < 1`），调度引擎在前置阶段立即拦截并抛出 `BusinessException`，严禁脏数据穿透至业务底层。

---

### 4.4 三阶段切面责任链拦截器 (`LocalJobInterceptor`)

适用于发版维护窗口静默拦截、灰度节点路由过滤、全链路审计追踪挂载与终态资源确定性清理。

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
```

#### 真实业务 Java 示例 (`SampleMaintenanceInterceptor.java`)

```java
@Component
public class SampleMaintenanceInterceptor implements LocalJobInterceptor {

    private final AtomicBoolean maintenanceMode = new AtomicBoolean(false);

    @Override
    public int getOrder() {
        return 10;
    }

    @Override
    public boolean preHandle(JobContext context) {
        if (maintenanceMode.get()) {
            log.warn("SampleMaintenanceInterceptor 检测到系统处于发版维护窗口，拦截跳过任务 [{}]",
                    context != null ? context.getJobName() : "UNKNOWN");
            return false;
        }
        return true;
    }

    @Override
    public void postHandle(JobContext context, JobResult result) {
        postHandleCount.incrementAndGet();
    }

    @Override
    public void afterCompletion(JobContext context, JobResult result, Throwable ex) {
        // 终态严格逆序清理，仅对 preHandle 已通过的拦截器触发
        afterCompletionCount.incrementAndGet();
    }
}
```

#### 核心机制与边界防御说明
1. **严格有序的三阶段生命周期**：多个 `LocalJobInterceptor` Bean 由自动装配结合 `SmartInitializingSingleton` 延迟收集排序（规避循环依赖），正序执行 `preHandle` 与 `postHandle`，并在 `finally` 中按**严格逆序**仅对已通过的拦截器执行 `afterCompletion`；
2. **拦截拒绝事件化与隔离清理**：任一 `preHandle` 返回 `false` 时，引擎自动置 `DISCARDED` 状态、保存审计记录并广播 `JobDiscardedEvent(DiscardReason.INTERCEPTOR_REJECTED)`；单个拦截器 `afterCompletion` 或 `postHandle` 抛异常均被隔离记录，绝不阻断其余上游拦截器清理或扭曲主终态。

---

### 4.5 非阻塞调度解耦与受管 Worker 虚拟线程适配 (`worker.*`)

在传统单机 `ThreadPoolTaskScheduler` 中，若几个高频任务或慢任务直接在调度线程运行或同步等待，会导致整个调度器池被阻塞饥饿，同节点其他准点 Cron 任务严重延迟。

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        pool-size: 4                  # 时钟调度推进线程数
        worker:
          mode: AUTO                  # AUTO (跟随 spring.threads.virtual.enabled) / PLATFORM / VIRTUAL
          core-pool-size: 4           # <=0 时自动继承 pool-size
          max-pool-size: 8            # <=0 时自动推导为 core * 2
          queue-capacity: 200
          keep-alive: 60s
          thread-name-prefix: "ateng-job-worker-"
          concurrency-limit: -1       # VIRTUAL 模式下的并发限流上限 (-1 无限制)
```

#### 核心机制与边界防御说明
1. **调度池与执行池零阻塞彻底解耦**：`CRON` 与 `FIXED_RATE` 到达触发点后，`localJobTaskScheduler` 时钟线程极速通过 `AsyncContext.wrap(...)` 投递至 `localJobWorkerExecutor` 立即返回；`FIXED_DELAY` 在 Worker 执行结束后的 `finally` 回调中计算下一轮启动时间，彻底杜绝调度线程同步 `future.get()` 占坑饥饿。
2. **复用 Core `AsyncExecutorFactory` 双模装配**：依据 `worker.mode`（`AUTO` / `PLATFORM` / `VIRTUAL`）平滑装配 `ThreadPoolTaskExecutor` 或 JDK 21+ 虚拟线程 `SimpleAsyncTaskExecutor`（Bean 名称保持 `localJobWorkerExecutor` 并支持外部 `@ConditionalOnMissingBean` 覆盖）。

---

## 5. 企业级 SaaS 与轻量集群套件 (Capability Domain: Multi-Tenant & Cluster Lock)

面向现代 SaaS 架构与微服务多 Pod 容器化部署提供开箱即用支持。

### 5.1 SaaS 多租户全模态隔离、并发遍历与 Fail-Safe 容错

#### 本节专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      local:
        enabled: true
        pool-size: 5
```

#### 租户发现服务 SPI 实现 (`SampleTenantProvider.java`)

```java
@Component
public class SampleTenantProvider implements TenantProvider {

    @Override
    public List<String> getTenantIds() {
        // 从租户管理中台或配置中心拉取当前活跃租户列表
        return List.of("tenant-corp-a", "tenant-corp-b", "tenant-corp-c");
    }
}
```

#### 真实业务 Java 示例 (`MultiTenantBillingScenarioJob.java`)

```java
@Component
public class MultiTenantBillingScenarioJob {

    @LocalJob(
            name = "multiTenantBillingJob",
            description = "多租户账单自动化结算与出账任务",
            tenantMode = JobTenantMode.ITERATE, // 声明为全租户轮询模态
            tenantConcurrency = 3,              // 受 Semaphore(3) 背压限流在 Worker 线程池并发执行
            fixedDelay = "1h",
            initialDelay = "1h"
    )
    public JobResult executeMultiTenantBilling(JobContext context) {
        String currentTenant = context.getTenantId();
        // 调度引擎已通过 AsyncContext.wrap 与 TenantContextHolder 自动隔离绑定当前租户及 MDC
        return JobResult.success("租户 [" + currentTenant + "] 账单核算成功");
    }
}
```

#### 核心机制与边界防御说明
1. **三阶模态、租户去重与信号量并发背压**：
   - `IGNORE`（默认）：忽略租户概念，全局单次执行；
   - `PARAM`：从触发入参提取 `tenantId` 并在当前租户上下文中执行；
   - `ITERATE`：全租户轮询模态，自动过滤空租户并按首次出现顺序去重；配置 `tenantConcurrency > 1`（`<=0` 自动归一化为 `1`）时通过 `localJobWorkerExecutor`、`Semaphore(tenantConcurrency)` 背压限流与 `AsyncContext.wrap` 四维上下文隔离并发遍历各租户，等待循环使用可中断 `Future.get()` 响应 `interrupt`/`SHUTDOWN` 与失锁终止，子线程 `finally` 确定性恢复 `TenantContextHolder`；
2. **Fail-Safe 容错与有界聚合防 OOM**：在 `ITERATE` 模态下，若 `TenantProvider.getTenantIds()` 抛异常会完整记录 `FAILED` 并广播告警；单租户执行失败自动隔离不阻断其余租户，聚合日志总行数受 `max-log-lines-per-execution` 硬封顶、错误摘要封顶 50 条，彻底杜绝千租户大盘拉爆堆内存。

---

### 5.2 原生零臃肿 Redis 轻量集群互斥防重、双层身份隔离与 Watchdog 自动续期

无需引入重量级 Redisson 或大型分布式调度中心，仅依托 Spring Data Redis 原生原子原语实现轻量集群防重、跨服务命名空间隔离、看门狗自动续期、状态探测、存储故障治理与最小持有防时钟漂移。

#### 本节专属 YAML 配置片段 (`application.yml` 与 `application-local.yml`)

```yaml
# 默认配置（保障 CI 离线 100% 自洽，同时按 spring.application.name 自动隔离命名空间）
ateng:
  boot:
    job:
      local:
        namespace: ""                        # 可选显式命名空间，留空在 isolate-by-application-name=true 时取 spring.application.name
        isolate-by-application-name: true    # 是否自动拼入应用名防跨服务共享 Redis/JDBC 锁表串锁
        node-id: ""                          # 全局统一节点标识，留空自动生成 <hostname>:<8位UUID>
        cluster-lock:
          enabled: true
          type: LOCAL                        # 默认单机内存锁保底；AUTO 为 REDIS->LOCAL（绝不隐式选用 JDBC）
          key-prefix: "ateng:job:lock:"
          default-lease-time: 5m
          default-min-hold-time: 0s          # 最小锁持有防时钟漂移窗口（0s 表示不开启）
          failure-policy: FAIL_CLOSED        # 锁存储异常容错策略：FAIL_CLOSED (跳过并告警) / FAIL_OPEN (记 ERROR 后放行)
          auto-renew: true                   # 持锁长任务看门狗自动续期（周期 leaseTime/3）
          max-renew-duration: 2h             # 自动续期最长总持锁上限（0s 不限制）
          interrupt-on-renew-failure: false  # 续期失锁是否立即中断 Worker 线程（默认保守不强杀）

# 本地联调或生产集群配置 (application-local.yml / 生产环境)
spring:
  application:
    name: order-service
  data:
    redis:
      host: YOUR_REDIS_HOST
      port: 6379
ateng:
  boot:
    job:
      local:
        cluster-lock:
          type: REDIS                        # 实际生效锁键前缀自动解析为 ateng:job:lock:order-service:
          default-min-hold-time: 500ms
          failure-policy: FAIL_CLOSED
          auto-renew: true
```

#### 真实业务 Java 示例 (`ClusterDeduplicationScenarioJob.java`)

```java
@Component
public class ClusterDeduplicationScenarioJob {

    @LocalJob(
            name = "clusterDeduplicationJob",
            description = "分布式多节点集群防重抢占与互斥调度任务",
            clusterLock = true,             // 开启集群互斥防重
            clusterLockLeaseTime = "1m",    // 安全租约时长 1 分钟
            clusterLockMinHoldTime = "600ms", // 非阻塞最小持有期，防多节点毫秒级时钟漂移重复触发
            fixedDelay = "1h",
            initialDelay = "1h"
    )
    public JobResult executeClusterDeduplication(JobContext context) {
        int count = executionCount.incrementAndGet();
        context.log("成功抢占集群互斥分布式锁，执行分布式去重任务，当前轮次: " + count);
        log.info("clusterDeduplicationJob acquired cluster lock and running, count={}, traceId={}",
                count, context.getTraceId());
        return JobResult.success("集群防重互斥锁获取成功，第 [" + count + "] 轮全局唯一任务调度完成");
    }
}
```

#### 核心机制与边界防御说明
1. **显式配置防静默误降级 (`type=REDIS` Fail-Fast)**：当 `cluster-lock.enabled=true` 且 `type=REDIS` 时，若类路径缺少 Redis 依赖或容器中不存在 `StringRedisTemplate` Bean，自动装配将在启动期立即抛出 `IllegalStateException` 快速失败，绝不静默退化为单机内存锁导致多节点同时重复跑批；仅 `type=AUTO` 允许无 Redis 时平滑回落 `LocalJobClusterLockProvider`。
2. **`JobLockHandle.error(...)` 与 `ClusterLockFailurePolicy` 故障隔离**：`RedisJobClusterLockProvider` 在遇到网络超时、Redis 宕机等存储异常时不再返回“抢锁失败 (`notAcquired`)”，而是显式返回 `JobLockHandle.error(lockKey, cause)`（`isError() == true`），并由 `ScheduledJobTask` 触发独立事件 `JobClusterLockErrorEvent`（严禁混发 `JobDiscardedEvent`）：
   - `FAIL_CLOSED`（默认）：跳过本次执行防止无锁重入，置 `lastStatus = "CLUSTER_LOCK_ERROR"`，持久化异常记录并广播 `JobFailedEvent` 触发故障告警；
   - `FAIL_OPEN`：记录高优 `ERROR` 日志并累加异常指标后放行本次业务执行，保障弱依赖容忍场景可用性。
3. **原子租约抢占 (SET NX PX) 与句柄时间锚点**：多节点并发触发时，首个向 Redis 执行 `SET ateng:job:lock:<jobName> <nodeId@threadId:uuid> PX <leaseMs> NX` 成功的节点获得执行权并返回携带 `acquiredAt` 的 `JobLockHandle`；正常抢锁竞争失败（锁已被其他节点合法持有）则跳过并广播 `JobDiscardedEvent(DiscardReason.CLUSTER_LOCKED)`。
4. **零线程阻塞最小持有收缩与 Watchdog 自动续期 (Lua `PEXPIRE`)**：释放锁时若配置了 `clusterLockMinHoldTime` 且实际持有未满窗口，**绝不调用 `Thread.sleep` 阻塞 Worker 线程**，而是计算不超过既有租约上限的剩余窗口 `remainingMs`，通过属主校验 + `PEXPIRE` 原子 Lua 脚本收缩租期（若已超时或属主不符则安全退出）。持锁长任务开启 `cluster-lock.auto-renew=true`（默认）时，看门狗按 `leaseTime / 3` 自动触发 `renew(handle, leaseTime)`（受 `max-renew-duration=2h` 上限保护）；遇存储失锁默认保守不强杀半事务 Worker，发布 `JobClusterLockRenewFailedEvent` 并累加 `ateng.job.local.cluster.lock.renew.failed` 指标（强一致性业务可显式开启 `interrupt-on-renew-failure=true`）。
5. **双层身份与非重复拼接防卫**：当 `isolate-by-application-name=true`（默认）且锁前缀/同步主题沿用框架默认值时，自动派生 `<namespace>` 隔离段避免微服务跨应用共享集群串锁；一旦用户显式设置了自定义非默认 `key-prefix` 或 `topic`，绝不重复追加 `namespace`。

---

### 5.3 轻量 Redis Pub/Sub 集群动态同步与按需重建 (`RELOAD`)

在无中心多实例部署场景下，当某个 Pod 通过 `LocalJobTemplate` / `/actuator/localjobs` 动态执行 `pause`、`resume`、`updateCron`、`updateFixedRate`、`updateFixedDelay`、`remove` 或显式 `reload` 时，依托 Spring Data Redis 原生 `StringRedisTemplate` Pub/Sub 将变更轻量化广播至集群其余节点，**坚持零 Redisson 依赖哲学**。

#### 本节专属 YAML 配置片段 (`application.yml` 与 `application-local.yml`)

```yaml
# 默认配置（保障单机部署与 CI 离线 100% 自洽，零主动 Redis 建连）
ateng:
  boot:
    job:
      local:
        cluster-sync:
          enabled: false                  # 默认显式关闭，自动装配零开销 NoopLocalJobClusterSyncProvider
          type: AUTO                      # AUTO: 自动探测并降级 Noop / REDIS: 强制 Redis / NONE: 强制关闭
          topic: "ateng:job:local:sync"   # Redis Pub/Sub 同步广播主题
          verify-from-repository: true    # 非内存持久化仓储下回查权威元数据后再应用

# 本地联调或生产集群配置 (application-local.yml / 生产集群显式激活)
ateng:
  boot:
    job:
      local:
        cluster-sync:
          enabled: true
          type: REDIS                     # 启用即强要求 StringRedisTemplate 与 RedisConnectionFactory，缺失快速失败
          topic: "ateng:job:local:sync"
          node-id: ""                     # 留空时自动生成 <hostname>:<8位UUID>，防止同机多实例自过滤碰撞
          verify-from-repository: true
```

#### 真实业务 Java 示例 (`SampleDynamicReportReloadHandler.java`)

应用层只需实现 `LocalJobDynamicReloadHandler` SPI，即可通过显式 `localJobTemplate.reload(jobName)` 或 Actuator/Controller 按需从规则库、配置中心或脚本引擎拉取定义并在多节点同步上下线或热替换处理器：

```java
@Component
public class SampleDynamicReportReloadHandler implements LocalJobDynamicReloadHandler {

    private final Map<String, DynamicJobRule> ruleStore = new ConcurrentHashMap<>();

    @Override
    public Optional<LocalJobRegistration> reload(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return Optional.empty();
        }
        DynamicJobRule rule = ruleStore.get(jobName.trim());
        if (rule == null || !rule.active()) {
            // 返回 Optional.empty() 时，本机与所有远端节点自动注销移除该任务
            return Optional.empty();
        }

        String currentCron = rule.cron();
        JobDefinition definition = JobDefinition.builder()
                .jobName(jobName.trim())
                .triggerType(TriggerType.CRON)
                .cron(currentCron)
                .description("动态销售报表聚合与邮件投递任务")
                .build();

        return Optional.of(LocalJobRegistration.of(definition, ctx -> {
            ctx.log("动态报表任务 [" + ctx.getJobName() + "] 开始生成报表，生效 Cron=" + currentCron);
            return JobResult.success("动态销售报表生成成功（Cron=" + currentCron + "）");
        }));
    }
}
```

#### 核心机制与边界防御说明
1. **自动装配与监听容器 Fail-Open**：`cluster-sync.enabled` 默认为 `false`（装配 `NoopLocalJobClusterSyncProvider`），确保单机和 CI 无外部 Redis 时零建连零报错；开启后 `type=REDIS` 在缺少 `StringRedisTemplate`/`RedisConnectionFactory` 时启动期抛出 `IllegalStateException` Fail-Fast，`RedisMessageListenerContainer.start()` 采用匿名子类 Fail-Open 降级防止运行期 Redis 短暂抖动阻断应用启动（且绝不占用业务 `localJobWorkerExecutor` 防止单核心饿死）。
2. **64 槽位任务级条带锁并发隔离**：`LocalJobRegistry` 维护固定 64 槽位 `ReentrantLock[]`（使用绝对值路由槽位，严禁 `synchronized` 杜绝 JDK 21+ 虚拟线程 Carrier Pinning），将同一 `jobName` 的注册、本地调优、仓储持久化和远端消费全部串行化；不同任务之间完全无锁并行。
3. **仅同步显式运行期变更（防启动广播风暴）**：仅运行期显式调用 `pause`、`resume`、`updateCron`、`updateFixedRate`、`updateFixedDelay`、`remove` 与 `reload` 向频道广播轻量文本载荷 `LocalJobSyncMessage`（严禁序列化 `Trigger` 或 Lambda）；`@LocalJob` 注解启动扫描与 `register*` 绝不触发 `RELOAD` 广播风暴；广播发送失败采取 **Fail-Open** 仅记录 `ERROR` 并发布 `JobClusterSyncEvent(outcome=FAILED)`，绝不回滚本机和数据库已落地的修改。
4. **自产自消与混合权威防乱序机制**：
   - `RedisLocalJobClusterSyncProvider` 内置基于 `sourceNodeId` 的自回环过滤（发布 `PUBLISH` 与接收自过滤均触发观测事件）；
   - 当部署了共享外部 `JobMetadataRepository` 且 `verify-from-repository=true`（默认）时，消费端在任务级锁内**先回查权威持久化仓储并全量合并生效**（若仓储记录已删则返回 empty 后本地自动 `remove`）；若仍在使用默认 `InMemoryJobMetadataRepository`，则智能切换为纯消息直接应用，并依托单调递增 `eventTimestamp` 拦截滞后乱序旧消息。
5. **远端 `RELOAD` 一致性与下线闭环**：远端消费 `RELOAD` 同样校验回调返回 `JobDefinition.getJobName()` 必须与请求 `jobName` 严格一致（不匹配立即 Fail-Fast 并记 `FAILED` 而不污染注册表）；回调返回 `Optional.empty()` 时双端/多端一致执行注销移除。

---

### 5.4 纯 ANSI 可选 JDBC 轻量集群互斥锁 (无 Redis 双活兜底)

面向未部署 Redis、但已有关系型数据库（MySQL 8 / PostgreSQL / 达梦 / H2）的单体双活或轻量微服务多副本场景，提供无任何方言绑定、纯 ANSI SQL 的 `JdbcJobClusterLockProvider` 互斥防重实现。

> **关键安全约定**：`cluster-lock.type=AUTO`（默认）仅按 `REDIS -> LOCAL` 顺序探测，**绝对不会因为容器内存在 `DataSource` / `JdbcTemplate` 就隐式切换为 `JDBC` 锁**；必须显式配置 `cluster-lock.type: JDBC` 才会启用该驱动（缺 `JdbcTemplate` Bean 时启动期 Fail-Fast）。

#### 本节专属 YAML 配置片段 & ANSI 建表 DDL

```yaml
ateng:
  boot:
    job:
      local:
        cluster-lock:
          type: JDBC                     # 显式开启 JDBC 轻量集群互斥锁（AUTO 绝不隐式选用）
          jdbc:
            table-name: ateng_job_lock   # 纯 ANSI 锁表名（仅允许 [a-zA-Z0-9_$.] 防 SQL 注入）
            auto-create-table: false     # 默认 false 遵循 DBA/Flyway 建表规范，开发环境或 H2 可按需设为 true
```

```sql
-- 兼容 MySQL 8 / PostgreSQL / H2 的纯 ANSI 标准 DDL（按需由 DBA / Flyway 初始化）
CREATE TABLE IF NOT EXISTS ateng_job_lock (
    lock_key        VARCHAR(200) NOT NULL PRIMARY KEY,
    lock_owner      VARCHAR(128) NOT NULL,
    acquired_at     TIMESTAMP(3) NOT NULL,
    lease_expire_at TIMESTAMP(3) NOT NULL
);
```

#### 核心机制与边界防御说明
1. **`PROPAGATION_REQUIRES_NEW` 独立短事务与跨库原子抢锁**：自动装配向 `JdbcJobClusterLockProvider` 注入可选 `PlatformTransactionManager`，所有抢锁、续期与释放 SQL 均在 `PROPAGATION_REQUIRES_NEW` 独立事务中提交——既避免外层业务事务回滚导致线上锁记录丢失，也彻底杜绝 `INSERT` 主键冲突（`DuplicateKeyException`）毒化 PostgreSQL 外层事务状态；抢锁优先执行 `UPDATE ... WHERE lock_key = ? AND lease_expire_at <= ?` 原子覆盖僵尸锁，影响 `0` 行再执行 `INSERT` 安全判定竞争失败。
2. **UTC 跨时区一致、长度硬防卫与健康探活**：所有 `TIMESTAMP(3)` 绑定均显式传入 UTC `Calendar`，消除多时区容器实例或数据库连接参数漂移；`lock_owner` 严格截断至 `<= 128` 字符并保留尾部唯一 UUID；超长 `namespace:jobName`（`> 200`）自动 SHA-256 折叠为精确 `200` 字符安全写入 `VARCHAR(200)` 主键；表名受严格正则 `^[A-Za-z_][A-Za-z0-9_]{0,63}(\.[A-Za-z_][A-Za-z0-9_]{0,63})?$` 校验；完整实现 `renewWithResult`、`unlock(handle, minHoldTime)`、`isLocked`、`checkHealth()` 与 `getProviderName()`（`"JDBC"`），异常转译为 `JobLockHandle.error(...)` 交由 `ClusterLockFailurePolicy` 治理。

---

## 6. 生产扩展接管与可观测性套件 (Capability Domain: Extensibility & Observability)

所有扩展点均基于标准 SPI 与 `@ConditionalOnMissingBean` 契约，支持企业级生产接管。

### 6.1 三阶告警防风暴聚合器与分布式共享状态 (`JobAlertStateStore` SPI)

针对高频失败任务可能导致群机器人消息爆炸被打爆封禁的痛点，Starter 标配三阶告警聚合器与可插拔 `JobAlertStateStore` SPI：
1. **首发即送**：首次发生失败立即推送高危告警，保障告警实时性；
2. **滑动窗口累计**：在静默期内（默认 5 分钟）抑制后续重复告警，仅原子累加错误计数与最近异常上下文；
3. **聚合阶段汇报、隔离桶防串扰与自愈恢复**：窗口期满仍未恢复时推送汇总统计；`FAILED`/`TIMEOUT` 主桶与 `#SLOW`（慢任务预警）、`#LOCK_RENEW`（锁续期失败）告警桶严格物理隔离，确保慢任务或续期预警绝不会触发假“故障自愈”通知，也不会压制随后发生的真实故障告警；主桶任务重新调度成功时，原子摘取故障记录并全局唯一推送绿色**故障自愈通知**闭环；通知 Markdown 卡片对异常文本执行反引号/换行转义清洗与 1000 字符安全截断，杜绝异常栈破坏卡片排版或注入链接；
4. **单机/分布式双模及 Fail-Open 容错**：通过 `alert.anti-storm.store-type` 支持 `AUTO`（仅当 `cluster-lock.enabled=true` 且 `cluster-lock.type != LOCAL` 且存在 `StringRedisTemplate` 时选用 `RedisJobAlertStateStore` Lua 状态机并自动带 `namespace` 前缀，否则保底有界 4096 容量的 `InMemoryJobAlertStateStore`）、`REDIS`（缺 Redis 启动 Fail-Fast）、`LOCAL`；运行期 Redis 异常时 **Fail-Open 降级为本地内存兜底**，绝不漏发告警。

可通过实现 `JobAlertHandler` SPI 接管最终消息渠道（钉钉、企业微信、飞书机器人）：

```java
@Component
public class SampleCustomJobAlertHandler implements JobAlertHandler {

    @Override
    public void handleAlert(JobAlertContext context) {
        // 自定义对接企业内部告警监控平台或协同群机器人
    }
}
```

---

### 6.2 监听 Spring 领域事件总线 (`JobEvent` 族与同步事件)

调度引擎在调度与集群同步各生命周期节点广播强类型事件（注意：`JobClusterSyncEvent` 直接继承 `ApplicationEvent` 与任务业务执行事件 `JobEvent` 物理隔离）：

```java
@Component
public class SampleJobEventListener {

    @EventListener
    public void onJobStarting(JobStartingEvent event) {
        // 捕获任务启动：event.getJobName(), event.getTraceId()
    }

    @EventListener
    public void onJobSuccess(JobSuccessEvent event) {
        // 捕获执行成功：event.getDurationMs(), event.getResult()
    }

    @EventListener
    public void onJobFailed(JobFailedEvent event) {
        // 捕获执行失败：event.getErrorMsg(), event.getRetryCount()
    }

    @EventListener
    public void onJobTimeout(JobTimeoutEvent event) {
        // 捕获硬超时熔断：event.getTimeout()
    }

    @EventListener
    public void onJobSlow(JobSlowEvent event) {
        // 捕获软慢任务预警（不中断执行）：event.getElapsedMs(), event.getSlowThreshold(), event.isInFlight()
    }

    @EventListener
    public void onJobDiscarded(JobDiscardedEvent event) {
        // 捕获并发丢弃、集群抢锁失败或拦截器拒绝：event.getDiscardReason(), event.getReason()
    }

    @EventListener
    public void onJobClusterLockError(JobClusterLockErrorEvent event) {
        // 捕获集群锁底层存储异常：event.getPolicy(), event.getCause()
    }

    @EventListener
    public void onJobClusterLockRenewFailed(JobClusterLockRenewFailedEvent event) {
        // 捕获 Watchdog 自动续期失锁：event.getNodeId(), event.getErrorMsg()
    }

    @EventListener
    public void onJobClusterSync(JobClusterSyncEvent event) {
        // 捕获集群同步发布/消费观测事件：event.getDirection(), event.getEventType(), event.getOutcome()
    }
}
```

---

### 6.3 云原生 Micrometer 监控指标度量 (`LocalJobMetricsBinder`) 与专属健康探针 (`LocalJobHealthIndicator`)

引入 `MeterRegistry` 即可自动导出云原生低基数监控指标至 Prometheus / Grafana：
* **`ateng.job.local.execution` (Timer)**：度量任务执行耗时分布（P95/P99）与执行频次，携带标签 `jobName`、`status`、`triggerType`；
* **`ateng.job.local.discarded` (Counter)**：统计因并发重叠、集群正常抢锁失败、拦截器拒绝或 Worker 池饱和拒单（`WORKER_POOL_SATURATED`）导致的跳过次数，标签 `jobName`、`triggerType`、`reason`（严格执行低基数枚举白名单，未知原因归并至 `OTHER`）；
* **`ateng.job.local.slow` (Counter)**：统计触发 `slowThreshold` 软慢任务预警的次数，标签 `jobName`、`triggerType`；
* **`ateng.job.local.retry` (Counter)**：统计任务实际发生的重试总次数（在成功、失败与超时终态累计 `retryCount`），标签 `jobName`、`triggerType`；
* **`ateng.job.local.cluster.lock.error` (Counter)**：独立统计集群互斥锁底层存储异常次数（覆盖 `FAIL_CLOSED` 与 `FAIL_OPEN`），标签 `jobName`、`policy`；
* **`ateng.job.local.cluster.lock.renew.failed` (Counter)**：统计 Watchdog 持锁自动续期返回失败或抛出存储异常的次数，标签 `jobName`；
* **`ateng.job.local.cluster.sync` (Counter)**：低基数统计轻量集群动态同步发布、消费、自过滤忽略与异常次数，标签 `direction`（`PUBLISH`/`RECEIVE`）、`eventType`、`outcome`（`SUCCESS`/`FAILED`/`IGNORED`）；
* **`ateng.job.local.active` (Gauge)**：实时度量当前系统正在运行中的活跃 Worker 任务数（含已注销/重载但仍在途收尾的孤儿任务）；
* **`ateng.job.local.registered` (Gauge)**：实时度量当前调度注册表已纳管的任务总数。

引入 `spring-boot-starter-actuator` 时，自动装配 `LocalJobHealthIndicator` 并在 `/actuator/health` 暴露 `localJob` 组件明细：
* 内置 `ReentrantLock` + 单调时钟 `health.cache-ttl`（默认 `10s`）防 K8s 高频探活压垮后端，以及有界异步 `health.probe-timeout`（默认 `1s`）防止 Redis/JDBC 探测悬挂；
* 引擎未就绪或停机返回 `OUT_OF_SERVICE`；集群锁开启且 `FAIL_CLOSED` 探测失联返回 `DOWN`；集群锁 `FAIL_OPEN` 或集群同步失联返回 `UP` 并标注 `degraded=true`。

---

### 6.4 内存有界防 OOM、存储全量仲裁与入参上下文安全防卫

#### 本节专属 YAML 配置片段 (`application.yml`)

```yaml
ateng:
  boot:
    job:
      local:
        prefer-database-config: true            # 命中持久化仓储记录时全量融合且不反向覆盖 DB
        in-memory-log-capacity: 100             # 单任务环形历史队列最大容量
        max-log-lines-per-execution: 500        # 单次执行收集日志最大行数
        max-log-line-length: 2000               # 单行日志最大字符长度（<= 0 不限制）
        log-retention: 7d                       # 历史执行记录保留时长
        log-cleanup-interval: 1h                # 写入路径过期清理 CAS 最小触发间隔（0s 关闭热路径清理）
        persist-cluster-locked-log: false       # 集群抢锁竞争跳过时默认免落盘，降噪减压
        allow-context-override-from-params: false # 默认严禁入参覆写 traceId / userId 与已有租户上下文
```

#### 核心机制与边界防御说明

1. **三重有界防堆 OOM 与写路径节流降噪**：
   - 队列有界 + 行数截断 + 单行长度截断：`InMemoryJobLogStorageProvider` 按 `in-memory-log-capacity`（默认 `100`）环形淘汰；单次调度中 `JobContext.log(...)` 同时受 `max-log-lines-per-execution`（默认 `500` 行）和 `max-log-line-length`（默认 `2000` 字符，超出截断并附加 `... [LINE_TRUNCATED]`，`<= 0` 不限制）双重护栏保护；
   - 全局 CAS 写路径清理节流：`ScheduledJobTask` 使用全局共享 `AtomicLong` 执行非阻塞 CAS 频控，按 `log-cleanup-interval`（默认 `1h`）间隔触发 `cleanExpiredLogs(log-retention)`，消除高并发任务每次执行全表/全队列扫描引发的写放大（设为 `0s` 可关闭写入热路径自动清理，交由独立定时巡检处理）；
   - 集群抢锁噪声免落盘：`persist-cluster-locked-log` 默认 `false`，`SKIPPED_CLUSTER_LOCKED` 默认仅更新内存看板与发布事件/指标而不持久化海量空跑流水，按需开启。
2. **三层配置全量在线调优仲裁**：严格遵循 `JobMetadataRepository` 持久化记录（当 `prefer-database-config: true` 且存在记录，全量融合 `status`/`enabled`、触发器、时间间隔、`zone`、`description`、`strategy`、`timeout`、`maxRetries`、`retryInterval`、`clusterLock*`、`fallbackMethod`、`tenantMode`、`tenantConcurrency` 并严禁反向覆盖 DB） > YAML `ateng.boot.job.local.jobs.<jobName>.*` > `@LocalJob`（经 `EmbeddedValueResolver` 解析 `${...}`） > 全局默认值。
3. **审计节点归属与租户增强**：`JobExecutionRecord` 自动捕获 `nodeId`（与集群锁/同步同一真源）和执行租户 `tenantId`，便于多实例排障溯源。
4. **入参上下文防覆写安全守卫 (`allow-context-override-from-params`)**：默认关闭（`false`），严禁手动或外部传入的 `params` 伪造覆盖无锁 MDC `traceId`、覆盖 `UserContextHolder` 发起人标识或篡改调用方已绑定的租户上下文；对 `JobTenantMode.PARAM` 仅在当前线程尚未绑定租户时才从合法非空白 `params.get("tenantId")` 取值，并彻底拦截 `null`/空白字符串注入污染上下文。

---

## 7. 生产运维管控实测 (Capability Domain: Operations & Verification)

提供三大领域高内聚 `@RestController` 与 Spring Boot Actuator 原生端点双重运维体验。

### 7.1 Sample 领域 Controller 接口实测体验

样例工程在 `/sample/job-local/*` 下提供标准化 HTTP 体验端点（返回统一强类型 `Result<T>`）：

#### 1. 手动即时触发与异步触发任务
```bash
# 同步触发
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/dailyReconciliationJob"

# 异步提交至受管 Worker 池执行并立即返回 ACCEPTED 回执
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger-async/dailyReconciliationJob"

# 纯手动任务触发（manual=true 且默认合并 YAML jobs.manualOrderBackfillJob.params）
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/manual-backfill" \
  -H "Content-Type: application/json" \
  -d '{"bizDate":"2026-12-16"}'
```
响应示例：
```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "success": true,
    "message": "对账完成，匹配成功: 1200 条，异常 0 条",
    "data": null
  },
  "timestamp": 1731300000000,
  "success": true,
  "traceId": "9ed454e2dbea7c2c5d884bf42f735627"
}
```

#### 2. 携带业务参数触发归档与 JSR-303 防卫验证
```bash
# 合规入参触发
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/archiving" \
  -H "Content-Type: application/json" \
  -d '{"tableName":"t_order_history","retentionDays":90,"batchSize":500,"dryRun":true}'

# 非法入参触发（自动阻断返回 400 校验异常）
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/archiving" \
  -H "Content-Type: application/json" \
  -d '{"tableName":"","retentionDays":-5}'
```

#### 3. 超时降级补偿与发版维护窗口拦截体验
```bash
# 触发第三方支付对账超时熔断与同 Bean fallbackMethod 降级补偿
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/timeout-fallback?simulateTimeout=true"

# 触发全局 LocalJobTimeoutFallbackHandler SPI 兜底降级补偿
curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/global-timeout-fallback"

# 开启系统发版维护窗口切面拦截器（后续新触发将被 INTERCEPTOR_REJECTED 拦下并记 DISCARDED）
curl -X POST "http://localhost:8080/sample/job-local/manage/interceptor/maintenance?enabled=true"

# 关闭发版维护窗口拦截器恢复正常调度
curl -X POST "http://localhost:8080/sample/job-local/manage/interceptor/maintenance?enabled=false"
```

#### 4. 动态生命周期管控 (暂停 / 恢复 / 动态注册 / 注销)
```bash
# 暂停任务周期自动调度
curl -X POST "http://localhost:8080/sample/job-local/manage/pause/dailyReconciliationJob"

# 恢复任务周期自动调度
curl -X POST "http://localhost:8080/sample/job-local/manage/resume/dailyReconciliationJob"

# 动态修改 Cron 周期为每日凌晨 3 点
curl -X POST "http://localhost:8080/sample/job-local/manage/update/cron" \
  -H "Content-Type: application/json" \
  -d '{"jobName":"dailyReconciliationJob","cronExpression":"0 0 3 * * ?"}'

# 编程式动态注册新任务
curl -X POST "http://localhost:8080/sample/job-local/manage/dynamic/register" \
  -H "Content-Type: application/json" \
  -d '{"jobName":"dynamicCleanupJob","cron":"0 0 4 * * ?","description":"动态清理任务"}'

# 动态注销任务
curl -X DELETE "http://localhost:8080/sample/job-local/manage/dynamicCleanupJob"

# 显式按需重载动态受管任务并向集群广播 RELOAD（依赖 LocalJobDynamicReloadHandler）
curl -X POST "http://localhost:8080/sample/job-local/manage/reload/dynamicSalesReportJob"
```

#### 5. 任务状态全量巡检、锁探测、集群同步运行态与审计日志回查
```bash
# 巡检全量任务清单（包含真实下次触发时间戳 nextExecutionTime）
curl -X GET "http://localhost:8080/sample/job-local/audit/jobs"

# 查询单任务详情（含 nextExecutionTime、fallbackMethod、tenantConcurrency）
curl -X GET "http://localhost:8080/sample/job-local/audit/jobs/dailyReconciliationJob"

# 实时探测指定任务集群互斥锁持有状态（最小持有窗口内返回 true）
curl -X GET "http://localhost:8080/sample/job-local/audit/jobs/clusterDeduplicationJob/lock-status"

# 查询集群动态同步运行态（enabled / provider / topic / nodeId）
curl -X GET "http://localhost:8080/sample/job-local/audit/cluster-sync"

# 查询定时引擎统一运行态自省快照（namespace / nodeId / zone / clusterLockProvider / workerMode）
curl -X GET "http://localhost:8080/sample/job-local/audit/runtime-info"

# 回查最近 5 条执行审计日志（含 nodeId 与 tenantId）
curl -X GET "http://localhost:8080/sample/job-local/audit/jobs/dailyReconciliationJob/logs?limit=5"

# Cron 触发时序预演未来 3 次时钟点（支持显式指定时区 zone）
curl -X POST "http://localhost:8080/sample/job-local/audit/cron/preview" \
  -H "Content-Type: application/json" \
  -d '{"cron":"0 0 2 * * ?","count":3,"zone":"America/New_York"}'
```

---

### 7.2 Actuator 运维管控与健康探针实测 (`/actuator/localjobs` & `/actuator/health`)

适用于云原生监控系统（K8s 探针、自动化运维平台）直接集成：

```bash
# 0. 健康探针（返回 localJob 组件的 UP/OUT_OF_SERVICE/DOWN 与 degraded/registeredJobs/activeExecutions 明细）
curl -X GET "http://localhost:8080/actuator/health"

# 1. 全量任务巡检（响应中含 clusterSync 与 runtimeInfo 只读摘要）
curl -X GET "http://localhost:8080/actuator/localjobs"

# 2. 单任务详情与最近日志
curl -X GET "http://localhost:8080/actuator/localjobs/dailyReconciliationJob"

# 3. 预演未来触发时钟点（支持可选 zone 参数）
curl -X GET "http://localhost:8080/actuator/localjobs?cron=0+0+2+*+*+?&count=3&zone=Asia/Shanghai"

# 4. 手动立即触发任务 / 异步触发任务 (触发超时或异常时返回结构化 errorType JSON，绝不裸抛 HTTP 500)
curl -X POST "http://localhost:8080/actuator/localjobs/dailyReconciliationJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "trigger"}'
curl -X POST "http://localhost:8080/actuator/localjobs/dailyReconciliationJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "triggerAsync"}'

# 5. 暂停 / 恢复 / 主动协作式中止运行中任务 (action=interrupt)
curl -X POST "http://localhost:8080/actuator/localjobs/dailyReconciliationJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "pause"}'
curl -X POST "http://localhost:8080/actuator/localjobs/dailyReconciliationJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "resume"}'
curl -X POST "http://localhost:8080/actuator/localjobs/batchSettlementSlowCancelJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "interrupt"}'

# 6. 动态变更周期 (updateCron / updateFixedRate / updateFixedDelay，支持扁平 HTTP 参数)
curl -X POST "http://localhost:8080/actuator/localjobs/dailyReconciliationJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "updateCron", "cron": "0 15 3 * * ?"}'
curl -X POST "http://localhost:8080/actuator/localjobs/systemMetricsSamplingJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "updateFixedRate", "fixedRate": "12s"}'
curl -X POST "http://localhost:8080/actuator/localjobs/orderTimeoutCancelJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "updateFixedDelay", "fixedDelay": "20s"}'

# 7. 动态按需重载任务并向集群广播 RELOAD 事件
curl -X POST "http://localhost:8080/actuator/localjobs/dynamicSalesReportJob" \
  -H "Content-Type: application/json" \
  -d '{"action": "reload"}'
```

---

## 8. 完整 YAML 配置属性清单 (维度三：全量速查附录)

以下为 `ateng.boot.job.local` 前缀下所有支持的强类型配置属性：

```yaml
ateng:
  boot:
    job:
      local:
        # 是否开启单机定时任务基础设施，默认 true
        enabled: true
        # 应用级命名空间，留空在 isolate-by-application-name=true 时取 spring.application.name
        namespace: ""
        # 共享 Redis / JDBC 锁表下是否自动按 spring.application.name 隔离键空间，默认 true
        isolate-by-application-name: true
        # 全局统一节点唯一标识，留空自动生成 <hostname>:<8位UUID>（贯通锁、同步、审计与运行态）
        node-id: ""
        # 全局默认 Cron 调度与预演时区，留空沿用 JVM ZoneId.systemDefault()（示例 "Asia/Shanghai"）
        zone: ""
        # 是否优先使用数据库中的持久化状态与周期覆盖代码静态注解，默认 true
        prefer-database-config: true
        # 调度线程池核心大小，默认 Math.max(4, CPU 核心数)
        pool-size: 4
        # 调度线程名称前缀，默认 "ateng-job-local-"
        thread-name-prefix: "ateng-job-local-"
        # 优雅停机最大等待完成时长，默认 30s
        shutdown-await-termination-period: 30s
        # 内存中每个任务保留的历史执行日志最大条数，默认 100 条 (超出后 FIFO 环形淘汰防堆 OOM)
        in-memory-log-capacity: 100
        # 单次任务执行期间 JobContext.log(...) 允许收集的最大日志行数，默认 500 行
        max-log-lines-per-execution: 500
        # 单条任务日志允许保留的最大字符长度，默认 2000 字符（<= 0 表示不限制）
        max-log-line-length: 2000
        # 历史执行日志默认保留时长（强类型 Duration），默认 7d
        log-retention: 7d
        # 执行记录写入路径触发过期日志清理的最小时间间隔（强类型 Duration），默认 1h（0s 或非正数关闭写入热路径清理）
        log-cleanup-interval: 1h
        # 集群抢锁竞争跳过 (SKIPPED_CLUSTER_LOCKED) 时是否持久化执行记录，默认 false（降噪减压）
        persist-cluster-locked-log: false
        # 是否允许触发入参 params 覆写 traceId / userId / 已绑定租户上下文，默认 false（防伪造篡改）
        allow-context-override-from-params: false
        # 受管 Worker 业务执行池配置（与调度时钟物理隔离）
        worker:
          # Worker 核心线程数（<= 0 时自动沿用顶层 pool-size），默认 0
          core-pool-size: 0
          # Worker 最大线程数（<= 0 时自动推导为有效核心线程数的 2 倍），默认 0
          max-pool-size: 0
          # Worker 有界阻塞队列容量，默认 1000
          queue-capacity: 1000
          # 空闲线程保活时长，默认 60s
          keep-alive: 60s
          # Worker 线程名前缀，默认 "ateng-job-worker-"
          thread-name-prefix: "ateng-job-worker-"
          # 执行线程模式: AUTO (跟随 Spring 虚拟线程环境) / PLATFORM / VIRTUAL，默认 AUTO
          mode: AUTO
          # VIRTUAL 虚拟线程模式并发限流上限，默认 -1（不限制）
          concurrency-limit: -1
        # Actuator 运维端点配置
        actuator:
          # 是否启用 /actuator/localjobs 运维管控端点，默认 true
          enabled: true
        # Actuator 健康探针配置 (/actuator/health -> localJob)
        health:
          # 是否启用 LocalJobHealthIndicator 健康探针，默认 true
          enabled: true
          # 探活结果缓存防刷时长（0s 关闭缓存每次实时探测），默认 10s
          cache-ttl: 10s
          # 是否主动探测已激活的外部集群锁 / 集群同步依赖（Redis PING / JDBC SELECT 1），默认 true
          probe-dependencies: true
          # 单次外部依赖异步探活硬超时时长，默认 1s
          probe-timeout: 1s
        # 全局失败重试退避策略配置（支持在 jobs.<jobName>.* 中按任务局部覆写）
        retry:
          # 指数退避乘子（须 >= 1.0），默认 2.0
          multiplier: 2.0
          # 单次重试退避等待上限，默认 60s
          max-delay: 60s
          # 是否开启随机抖动防止多实例重试惊群，默认 true
          jitter: true
          # 是否经 Core FatalExceptionClassifier 对致命不可恢复异常跳过剩余重试，默认 false
          skip-fatal-exceptions: false
        # 告警与通知配置
        alert:
          # 是否开启任务失败、超时、慢任务与锁续期失败告警通知，默认 false
          enabled: false
          # 是否对触发 slowThreshold 的慢任务发送独立 #SLOW 桶告警，默认 true
          slow-alert-enabled: true
          # 告警渠道名称（代码默认 null，缺省使用默认通知渠道；可选示例 "ops-robot", "dingtalk", "wecom", "feishu"）
          channel: ""
          # 三阶告警防风暴聚合器配置
          anti-storm:
            # 是否开启防风暴聚合抑制，默认 true
            enabled: true
            # 滑动静默窗口时长，默认 5m (在此期间内高频持续失败不重复发警报)
            silence-window: 5m
            # 任务自愈成功后是否发送恢复通知，默认 true
            recovery-notice: true
            # 分布式防风暴状态存储驱动: AUTO (非 LOCAL 锁且有 Redis 时自动 Redis) / REDIS / LOCAL，默认 AUTO
            store-type: AUTO
            # 分布式防风暴状态在 Redis 中的键名前缀（自动追加 namespace），默认 "ateng:job:alert:"
            key-prefix: "ateng:job:alert:"
        # 云原生监控度量指标配置
        metrics:
          # 是否开启 Micrometer 调度指标导出，默认 true
          enabled: true
        # 轻量集群互斥防重锁配置
        cluster-lock:
          # 是否全局开启集群互斥防重锁支持，默认 true
          enabled: true
          # 集群互斥锁类型: AUTO (仅 REDIS->LOCAL) / REDIS (强制Redis) / JDBC (显式启用纯ANSI JDBC锁) / LOCAL (单机内存)
          type: AUTO
          # Redis 互斥锁键名前缀，默认 "ateng:job:lock:"
          key-prefix: "ateng:job:lock:"
          # 互斥锁默认防死锁安全租约时长，默认 5m
          default-lease-time: 5m
          # 集群互斥锁最小持有防时钟漂移默认窗口，默认 0s
          default-min-hold-time: 0s
          # 集群锁底层存储异常时的容错策略: FAIL_CLOSED (默认跳过并报警) / FAIL_OPEN (记 ERROR 后放行)
          failure-policy: FAIL_CLOSED
          # 持锁长任务看门狗自动续期开关（周期 leaseTime/3），默认 true
          auto-renew: true
          # 看门狗自动续期最大总持锁上限（0s 不限制），默认 2h
          max-renew-duration: 2h
          # 续期失败失锁时是否主动中断 Worker 线程（默认 false 保守不强杀）
          interrupt-on-renew-failure: false
          # 可选纯 ANSI JDBC 锁配置（仅 cluster-lock.type=JDBC 时生效）
          jdbc:
            # 锁表名称，默认 "ateng_job_lock"
            table-name: "ateng_job_lock"
            # 是否在启动期自动幂等创建缺失的锁表（生产请遵循 DBA 规范保持默认 false）
            auto-create-table: false
        # 轻量 Redis Pub/Sub 集群动态同步配置
        cluster-sync:
          # 是否启用轻量集群动态同步广播，默认 false（显式开启，避免单机与离线环境主动建连）
          enabled: false
          # 集群同步驱动类型: AUTO (自动探测降级 Noop) / REDIS (强制 Redis，缺依赖 Fail-Fast) / NONE (强制关闭)
          type: AUTO
          # Redis Pub/Sub 集群同步广播频道主题名称，默认 "ateng:job:local:sync"
          topic: "ateng:job:local:sync"
          # 旧版本节点标识配置（建议改用顶层 ateng.boot.job.local.node-id；未配顶层时平滑兼容回退）
          node-id: ""
          # 同步消费端在共享非内存 JobMetadataRepository 下是否先回查权威持久化配置再应用，默认 true
          verify-from-repository: true
          # 单条同步报文最大字节上限（解码前校验防超大垃圾载荷，最小 256 字节），默认 64KB
          max-message-bytes: 64KB
          # 跨节点 INTERRUPT 广播最大允许延迟，超龄陈旧消息自动丢弃，默认 60s
          interrupt-max-age: 60s
          # 监听容器专属受管守护线程池核心线程数，默认 2
          listener-core-pool-size: 2
          # 监听容器专属受管守护线程池最大线程数，默认 4
          listener-max-pool-size: 4
          # 监听容器专属受管守护线程池队列容量，默认 512
          listener-queue-capacity: 512
        # 按任务名外部化轻量覆写映射（优先级低于 DB 持久化、高于 @LocalJob 注解）
        jobs:
          dailyReconciliationJob:
            enabled: true
            cron: "0 0 2 * * ?"
            zone: "Asia/Shanghai"
            strategy: DISCARD
            timeout: 5m
            slow-threshold: 1m
            max-retries: 0
            retry-interval: 1s
            retry-multiplier: 2.0
            max-retry-delay: 60s
            retry-jitter: true
            retry-skip-fatal-exceptions: false
            cluster-lock: true
            cluster-lock-lease-time: 5m
            cluster-lock-min-hold-time: 0s
            cluster-lock-auto-renew: true
            params:
              batchSize: 200
```
