# ateng-boot-sample-workflow 轻量持久化审批工作流体验工程

> 专注于演示与自验 `ateng-boot-workflow` 在真实企业费用报销、用印审批场景下的全生命周期能力，包含多领域 REST 控制器、动态表前缀 `oa_` + Flyway 自动迁移、H2 MySQL/PostgreSQL 双兼容模式及多租户并发状态机。

---

## 1. 快速启动与服务端口

- **默认 HTTP 端口**：`8080`（可在 `src/main/resources/application.yml` 中修改）
- **启动方式**：
  ```bash
  # 方式一：IDE 中运行 SampleWorkflowApplication.java 的 main 方法
  # 方式二：命令行启动
  mvn spring-boot:run -pl ateng-boot-samples/ateng-boot-sample-workflow
  ```

---

## 2. 运行环境与双模切换

- **默认/CI 模式 (`!local`)**：使用内置 H2 内存数据库（MySQL 兼容模式 + `ateng.boot.flyway.vendor.resolve-h2-compatibility-mode=true`），启用 `ateng.boot.mybatis-plus.tenant.enabled=true` 与动态表前缀 `oa_`，启动时自动建表并装配 `MyBatis-Plus` 7 表仓储与本地 `ReentrantLock` 短锁，无需外部中间件即可 100% 离线体验与回归；
- **Local 真实模式 (`local`)**：如需连接真实 MySQL 8 / PostgreSQL 15+ 与 Redis 分布式锁，复制 `src/main/resources/application-local.example.yml` 为 `application-local.yml` 并填入真实数据库连接与凭据（已被 `.gitignore` 忽略，CI 零风险），附加 `-Dspring-boot.run.profiles=local` 启动即可直连联调。

> 请求通过请求头 `X-Tenant-Id`（默认 `tenant-demo`）与 `X-User-Id`（默认 `alice`）传递租户与当前操作人，由 `WorkflowSampleContextFilter` 在请求生命周期内透传并自动清理。

---

## 3. 核心 Controller 接口与一键体验

应用按业务领域拆分为 **4 大高内聚场景控制器**（全部遵循 `Result<T>` 显式响应与 JSR-303 DTO 入参防卫，严禁泄露持久层实体）：

### 3.1 领域一：流程定义、拓扑预检与版本生命周期 (`WorkflowDefinitionController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **一键初始化并发布费用报销流程模板** | `POST /sample/workflow/definitions/bootstrap-expense` | `curl -X POST "http://localhost:8080/sample/workflow/definitions/bootstrap-expense" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: admin"` |
| **只读干跑校验流程图拓扑 (`validateDefinition`)** | `POST /sample/workflow/definitions/validate` | `curl -X POST "http://localhost:8080/sample/workflow/definitions/validate" -H "Content-Type: application/json" -d "{\"graph\":{\"nodes\":[{\"nodeId\":\"start\",\"nodeType\":\"START\"},{\"nodeId\":\"end\",\"nodeType\":\"END\"}],\"edges\":[{\"edgeId\":\"e1\",\"sourceNodeId\":\"start\",\"targetNodeId\":\"end\"}]}}"` |
| **保存草稿并发布版本 (`saveDraft` / `publishDefinition`)** | `POST /sample/workflow/definitions/draft` · `/{key}/publish` | `curl -X POST "http://localhost:8080/sample/workflow/definitions/expense_reimbursement/publish" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: admin"` |
| **挂起 / 恢复 / 在途防误删 (`suspend` / `resume` / `delete`)** | `POST .../suspend` · `POST .../resume` · `DELETE /{key}` | `curl -X POST "http://localhost:8080/sample/workflow/definitions/expense_reimbursement/suspend" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: admin"` |
| **查询定义详情、历史版本与节点字段权限** | `GET /by-id/{id}` · `/{key}` · `/{key}/versions` · `/page` | `curl "http://localhost:8080/sample/workflow/definitions/page?current=1&size=10" -H "X-Tenant-Id: tenant-demo"` |
| **按节点权限矩阵裁剪 `HIDDEN` 表单字段 (`stripHiddenFields`)** | `POST /{key}/versions/{ver}/nodes/{nodeId}/strip-hidden-fields` | `curl -X POST "http://localhost:8080/sample/workflow/definitions/expense_reimbursement/versions/1/nodes/dept_approve/strip-hidden-fields" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -d "{\"formData\":{\"amount\":15000,\"financeRemark\":\"保密\",\"items\":[{\"itemName\":\"机票\",\"amount\":2000,\"internalCostNote\":\"底价\"}]}}"` |

