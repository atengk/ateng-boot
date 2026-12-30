# LocalJob 单体与微服务轻量定时调度底座

面向单体多实例与微服务多副本共用的无中心（Zero-Coordinator）生产级轻量定时调度基础设施，坚持纯原生无重依赖哲学，基于 Spring `ThreadPoolTaskScheduler` 时钟调度池与可配双模 Worker 执行池（支持平台线程池与 JDK 21+ 虚拟线程）非阻塞隔离体系，提供声明式 `@LocalJob` 注解（支持组合元注解、`${...}` 占位符、显式时区 `zone`、纯手动任务 `manual` 与软慢任务预警 `slowThreshold`）与对称编程式门面 `LocalJobTemplate`（含 `triggerAsync`、`registerManual`、协作式运行中任务中止 `interrupt` 与节点运行态自省 `getRuntimeInfo`）、纯 Spring 原生 `Validator` 配置启动期 Fail-Fast 校验、三层配置仲裁（数据库持久化 > YAML 任务级覆写 > 注解静态默认）、应用级命名空间隔离（`JobNamespace`）与统一实例标识（`JobNodeId`）、四阶重叠并发防卫策略（`OverlappingStrategy` 与按执行隔离的 `ExecutionHandle`/`AttemptGuard` 防误杀看门狗）、硬超时熔断与两级降级补偿（`fallbackMethod` / `LocalJobTimeoutFallbackHandler`）、可配退避抖动与致命异常短路重试（`RetryProperties`）、三阶段切面责任链拦截器（`LocalJobInterceptor`）、SaaS 多租户去重与有界日志信号量受管并发遍历（`JobTenantMode`）、32 位无锁 MDC `traceId` 全链路追踪与入参上下文覆写安全防护、固定 64 条带任务级 `ReentrantLock` 生命周期串行化、全 `ReentrantLock` 有界环形淘汰防 OOM（`JobLogStorageProvider`）、防死锁租约与防时钟漂移最小持有及 Watchdog 自动续期的三模轻量集群互斥锁（`JobClusterLockProvider`：内存 / Redis / 可选纯 ANSI `PROPAGATION_REQUIRES_NEW` 独立事务 JDBC 锁，含 `REDIS`/`JDBC` 锁启动期 Fail-Fast 与 `ClusterLockFailurePolicy` 异常治理）、轻量 Redis Pub/Sub 集群动态同步 SPI（`LocalJobClusterSyncProvider` / `LocalJobDynamicReloadHandler` / `RELOAD` / `INTERRUPT`）、`SmartLifecycle` 协作式优雅停机排空与孤儿活跃任务追踪、`/actuator/localjobs` 结构化运维管控端点、`/actuator/health` 专属缓存探针 `LocalJobHealthIndicator`、Spring 领域事件总线及单机/分布式隔离桶防风暴告警桥接设施。

## Language

**LocalJob (受管定时任务)**:
由 `@LocalJob` 声明（支持占位符、显式时区 `zone` 与 `manual` 纯手动任务）或由 `LocalJobTemplate` 动态注册的受管定时调度任务单元，具备独立的生命周期状态、并发防卫、集群互斥与监控审计机制。
_Avoid_: 定时器, 后台线程, 轮询器, Timer, WorkerThread, CronTask

**LocalJobTemplate (定时任务操作门面)**:
为应用提供对受管定时任务动态增删（含 `registerManual`）、启停、周期变更、按需重建与集群同步广播（`reload`）、主动协作式中止运行中任务（`interrupt`）、同步/异步手动触发（`trigger` / `triggerAsync`）、状态与节点运行态巡检（`getRuntimeInfo`）及带时区预演的统一对称操作门面。
_Avoid_: 任务管理器, 调度中心, JobManager, SchedulerCenter

**ScheduledJobTask (受管调度任务实例)**:
单机任务在运行时的受管执行包装类，内聚重叠并发锁、按次隔离的 `ExecutionHandle`/`AttemptGuard` 防误杀看门狗、Worker 执行池调度、超时强中断、软慢任务预警计时器、可配指数退避重试、MDC 注入与领域事件广播。
_Avoid_: 运行线程, 任务封装, Runner, TaskWrapper

