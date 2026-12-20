# ateng-boot-job-xxl 分布式任务调度增强基础设施 Starter

> 面向生产级分布式环境的 XXL-Job 分布式任务调度增强基础设施 Starter，坚持纯原生、零臃肿依赖与显式强类型契约设计。提供方法级 `@AtengXxlJob` 生产增强注解、三阶平滑停机排空状态机（`registryRemove` -> 轮询排空 -> Netty 销毁）、本地硬超时强中断看门狗与两级降级补偿机制（同 Bean 就地补偿 + `JobTimeoutFallbackHandler` 全局 SPI）、任务执行切面责任链拦截器 SPI（`XxlJobInterceptor` 优雅拦截跳过防告警风暴）、节点级任务运行时治理总线（`JobRuntimeGovernor` 内存动态静默与恢复）、SLF4J 动态日志双写镜像（`XxlJobLogbackAppenderRegistrar`）、四维全链路上下文与租户透传（MDC `traceId` / 操作人 / 租户模式）、大数据游标流式分片防 OOM 模板（`XxlShardingBatchTemplate`，含 `FailedBatch<T>` 失败切片收集与进度打卡）、多租户隔离与受管并发遍历模板（`TenantJobTemplate.executeForEachTenantParallel` 信号量背压并发）、官方 3.x OpenAPI 容灾门面（`XxlJobAdminTemplate`）、告警风暴抑制三阶状态机（首发告警 / 聚合摘要 / 故障自愈）、Spring Boot Actuator 运维管控端点（`/actuator/xxljobs`）、健康探针（`/actuator/health`）、Micrometer 监控度量（`ateng.job.xxl.execution`）及脱网极速调试门面（`XxlJobTestHelper` 支持 POJO 自动序列化绑定与 JSR-303 防卫）。

---

## 0. 特性与公共 API 全景速查矩阵 (Feature & API Panorama Matrix)

