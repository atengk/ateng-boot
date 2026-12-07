# LocalJob 单机定时任务与轻量调度底座

面向单机定时调度与轻量分布式集群防重的生产级调度基础设施，坚持纯原生无重依赖哲学，基于 Spring `ThreadPoolTaskScheduler` 与受管异步 Worker 线程池提供声明式 `@LocalJob` 注解与对称编程式门面 `LocalJobTemplate`、四阶重叠并发防卫策略（`OverlappingStrategy`）、硬超时熔断与两级降级补偿（`fallbackMethod` / `LocalJobTimeoutFallbackHandler`）、指数退避重试、三阶段切面责任链拦截器（`LocalJobInterceptor`）、SaaS 多租户全模态与信号量受管并发遍历（`JobTenantMode`）、32 位无锁 MDC `traceId` 全链路追踪与入参上下文覆写安全防护、固定 64 条带任务级 `ReentrantLock` 生命周期串行化、两级配置全量在线可调字段防覆写仲裁与全 `ReentrantLock` 有界环形淘汰防 OOM（`JobLogStorageProvider`，含写入路径清理 CAS 频控、抢锁噪声免落盘与单行日志截断）、防死锁租约及防时钟漂移最小持有轻量集群互斥锁（`JobClusterLockProvider`，含 `REDIS` 锁启动期 Fail-Fast 与 `ClusterLockFailurePolicy` 异常治理）、轻量 Redis Pub/Sub 集群动态同步 SPI（`LocalJobClusterSyncProvider` / `LocalJobDynamicReloadHandler`）、`SmartLifecycle` 优雅停机排空、`/actuator/localjobs` 运维管控端点、Spring 领域事件总线及群机器人防风暴告警桥接设施。

## Language

**LocalJob (单机受管定时任务)**:
由 `@LocalJob` 声明或由 `LocalJobTemplate` 动态注册的受管定时调度任务单元，具备独立的生命周期状态、并发防卫与监控审计机制。
_Avoid_: 定时器, 后台线程, 轮询器, Timer, WorkerThread, CronTask

**LocalJobTemplate (定时任务操作门面)**:
为应用提供对受管定时任务动态增删、启停、周期变更、按需重建与集群同步广播（`reload`）、手动触发及状态巡检的统一对称操作门面。
_Avoid_: 任务管理器, 调度中心, JobManager, SchedulerCenter

**ScheduledJobTask (受管调度任务实例)**:
单机任务在运行时的受管执行包装类，内聚重叠并发锁、Worker 执行池调度、超时强中断、指数退避重试、MDC 注入与领域事件广播。
_Avoid_: 运行线程, 任务封装, Runner, TaskWrapper

**JobContext (任务执行上下文)**:
注入到任务执行方法内部的运行时上下文句柄，提供当前调度的 `traceId`、`jobName`、`fireTime`、自定义入参及结构化日志追加能力（`log(...)`）。
_Avoid_: 全局环境, 线程变量, TaskEnv, ThreadLocalContext

**JobResult (任务执行结果产物)**:
承载任务执行成功/失败状态、人读业务摘要信息与业务产物载荷数据的强类型执行结果模型。
_Avoid_: 响应对象, 结果报文, ResultVO, TaskOutput

**JobExecutionRecord (任务执行审计记录)**:
记录单次任务调度的全局唯一记录 ID、链路追踪 `traceId`、触发方式、启动与完成时间、执行耗时、最终状态、重试次数及执行日志列表的历史模型。
_Avoid_: 日志实体, 执行历史, HistoryLog, TaskRecord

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
在多实例或多 Pod 部署环境下，协调同一任务仅由单一节点获得执行权的互斥锁抽象，支持抢锁安全跳过与租约自动防死锁。
_Avoid_: 分布式锁, Redis锁, DistributedLock, RedissonLock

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
暴露于 `/actuator/localjobs` 的 Spring Boot Actuator 运维端点，提供标准化 HTTP 接口进行全量巡检（含只读 `clusterSync` 运行态摘要）、单任务详情查询、手动即时触发、暂停、恢复及 `reload` 动态重建。
_Avoid_: 运维接口, 控制台API, OpsController, AdminAPI

**JobTenantMode (多租户调度隔离模态)**:
定义受管定时任务在 SaaS 多租户架构下的执行隔离策略：`IGNORE`（忽略租户全局运行）、`PARAM`（指定入参租户运行）、`ITERATE`（全租户轮询隔离运行）。
_Avoid_: 租户类型, 隔离级别, TenantType, TenantLevel

**TenantProvider (有效租户发现 SPI)**:
当任务配置为 `ITERATE` 全租户轮询模式时，向调度引擎提供当前系统全部有效租户 ID 列表的扩展点接口。
_Avoid_: 租户仓储, 租户服务, TenantService, TenantRepository

**AntiStormJobAlertAggregator (三阶告警防风暴聚合器)**:
高频任务持续失败时，实施“首次即刻通知、滑动静默窗口期内聚合错误计数、自愈闭环发送恢复通知”的三阶告警抑制与自愈管理设施。
_Avoid_: 告警拦截器, 限流器, AlertFilter, AlertLimiter

**RedisJobClusterLockProvider (Redis 轻量集群互斥锁提供者)**:
基于 Spring 原生 `StringRedisTemplate` 与原子 Lua 脚本实现的低延迟轻量集群互斥锁，支持租约超时自动防死锁与属主防误删防卫。
_Avoid_: Redisson锁, Redis加锁器, RedisLocker, LockService

**LocalJobMetricsBinder (Micrometer 云原生指标采集器)**:
将受管定时任务的执行次数、成功失败状态、耗时直方图（P95/P99）、并发丢弃、活跃执行、集群锁存储异常（`ateng.job.local.cluster.lock.error`）与集群动态同步（`ateng.job.local.cluster.sync`）等低基数指标桥接导出至 Micrometer 与 Prometheus 的监控采集设施。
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
标识集群动态同步广播语义的离散枚举，涵盖 `PAUSE`、`RESUME`、`UPDATE_CRON`、`UPDATE_FIXED_RATE`、`UPDATE_FIXED_DELAY`、`REMOVE` 与 `RELOAD`。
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