**JobContext (任务执行上下文)**:
注入到任务执行方法内部的运行时上下文句柄，提供当前调度的 `traceId`、`jobName`、`fireTime`、自定义入参、结构化日志追加（`log(msg)` 与 SLF4J `log(format, args)`）、协作式取消感知（`isCancelled()` / `getCancelReason()`）及当前 1-based 重试尝试序号（`getAttempt()`）。
_Avoid_: 全局环境, 线程变量, TaskEnv, ThreadLocalContext

**JobResult (任务执行结果产物)**:
承载任务执行成功/失败状态、人读业务摘要信息与业务产物载荷数据的强类型执行结果模型。
_Avoid_: 响应对象, 结果报文, ResultVO, TaskOutput

**JobExecutionRecord (任务执行审计记录)**:
记录单次任务调度的全局唯一记录 ID、链路追踪 `traceId`、执行节点 `nodeId`、租户标识 `tenantId`、触发方式、启动与完成时间、执行耗时、最终状态、重试次数及执行日志列表的历史模型。
_Avoid_: 日志实体, 执行历史, HistoryLog, TaskRecord

**JobInfo (任务运行时状态视图)**:
承载受管定时任务的配置元数据、生效时区（`zone`）、锁自动续期开关（`clusterLockAutoRenew`）、下次触发时间及最近执行态势的只读运行时视图对象。
_Avoid_: 任务详情实体, 运行态Entity, TaskStatusDTO, JobDetailBean

**JobStatus (任务生命周期状态)**:
标识定时任务在调度运行时的离散状态：`RUNNING`（正常调度运行中）、`PAUSED`（已暂停周期调度）、`STOPPED`（已停止或注销）。
_Avoid_: 任务标志, 运行标记, StateFlag, RunStatus

**TriggerType (任务触发方式)**:
标识任务单次执行的驱动源：`CRON`（标准 Cron 表达式时钟触发）、`FIXED_RATE`（固定频率间隔触发）、`FIXED_DELAY`（固定延迟间隔触发）、`MANUAL`（通过 API/Actuator 手动立即触发）。
_Avoid_: 调度模式, 触发源, FireMode, ScheduleType

**OverlappingStrategy (重叠并发防卫策略)**:
当前序任务尚未结束而后序触发周期已到达时，调度引擎所执行的并发保护策略：`DISCARD`（防雪崩跳过）、`QUEUE`（平滑排队执行）、`CONCURRENT`（并行并发执行）、`INTERRUPT`（打断前序执行）。
_Avoid_: 并发控制, 冲突策略, ConcurrencyMode, ConflictPolicy

**JobClusterLockProvider (轻量集群互斥锁 SPI)**:
在单体多活或微服务多副本部署环境下，协调同一任务仅由单一节点获得执行权的互斥锁抽象，支持抢锁安全跳过、租约自动防死锁、自动续期与驱动自描述名称（`getProviderName`）。
_Avoid_: 分布式锁, Redis锁, DistributedLock, RedissonLock

**JobNamespace (任务应用命名空间)**:
用于在共享中间件（Redis / JDBC 锁表）环境中隔离不同微服务或应用键空间的应用级前缀标识，同应用多实例共享同一命名空间以协同抢锁与同步，缺省自动对齐 `spring.application.name`。
_Avoid_: 服务前缀, 租户前缀, RedisPrefix, AppTag

**JobNodeId (任务调度实例节点标识)**:
在单应用多实例或同宿主机多进程部署场景下唯一标识当前调度实例的节点签名（默认 `<hostname>:<8位随机UUID>`），全模块统一复用于集群锁属主、同步广播自过滤、执行审计及运行态快照。
_Avoid_: 机器码, IP标识, HostId, InstanceTag

**JobLockHandle (集群锁持有句柄)**:
集群互斥锁尝试加锁后返回的生命周期凭证，显式区分成功持锁、正常抢锁竞争失败与底层存储异常错误态（`error` / `cause`），持有者在任务完成后必须显式释放。
_Avoid_: 锁令牌, 钥匙, LockToken, KeyHandle

**JobMetadataRepository (任务元数据仓库 SPI)**:
提供任务静态与动态元数据持久化读写的扩展点，支持数据库动态配置仲裁覆盖代码注解静态配置。
_Avoid_: 数据库仓库, 配置表, TaskDAO, ConfigRepository

**JobLogStorageProvider (任务日志存储 SPI)**:
提供执行审计日志暂存与检索的扩展点，默认通过内存有界队列实现 FIFO 环形淘汰，支持最大保留条数与时间窗口滚动清理防堆 OOM。
_Avoid_: 日志库, 审计表, LogDAO, HistoryStorage