| 特性分类 | 特性名称 | 核心门面 / 注解 / SPI | 关键配置项 (`ateng.boot.job.xxl.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (*Test / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **声明式增强** | 增强任务注解（支持独立单注解注册） | `@AtengXxlJob` | `enabled`<br>`context-aspect-enabled` | 支持单独标注或与 `@XxlJob` 双标使用（`init`/`destroy` 与缺省方法名回退），按需织入四维上下文、重试与超时补偿 | `AtengXxlJobSpringExecutorRegistrationTest` / `PaymentCallbackRetryJobHandler` |
| **声明式增强** | 任务标识名称与生命周期 | `@AtengXxlJob.value`<br>`init` / `destroy` | - | `String value()` / `init()` / `destroy()`（同时标注 `@XxlJob` 时优先取 `@XxlJob.value()`，留空回退方法名） | `AtengXxlJobSpringExecutorRegistrationTest` / `PaymentCallbackRetryJobHandler` |
| **声明式增强** | 本地硬超时阈值 | `@AtengXxlJob.timeout` | `default-job-timeout` | `String timeout()`，声明式本地硬超时字符串（如 `200ms`、`30s`），约束包含重试在内的整次调度生命周期 | `LocalWatchdogTest` / `XxlJobRetryIntegrationTest` / `HistoryDataArchiveJobHandler` |
| **声明式增强** | 方法级本地退避重试 | `@AtengXxlJob.retryCount`<br>`retryInterval` | `default-job-timeout` | `int retryCount()`（默认 0）与 `String retryInterval()`（默认 `1s`），仅对非致命瞬态异常退避重试，JSR-303/`Error`/`TimeoutException`/看门狗超时零重试 | `XxlJobRetryIntegrationTest` / `PaymentCallbackRetryJobHandler` |
| **声明式增强** | 多租户隔离模式 | `@AtengXxlJob.tenantMode` | - | `JobTenantMode tenantMode()`，支持 `IGNORE`（忽略租户）、`PARAM`（入参绑定）、`ITERATE`（全租户遍历） | `XxlJobContextAspectTest` / `TenantJobHandler` |
| **声明式增强** | 超时降级补偿方法 | `@AtengXxlJob.fallback` | - | `String fallback()`，指定同 Bean 降级补偿方法名，任务超时中断后就地异步触发补偿逻辑 | `LocalWatchdogTest` / `HistoryDataArchiveJobHandler` |
| **声明式增强** | 方法级告警开关 | `@AtengXxlJob.alertEnabled` | `alert-enabled` | `boolean alertEnabled()`，方法级精细化静音开关，默认 true | `XxlJobAlertAggregatorTest` / `OrderReconciliationJobHandler` |
| **声明式增强** | 方法级失败抑制阈值 | `@AtengXxlJob.alertSuppressThreshold` | `alert-suppress-threshold` | `int alertSuppressThreshold()`，方法级连续失败告警触发阈值（-1 表示继承全局配置） | `XxlJobAlertAggregatorTest` / `OrderReconciliationJobHandler` |
| **参数防卫校验** | JSR-303 快速失败 | 方法形参声明 `@Valid` | - | 切面自动将调度 JSON 入参反序列化为形参强类型 DTO 并执行 JSR-303 防卫与 Fail-Fast 阻断 | `XxlJobContextAspectTest` / `ParamValidationJobHandler` |
| **参数防卫校验** | 入参上下文安全防卫 | `XxlJobContextAspect.sanitizeContextValue` | `allow-context-override-from-params`<br>`allow-trace-id-from-params`<br>`allow-user-id-from-params`<br>`allow-tenant-id-from-params`<br>`allow-bare-tenant-param` | 默认禁止入参覆写 `userId` 及将裸字符串误吞为 `tenantId`，并严格过滤 `\r`/`\n` CRLF 与 `"null"`/`"undefined"` 字面量 | `XxlJobContextAspectTest` / `SampleJobXxlIntegrationTest` |
| **切面拦截责任链** | 任务执行切面拦截器 SPI | `XxlJobInterceptor` | - | 三阶段切面扩展点：`preHandle`、`postHandle`、`afterCompletion`，支持企业级灰度与审计 | `XxlJobInterceptorIntegrationTest` / `CanaryAuditJobInterceptor` |
| **切面拦截责任链** | 灰度跳过优雅终止 | `XxlJobInterceptor.preHandle` | - | `boolean preHandle(XxlJobExecutionContext context)`，返回 false 时优雅终止并返回 200 SUCCESS 防告警风暴 | `XxlJobInterceptorIntegrationTest` / `CanaryAuditJobInterceptor` |
| **切面拦截责任链** | 任务执行后置处理 | `XxlJobInterceptor.postHandle` | - | `void postHandle(XxlJobExecutionContext context, Object result)`，任务成功执行后调用 | `XxlJobInterceptorIntegrationTest` / `CanaryAuditJobInterceptor` |
| **切面拦截责任链** | 任务完成终态清理 | `XxlJobInterceptor.afterCompletion` | - | `void afterCompletion(XxlJobExecutionContext context, Throwable throwable)`，在 finally 块逆序触发终态归档 | `XxlJobInterceptorIntegrationTest` / `CanaryAuditJobInterceptor` |
| **切面拦截责任链** | 执行上下文全量元数据 | `XxlJobExecutionContext` | - | 跨三阶段透传 `getJobId()`、`getLogId()`、`getJobHandler()`、`getShardIndex()`、`getShardTotal()`、`getJobParam()`、`getTargetMethod()`、`getTraceId()`、`getTenantId()` 与 `attributes` | `XxlJobInterceptorIntegrationTest` / `CanaryAuditJobInterceptor` |
| **运行时治理** | 节点级任务治理总线 | `JobRuntimeGovernor` | - | 内存单例总线，支持在单个节点维度对特定任务实施临时静默与恢复，随 Pod 重启自复位 | `JobRuntimeGovernorTest` / `XxlJobGovernorController` |
| **运行时治理** | 暂停任务处理器 | `JobRuntimeGovernor.pause` | - | `void pause(String handler)`，将指定任务加入内存静默名单，被调度触发时直接旁路跳过 | `JobRuntimeGovernorTest` / `XxlJobGovernorController` |
| **运行时治理** | 恢复任务处理器 | `JobRuntimeGovernor.resume` | - | `void resume(String handler)`，将指定任务移出静默名单，恢复正常调度执行 | `JobRuntimeGovernorTest` / `XxlJobGovernorController` |
| **运行时治理** | 静默状态判定与列表 | `JobRuntimeGovernor.isPaused` | - | `boolean isPaused(String handler)` 与 `Set<String> getPausedHandlers()` 查询当前节点静默清单 | `JobRuntimeGovernorTest` / `XxlJobGovernorController` |
| **超时降级补偿** | 本地硬超时守护时间轮 | `LocalWatchdog` | `default-job-timeout` | 基于 Netty `HashedWheelTimer` 与受管线程工厂，透传调度 `XxlJobContext` 写入红字超时日志、强行中断工作线程并广播 `JobTimeoutEvent` | `LocalWatchdogTest` / `HistoryDataArchiveJobHandler` |
| **超时降级补偿** | 全局超时降级处理器 SPI | `JobTimeoutFallbackHandler` | - | `void onTimeout(JobExecutionMetadata metadata, Duration elapsed)`，全局超时异步补偿回调 | `LocalWatchdogTest` / `HistoryDataArchiveJobHandler` |
| **超时降级补偿** | 任务超时领域事件 | `JobTimeoutEvent` | - | Spring 领域事件，携带 `jobId`、`jobHandler`、`timeout`、`elapsed` 耗时元数据 | `LocalWatchdogTest` |
| **分片流式批处理** | 无状态策略派生视图 | `XxlShardingBatchTemplate` | `batch-size`<br>`progress-log-interval` | `withFailFast(boolean)` / `withProgressLogInterval(int)` 返回不可变派生视图，零单例串扰 | `BatchFailureHandlerIntegrationTest` / `ShardingBatchJobHandler` |
| **分片流式批处理** | 失败切片回调 SPI | `BatchFailureHandler<T>` | - | `@FunctionalInterface extends Consumer<FailedBatch<T>>`，`onFailure(FailedBatch)` 支持全局 Spring Bean 自动装配与“显式优先、全局兜底”两级仲裁 | `BatchFailureHandlerIntegrationTest` / `DeadLetterBatchFailureHandler` |
| **分片流式批处理** | 步长流式顺序消费 | `XxlShardingBatchTemplate` | `batch-size` | `executeStep(initialId, batchSize, queryFunc, idExtractor, consumer, failureHandler)` 游标拉取 | `XxlShardingBatchTemplateTest` / `ShardingBatchJobHandler` |
| **分片流式批处理** | 步长逐条流式消费 | `XxlShardingBatchTemplate` | `batch-size` | `executeStepForEach(initialId, batchSize, queryFunc, idExtractor, itemConsumer, failureHandler)` | `XxlShardingBatchTemplateTest` |
| **分片流式批处理** | 分片智能过滤流式消费 | `XxlShardingBatchTemplate` | `batch-size` | `executeShardedStep(sharding, initialId, batchSize, queryFunc, idExtractor, consumer, failureHandler)` | `XxlShardingBatchTemplateTest` / `ShardingBatchJobHandler` |
| **分片流式批处理** | 步长受管并发消费 | `XxlShardingBatchTemplate` | `batch-max-concurrency` | `executeStepParallel(...)` 基于 `ReentrantLock` 与信号量背压并发消费，透传四维上下文与死信收集 | `BatchFailureHandlerIntegrationTest` / `XxlShardingBatchTemplateTest` |
| **分片流式批处理** | 分片广播受管并发消费 | `XxlShardingBatchTemplate` | `batch-max-concurrency` | `executeShardedStepParallel(...)` 广播分片智能切片 + 受管线程池并发消费 + `BatchFailureHandler` SPI | `BatchFailureHandlerIntegrationTest` / `ShardingBatchJobHandler` |
| **分片流式批处理** | 失败切片死信模型 | `FailedBatch<T>` | - | 封装 `items`（失败明细）、`batchIndex`、`cursorId`、`cause`，供补偿回调持久化死信 | `XxlShardingBatchTemplateTest` / `XxlJobDeadLetterController` |
| **分片流式批处理** | 执行结果统计模型 | `BatchExecutionResult` | - | 封装总数、成功数、失败数、批次数、耗时与有界失败集合（`MAX_FAILED_ITEMS=1000` 截断防 OOM） | `XxlShardingBatchTemplateTest` / `ShardingBatchJobHandler` |
| **分片流式批处理** | 实时流式进度打卡 | `XxlShardingBatchTemplate` | `progress-log-interval` | 定期输出结构化进度日志（默认每 5000 条输出一次已推进总数与耗时），消除长任务盲盒 | `XxlShardingBatchTemplateTest` / `ShardingBatchJobHandler` |
| **多租户遍历** | 顺序多租户隔离遍历 | `TenantJobTemplate` | - | `executeForEachTenant(action)`，在独立租户沙箱中流式遍历各租户执行，杜绝数据串写 | `TenantJobTemplateTest` / `TenantJobHandler` |
| **多租户遍历** | 受管并发多租户遍历 | `TenantJobTemplate` | `batch-max-concurrency` | `executeForEachTenantParallel(action)`，基于信号量背压、`ReentrantLock` 与受管线程池并发遍历 | `TenantJobTemplateTest` / `TenantJobHandler` |
| **多租户遍历** | 租户列表提供者 SPI | `TenantListProvider` | - | `List<String> getTenantIds()`，供业务系统注册有效租户提供者，配合模板遍历 | `TenantJobTemplateTest` / `TenantJobHandler` |
| **ORM 流式扩展** | MyBatis-Plus 游标批处理 | `XxlMyBatisStreamingTemplate` | - | `executeStreaming(...)` / `executeStreamingParallel(...)`、协变 `withFailFast`/`withProgressLogInterval` 与 `BatchFailureHandler` SPI | `BatchFailureHandlerIntegrationTest` / `XxlShardingBatchTemplateTest` |
| **OpenAPI 门面** | 调度任务生命周期管理 | `XxlJobAdminTemplate` | `admin-addresses`<br>`access-token` | `addJob`、`updateJob`、`startJob`、`stopJob`、`removeJob`、`triggerJob`，支持集群多节点故障转移 | `XxlJobAdminTemplateTest` / `XxlJobAdminController` |
| **脱网极速调试** | 脱网单测手动触发 | `XxlJobTestHelper` | - | `trigger(handler, paramObject, shardIndex, shardTotal, tenantId)`，支持 POJO 自动序列化与 JSR-303 防卫 | `XxlJobTestHelperTest` / `XxlJobTriggerController` |
| **运维端点** | 全量 Handler 状态清单 | `XxlJobEndpoint` | `enabled`<br>`admin-addresses`<br>`endpoint-enabled`<br>`endpoint-write-enabled` | `GET /actuator/xxljobs`，列出已注册的 JobHandler 概览、执行器端口、元数据、静默状态及 `writeEnabled` 写操作开关 | `XxlJobEndpointTest` / `SampleJobXxlIntegrationTest` |
| **运维端点** | 单 Handler 详情与诊断 | `XxlJobEndpoint` | `enabled`<br>`admin-addresses`<br>`endpoint-enabled` | `GET /actuator/xxljobs/{handler}`，查询指定 Handler 的反射元数据、目标类与当前静默状态 | `XxlJobEndpointTest` / `SampleJobXxlIntegrationTest` |
| **运维端点** | 动态节点治理操作 | `XxlJobEndpoint` | `endpoint-write-enabled` | `POST /actuator/xxljobs/{handler}/pause` 与 `/resume`；默认写保护拒绝，开启后支持在线暂停与恢复单节点任务 | `XxlJobEndpointTest` / `XxlJobGovernorController` |
| **运维端点** | 动态脱网运维触发 | `XxlJobEndpoint` | `endpoint-write-enabled` | `POST /actuator/xxljobs/{handler}`；默认写保护返回 `FORBIDDEN`，开启后允许传参在线手动触发 | `XxlJobEndpointTest` / `SampleJobXxlIntegrationTest` |
| **执行器加固** | 生产增强执行器与 GLUE 禁用 | `AtengXxlJobSpringExecutor` | `admin-addresses`<br>`appname`<br>`port`<br>`ip`<br>`address`<br>`glue-enabled` | 继承官方执行器，装配三阶停机排空、CIDR 防火墙、端口顺延自愈、默认禁用 GLUE 远程代码执行与静态反射契约自检 `getMissingReflectionBindings()` | `AtengXxlJobSpringExecutorRegistrationTest` / `SampleJobXxlApplication` |
| **执行器加固** | 优雅停机状态机 | `AtengXxlJobSpringExecutor.stop()` | `drain-timeout` | 阶段一主动注销（`registryRemove`）-> 阶段二轮询排空 -> 阶段三物理销毁 Netty | `AtengXxlJobSpringExecutorTest` |
| **内嵌通信服务** | 独立业务线程池定制 | `AtengEmbedServer` | `biz-thread-core-pool-size`<br>`biz-thread-max-pool-size`<br>`biz-thread-queue-capacity`<br>`biz-thread-keep-alive`<br>`biz-thread-allow-core-timeout` | 内嵌 Netty 通信服务端，默认提升业务池至 `core=16`/`max=200`/`queue=2000` 并开启核心线程回收，消除官方 `corePoolSize=0` 瓶颈 | `AtengEmbedServerTest` |
| **安全防火墙** | 入站 CIDR 白名单 | `XxlJobFirewallInboundHandler` | `cidr-whitelist` | 支持单个 IP 与 CIDR 掩码段（如 `192.168.0.0/16`），非白名单入站连接直接阻断 | `XxlJobFirewallInboundHandlerTest` / `AtengEmbedServerTest` |
| **安全防火墙** | 令牌防空鉴权 | `XxlJobFirewallInboundHandler` | `access-token`<br>`require-access-token` | 校验调度请求头中的 AccessToken，支持启动期未配置令牌时 Fail-Fast 快速拦截 | `AtengXxlJobSecurityE2ETest` / `AtengXxlJobAutoConfigurationTest` |
| **告警自愈** | 告警风暴抑制器 | `XxlJobAlertAggregator` | `alert-enabled`<br>`alert-suppress-duration`<br>`alert-suppress-threshold` | 聚合失败异常，首发立即告警 -> 抑制窗口内静默聚合为富文本摘要 -> 成功时自愈恢复 | `XxlJobAlertAggregatorTest` / `OrderReconciliationJobHandler` |
| **告警自愈** | 告警领域事件 | `XxlJobAlertEvent` | - | Spring 标准领域事件，携带 `alertType` (`INITIAL_FAILURE` / `FAILURE_SUMMARY` / `RECOVERY`)、`failureCount`、`throwable` | `XxlJobAlertAggregatorTest` / `SampleJobXxlIntegrationTest` |
| **健康探针** | 执行器健康状态检测 | `XxlJobHealthIndicator` | `enabled`<br>`admin-addresses` | 暴露于 `/actuator/health`，`admin-addresses` 缺省时不注册或运行时返回 `UP`（`status=BYPASSED`），有配置时探测执行器端口连通性 | `XxlJobActuatorAndMetricsTest` / `SampleJobXxlIntegrationTest` |
| **监控度量** | Micrometer 核心指标 | `XxlJobMetricsBinder` | `metrics-include-tenant-tag`<br>`metrics-max-cache-size` | 发布 `ateng.job.xxl.execution` Timer 指标；默认省略高基数 `tenant` 标签并采用 `ReentrantLock` 有界缓存与 `_overflow_` 桶防膨胀 | `XxlJobActuatorAndMetricsTest` / `SampleJobXxlIntegrationTest` |
| **日志镜像** | SLF4J 双写动态桥接 | `XxlJobLogbackAppenderRegistrar` | `log-mirror-enabled` | 自动向 Logback Root Logger 挂载动态 Appender，在调度线程将日志镜像至调度中心 | `XxlJobLogbackAppenderRegistrarTest` / `SystemWarmupJobHandler` |
| **日志治理** | 受管历史日志安全清理 | `AtengJobLogFileCleanHelper` | `log-path`<br>`log-retention-days` | 优先托管至外部 `TaskScheduler`/`ScheduledExecutorService`（停机仅取消自身任务不误关），缺省回退自持有 `ThreadPoolTaskScheduler` | `AtengJobLogFileCleanHelperTest` |
| **执行器注解对齐** | 注解元信息共享解析器 | `AtengXxlJobAnnotationHelper` | - | `resolveHandlerName`、`shouldRegisterAtengHandler`、`resolveLifecycleMethod` 统一扫描、测试与切面命名 | `AtengXxlJobSpringExecutorRegistrationTest` |
| **执行器调度器** | 业务工作线程池线程 | `AtengJobThread` | - | 取代官方裸 `new Thread(futureTask)`，托管业务异步执行与超时中断响应 | `AtengJobThreadTest` |
| **执行器加固** | 端口冲突顺延解析器 | `XxlJobPortResolver` | `port`<br>`port-detection-max-retry` | 绑定冲突时以步长 1 自动向上顺延探测空闲端口，防单机多实例启动冲突 | `XxlJobPortResolverTest` |
| **执行器加固** | 网卡/容器 IP 探测器 | `ContainerIpDetector` | `ip` | 过滤虚拟/回环网卡，精准识别物理网卡或容器 POD 真实可路由 IP | `ContainerIpDetectorTest` |
| **上下文传播** | 调度上下文异步全链路传播 | `XxlJobContextSnapshotProvider` | - | 实现 `AsyncContextSnapshotProvider` SPI，治理 `InheritableThreadLocal` 跨池浅拷贝污染 | `XxlJobContextSnapshotProviderTest` |
| **自动装配** | 模块自动装配入口与双条件守卫 | `AtengXxlJobAutoConfiguration`<br>`XxlJobConfiguredCondition`<br>`XxlJobAdminConfiguredCondition` | `enabled`<br>`admin-addresses` | 类级 `XxlJobConfiguredCondition` 实现零配置静默待命；仅显式配置 `enabled=true`（无 `admin-addresses`）时激活本地切面、模板与看门狗；`admin-addresses` 就绪后方激活执行器、Logback、探针与运维端点 | `AtengXxlJobAutoConfigurationTest` |

---

## 1. 模块定位与快速起步 (Quick Start)

### 1.1 核心痛点与生产级增强宣言

原生开源版 XXL-Job 在企业级微服务上云落地过程中，常见以下痛点：
- **发布停机杀任务引发脏数据**：默认停机策略直接关闭执行器 Netty，运行中的耗时长任务被硬杀，导致数据库与中间件数据不一致；
- **内网安全防御薄弱**：默认执行器端口直接向整个网络开放，缺乏入站网络白名单，容易受到伪造调度或端口扫描渗透；
- **失败重试导致告警风暴**：高频调度或分片任务连续失败时，产生数以千计的重复告警短信/邮件，淹没值班人员；
- **大数据量批处理易 OOM**：缺乏统一流式防 OOM 规范，一次性拉取海量数据极易造成 JVM 堆溢出或无界悬挂；
- **单节点异常无法热治理**：单个 Pod 偶发硬件故障或网络抖动时，无法在线静默该节点的任务，只能重启或摘除 Pod；
- **日志两头割裂**：开发者在业务代码中打 `log.info`，调度中心管理台却无法实时查看，必须手动调用 `XxlJobHelper.log` 双重维护。

`ateng-boot-job-xxl` 专为解决上述痛点而设计，提供 100% 原生、零臃肿的开箱即用加固能力。

### 1.2 Maven 坐标引入

在已导入 `ateng-boot-bom` 的工程中，无需声明版本号即可直接引入：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-job-xxl</artifactId>
</dependency>
```

若未统一导入 BOM，也可独立显式声明当前版本：

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-job-xxl</artifactId>
    <version>1.2.1</version>
</dependency>
```

### 1.3 最小起步配置 (`application.yml`)

```yaml
server:
  port: 8080

ateng:
  boot:
    job:
      xxl:
        enabled: true                                      # 是否启用执行器自动装配
        admin-addresses: http://127.0.0.1:8080/xxl-job-admin # 调度中心核心服务地址
        appname: xxl-job-sample-executor                   # 执行器应用标识
        access-token: default_token                        # 通信访问令牌
        port: 9999                                         # 执行器 Netty 通信端口 (支持冲突顺延自愈)
        log-path: ./logs/xxl-job/jobhandler                # 日志存储根目录
        log-retention-days: 7                              # 日志清理保留天数
        timeout: 30s                                       # RPC 通信超时阈值
        drain-timeout: 30s                                 # 平滑停机最大排空等待时长
        default-job-timeout: 1h                            # 默认看门狗硬超时阈值 (防无界挂起)
```

### 1.4 编写第一个声明式增强任务 (`SystemWarmupJobHandler`)

以下代码 100% 逆向提取自场景样例工程 [`ateng-boot-sample-job-xxl`](../ateng-boot-samples/ateng-boot-sample-job-xxl)：

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * 系统冷启动预热巡检与基础调度任务处理器
 */
@Component
public class SystemWarmupJobHandler {

    private static final Logger log = LoggerFactory.getLogger(SystemWarmupJobHandler.class);

    @XxlJob("systemWarmupJob")
    @AtengXxlJob(value = "systemWarmupJob", timeout = "5s")
    public void executeSystemWarmup() {
        String param = XxlJobHelper.getJobParam();
        String traceId = MDC.get("traceId");

        // 业务日志：通过 XxlJobLogbackAppenderRegistrar 自动实时镜像推送到调度中心
        log.info(">>>>>> [SystemWarmupJobHandler] 执行系统热点缓存预热与巡检, 入参: {}, traceId: {}", param, traceId);
        XxlJobHelper.log("执行器日志镜像已同步: traceId={}", traceId);

        XxlJobHelper.handleSuccess("系统预热巡检任务执行完毕，入参: " + param);
    }
}
```

---

## 2. 核心架构与设计不变量 (Architecture & Invariants)

### 2.1 三阶平滑停机排空状态机 (Graceful Shutdown State Machine)

当应用接收到停机信号（如 K8s SIGTERM 或 JVM Shutdown Hook）时，框架不会粗暴杀死正在运行的任务，而是执行确定性的三阶平滑停机排空流程：

```mermaid
sequenceDiagram
    autonumber
    participant JVM as Spring 容器 (ContextClosedEvent)
    participant Executor as AtengXxlJobSpringExecutor
    participant Admin as XXL-Job 调度中心
    participant Tasks as 活跃任务工作线程
    participant Netty as AtengEmbedServer (Netty)

    JVM->>Executor: 触发 stop() 生命周期销毁
    Note over Executor,Admin: 阶段一：主动注销
    Executor->>Admin: registryRemove(appname, address)
    Admin-->>Executor: 注销成功，停止向本节点派发新任务
    
    Note over Executor,Tasks: 阶段二：轮询排空
    loop 每 200ms 检查活跃任务数 (最大等待 drain-timeout=30s)
        Executor->>Tasks: 检测当前正在执行的任务数
        alt 活跃任务清零
            Tasks-->>Executor: activeCount == 0 (排空完毕)
        else 超过 drain-timeout
            Executor->>Tasks: 超时强制中断剩余线程 (硬看门狗兜底)
        end
    end

    Note over Executor,Netty: 阶段三：物理销毁
    Executor->>Netty: stop() 销毁 Netty 服务端通道并释放端口
    Executor-->>JVM: 停机完毕，无脏状态退出
```

### 2.2 入站 CIDR 白名单安全防火墙

`AtengEmbedServer` 在 Netty Channel 入站握手阶段执行前置网络防火墙校验：
1. **网络层 IP 匹配**：读取客户端对端 `InetSocketAddress`，与配置的 `ateng.boot.job.xxl.cidr-whitelist` 进行 CIDR 掩码匹配；若配置非空且不匹配，立即断开 Channel 连接；
2. **应用层 Token 鉴权**：校验 HTTP Header 中的 `XXL-JOB-ACCESS-TOKEN`；若启用 `require-access-token: true` 且未配 Token，应用启动阶段直接 Fail-Fast 拦截。

### 2.3 四维上下文透传与多租户隔离时序

每次调度请求进入切面后，框架自动生成无锁 MDC `traceId`，挂载操作人与租户沙箱，并在 `finally` 块中 100% 确保资源无泄漏清理：

```mermaid
flowchart TD
    A["调度请求到达"] --> B["XxlJobContextAspect 前置切面"]
    B --> C["注入无锁 32 位 MDC traceId"]
    B --> D{"解析 JobTenantMode"}
    D -->|IGNORE| E["标记 TenantContextHolder.setIgnoreTenant(true)"]
    D -->|PARAM| F["受控开关校验后提取并清洗 tenantId 注入 TenantContextHolder"]
    D -->|ITERATE| G["托管给 TenantJobTemplate 进行全租户沙箱遍历"]
    E & F & G --> H["挂载本地硬看门狗 LocalWatchdog 时间轮"]
    H --> I["执行业务任务方法"]
    I --> J["XxlJobContextAspect 后置 finally 清理"]
    J --> K["注销看门狗定时器"]
    J --> L["无条件清空 MDC traceId 与 Tenant 上下文"]
```

---

## 3. 声明式调度与强类型防御套件 (Declarative & Type-Safe)

### 3.1 `@AtengXxlJob` 声明式增强与四维上下文透传

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        context-aspect-enabled: true                       # 是否启用调度任务执行切面 (默认 true)
        default-job-timeout: 1h                            # 默认任务看门狗硬超时阈值 (默认 1 小时)
        managed-pool-enabled: false                        # 是否将调度方法提交至 Core 受管异步线程池
        allow-context-override-from-params: true           # 是否允许从入参反解析链路与租户上下文 (总开关)
        allow-trace-id-from-params: true                   # 是否允许从入参提取 traceId
        allow-user-id-from-params: false                   # 默认禁止入参覆写操作人 userId (防伪造身份)
        allow-tenant-id-from-params: true                  # 是否允许从结构化 JSON/DTO 提取 tenantId
        allow-bare-tenant-param: false                     # 默认禁止将裸纯文本入参直接当作 tenantId
```

#### 实战业务代码 (`SystemWarmupJobHandler`)

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

@Component
public class SystemWarmupJobHandler {

    private static final Logger log = LoggerFactory.getLogger(SystemWarmupJobHandler.class);

    @XxlJob("systemWarmupJob")
    @AtengXxlJob(value = "systemWarmupJob", timeout = "5s")
    public void executeSystemWarmup() {
        String param = XxlJobHelper.getJobParam();
        String traceId = MDC.get("traceId");

        log.info(">>>>>> [SystemWarmupJobHandler] 执行系统热点缓存预热与巡检, 入参: {}, traceId: {}", param, traceId);
        XxlJobHelper.log("执行器日志镜像已同步: traceId={}", traceId);

        XxlJobHelper.handleSuccess("系统预热巡检任务执行完毕，入参: " + param);
    }
}
```

#### 核心机制与边界防御
- **四维上下文注入与安全防卫**：切面在方法执行前默认生成 32 位无锁 UUID 作为 MDC `traceId`，并通过安全策略开关精细控制从调度参数反解析上下文覆盖（默认关闭 `allow-user-id-from-params` 防伪造操作人与关闭 `allow-bare-tenant-param` 防裸字符串租户越权，开启 `allow-context-override-from-params` / `allow-trace-id-from-params` / `allow-tenant-id-from-params` 并严格拦截 `\r`/`\n` CRLF 注入及 `"null"`/`"undefined"` 字面量）；
- **异步安全与看门狗上下文透传**：当配置 `managed-pool-enabled: true` 时，任务被提交至 Core 受管线程池执行，并在启动 `LocalWatchdog` 前将捕获的四维调度上下文 `XxlJobContext` 一并透传至看门狗回调，切面在 `finally` 块中无条件执行 `MDC.remove("traceId")` 与上下文清理，彻底杜绝线程复用引发的串染。

---

### 3.2 JSR-303 强类型参数校验与 POJO 自动绑定防卫

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        context-aspect-enabled: true                       # 依赖切面执行入参自动反序列化与 JSR-303 防卫
```

#### 实战业务代码 (`UserSyncParam` + `ParamValidationJobHandler`)

```java
package io.github.atengk.boot.sample.job.xxl.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.Serializable;

public class UserSyncParam implements Serializable {
    private static final long serialVersionUID = 1L;

    @NotBlank(message = "同步批次号 batchNo 不能为空")
    private String batchNo;

    @NotNull(message = "批大小 batchSize 不能为空")
    @Min(value = 1, message = "批大小不能小于 1")
    @Max(value = 1000, message = "单批同步上限不能超过 1000")
    private Integer batchSize;

    private String tenantId;
    // Getters & Setters...
}
```

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import io.github.atengk.boot.sample.job.xxl.dto.UserSyncParam;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ParamValidationJobHandler {

    private static final Logger log = LoggerFactory.getLogger(ParamValidationJobHandler.class);

    @XxlJob("userSyncJob")
    @AtengXxlJob(value = "userSyncJob")
    public void executeUserSync(@Valid UserSyncParam param) {
        log.info(">>>>>> [ParamValidationJobHandler] 开始执行用户同步任务, 批次: {}, 批大小: {}, 租户: {}",
                param.getBatchNo(), param.getBatchSize(), param.getTenantId());

        XxlJobHelper.log("用户同步批次 [{}] 校验通过，正在处理 {} 条数据...", param.getBatchNo(), param.getBatchSize());
        XxlJobHelper.handleSuccess("同步任务成功完成, 处理批大小: " + param.getBatchSize());
    }
}
```

#### 核心机制与边界防御
- **Fail-Fast 快速失败**：切面感知方法形参带有 `@Valid` 注解时，使用 `JsonUtil` 将调度传入的 JSON 字符串反序列化为目标 POJO，并调用 `ValidatorUtil.validate(obj)` 执行防卫校验；
- **异常阻断与精准日志**：若参数格式非法或字段缺失，直接阻断业务逻辑执行，并向调度中心记录详尽的违规字段明细，触发首发告警，避免脏入参引发数据库脏数据。

---

### 3.3 独立单注解注册与方法级本地退避重试 (`retryCount` / `retryInterval`)

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        context-aspect-enabled: true                       # 依赖切面编排本地退避重试与看门狗总超时约束
        default-job-timeout: 1h                            # 默认总超时阈值（涵盖所有本地重试与退避休眠耗时）
        managed-pool-enabled: true                         # 是否交由 Core 受管异步线程池执行
```

#### 实战业务代码 (`PaymentCallbackRetryJobHandler`)

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobContext;
import com.xxl.job.core.context.XxlJobHelper;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class PaymentCallbackRetryJobHandler {

    private static final Logger log = LoggerFactory.getLogger(PaymentCallbackRetryJobHandler.class);

    private final ConcurrentMap<String, AtomicInteger> attemptCounters = new ConcurrentHashMap<>();
    private final AtomicInteger totalExecutions = new AtomicInteger();

    /**
     * 独立单注解声明的支付回调补偿任务：首次失败 + 最多 2 次本地退避重试 (共 3 次尝试)
     */
    @AtengXxlJob(value = "paymentCallbackRetryJob", timeout = "5s", retryCount = 2, retryInterval = "100ms")
    public void executePaymentCallbackRetry() {
        String param = XxlJobHelper.getJobParam();
        int failTimes = resolveFailTimes(param);
        String runKey = resolveRunKey(param);
        int attempt = attemptCounters.computeIfAbsent(runKey, k -> new AtomicInteger()).incrementAndGet();
        totalExecutions.incrementAndGet();

        log.info(">>>>>> [PaymentCallbackRetryJobHandler] 执行支付回调推送 runKey={}, 第 {} 次尝试, failTimes={}",
                runKey, attempt, failTimes);

        if (attempt <= failTimes) {
            if (attempt >= 3) {
                attemptCounters.remove(runKey);
            }
            String errMsg = failTimes > 2
                    ? "商户回调网关持续不可用 (attempt-" + attempt + ")"
                    : "商户回调网关瞬态抖动 (attempt-" + attempt + ")";
            throw new IllegalStateException(errMsg);
        }

        attemptCounters.remove(runKey);
        XxlJobHelper.handleSuccess("支付回调经本地退避重试第 " + attempt + " 次自愈成功");
    }

    private int resolveFailTimes(String param) {
        if (param == null || param.isBlank()) {
            return 2;
        }
        for (String segment : param.split(",")) {
            String trimmed = segment.trim();
            if (trimmed.startsWith("failTimes=")) {
                String value = trimmed.substring("failTimes=".length()).trim();
                try {
                    return Math.max(0, Integer.parseInt(value));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("非法 failTimes 参数值: " + value, e);
                }
            }
        }
        return 2;
    }

    private String resolveRunKey(String param) {
        if (param != null && !param.isBlank()) {
            return param;
        }
        XxlJobContext context = XxlJobContext.getXxlJobContext();
        return context != null ? ("log-" + context.getLogId()) : "default-run";
    }
}
```

#### 核心机制与边界防御
- **独立注册与命名优先级**：`AtengXxlJobSpringExecutor` 自动扫描仅标注 `@AtengXxlJob` 的方法并支持 `init`/`destroy` 与缺省方法名回退；通过 `AtengXxlJobAnnotationHelper` 与 `XxlJobTestHelper`、`XxlJobContextAspect` 保持严格一致（双标时优先取 `@XxlJob.value()`，跨方法同名启动期 Fail-Fast）；
- **瞬态自愈与状态复位**：每次重试前自动清理上一轮可能写入 `XxlJobContext` 的残留 `handleFail` 失败码/文案；重试恢复成功时不触发 `INITIAL_FAILURE` 误告警且正常回调拦截器 `postHandle`；耗尽重试保留完整原始 `cause` 链并收敛触发单次告警；
- **零重试与总超时红线**：对 JSR-303 参数校验失败、畸形 JSON 反序列化、`Error`、`TimeoutException`、`InterruptedException`、看门狗硬超时、`JobRuntimeGovernor` 节点静默与 `XxlJobInterceptor` 拦截严格执行 **0 次重试**；`timeout` 约束覆盖直跑与受管线程池模式下的整次调度周期（含重试与退避休眠）。

---

## 4. 高可靠韧性保障套件 (Resilience & Reliability)

### 4.1 本地硬看门狗超时强中断与同 Bean 就地降级补偿

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        default-job-timeout: 1h                            # 默认任务本地硬看门狗超时时限 (如方法未单独配置时生效)
```

#### 实战业务代码 (`HistoryDataArchiveJobHandler`)

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import io.github.atengk.boot.job.xxl.watchdog.JobExecutionMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class HistoryDataArchiveJobHandler {

    private static final Logger log = LoggerFactory.getLogger(HistoryDataArchiveJobHandler.class);

    /**
     * 历史冷数据归档任务：设置 200ms 硬看门狗超时时限，超时后自动回调 onArchiveTimeoutFallback
     */
    @XxlJob("historyDataArchiveJob")
    @AtengXxlJob(value = "historyDataArchiveJob", timeout = "200ms", fallback = "onArchiveTimeoutFallback")
    public void executeHistoryDataArchive() {
        log.info(">>>>>> [HistoryDataArchiveJobHandler] 开始执行历史冷数据大批量归档扫描...");
        try {
            Thread.sleep(1500); // 模拟耗时超过看门狗 200ms 阈值
        } catch (InterruptedException e) {
            log.warn(">>>>>> [HistoryDataArchiveJobHandler] 捕获到硬看门狗线程中断信号并优雅退出！");
            XxlJobHelper.handleSuccess("归档任务超时被看门狗中断，触发就地降级补偿: historyDataArchiveJob");
            return;
        }
        XxlJobHelper.handleSuccess("未超时正常执行完成");
    }

    /**
     * 就地降级补偿方法：支持自动注入 JobExecutionMetadata 与已耗时 Duration
     */
    public void onArchiveTimeoutFallback(JobExecutionMetadata metadata, Duration elapsed) {
        log.warn(">>>>>> [HistoryDataArchiveJobHandler] 触发就地降级补偿回调! 任务: {}, 耗时: {}ms",
                metadata.getJobName(), elapsed.toMillis());
        // 生产实践：释放分布式事务锁、标记批次状态为待人工冲正，或异步发布死信告警
    }
}
```

#### 核心机制与边界防御
- **时间轮强中断与上下文桥接**：底层基于 Netty `HashedWheelTimer` 构建轻量无锁看门狗，超限时向执行线程发送 `Thread.interrupt()` 中断信号；触发 `XxlJobHelper.handleTimeout` 前自动恢复捕获的 `XxlJobContext` 并在 `finally` 清理，确保红字超时日志准确归档至对应调度日志文件；
- **两级降级补偿**：优先就地调用同 Bean 的 `fallback` 声明方法（支持参数自动匹配）；若未声明就地方法，则兜底调用 Spring 上下文中的 `JobTimeoutFallbackHandler` 全局 SPI，最后发布 `JobTimeoutEvent` 领域事件供监控大盘消费。

---

### 4.2 告警风暴抑制三阶状态机与自动自愈

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        alert-enabled: true                                # 是否启用告警防风暴聚合
        alert-suppress-duration: 5m                        # 告警风暴抑制周期时限 (在此周期内的连续重复失败将被聚合)
        alert-suppress-threshold: 3                        # 触发告警摘要的连续失败次数阈值
```

#### 实战业务代码 (`OrderReconciliationJobHandler`)

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobHelper;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class OrderReconciliationJobHandler {

    private static final Logger log = LoggerFactory.getLogger(OrderReconciliationJobHandler.class);
    private final AtomicBoolean faultInjected = new AtomicBoolean(false);

    public void setFaultInjected(boolean fault) {
        this.faultInjected.set(fault);
    }

    @AtengXxlJob(value = "orderReconciliationJob")
    public void executeOrderReconciliation() {
        String param = XxlJobHelper.getJobParam();
        boolean hasDiff = faultInjected.get() || (param != null && param.contains("hasDiff=true"));
        if (hasDiff) {
            log.error(">>>>>> [OrderReconciliationJobHandler] 发现订单与支付渠道对账差错，借贷金额不平！");
            throw new RuntimeException("对账发现金额差错不平，触发差错调账告警！");
        }
        log.info(">>>>>> [OrderReconciliationJobHandler] 订单每日对账完成，借贷平衡。");
        XxlJobHelper.handleSuccess("订单每日对账完成，平账成功");
    }
}
```

#### 核心机制与边界防御
- **状态转移三阶段**：
  1. `INITIAL_FAILURE`（首发告警）：首次失败立即投递，告警信息包含完整堆栈；
  2. `FAILURE_SUMMARY`（静默聚合）：窗口内连续失败被抑制，累计达到阈值或窗口期满时发出包含累计次数与最新异常的摘要卡片；
  3. `RECOVERY`（故障自愈）：经历连续失败后首次成功，自动发出绿色自愈通知并重置失败计数器；
- **方法级精细化静音**：可通过 `@AtengXxlJob(alertEnabled = false)` 针对低优先级离线跑轰任务独立静音。

---

### 4.3 SLF4J 动态日志双写镜像与调度中心实时追踪

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        log-mirror-enabled: true                           # 是否启用 SLF4J 日志自动镜像至调度执行日志文件
        log-path: ./logs/xxl-job/jobhandler                # 执行器本地调度日志根路径
        log-retention-days: 7                              # 本地历史日志清理保留天数
```

#### 实战业务代码

```java
// 开发者无需关心 XXL-Job 专属 API，直接使用标准 SLF4J 打印日志：
log.info(">>>>>> 开始执行批量订单核销, 当前节点: {}", nodeAddress);
// 框架自动通过 XxlJobLogbackAppenderRegistrar 拦截当前调度线程日志并镜像写入 XXL-Job 本地日志文件
```

#### 核心机制与边界防御
- **动态 Logback 挂载**：启动期由 `XxlJobLogbackAppenderRegistrar` 动态向 Logback Root Logger 挂载镜像 Appender；
- **线程上下文隔离**：仅拦截当前线程且 `XxlJobContext.getXxlJobContext() != null` 的调度线程日志，业务普通 Web 线程零性能开销；
- **受管调度历史日志清理**：`AtengJobLogFileCleanHelper` 彻底移除 `Executors` 野线程，支持注入外部 Spring 受管 `TaskScheduler`（`ThreadPoolTaskScheduler`）或 `ScheduledExecutorService`，缺省时创建守护型自持有 `ThreadPoolTaskScheduler`；`stop()` 仅取消自身调度任务绝不误关外部共享调度器，在多实例共享磁盘与 Windows 平台下执行日期正则与隐藏文件防卫。

---

## 5. 分布式分片与多租户并发套件 (Sharding & Multitenancy)

### 5.1 大数据游标流式分片防 OOM 与死信收集 (`XxlShardingBatchTemplate`)

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        batch-size: 1000                                   # 分片流式批处理默认单批条数
        batch-max-concurrency: 8                           # 分片流式批处理默认最大并发度
        progress-log-interval: 5000                        # 分片批处理实时进度打卡步长间隔条数
```

#### 实战业务代码 (`ShardingBatchJobHandler`)

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import io.github.atengk.boot.job.xxl.model.ShardingContext;
import io.github.atengk.boot.job.xxl.template.BatchExecutionResult;
import io.github.atengk.boot.job.xxl.template.FailedBatch;
import io.github.atengk.boot.job.xxl.template.XxlShardingBatchTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class ShardingBatchJobHandler {

    private static final Logger log = LoggerFactory.getLogger(ShardingBatchJobHandler.class);
    private final XxlShardingBatchTemplate batchTemplate;
    private final List<FailedBatch<OrderSettlementItem>> deadLetters = new CopyOnWriteArrayList<>();

    public ShardingBatchJobHandler(XxlShardingBatchTemplate batchTemplate) {
        this.batchTemplate = batchTemplate;
    }

    @XxlJob("shardingBatchDeadLetterJob")
    @AtengXxlJob(value = "shardingBatchDeadLetterJob", timeout = "30s")
    public void executeShardingBatchWithDeadLetter(ShardingContext shardingContext) {
        log.info(">>>>>> [ShardingBatchJobHandler] 开始执行带死信补偿回调的分片批处理任务...");
        deadLetters.clear();

        BatchExecutionResult summary = batchTemplate.executeShardedStep(
                shardingContext,
                0L,                  // 初始游标 ID
                5,                   // 每批拉取 5 条
                15L,                 // 预估总条数，用于实时进度打卡
                false,               // failFast = false: 容错继续处理其余切片并收集死信
                (lastId, limit) -> {
                    long currentId = lastId != null ? lastId : 0L;
                    if (currentId >= 15) {
                        return List.of();
                    }
                    List<OrderSettlementItem> batch = new ArrayList<>();
                    for (int i = 1; i <= limit; i++) {
                        long id = currentId + i;
                        batch.add(new OrderSettlementItem(id, "ORDER-" + id, (int) (id % 100)));
                    }
                    return batch;
                },
                OrderSettlementItem::id,       // 主键提取器
                batch -> {
                    for (OrderSettlementItem order : batch) {
                        if (order.id() == 8L) {
                            throw new RuntimeException("订单 [ID=" + order.id() + "] 模拟业务处理失败");
                        }
                    }
                },
                failedBatch -> {
                    log.warn(">>>>>> [DeadLetter] 捕获失败切片进入死信回调: 批次 {}, 失败条数 {}",
                            failedBatch.getBatchIndex(), failedBatch.getItems().size());
                    deadLetters.add(failedBatch); // 显式就近回调优先覆盖全局 BatchFailureHandler SPI
                }
        );

        XxlJobHelper.handleSuccess(String.format("分片批处理完成: 成功 %d 条, 失败 %d 条, 死信收集 %d 批",
                summary.getSuccessCount(), summary.getFailCount(), deadLetters.size()));
    }

    /**
     * 并发分片流式批处理：依托无状态不可变派生视图 (withFailFast / withProgressLogInterval) 与全局 BatchFailureHandler SPI
     */
    @AtengXxlJob(value = "shardingParallelBatchJob", timeout = "30s")
    public void executeShardingParallelWithGlobalFailureSpi(ShardingContext shardingContext) {
        BatchExecutionResult summary = batchTemplate
                .withFailFast(false)
                .withProgressLogInterval(5)
                .executeShardedStepParallel(
                        shardingContext,
                        0L,
                        5,
                        4,
                        (lastId, limit) -> {
                            long currentId = lastId != null ? lastId : 0L;
                            if (currentId >= 20) {
                                return List.of();
                            }
                            List<OrderSettlementItem> batch = new ArrayList<>();
                            for (int i = 1; i <= limit; i++) {
                                long id = currentId + i;
                                batch.add(new OrderSettlementItem(id, "PARALLEL-ORDER-" + id, (int) (id % 100)));
                            }
                            return batch;
                        },
                        OrderSettlementItem::id,
                        batch -> {
                            for (OrderSettlementItem order : batch) {
                                if (order.id() == 8L || order.id() == 16L) {
                                    throw new IllegalStateException("并发分片订单 [ID=" + order.id() + "] 消费异常");
                                }
                            }
                        }
                );

        XxlJobHelper.handleSuccess(String.format("并发分片批处理完成: 成功 %d 条, 失败 %d 条, 耗时 %dms",
                summary.getSuccessCount(), summary.getFailCount(), summary.getDuration().toMillis()));
    }

    public record OrderSettlementItem(Long id, String orderNo, Integer amount) {}
}
```

#### 核心机制与边界防御
- **主键游标分页**：基于 `WHERE id > :lastId ORDER BY id ASC LIMIT :batchSize` 模式，杜绝深分页 `OFFSET` 性能恶化；
- **无状态派生视图防串扰**：通过 `withFailFast(boolean)` 与 `withProgressLogInterval(int)` 派生携带独立不可变策略快照的轻量视图实例，彻底消灭共享单例在高并发调用下的状态篡改；
- **两级失败回调仲裁**：传入非空 `failureHandler` 时仅执行显式回调；传入 `null` 或省略回调时自动路由至容器全局 `BatchFailureHandler` Bean，单批绝不双重触发；
- **堆内存防 OOM 与零 Pinning**：基于 `ReentrantLock` 保护的 `BatchExecutionResult` 强制实施 `MAX_FAILED_ITEMS = 1000` 截断防线，溢出置位 `truncatedFailures = true` 同时保留精确 `failCount`。

---

### 5.2 多租户隔离全模态与受管并发遍历 (`TenantJobTemplate`)

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        batch-max-concurrency: 8                           # 多租户受管并发遍历的最大并行租户数
```

#### 实战业务代码 (`TenantJobHandler`)

```java
package io.github.atengk.boot.sample.job.xxl.handler;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.job.xxl.annotation.AtengXxlJob;
import io.github.atengk.boot.job.xxl.enums.JobTenantMode;
import io.github.atengk.boot.job.xxl.template.BatchExecutionResult;
import io.github.atengk.boot.job.xxl.template.TenantJobTemplate;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
public class TenantJobHandler {

    private final TenantJobTemplate tenantJobTemplate;

    public TenantJobHandler(TenantJobTemplate tenantJobTemplate) {
        this.tenantJobTemplate = tenantJobTemplate;
    }

    // 1. 声明式：全局系统级任务（忽略租户隔离）
    @XxlJob("globalArchiveJob")
    @AtengXxlJob(value = "globalArchiveJob", tenantMode = JobTenantMode.IGNORE)
    public void executeGlobalArchive() {
        boolean ignoreTenant = TenantContextHolder.isIgnoreTenant(); // true
        XxlJobHelper.handleSuccess("全局归档成功, ignoreTenant=" + ignoreTenant);
    }

    // 2. 声明式：参数绑定单租户任务（从任务入参解析并挂载当前租户）
    @XxlJob("tenantScopedJob")
    @AtengXxlJob(value = "tenantScopedJob", tenantMode = JobTenantMode.PARAM)
    public void executeTenantScoped() {
        String currentTenant = TenantContextHolder.getTenantId();
        XxlJobHelper.handleSuccess("特定租户任务完成, 当前租户=" + currentTenant);
    }

    // 3. 编程式：全租户沙箱受管并发遍历
    @XxlJob("parallelTenantJob")
    @AtengXxlJob(value = "parallelTenantJob", tenantMode = JobTenantMode.ITERATE)
    public void executeParallelTenant() {
        BatchExecutionResult result = tenantJobTemplate.executeForEachTenantParallel(tenantId -> {
            String currentTenant = TenantContextHolder.getTenantId();
            if (!Objects.equals(tenantId, currentTenant)) {
                throw new IllegalStateException("租户上下文不匹配: expected=" + tenantId + ", actual=" + currentTenant);
            }
        });

        XxlJobHelper.handleSuccess(String.format("多租户并发遍历完成: 总数 %d, 成功 %d, 失败 %d",
                result.getTotalCount(), result.getSuccessCount(), result.getFailCount()));
    }
}
```

#### 核心机制与边界防御
- **多租户全模态支持**：涵盖 `IGNORE`（系统级全表归档）、`PARAM`（指定租户触发）与 `ITERATE`（全量租户轮流遍历）；
- **信号量背压并发**：`executeForEachTenantParallel` 基于 Core 受管线程池与 `Semaphore` 背压限流，为每个并发线程深拷贝独立租户沙箱并在执行完毕后执行清理，彻底杜绝数据串写。

---

## 6. 运行时节点治理与安全套件 (Governance & Security)

### 6.1 `JobRuntimeGovernor` 节点级任务动态静默与恢复

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        enabled: true
management:
  endpoints:
    web:
      exposure:
        include: "health,info,metrics,xxljobs"             # 暴露 xxljobs 治理端点
```

#### 实战业务代码

```java
@Autowired
private JobRuntimeGovernor governor;

public void hotIsolateTask(String handlerName) {
    // 1. 内存级临时暂停任务（随 Pod 重启自复位，不影响集群中其他节点）
    governor.pause(handlerName);
    
    // 2. 状态查询
    boolean paused = governor.isPaused(handlerName);
    Set<String> pausedList = governor.getPausedHandlers();
    
    // 3. 恢复调度执行
    governor.resume(handlerName);
}
```

#### 核心机制与边界防御
- **单节点热隔离**：当某个 Pod 的本地缓存或下游通道出现异常时，无需下线整个 Pod，直接通过治理总线静默该任务，被调度触发时切面直接报告 200 SUCCESS 跳过；
- **随 Pod 声明周期自复位**：治理状态基于内存线程安全集合维护，Pod 重启后自动恢复默认调度态，避免遗留脏配置导致任务长期漏跑。

---

### 6.2 入站 CIDR 白名单安全防火墙与令牌防空防卫

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        access-token: "PRODUCTION_SECRET_TOKEN"            # 通信交互访问令牌
        require-access-token: true                         # 强制要求令牌配置，未配时应用启动 Fail-Fast
        cidr-whitelist:                                    # 执行器入站网络白名单 (支持单 IP 与 CIDR 子网掩码)
          - 127.0.0.1
          - 10.0.0.0/8
          - 172.16.0.0/12
          - 192.168.0.0/16
```

#### 核心机制与边界防御
- **握手前置阻断**：非白名单来源的 HTTP 请求在 Netty 握手与 Channel 注册阶段直接断开连接，消耗极少 CPU 资源；
- **令牌防空拦截**：`requireAccessToken: true` 能够在微服务部署时防止因研发漏配令牌导致暴露在内网中的执行器接口被恶意伪造调用。

---

### 6.3 端口冲突顺延自愈与三阶平滑停机排空

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        port: 9999                                         # 执行器首选监听端口
        port-detection-max-retry: 100                      # 端口冲突探测最大顺延重试步长 (9999 -> 10099)
        drain-timeout: 30s                                 # 容器平滑停机任务排空最大等待超时时限
```

#### 核心机制与边界防御
- **单机多实例端口自愈**：在本地开发或单物理机混合部署场景下，若首选端口 9999 被占用，`XxlJobPortResolver` 自动向后探测递增端口（9999 -> 10000 -> 10001），成功绑定后自动将新端口上报给调度中心；
- **确定性排空保证**：平滑停机期间持续轮询活跃任务计数，达到 `drain-timeout` 后触发强中断释放，确保服务能平滑准出。

### 6.4 `AtengEmbedServer` 业务线程池并发调优与安全开关

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        glue-enabled: false                                # 默认禁用 GLUE 远程代码执行，防 RCE 攻击面
        biz-thread-core-pool-size: 16                      # 内嵌 Netty 业务处理线程池核心线程数
        biz-thread-max-pool-size: 200                      # 内嵌 Netty 业务处理线程池最大线程数
        biz-thread-queue-capacity: 2000                    # 内嵌 Netty 有界业务任务队列容量
        biz-thread-keep-alive: 60s                         # 业务空闲线程存活时长
        biz-thread-allow-core-timeout: true                # 允许空闲超时后回收核心线程内存
```

#### 核心机制与边界防御
- **突破 `corePoolSize=0` 串行瓶颈**：官方实现采用 `corePoolSize=0` 搭配无弹性容量 `2000` 队列，队列满前退化为单线程串行执行入站 RPC；`AtengEmbedServer` 默认提升至 `core=16`/`max=200`/`queue=2000` 并开启 `allowCoreThreadTimeOut`，同时对非正数配置及 `core > max` 自动实施边界安全钳位；
- **默认禁用 GLUE 远程脚本**：`AtengXxlJobSpringExecutor` 构造器与自动装配双路径默认注入 `glue-enabled: false`，仅受控内网场景可显式开启；
- **行为验证**：详见单测 `AtengEmbedServerTest` 与 `AtengXxlJobAutoConfigurationTest`。

---

## 7. OpenAPI 集群编程式管控与脱网调试套件 (OpenAPI & Testing)

### 7.1 `XxlJobAdminTemplate` 调度中心生命周期管理与故障转移

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        admin-addresses: http://10.0.0.1:8080/xxl-job-admin,http://10.0.0.2:8080/xxl-job-admin # 多节点集群逗号分隔
        access-token: "ADMIN_API_TOKEN"
        timeout: 10s                                       # 门面 RPC 调用超时阈值
```

#### 实战业务代码

```java
@Autowired
private XxlJobAdminTemplate adminTemplate;

public void dynamicScheduleOperations() {
    // 1. 编程式动态新增调度任务
    JobAddRequest addRequest = new JobAddRequest();
    addRequest.setJobGroup(1);
    addRequest.setName("每日凌晨数据清洗任务");
    addRequest.setExecutorHandler("dailyCleanJob");
    addRequest.setScheduleType("CRON");
    addRequest.setScheduleConf("0 0 2 * * ?");
    int newJobId = adminTemplate.addJobAndGetId(addRequest);

    // 2. 更新调度任务配置
    JobUpdateRequest updateRequest = new JobUpdateRequest();
    updateRequest.setId(newJobId);
    updateRequest.setName("每日凌晨数据清洗任务-已调优");
    updateRequest.setExecutorHandler("dailyCleanJob");
    updateRequest.setScheduleType("CRON");
    updateRequest.setScheduleConf("0 0 4 * * ?");
    adminTemplate.updateJob(updateRequest);

    // 3. 启动与停止任务
    adminTemplate.startJob(newJobId);
    adminTemplate.stopJob(newJobId);

    // 4. 编程式即时触发一次执行
    adminTemplate.triggerJob(newJobId, "manual-trigger-param");

    // 5. 清理注销任务
    adminTemplate.removeJob(newJobId);
}
```

#### 核心机制与边界防御
- **集群故障转移（Failover Retry）**：当配置多个调度中心地址时，任一节点发生网络抖动或宕机，门面自动平滑切换至下一健康节点发起重试；
- **强类型契约响应**：屏蔽底层非标准 JSON 响应结构，统一转译为类型安全的 Java DTO 并保留底层异常因果链。

---

### 7.2 `XxlJobTestHelper` 本地脱网自验门面

#### 实战单测与本地体验代码

```java
@Test
void testOfflineExecution() {
    // 1. 无参快速脱网触发
    XxlJobTestResult result = XxlJobTestHelper.trigger("systemWarmupJob");
    assertTrue(result.isSuccess());
    assertEquals(200, result.handleCode());

    // 2. 强类型 POJO 自动序列化并触发 JSR-303 防卫校验
    UserSyncParam param = new UserSyncParam();
    param.setBatchNo("BATCH-20261111-001");
    param.setBatchSize(200);
    param.setTenantId("TENANT-001");

    XxlJobTestResult pojoResult = XxlJobTestHelper.trigger("userSyncJob", param);
    assertTrue(pojoResult.isSuccess());
    assertEquals(200, pojoResult.handleCode());

    // 3. 模拟分布式广播分片 (当前分片 0，总分片 2)
    XxlJobTestResult shardResult = XxlJobTestHelper.trigger("shardingBatchJob", null, 0, 2);
    assertTrue(shardResult.isSuccess());
}
```

#### 核心机制与边界防御
- **零环境依赖**：无需启动 XXL-Job 调度中心服务端与数据库，直接在本地单测进程中构建无锁虚拟上下文并触发任务；
- **全真实切面织入**：100% 触发 JSR-303 格式校验、本地看门狗超时监控与切面拦截器，单测通过即可保证生产执行行为一致。

---

## 8. 生产扩展接管与核心非功能边界 (Customization & Boundaries)

### 8.1 任务执行切面责任链拦截器 SPI (`XxlJobInterceptor`)

实现 `XxlJobInterceptor` SPI，可非侵入式织入节点准入预检、金丝雀灰度放行与终态审计。

```java
package io.github.atengk.boot.sample.job.xxl.interceptor;

import io.github.atengk.boot.job.xxl.interceptor.XxlJobExecutionContext;
import io.github.atengk.boot.job.xxl.interceptor.XxlJobInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class CanaryAuditJobInterceptor implements XxlJobInterceptor {

    private static final Logger log = LoggerFactory.getLogger(CanaryAuditJobInterceptor.class);

    @Override
    public boolean preHandle(XxlJobExecutionContext context) throws Exception {
        String jobName = context.getJobName();

        // 灰度拦截跳过规则：若任务名为 canarySkipJob，则优雅拦截并直接报告 200 SUCCESS
        if ("canarySkipJob".equalsIgnoreCase(jobName)) {
            log.warn(">>>>>> [CanaryAuditJobInterceptor] 任务 [{}] (jobId={}, logId={}) 命中灰度拦截跳过规则，优雅终止执行！",
                    jobName, context.getJobId(), context.getLogId());
            return false;
        }

        log.info(">>>>>> [CanaryAuditJobInterceptor] [preHandle] 任务 [{}] 准入审计放行, jobId={}, logId={}, shard={}/{}, traceId={}",
                jobName, context.getJobId(), context.getLogId(), context.getShardIndex(), context.getShardTotal(), context.getTraceId());
        return true;
    }

    @Override
    public void postHandle(XxlJobExecutionContext context, Object result) throws Exception {
        log.info(">>>>>> [CanaryAuditJobInterceptor] [postHandle] 任务 [{}] (jobId={}, logId={}) 正常完成回调",
                context.getJobHandler(), context.getJobId(), context.getLogId());
    }

    @Override
    public void afterCompletion(XxlJobExecutionContext context, Throwable throwable) throws Exception {
        log.info(">>>>>> [CanaryAuditJobInterceptor] [afterCompletion] 任务 [{}] (jobId={}, logId={}) 执行终态归档, 异常: {}",
                context.getJobHandler(), context.getJobId(), context.getLogId(), throwable != null ? throwable.getMessage() : "none");
    }
}
```

### 8.2 全局失败切片兜底处理器 SPI (`BatchFailureHandler<T>`)

实现函数式 SPI `BatchFailureHandler<T>`（兼容 `Consumer<FailedBatch<T>>`）并注册为 Spring Bean，为未显式传入就近回调的流式分片批处理提供全局死信收集：

```java
@Component
public class DeadLetterBatchFailureHandler implements BatchFailureHandler<Object> {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterBatchFailureHandler.class);

    @Override
    public void onFailure(FailedBatch<Object> failedBatch) {
        if (failedBatch == null) {
            return;
        }
        log.warn(">>>>>> [DeadLetterBatchFailureHandler] 全局 SPI 兜底接收失败切片: batchIndex={}, cursorId={}, items={}, cause={}",
                failedBatch.getBatchIndex(),
                failedBatch.getCursorId(),
                failedBatch.getItems().size(),
                failedBatch.getCause() != null ? failedBatch.getCause().getMessage() : "none");
    }
}
```

### 8.3 全局超时降级处理器 SPI (`JobTimeoutFallbackHandler`)

当任务超时且未声明同 Bean 就地 `fallback` 时，系统自动回调全局降级 SPI：

```java
@Component
public class GlobalJobTimeoutFallbackHandler implements JobTimeoutFallbackHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalJobTimeoutFallbackHandler.class);

    @Override
    public void onTimeout(JobExecutionMetadata metadata, Duration elapsed) {
        log.error(">>>>>> [全局任务超时告警] 任务 [{}] 在经过 {}ms 后被硬看门狗中断执行！",
                metadata.getJobName(), elapsed.toMillis());
        // 生产实践：统一投递企业微信 / 钉钉超时卡片，或者记录告警事件至审计中心
    }
}
```

### 8.4 全链路 `ReentrantLock` 虚拟线程防 Carrier Pinning 契约
- `ateng-boot-job-xxl` 全模块（包含 `XxlShardingBatchTemplate`、`XxlMyBatisStreamingTemplate`、`TenantJobTemplate`、`XxlJobAlertAggregator`、`XxlJobTestHelper`、`AtengJobLogFileCleanHelper`）严格消除 `synchronized` 与 `Executors` 创建野线程行为（源码检出 0 处 `synchronized` 与 0 处 `Executors.`），所有互斥状态严格使用显式 `ReentrantLock` 并在 `finally` 校验 `isHeldByCurrentThread()` 释放，确保 JDK 21+ 虚拟线程运行时零 Carrier Pinning。

### 8.5 堆内存防 OOM 刚性熔断不变量 (`MAX_FAILED_ITEMS = 1000`)
- 在千万级数据分片处理中，若下游存储发生全局故障，可能会连续产生数万条失败明细；
- 为防止将海量失败实体缓存在 `BatchExecutionResult` 中引发 JVM 堆内存溢出（OOM），框架在 `BatchExecutionResult` 中硬编码刚性上限 `MAX_FAILED_ITEMS = 1000`；溢出部分自动截断并置位 `truncatedFailures = true`，同时完整保留 `failCount` 失败计数，坚守内存确定性生命周期防线。

### 8.6 拦截器返回值语义规范 (`preHandle` 返回 `false` 报告 200 SUCCESS)
- 在微服务集群进行金丝雀灰度发布或节点预检时，若某节点判定该任务不应在本机执行，拦截器 `preHandle` 返回 `false`；
- 框架与 XXL-Job 调度中心协议达成共识：此时切面自动拦截并向调度中心报告 `200 SUCCESS` 并在消息中标记 `[INTERCEPTED]`，防止调度中心判定为网络或业务故障引发重试与报警风暴。

### 8.7 Actuator 运维管控端点与 Micrometer 度量

#### 专属 YAML 配置片段

```yaml
ateng:
  boot:
    job:
      xxl:
        endpoint-enabled: true                             # 启用 Actuator xxljobs 只读巡检端点 (需配 admin-addresses)
        endpoint-write-enabled: false                      # 默认写保护关闭 trigger/pause/resume，按需显式开启
        metrics-include-tenant-tag: false                  # 默认省略高基数 tenant 标签，防时间序列爆炸
        metrics-max-cache-size: 1024                       # MeterRegistry Timer 本地缓存最大维度条目上限
