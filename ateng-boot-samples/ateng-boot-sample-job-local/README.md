# ateng-boot-sample-job-local 单机定时任务体验工程

> 专注于演示与自验 `ateng-boot-job-local` 企业级无中心定时调度核心特性（声明式 `@LocalJob` 注解与组合元注解支持、占位符解析、`manual = true` 纯手动任务与 YAML 默认参数浅合并、双层身份 `namespace`/`nodeId` 隔离与显式时区 `zone`、四阶重叠并发防卫 `OverlappingStrategy` 与非阻塞调度解耦/虚拟线程 Worker 装配、硬超时强中断熔断、软慢任务预警 `slowThreshold` 与 `JobSlowEvent`、协作式任务中止 `interrupt` 与 `context.isCancelled()`、可配指数退避与抖动重试、两级超时降级补偿 `fallbackMethod` / `LocalJobTimeoutFallbackHandler`、三阶段切面责任链拦截器 `LocalJobInterceptor`、强类型 DTO 参数校验与入参上下文安全守卫、SaaS 多租户信号量并发轮询 `tenantConcurrency`、支持 Watchdog 自动续期/防时钟漂移最小持有窗口/可选纯 ANSI JDBC `PROPAGATION_REQUIRES_NEW` 独立事务锁及故障策略的轻量集群互斥锁、轻量 Redis Pub/Sub 集群动态同步与按需重建 `reload`/`interrupt` 广播、Spring 领域事件与隔离桶分布式 `JobAlertStateStore` 防风暴告警桥接、云原生 Micrometer 指标度量、`/actuator/health` 专属健康探针 `LocalJobHealthIndicator`、以及三大高内聚领域 Controller、异步触发 `triggerAsync`、节点运行态自省 `runtime-info` 与 Actuator `/actuator/localjobs` 运维管控端点）在真实企业场景下的开箱使用。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleJobLocalApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-job-local
  ```

---

## 2. 运行环境与双模切换

- **默认 / CI 模式（`!local`）**：内置默认配置 `ateng.boot.job.local.cluster-lock.type: LOCAL` 单机内存互斥锁保底、`cluster-lock.auto-renew: true`、`zone: Asia/Shanghai`、`worker.mode: AUTO` 与 `ateng.boot.job.local.cluster-sync.enabled: false`（自动装配零开销 `NoopLocalJobClusterSyncProvider`），同时通过 `!local` Profile 排除外部 Redis 与 DataSource 自动装配并自动激活 `spring.application.name` 应用级命名空间隔离（Sync 主题 `ateng:job:local:sync:ateng-boot-sample-job-local`），无需任何外部中间件即可一键启动并 100% 离线跑通全部测试；
- **Local 真实模式（`local` / `local,local-jdbc` / `local,local-jdbc,local-pg`）**：复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入占位符对应的真实连接参数（已由 `.gitignore` 忽略，CI 零污染风险），即可直连真实物理 Redis、MySQL 与 PostgreSQL 验证集群互斥锁（含原子 Lua 属主释放、看门狗续期、JDBC `PROPAGATION_REQUIRES_NEW` 独立事务与超长键 SHA-256 折叠）、Redis Pub/Sub 集群动态同步（含 `INTERRUPT` 广播与超大报文拦截）、分布式防风暴孤立桶与 `/actuator/health` 真实探活。

---

## 3. 核心 Controller 接口与一键体验

能通过 HTTP 调用的功能已按业务领域拆分为三大高内聚 `@RestController`（严格恪守 Zero-Entity-Leakage，出参统一显式包装强类型 `Result<T>`）：

| 功能场景 | Controller 类 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- | :--- |
| **手动即时触发任务** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/{jobName}` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/dailyReconciliationJob"` |
| **异步立即触发任务 (返回 ACCEPTED 回执)** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger-async/{jobName}` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger-async/dailyReconciliationJob"` |
| **纯手动补单任务 (manual=true 与参数浅合并)** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/manual-backfill` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/manual-backfill" -H "Content-Type: application/json" -d '{"bizDate":"2026-12-26"}'` |
| **商户批量清算 (慢任务软预警与协作式中止)** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/batch-settlement` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/batch-settlement?batchCount=4&stepDelayMs=55"` |
| **带参触发数据归档 (合规入参)** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/archiving` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/archiving" -H "Content-Type: application/json" -d '{"tableName":"t_order_history","retentionDays":90,"batchSize":500,"dryRun":true}'` |
| **带参触发归档 (JSR-303 快速失败)** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/archiving` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/archiving" -H "Content-Type: application/json" -d '{"tableName":"","retentionDays":-5}'` |
| **多租户并发账单轮询 (ITERATE, concurrency=3)** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/billing` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/billing"` |
| **轻量集群互斥锁触发 (minHoldTime=600ms)** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/cluster-lock` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/cluster-lock"` |
| **支付对账超时熔断与同 Bean 降级补偿** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/timeout-fallback` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/timeout-fallback?simulateTimeout=true"` |
| **无方法降级时的全局超时降级 SPI** | `LocalJobScheduleController` | `POST /sample/job-local/schedule/trigger/global-timeout-fallback` | `curl -X POST "http://localhost:8080/sample/job-local/schedule/trigger/global-timeout-fallback"` |
| **暂停任务周期自动调度** | `LocalJobManageController` | `POST /sample/job-local/manage/pause/{jobName}` | `curl -X POST "http://localhost:8080/sample/job-local/manage/pause/dailyReconciliationJob"` |
| **恢复任务周期自动调度** | `LocalJobManageController` | `POST /sample/job-local/manage/resume/{jobName}` | `curl -X POST "http://localhost:8080/sample/job-local/manage/resume/dailyReconciliationJob"` |
| **主动协作式中止运行中任务 (并广播 INTERRUPT)** | `LocalJobManageController` | `POST /sample/job-local/manage/interrupt/{jobName}` | `curl -X POST "http://localhost:8080/sample/job-local/manage/interrupt/batchSettlementSlowCancelJob"` |
| **动态更新 Cron 表达式** | `LocalJobManageController` | `POST /sample/job-local/manage/update/cron` | `curl -X POST "http://localhost:8080/sample/job-local/manage/update/cron" -H "Content-Type: application/json" -d '{"jobName":"dailyReconciliationJob","cronExpression":"0 0 3 * * ?"}'` |
| **动态更新固定频率 (FixedRate)** | `LocalJobManageController` | `POST /sample/job-local/manage/update/rate` | `curl -X POST "http://localhost:8080/sample/job-local/manage/update/rate" -H "Content-Type: application/json" -d '{"jobName":"systemMetricsSamplingJob","fixedRate":"10s"}'` |
| **动态更新固定延迟 (FixedDelay)** | `LocalJobManageController` | `POST /sample/job-local/manage/update/delay` | `curl -X POST "http://localhost:8080/sample/job-local/manage/update/delay" -H "Content-Type: application/json" -d '{"jobName":"orderTimeoutCancelJob","fixedDelay":"15s"}'` |
| **编程式动态注册新 Cron 任务** | `LocalJobManageController` | `POST /sample/job-local/manage/dynamic/register` | `curl -X POST "http://localhost:8080/sample/job-local/manage/dynamic/register" -H "Content-Type: application/json" -d '{"jobName":"dynamicCleanupJob","cron":"0 0 4 * * ?","description":"动态清理任务"}'` |
| **编程式动态注册纯手动任务 (`registerManual`)** | `LocalJobManageController` | `POST /sample/job-local/manage/dynamic/register-manual` | `curl -X POST "http://localhost:8080/sample/job-local/manage/dynamic/register-manual" -H "Content-Type: application/json" -d '{"jobName":"manualDynamicAuditJob","description":"动态手动核查任务"}'` |
| **动态注销并移除受管任务** | `LocalJobManageController` | `DELETE /sample/job-local/manage/{jobName}` | `curl -X DELETE "http://localhost:8080/sample/job-local/manage/dynamicCleanupJob"` |
| **按需重载动态受管任务并同步集群** | `LocalJobManageController` | `POST /sample/job-local/manage/reload/{jobName}` | `curl -X POST "http://localhost:8080/sample/job-local/manage/reload/dynamicSalesReportJob"` |
| **系统发版维护窗口拦截器动态开关** | `LocalJobManageController` | `POST /sample/job-local/manage/interceptor/maintenance` | `curl -X POST "http://localhost:8080/sample/job-local/manage/interceptor/maintenance?enabled=true"` |
| **巡检全量受管任务清单** | `LocalJobAuditController` | `GET /sample/job-local/audit/jobs` | `curl -X GET "http://localhost:8080/sample/job-local/audit/jobs"` |
| **查询单任务详细状态与元数据 (含 slowThreshold)** | `LocalJobAuditController` | `GET /sample/job-local/audit/jobs/{jobName}` | `curl -X GET "http://localhost:8080/sample/job-local/audit/jobs/batchSettlementSlowCancelJob"` |
| **探测指定任务集群互斥锁持有状态** | `LocalJobAuditController` | `GET /sample/job-local/audit/jobs/{jobName}/lock-status` | `curl -X GET "http://localhost:8080/sample/job-local/audit/jobs/clusterDeduplicationJob/lock-status"` |
| **查询集群动态同步运行态** | `LocalJobAuditController` | `GET /sample/job-local/audit/cluster-sync` | `curl -X GET "http://localhost:8080/sample/job-local/audit/cluster-sync"` |
| **查询引擎统一运行态自省快照** | `LocalJobAuditController` | `GET /sample/job-local/audit/runtime-info` | `curl -X GET "http://localhost:8080/sample/job-local/audit/runtime-info"` |
| **回查最近执行审计历史日志 (含 nodeId/tenantId)** | `LocalJobAuditController` | `GET /sample/job-local/audit/jobs/{jobName}/logs` | `curl -X GET "http://localhost:8080/sample/job-local/audit/jobs/dailyReconciliationJob/logs?limit=5"` |
| **Cron 语法校验与指定时区时钟预演** | `LocalJobAuditController` | `POST /sample/job-local/audit/cron/preview` | `curl -X POST "http://localhost:8080/sample/job-local/audit/cron/preview" -H "Content-Type: application/json" -d '{"cron":"0 0 2 * * ?","count":3,"zone":"America/New_York"}'` |
| **滚动清理过期历史日志** | `LocalJobAuditController` | `DELETE /sample/job-local/audit/logs/expired` | `curl -X DELETE "http://localhost:8080/sample/job-local/audit/logs/expired?retention=7d"` |
| **Actuator 健康探针 (`localJob` 组件状态)** | `LocalJobHealthIndicator` | `GET /actuator/health` | `curl -X GET "http://localhost:8080/actuator/health"` |
| **Actuator 全量巡检端点 (含 sync 与 runtimeInfo)** | `LocalJobEndpoint` | `GET /actuator/localjobs` | `curl -X GET "http://localhost:8080/actuator/localjobs"` |
| **Actuator 时序预演端点 (支持可选 zone)** | `LocalJobEndpoint` | `GET /actuator/localjobs?cron=...&count=...&zone=...` | `curl -X GET "http://localhost:8080/actuator/localjobs?cron=0+0+2+*+*+?&count=3&zone=Asia/Shanghai"` |
| **Actuator 即时/异步触发、启停与主动中止** | `LocalJobEndpoint` | `POST /actuator/localjobs/{jobName}` | `curl -X POST "http://localhost:8080/actuator/localjobs/batchSettlementSlowCancelJob" -H "Content-Type: application/json" -d '{"action":"interrupt"}'` |
| **Actuator 动态变更周期 (`updateCron`/`FixedRate`/`FixedDelay`)** | `LocalJobEndpoint` | `POST /actuator/localjobs/{jobName}` | `curl -X POST "http://localhost:8080/actuator/localjobs/dailyReconciliationJob" -H "Content-Type: application/json" -d '{"action":"updateCron","cron":"0 15 3 * * ?"}'` |
| **Actuator 动态重载并广播 RELOAD** | `LocalJobEndpoint` | `POST /actuator/localjobs/{jobName}` | `curl -X POST "http://localhost:8080/actuator/localjobs/dynamicSalesReportJob" -H "Content-Type: application/json" -d '{"action":"reload"}'` |

---

## 4. 全真自动化回归命令

```bash
# 1. 默认离线阶梯二全量回归（CI / 零外部依赖）
mvn test -pl ateng-boot-job-local,ateng-boot-samples/ateng-boot-sample-job-local -am -T 1C -nsu -B

# 2. Local 真机联调：真实 Redis（集群锁 + 看门狗 + Pub/Sub 同步 + 防风暴）+ MySQL JDBC 锁验证
mvn test -pl ateng-boot-samples/ateng-boot-sample-job-local -Dspring.profiles.active=local -nsu -B

# 3. Local 真机联调：切换容器主集群锁为 MySQL JDBC 锁
mvn test -pl ateng-boot-samples/ateng-boot-sample-job-local -Dspring.profiles.active=local,local-jdbc -nsu -B

# 4. Local 真机联调：切换容器主集群锁为 PostgreSQL JDBC 锁
mvn test -pl ateng-boot-samples/ateng-boot-sample-job-local -Dspring.profiles.active=local,local-jdbc,local-pg -nsu -B
```

> 详细原理机制、配置清单与扩展定制，请参阅核心 Starter 文档：[ateng-boot-job-local README](../../ateng-boot-job-local/README.md)。