**JobAlertHandler (任务告警处理器 SPI)**:
当任务发生执行异常失败或硬超时熔断时，接收结构化告警上下文并向外部（控制台日志、企业微信、钉钉、飞书群机器人）转发的扩展点。
_Avoid_: 告警机, 报错监听, AlertSender, ErrorDispatcher

**LocalJobEndpoint (Actuator 运维管控端点)**:
暴露于 `/actuator/localjobs` 的 Spring Boot Actuator 运维端点，提供标准化 HTTP 接口进行全量巡检（含统一 `runtimeInfo` 与 `clusterSync` 摘要）、单任务详情查询、同步/异步手动触发（`trigger` / `triggerAsync`）、暂停、恢复、主动中止（`interrupt`）、动态周期变更（`updateCron` / `updateFixedRate` / `updateFixedDelay`）及 `reload` 动态重建，所有异常结构化封装杜绝裸 HTTP 500。
_Avoid_: 运维接口, 控制台API, OpsController, AdminAPI

**LocalJobHealthIndicator (调度引擎健康探针)**:
接入 `/actuator/health` 的 `localJob` 组件探针，依据引擎生命周期及已启用集群锁/集群同步依赖探活结果输出 `UP` / `OUT_OF_SERVICE` / `DOWN`（及 `degraded` 降级标记），内置 `ReentrantLock` 缓存防刷（`cache-ttl`）与有界异步探活超时（`probe-timeout`）。
_Avoid_: 健康检查类, 存活脚本, JobPing, HealthCheck

**JobSlowEvent (慢任务软预警领域事件)**:
受管任务单次执行耗时超过声明的 `slowThreshold` 时发布的非中断软预警领域事件（携带 `elapsedMs`、`slowThreshold` 与 `inFlight`），驱动 `ateng.job.local.slow` 指标与独立 `#SLOW` 桶防风暴告警而不强杀正在执行的业务事务。
_Avoid_: 慢日志事件, 耗时告警对象, SlowLogEvent, SlowWarningDTO

**CooperativeCancellation (协作式任务取消信号)**:
由运维主动 `interrupt(jobName)`、重叠 `INTERRUPT`、集群锁续期失败或容器停机排空向活跃执行句柄下发的统一取消契约，业务方法可通过 `JobContext.isCancelled()` / `getCancelReason()` 优雅收口，其中人工中止落 `CANCELLED` 终态且不触发故障告警误报。
_Avoid_: 强杀信号, 线程终止标志, KillFlag, ForceStopSignal

**JobTenantMode (多租户调度隔离模态)**:
定义受管定时任务在 SaaS 多租户架构下的执行隔离策略：`IGNORE`（忽略租户全局运行）、`PARAM`（指定入参租户运行）、`ITERATE`（全租户轮询隔离运行）。
_Avoid_: 租户类型, 隔离级别, TenantType, TenantLevel

**TenantProvider (有效租户发现 SPI)**:
当任务配置为 `ITERATE` 全租户轮询模式时，向调度引擎提供当前系统全部有效租户 ID 列表的扩展点接口。
_Avoid_: 租户仓储, 租户服务, TenantService, TenantRepository

**AntiStormJobAlertAggregator (三阶告警防风暴聚合器)**:
高频任务持续失败时，实施“首次即刻通知、滑动静默窗口期内聚合错误计数、自愈闭环发送恢复通知”的三阶告警抑制与自愈管理设施，对 `FAILED`/`TIMEOUT` 主桶与 `#SLOW`、`#LOCK_RENEW` 预警桶实施物理隔离防止假恢复与误压制，并依托 `JobAlertStateStore` 在有界单机内存与多副本 Redis 共享态间自适应切换。
_Avoid_: 告警拦截器, 限流器, AlertFilter, AlertLimiter

**JobAlertStateStore (任务防风暴告警状态存储 SPI)**:
持久化或托管防风暴告警聚合状态的扩展点，支持纯本地内存兜底与原生 Redis 共享状态，并在底层故障时 Fail-Open 降级本地计数以避免漏报。
_Avoid_: 告警缓存, 报警仓库, AlertCache, AlertStateDAO