```

- **Actuator 运维端点（默认只读防护）**：
  - `GET /actuator/xxljobs`：获取所有受管 `@XxlJob` 列表、增强元数据、单节点静默状态与当前 `writeEnabled` 写状态；
  - `GET /actuator/xxljobs/{handler}`：查询指定 Handler 的反射元数据、目标 Bean、方法签名与静默状态；
  - `POST /actuator/xxljobs/{handler}`：默认关闭远端脱网写触发（返回 `success=false` / `status="FORBIDDEN"`），需显式配置 `ateng.boot.job.xxl.endpoint-write-enabled=true` 方可在线手动触发一次执行；
  - `POST /actuator/xxljobs/{handler}/pause`：单节点运行时动态暂停任务（受 `endpoint-write-enabled` 写开关守卫）；
  - `POST /actuator/xxljobs/{handler}/resume`：单节点运行时动态恢复任务（受 `endpoint-write-enabled` 写开关守卫）；
- **健康探针 (`/actuator/health`)**：
  - 探针 `XxlJobHealthIndicator` 仅在配置 `admin-addresses` 时装配，运行时若调度中心地址为空则返回 `UP`（`status="BYPASSED"`）避免假红灯；有配置时动态探测执行器运行时顺延自愈端口与 IP，上报网络监听连通性；
- **Micrometer 指标**：
  - 发布 `ateng.job.xxl.execution` Timer 度量，默认仅携带低基数 `handler` 与 `status`（`SUCCESS` / `FAILURE`）标签（`metrics-include-tenant-tag=false` 避免多租户高基数时间序列膨胀），并通过 `ReentrantLock` 维护上限 `metrics-max-cache-size`（默认 `1024`）有界缓存，超限自动收敛至 `_overflow_` 聚合桶（见 `XxlJobActuatorAndMetricsTest`）。

---

## 9. 完整 YAML 配置属性清单 (Full Configuration Properties)

| 配置属性路径 (`ateng.boot.job.xxl.*`) | 数据类型 | 默认值 | 详细配置说明 | 生产推荐与调优建议 |
| :--- | :--- | :--- | :--- | :--- |
| `enabled` | `boolean` | `true` | 是否启用 XXL-Job 执行器自动装配 | 基础开关，仅在非调度节点显式关闭 |
| `admin-addresses` | `String` | - | 调度中心核心服务地址列表，多个以英文逗号分隔 | 生产环境必须配置多个节点以实现自动容灾故障转移 |
| `access-token` | `String` | - | 执行器与调度中心交互鉴权访问令牌 (AccessToken) | 生产环境严禁留空，必须配置强密码凭据 |
| `require-access-token` | `boolean` | `false` | 是否强制要求配置有效 AccessToken | 建议生产开启，启动期未配置直接 Fail-Fast 拦截 |
| `appname` | `String` | `xxl-job-executor-ateng` | 执行器应用标识，用于调度中心执行器管理与分组路由 | 建议对齐微服务应用名并全局唯一命名 |
| `address` | `String` | - | 执行器注册地址，优先于 ip:port 格式使用 | 适用于容器外网映射、反向代理域名或特定集群穿透 |
| `ip` | `String` | - | 执行器绑定与上报 IP 地址 | 未配置时自动探测可用网卡或 POD_IP，推荐由容器平台注入 |
| `port` | `int` | `9999` | 执行器 Netty 监听端口 | 若被占用，框架自动以 1 为步长顺延探测可用空闲端口 |
| `log-path` | `String` | `logs/xxl-job/jobhandler` | 执行器运行期调度日志本地物理存储根目录 | 建议挂载至独立持久化卷或高速挂载点 |
| `log-retention-days` | `int` | `30` | 执行器日志本地清理保留天数 | 生产建议配置为 7~15 天，防日志把 Pod 磁盘打爆 |
| `timeout` | `Duration` | `30s` | 执行器与调度中心网络 RPC 通信超时阈值 | 建议 10s~30s，网络不稳定时可适当延长 |
| `log-mirror-enabled` | `boolean` | `true` | 是否启用 SLF4J 日志自动镜像至 XXL-Job 调度执行日志文件 | 建议保持开启，实现开发打日志与调度台查看合二为一 |
| `context-aspect-enabled` | `boolean` | `true` | 是否启用调度任务执行切面 (自动注入 MDC traceId 与多租户上下文) | 核心切面，不建议关闭 |
| `default-job-timeout` | `Duration` | `1h` | 默认任务本地硬看门狗超时时限 (防无界悬挂) | 建议全局配置合理上限（如 30m~1h），防止死锁悬挂 |
| `managed-pool-enabled` | `boolean` | `false` | 是否将调度方法提交至 Core 受管异步线程池执行 | 若任务需要纳入 Core 统一线程池治理可开启 |
| `cidr-whitelist` | `List<String>` | `[]` | 执行器入站 CIDR 白名单网段列表 | 强烈建议配置调度中心机器所属私网网段（如 `10.0.0.0/8`） |
| `drain-timeout` | `Duration` | `30s` | 容器平滑停机任务排空最大等待超时时限 | 生产建议与容器平滑下线优雅终止周期对齐（如 30s~60s） |
| `port-detection-max-retry` | `int` | `100` | 端口冲突探测最大顺延重试步长 | 默认 100 步长足以应对单机密集多节点场景 |
| `alert-enabled` | `boolean` | `true` | 是否启用任务三阶告警防风暴与自愈通知 | 生产建议保持开启，有效防御告警风暴 |
| `alert-suppress-duration` | `Duration` | `5m` | 告警防风暴聚合抑制周期时限 | 建议配置为 5m~15m，避免同一异常短时间内反复告警 |
| `alert-suppress-threshold` | `int` | `10` | 告警防风暴聚合连续失败次数阈值 | 连续失败达到该阈值时触发摘要通知，建议 5~10 次 |
| `batch-size` | `int` | `1000` | 分片流式批处理默认单批条数 | 根据单条业务实体大小合理调优，防止单批内存过大 |
| `batch-max-concurrency` | `int` | `8` | 分片流式批处理与多租户遍历默认最大并发度 | 建议设置为 CPU 核心数或受管线程池允许并发上限 |
| `progress-log-interval` | `int` | `5000` | 分片流式批处理实时进度打卡步长间隔条数 | 消除长耗时批处理盲盒，建议配置 1000~5000 条 |
| `glue-enabled` | `boolean` | `false` | 是否允许执行 GLUE 远程在线脚本任务（含 Groovy/Shell 等动态模式） | **安全默认关闭**；严禁在无严格管控公网环境开启以防 RCE 风险 |
| `allow-context-override-from-params` | `boolean` | `true` | 是否允许从调度入参提取链路/租户上下文覆盖环境上下文 | 关闭后完全屏蔽一切调度参数对当前上下文的重写 |
| `allow-trace-id-from-params` | `boolean` | `true` | 是否允许从调度入参提取 `traceId` 作为当前任务追踪标识 | 校验严格拦截换行符与 `"null"`/`"undefined"` 字面量 |
| `allow-user-id-from-params` | `boolean` | `false` | 是否允许从调度入参反解析 `userId` 注入当前操作人上下文 | **默认 Fail-Closed 关闭**，防止非法入参伪造管理后台操作人身份 |
| `allow-tenant-id-from-params` | `boolean` | `true` | 是否允许从结构化 JSON 入参或参数对象提取 `tenantId` | 适用于 `JobTenantMode.PARAM` 多租户定向调度 |
| `allow-bare-tenant-param` | `boolean` | `false` | 当参数非 JSON/键值对时，是否允许直接将纯文本入参（如裸 URL 或单字符串）整体视为 `tenantId` | **默认关闭**；防止业务入参 URL 或任意字符串被误解析并泄露至租户上下文 |
| `biz-thread-core-pool-size` | `int` | `16` | 内嵌通信服务 `AtengEmbedServer` 业务处理线程池核心线程数 | 突破官方 `corePoolSize=0`（配合有界队列退化为单线程）瓶颈，按节点 QPS 与任务阻塞比例调优 |
| `biz-thread-max-pool-size` | `int` | `200` | 内嵌通信服务 `AtengEmbedServer` 业务处理线程池最大线程数 | 需大于等于核心线程数（运行时自动下限校准） |
| `biz-thread-queue-capacity` | `int` | `2000` | 内嵌通信服务 `AtengEmbedServer` 有界任务队列容量 | 防范瞬时调度突发打满队列触发拒绝策略 |
| `biz-thread-keep-alive` | `Duration` | `60s` | 内嵌通信服务业务线程空闲存活时间 | 配合 `biz-thread-allow-core-timeout` 动态收缩空闲线程 |
| `biz-thread-allow-core-timeout` | `boolean` | `true` | 是否允许回收空闲超时后的核心业务线程 | 闲时自动释放高水位核心线程内存占用 |
| `metrics-include-tenant-tag` | `boolean` | `false` | Micrometer 度量是否附带 `tenant` 标签 | 大型多租户 SaaS 平台保持默认关闭，防止高基数指标引发 Prometheus OOM |
| `metrics-max-cache-size` | `int` | `1024` | `XxlJobMetricsBinder` 内部 Timer 实例缓存最大条目数 | 超出上限的动态组合折叠计入 `_overflow_` 聚合桶，保障内存与指标基数收敛 |
| `endpoint-enabled` | `boolean` | `true` | 是否启用 Actuator `xxljobs` 只读诊断端点（仍受 `admin-addresses` 守卫） | 配合 `admin-addresses` 缺省静默机制隔离未接入调度中心的环境 |
| `endpoint-write-enabled` | `boolean` | `false` | 是否允许通过 Actuator `xxljobs` 执行器写端点触发任务或暂停/恢复 | **默认写保护关闭**；仅受控内网或调试沙箱可开启，防止未授权误操作 |

---

## 附录：场景样例工程与 Controller 体验矩阵 (Sample Controllers)

本 Starter 具备 1:1 独立场景体验工程 [`ateng-boot-sample-job-xxl`](../ateng-boot-samples/ateng-boot-sample-job-xxl)。该工程已引入 Web 底座并按领域拆分为 4 大专属 `@RestController`，所有接口均返回统一强类型 `Result<T>`：

| 领域控制器 | 体验端点与请求方式 | 业务场景描述 | 快速体验 cURL 命令 |
| :--- | :--- | :--- | :--- |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/warmup` | 手动触发系统冷启动热点缓存预热巡检任务 | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/warmup"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/user-sync` | 触发强类型参数校验任务（支持 JSR-303 防卫） | `curl -X POST -H "Content-Type: application/json" -d '{"batchNo":"BATCH-20261111-001","batchSize":300,"tenantId":"TENANT-1001"}' "http://localhost:8080/sample/job-xxl/trigger/user-sync"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/sharding-batch` | 模拟大数据流式分片广播与显式死信回调 | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/sharding-batch?shardIndex=0&shardTotal=2"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/sharding-parallel` | 并发分片批处理（派生视图 + 全局 `BatchFailureHandler` SPI） | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/sharding-parallel?shardIndex=0&shardTotal=2"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/reconciliation` | 模拟订单对账与注入借贷不平衡差错告警 | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/reconciliation?hasDiff=true"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/timeout-archive` | 模拟历史数据归档扫描超时与就地降级补偿 | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/timeout-archive"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/canary` | 演练 `XxlJobInterceptor` 灰度拦截与 `jobId`/`logId` 元数据审计 | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/canary?skip=true"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/retry` | 演练独立单注解 `@AtengXxlJob` 退避重试自愈与耗尽路径 | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/retry?failTimes=2"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/tenant/global` | 触发平台级全租户忽略任务（IGNORE 模态） | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/tenant/global"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/tenant/scoped` | 触发单租户入参绑定隔离任务（PARAM 模态） | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/tenant/scoped?tenantId=TENANT-888"` |
| **`XxlJobTriggerController`** | `POST /sample/job-xxl/trigger/tenant/parallel` | 触发多租户沙箱受管并发遍历核算任务（ITERATE 模态） | `curl -X POST "http://localhost:8080/sample/job-xxl/trigger/tenant/parallel"` |
| **`XxlJobGovernorController`** | `POST /sample/job-xxl/governor/pause/{handler}` | 单节点内存级在线暂停特定任务 | `curl -X POST "http://localhost:8080/sample/job-xxl/governor/pause/pausableTaskJob"` |
| **`XxlJobGovernorController`** | `POST /sample/job-xxl/governor/resume/{handler}` | 单节点内存级在线恢复特定任务 | `curl -X POST "http://localhost:8080/sample/job-xxl/governor/resume/pausableTaskJob"` |
| **`XxlJobGovernorController`** | `GET /sample/job-xxl/governor/paused-handlers` | 查看当前节点被动态静默的任务清单 | `curl -X GET "http://localhost:8080/sample/job-xxl/governor/paused-handlers"` |
| **`XxlJobAdminController`** | `POST /sample/job-xxl/admin/jobs` | 依托 OpenAPI 动态向调度中心注册新任务 | `curl -X POST -H "Content-Type: application/json" -d '{"jobGroup":1,"name":"动态报表任务","executorHandler":"reportJob","scheduleType":"CRON","scheduleConf":"0 0 3 * * ?"}' "http://localhost:8080/sample/job-xxl/admin/jobs"` |
| **`XxlJobAdminController`** | `PUT /sample/job-xxl/admin/jobs` | 依托 OpenAPI 动态更新调度中心已有任务配置 | `curl -X PUT -H "Content-Type: application/json" -d '{"id":101,"name":"动态报表任务-已更新","executorHandler":"reportJob","scheduleType":"CRON","scheduleConf":"0 0 4 * * ?"}' "http://localhost:8080/sample/job-xxl/admin/jobs"` |
| **`XxlJobAdminController`** | `POST /sample/job-xxl/admin/jobs/{jobId}/start` | 启动调度中心指定 ID 的任务 | `curl -X POST "http://localhost:8080/sample/job-xxl/admin/jobs/101/start"` |
| **`XxlJobAdminController`** | `POST /sample/job-xxl/admin/jobs/{jobId}/stop` | 停止调度中心指定 ID 的任务 | `curl -X POST "http://localhost:8080/sample/job-xxl/admin/jobs/101/stop"` |
| **`XxlJobAdminController`** | `POST /sample/job-xxl/admin/jobs/{jobId}/trigger` | 远程即时触发一次调度中心任务 | `curl -X POST "http://localhost:8080/sample/job-xxl/admin/jobs/101/trigger?param=manual-test"` |
| **`XxlJobAdminController`** | `DELETE /sample/job-xxl/admin/jobs/{jobId}` | 从调度中心移除指定任务 | `curl -X DELETE "http://localhost:8080/sample/job-xxl/admin/jobs/101"` |
| **`XxlJobDeadLetterController`** | `GET /sample/job-xxl/dead-letter/list` | 查询显式回调与全局 SPI 收集的死信切片队列 | `curl -X GET "http://localhost:8080/sample/job-xxl/dead-letter/list"` |
| **`XxlJobDeadLetterController`** | `POST /sample/job-xxl/dead-letter/replay` | 手动重放死信切片 | `curl -X POST "http://localhost:8080/sample/job-xxl/dead-letter/replay"` |
| **`XxlJobDeadLetterController`** | `DELETE /sample/job-xxl/dead-letter/clear` | 清理已解决的死信切片明细 | `curl -X DELETE "http://localhost:8080/sample/job-xxl/dead-letter/clear"` |