### 3.2 领域二：流程实例发起、重提、撤回、强终与历史事件 (`WorkflowInstanceController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **发起报销实例 (`startProcess`，含自动核验与分流)** | `POST /sample/workflow/instances/start` | `curl -X POST "http://localhost:8080/sample/workflow/instances/start" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: alice" -d "{\"processKey\":\"expense_reimbursement\",\"businessKey\":\"EXP-2026-001\",\"title\":\"GPU采购报销\",\"formData\":{\"amount\":18000,\"dept\":\"RD\",\"reason\":\"算力扩容\"}}"` |
| **发起人重提 `RETURNED` 暂停态实例 (`resubmit`)** | `POST /sample/workflow/instances/{instanceId}/resubmit` | `curl -X POST "http://localhost:8080/sample/workflow/instances/1001/resubmit" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: alice" -d "{\"formData\":{\"amount\":3000},\"comment\":\"调整报销金额重报\"}"` |
| **发起人撤回与管理员强制终止 (`withdraw` / `terminate`)** | `POST .../{instanceId}/withdraw` · `POST .../{instanceId}/terminate` | `curl -X POST "http://localhost:8080/sample/workflow/instances/1001/withdraw" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: alice" -d "{\"comment\":\"填写有误撤回\"}"` |
| **查询实例详情、分页、操作流水与 `afterCommit` 事件** | `GET /{id}` · `/page` · `/{id}/histories` · `/{id}/events` | `curl "http://localhost:8080/sample/workflow/instances/1001/histories" -H "X-Tenant-Id: tenant-demo"` |
| **查询实例在指定节点视角下的可见表单 (`getInstanceVisibleFormData`)** | `GET /sample/workflow/instances/{instanceId}/visible-form-data` | `curl "http://localhost:8080/sample/workflow/instances/1001/visible-form-data?nodeId=dept_approve" -H "X-Tenant-Id: tenant-demo"` |

### 3.3 领域三：待办/已办任务、会签审批、退回、转办与改派 (`WorkflowTaskController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **查询单条任务详情 (`getTask`)** | `GET /sample/workflow/tasks/{taskId}` | `curl "http://localhost:8080/sample/workflow/tasks/2001" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: mgr_zhang"` |
| **查询本人待办 / 已办任务列表 (`pageTodoTasks` / `pageDoneTasks`)** | `GET /sample/workflow/tasks/todo` · `GET /done` | `curl "http://localhost:8080/sample/workflow/tasks/todo" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: mgr_zhang"` |
| **查询任务字段权限与合法可退回节点列表** | `GET /{taskId}/field-permissions` · `/{taskId}/returnable-nodes` | `curl "http://localhost:8080/sample/workflow/tasks/2001/returnable-nodes" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: mgr_zhang"` |
| **查询待办任务节点视角裁剪后的可见表单 (`getTaskVisibleFormData`)** | `GET /sample/workflow/tasks/{taskId}/visible-form-data` | `curl "http://localhost:8080/sample/workflow/tasks/2001/visible-form-data" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: mgr_zhang"` |
| **审批通过 / 驳回 (`approveTask` / `rejectTask`)** | `POST /{taskId}/approve` · `POST /{taskId}/reject` | `curl -X POST "http://localhost:8080/sample/workflow/tasks/2001/approve" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: mgr_zhang" -d "{\"comment\":\"同意采购\",\"formData\":{\"deptRemark\":\"核实通过\"}}"` |
| **退回前置节点或 `START` (`returnTask`)** | `POST /sample/workflow/tasks/{taskId}/return` | `curl -X POST "http://localhost:8080/sample/workflow/tasks/2001/return" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: legal_zhao" -d "{\"targetNodeId\":\"start\",\"comment\":\"退回重报\"}"` |
| **就地转办与管理员改派 (`transferTask` / `reassignTask`)** | `POST /{taskId}/transfer` · `POST /{taskId}/reassign` | `curl -X POST "http://localhost:8080/sample/workflow/tasks/2001/transfer" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: fin_li" -d "{\"targetUserId\":\"fin_proxy\",\"comment\":\"休假代办\"}"` |

### 3.4 领域四：抄送收件箱、已读核销与引擎指标观测 (`WorkflowCcController`)

| 功能场景 | 请求方式与路径 | 快速体验 cURL 命令 |
| :--- | :--- | :--- |
| **人工发起流程抄送 (`ccProcess`)** | `POST /sample/workflow/cc/send` | `curl -X POST "http://localhost:8080/sample/workflow/cc/send" -H "Content-Type: application/json" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: alice" -d "{\"instanceId\":1001,\"targetUserIds\":[\"boss_liu\"],\"comment\":\"请知悉\"}"` |
| **分页查询收件箱与统计未读数 (`pageCcRecords` / `countUnreadCc`)** | `GET /page` · `GET /unread-count` | `curl "http://localhost:8080/sample/workflow/cc/unread-count" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: audit_archiver"` |
| **单条/批量标记抄送已读 (`markCcRead` / `markCcReadBatch`)** | `POST /{ccId}/read` · `POST /read-batch` | `curl -X POST "http://localhost:8080/sample/workflow/cc/3001/read" -H "X-Tenant-Id: tenant-demo" -H "X-User-Id: audit_archiver"` |
| **查看工作流 Micrometer 低基数指标快照** | `GET /sample/workflow/cc/metrics` | `curl "http://localhost:8080/sample/workflow/cc/metrics" -H "X-Tenant-Id: tenant-demo"` |

---

## 4. 全真自动化回归命令

```bash
mvn test -pl ateng-boot-workflow,ateng-boot-samples/ateng-boot-sample-workflow -am -T 1C -nsu -B
```

> 详细引擎设计原理、全量 API 全景速查矩阵、SPI 扩展与错误码字典，请参阅核心 Starter 文档：[ateng-boot-workflow README](../../ateng-boot-workflow/README.md)。