**RedisJobClusterLockProvider (Redis 轻量集群互斥锁提供者)**:
基于 Spring 原生 `StringRedisTemplate` 与原子 Lua 脚本实现的低延迟轻量集群互斥锁，支持租约超时自动防死锁与属主防误删防卫。
_Avoid_: Redisson锁, Redis加锁器, RedisLocker, LockService

**JdbcJobClusterLockProvider (JDBC 轻量集群互斥锁提供者)**:
基于 Spring 原生 `JdbcTemplate` 与纯 ANSI 极简锁表实现的无 Redis 集群互斥锁提供者，所有锁 SQL 在 `PROPAGATION_REQUIRES_NEW` 独立事务内使用 UTC 时间戳执行，支持 `lock_owner ≤ 128` 保尾截断、超长键 SHA-256 折叠为 200 字符与严格表名正则校验（仅在显式指定 `JDBC` 驱动时装配）。
_Avoid_: 数据库锁表服务, ShedLockAdapter, DbLocker, TableLockService

**ClusterLockAutoRenew (集群锁看门狗自动续期)**:
持锁长任务运行期间由调度器按租约三分之一间隔定期调用 `renew` 续命、任务结束确定性清理并受最大续期总时长保护防僵尸占锁的守护机制。
_Avoid_: 锁续命线程, 看门狗线程, LockDaemon, WatchdogThread

**JobClusterLockRenewFailedEvent (集群锁续期失败领域事件)**:
集群互斥锁看门狗在任务执行过程中续期返回失败或发生底层存储异常时发布的 Spring 领域事件，用于驱动告警与可观测性度量。
_Avoid_: 丢锁异常事件, 锁超时通知, LockLostNotice, RenewErrorEvent

**LocalJobMetricsBinder (Micrometer 云原生指标采集器)**:
将受管定时任务的执行次数与耗时直方图（`ateng.job.local.execution`）、严格白名单丢弃计数（`ateng.job.local.discarded`，含 `WORKER_POOL_SATURATED`）、软慢任务预警（`ateng.job.local.slow`）、重试计数（`ateng.job.local.retry`）、活跃执行与已注册任务数（`active`/`registered`）、集群锁异常/续期失锁及集群动态同步等低基数指标桥接导出至 Micrometer 与 Prometheus 的监控采集设施。
_Avoid_: 监控打点器, 指标统计, MetricsCollector, JobTracker

**LocalJobInterceptor (任务执行切面责任链拦截器 SPI)**:
为受管定时任务提供前置准入判定（`preHandle`）、执行后置处理（`postHandle`）与终态逆序清理（`afterCompletion`）的三阶段切面扩展点，支持维护窗口静默阻断、节点灰度过滤与全局审计。
_Avoid_: 任务过滤器, 调度钩子, JobFilter, ScheduleHook, TaskAspect

**LocalJobTimeoutFallbackHandler (任务超时降级补偿处理器 SPI)**:
当受管定时任务触发硬超时强中断且未声明方法级 `fallbackMethod`（或方法级降级委托兜底）时，由调度引擎触发的全局补偿降级扩展点，负责资源释放、状态回滚或返回降级结果产物。
_Avoid_: 超时回调, 降级工具, TimeoutCallback, FallbackHelper, OvertimeHandler

**LocalJobClusterSyncProvider (轻量集群动态同步 SPI)**:
负责在多节点部署下广播与订阅受管任务生命周期及周期变更事件、并在远端节点触发纯本地应用路径的轻量扩展点接口。
_Avoid_: 广播器, 同步器, SyncBus, ClusterBroadcaster

**RedisLocalJobClusterSyncProvider (Redis Pub/Sub 集群同步提供者)**:
基于 Spring 原生 `StringRedisTemplate` 与 `RedisMessageListenerContainer` 实现的零 Redisson 依赖集群同步提供者，内置节点自过滤与异常隔离。
_Avoid_: Redis广播器, Redisson同步器, PubSubSyncer, RedisSyncService

**NoopLocalJobClusterSyncProvider (空实现集群同步提供者)**:
单机部署、未开启集群同步或缺失 Redis 依赖时自动装配的零开销空操作同步提供者。
_Avoid_: 假同步器, 占位同步, MockSync, DummySyncProvider

**LocalJobSyncMessage (集群同步事件消息)**:
在集群节点间传递的受管任务动态变更协议载荷，携带来源节点标识、事件类型、任务名称、周期参数与事件时间戳。
_Avoid_: 同步报文, 广播DTO, SyncPayload, ClusterEventDTO

**LocalJobSyncEventType (集群同步事件类型)**:
标识集群动态同步广播语义的离散枚举，涵盖 `PAUSE`、`RESUME`、`UPDATE_CRON`、`UPDATE_FIXED_RATE`、`UPDATE_FIXED_DELAY`、`REMOVE`、`RELOAD` 与 `INTERRUPT`。
_Avoid_: 同步动作, 广播类型, SyncAction, BroadcastType

**ClusterSyncType (集群同步驱动类型)**:
定义集群动态同步自动装配模式的枚举：`AUTO`（自动探测 Redis 并降级空实现）、`REDIS`（强制 Redis 且缺依赖启动期快速失败）、`NONE`（强制关闭同步）。
_Avoid_: 同步模式, 驱动类型, SyncMode, SyncDriver

**LocalJobDynamicReloadHandler (动态任务重建回调 SPI)**:
响应显式 `RELOAD` 触发或集群广播、按任务名重新装配任务定义与执行处理器的声明式回调扩展点。
_Avoid_: 重载监听器, 任务工厂, ReloadCallback, JobRebuilder

**LocalJobRegistration (动态任务注册值对象)**:
封装 `JobDefinition` 与 `JobHandler` 的不可变注册载体，用于 `LocalJobDynamicReloadHandler` 向注册表原子交付待注册或待替换的任务定义。
_Avoid_: 注册对象, 任务包装, RegistrationDTO, JobPair

**LocalJobRuntimeInfo (任务引擎节点运行态快照)**:
汇总当前调度实例统一 `nodeId`、`namespace`、生效 `zone`、集群锁驱动名称与续期开关、集群同步驱动运行态及 Worker 执行模式等信息的不可变自省视图对象。
_Avoid_: 集群状态DTO, 节点信息Entity, RuntimeDTO, EngineStatusBean

**ClusterLockFailurePolicy (集群锁存储异常容错策略)**:
定义集群互斥锁底层存储发生连接或执行异常时的调度处置策略：`FAIL_CLOSED`（默认跳过执行并触发失败告警）与 `FAIL_OPEN`（记录故障指标后放行本地执行）。
_Avoid_: 锁降级模式, 异常处理策略, LockErrorMode, LockFallbackPolicy

**LocalJobScheduleController (任务调度触发控制器)**:
暴露于 `/sample/job-local/schedule` 的领域控制器，负责受管定时任务的手动即时触发、带参归档校验触发、SaaS 多租户并发轮询触发、超时同 Bean 与全局 SPI 降级补偿触发及集群互斥抢锁触发。
_Avoid_: 调度接口, 触发器, TriggerController, FireAPI

**LocalJobManageController (任务生命周期管控控制器)**:
暴露于 `/sample/job-local/manage` 的领域控制器，负责受管定时任务的暂停、恢复、Cron/频率/延迟周期动态重置、运行时编程式注册注销及发版维护窗口拦截器动态开关。
_Avoid_: 管理接口, 控制器API, AdminController, TaskManagerAPI

**LocalJobAuditController (任务状态巡检与审计控制器)**:
暴露于 `/sample/job-local/audit` 的领域控制器，负责全量受管任务清单巡检、单任务运行详情与集群锁持有状态探测查询、执行历史审计日志检索、Cron 未来时序预演与过期日志滚动清理。
_Avoid_: 审计接口, 日志控制器, LogController, QueryAPI

**JobDynamicRegisterRequest (动态任务注册请求契约)**:
承载运行时编程式动态注入新定时任务的入参模型，内聚任务名、描述、Cron 表达式、固定频率或固定延迟等参数并提供 JSR-303 Fail-Fast 校验。
_Avoid_: 注册参数, 新建任务DTO, RegisterParam, NewJobDTO

**JobCronUpdateRequest (Cron 表达式动态更新请求契约)**:
承载运行时动态修改指定受管任务 Cron 调度周期的入参模型，支持标准 6 位 Cron 校验与 Fail-Fast 防卫。
_Avoid_: 修改Cron参数, 更新表达式DTO, CronParam, UpdateCronDTO

**JobRateUpdateRequest (固定频率周期更新请求契约)**:
承载运行时动态调整固定频率 (FixedRate) 任务调度周期的入参模型，支持 Spring 格式时间间隔文本校验。
_Avoid_: 频率参数, 间隔DTO, RateParam, UpdateRateDTO

**JobDelayUpdateRequest (固定延迟周期更新请求契约)**:
承载运行时动态调整固定延迟 (FixedDelay) 任务调度周期的入参模型，支持 Spring 格式时间间隔文本校验。
_Avoid_: 延迟参数, 延后DTO, DelayParam, UpdateDelayDTO

**ArchivingJobParam (带参归档任务入参契约)**:
承载业务归档任务强类型参数的传输对象，支持业务表名与保留天数校验，与底层领域实体绝对解耦。
_Avoid_: 归档参数, 业务入参, ArchivingDTO, TableParam

**CronPreviewRequest (Cron 表达式预演请求契约)**:
承载 Cron 表达式合法性校验与未来时钟触发点计算的入参模型，包含待预演 Cron 文本与预演次数。
_Avoid_: 预演参数, 校验入参, PreviewParam, CheckCronDTO

**JobResultVO (任务执行结果展示模型)**:
向 Web 边界交付的强类型任务单次执行结果视图对象，内聚成功状态、业务摘要文案与执行耗时，彻底杜绝内部实体泄漏。
_Avoid_: 结果VO, 执行结果对象, ResultView, JobResponse

**JobInfoVO (受管任务元数据与状态展示模型)**:
向 Web 边界交付的受管定时任务全生命周期大盘概览视图对象，包含任务名、状态、触发类型、下次计划触发时间（`nextExecutionTime`）、集群锁最小持有期（`clusterLockMinHoldTime`）、降级补偿方法（`fallbackMethod`）、多租户并发度（`tenantConcurrency`）与最近结果摘要。
_Avoid_: 任务VO, 详情模型, TaskView, JobSummaryVO

**SampleMaintenanceInterceptor (发版维护窗口切面拦截器样例)**:
Sample 工程中基于 `LocalJobInterceptor` 实现的发版维护守卫，演示通过运维端点动态开关拦截窗口、拒绝新调度并触发 `INTERCEPTOR_REJECTED` 审计清理。
_Avoid_: 维护过滤器, 拦截样例, MaintenanceFilter, DemoInterceptor

**PaymentReconcileFallbackScenarioJob (支付对账超时降级场景任务)**:
Sample 工程中演示 `@LocalJob(timeout = "...", fallbackMethod = "...")` 硬超时熔断并自动切入 T+1 异步补账降级补偿的业务样例。
_Avoid_: 降级示例, 超时测试任务, FallbackDemo, TimeoutTestJob

**JobExecutionRecordVO (任务执行审计明细展示模型)**:
向 Web 边界交付的单次调度审计日志视图对象，包含记录 ID、MDC traceId、触发源、耗时、重试次数及有界审计日志列表。
_Avoid_: 审计VO, 日志视图, RecordView, AuditDetailVO

**CronPreviewVO (Cron 预演时钟点展示模型)**:
向 Web 边界交付的 Cron 校验结果与未来时钟触发序列视图对象，包含表达式有效性标识与未来 Instant 时间列表。
_Avoid_: 预演VO, 计算结果模型, PreviewResult, CronTimesVO

**DualModeScheduleEnvironment (双模联调环境体系)**:
兼顾 CI 离线自洽与真实外部中间件直连的测试运行模态：默认使用 LOCAL 本地防重锁或内存环境免外部依赖，本地联调通过 application-local.yml 激活真实 Redis 轻量集群锁。
_Avoid_: 双环境, 本地远程模式, TwoModes, DualProfile

**SampleDynamicReportReloadHandler (动态报表任务重建处理器样例)**:
Sample 工程中基于 `LocalJobDynamicReloadHandler` SPI 实现的内存动态规则装配器，演示按需触发 `RELOAD` 完成任务首次上线、Cron 热替换与返空同步下线。
_Avoid_: 动态回调样例, 热加载器, ReloadDemo, DynamicJobFactory

**ClusterSyncStatusVO (集群同步运行态视图模型)**:
向 Web 边界只读交付当前集群动态同步启用状态（`enabled`）、驱动类型（`provider`）、Pub/Sub 主题（`topic`）与节点标识（`nodeId`）的视图对象。
_Avoid_: 同步状态DTO, 集群信息Entity, SyncStatusDTO, ClusterSyncEntity
