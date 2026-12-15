# ateng-boot-workflow 轻量持久化审批工作流引擎 Starter

> 基于 **JDK 17 + Spring Boot `3.3.13` + 原生 JSON 流程图与表单 Schema** 构建的企业级轻量自研持久化审批工作流引擎。零重型第三方工作流包依赖与业务组织表耦合，开箱提供 **无环嵌套平衡 Fork-Join 状态机**、**单人 / 或签 / 全票与比例固定票数会签短路**、**退回兄弟分支清理与 `RETURNED` 发起人重提**、**零反射结构化条件树 DSL 与受控只读 SpEL 兜底**、**节点字段权限写入防越权守卫**、**7 表动态表前缀 (`MyBatis-Plus` / `Flyway` MySQL & PG 双库迁移) 与显式多租户** 及 **事务外置并发短锁与 `afterCommit` 轻量领域事件**，全面适配 OA 审批、费控报销、采购合同与 SaaS 多租户工作流底座。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / 枚举 / SPI | 关键配置项 (`ateng.boot.workflow.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (`*Test` / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **流程预检与草稿** | 拓扑干跑校验与草稿编辑 | `WorkflowTemplate` / `ProcessGraphValidator` / `GraphValidationResult` | 无 | `validateDefinition(graph)` / `saveDraft(SaveProcessDefinitionRequest)`（校验单起点、无环 DAG、连通性、排他默认边、嵌套平衡 Fork-Join，乐观锁保存草稿） | `ProcessGraphValidatorTest` / `WorkflowDefinitionController#validateDefinition` |
| **版本发布与治理** | 不可变快照与模板启停删 | `WorkflowTemplate` / `ProcessDefinitionStatus` / `ProcessPolicy` | 无 | `publishDefinition(processKey)` / `suspendDefinition(processKey)` / `resumeDefinition(processKey)` / `deleteDefinition(processKey)`（存在在途实例拒删 `65009`） | `WorkflowTemplateBasicFlowTest` / `WorkflowDefinitionController` |
| **定义投影查询** | 模板、版本与节点权限查询 | `WorkflowTemplate` / `ProcessDefinitionQuery` | 无 | `getDefinition(id)` / `getDefinitionByKey(key)` / `getDefinitionVersion(key, ver)` / `listDefinitionVersions(key)` / `pageDefinitions(query)` / `getFieldPermissions(key, ver, nodeId)` / `stripHiddenFields(key, ver, nodeId, formData)` | `WorkflowTemplateBasicFlowTest` / `WorkflowDefinitionController` |
| **实例发起与重提** | 绑定不可变版本启动与重提 | `WorkflowTemplate` / `StartProcessRequest` / `ResubmitProcessRequest` / `ProcessInstanceStatus` | `max-auto-steps` | `startProcess(request)` / `resubmit(request)`（防重 `businessKey` `65014`、外置实例锁包于单事务、触发 `SERVICE_TASK` 与条件重路由） | `WorkflowTemplateBasicFlowTest` / `WorkflowInstanceController` |
| **任务审批与会签** | 单人 / 或签 / 会签阈值短路 | `WorkflowTemplate` / `SignType` / `AndSignConfig` / `AndSignThresholdType` / `AndSignRejectPolicy` | 无 | `approveTask(ApproveTaskRequest)` / `rejectTask(RejectTaskRequest)`（`SINGLE`、`OR_SIGN`、`AND_SIGN` `ALL`/`PERCENTAGE`/`COUNT` 通过短路与 `IMPOSSIBLE_TO_PASS`/`ANY_REJECT` 裁决） | `WorkflowParallelAndAndSignTest` / `WorkflowTaskController` |
| **退回机制与防重** | 合法节点计算与安全回退 | `WorkflowTemplate` / `ReturnTaskRequest` / `ReturnableNodeVO` / `ExecutionTokenStatus` | 无 | `getReturnableNodes(taskId)` / `returnTask(ReturnTaskRequest)`（同作用域/跨上层及 `START` 退回，自动注销未决兄弟分支与任务） | `WorkflowReturnResubmitAndGovernanceTest` / `WorkflowTaskController#returnTask` |
| **转办撤回与特权** | 就地转办、三态撤回与兜底 | `WorkflowTemplate` / `WithdrawPolicy` / `WorkflowActionType` | 无 | `transferTask(request)` / `withdraw(request)` / `reassignTask(request)` / `terminateInstance(request)`（禁转己及同节点同僚 `65029`，管理员动作独立记流水） | `WorkflowReturnResubmitAndGovernanceTest` / `WorkflowTaskController` & `WorkflowInstanceController` |
| **抄送与任务查询** | 知会收件箱与待已办投影 | `WorkflowTemplate` / `CcReadStatus` / `WorkflowTaskStatus` | 无 | `ccProcess(req)` / `pageCcRecords(q)` / `countUnreadCc()` / `markCcRead(id)` / `markCcReadBatch(ids)` / `getInstance(id)` / `getInstanceVisibleFormData(id, nodeId)` / `pageInstances(q)` / `listTaskHistories(id)` / `getTask(id)` / `getTaskFieldPermissions(id)` / `getTaskVisibleFormData(id)` / `pageTodoTasks(q)` / `pageDoneTasks(q)` | `WorkflowTemplateBasicFlowTest` / `WorkflowCcController`, `WorkflowInstanceController` & `WorkflowTaskController` |
| **双层条件路由** | 零反射 DSL、SpEL 与连线元数据 | `WorkflowConditionEvaluator` / `WorkflowEdge`（含 `properties`） / `ConditionGroup` / `ConditionRule` / `ConditionLogic` / `ConditionOperator` | `max-condition-depth`, `condition.spel-enabled`, `condition.max-spel-length`, `condition.max-spel-ast-depth`, `condition.max-spel-ast-nodes` | 支持 13 类算子与 `form.*`/`vars.*`/`starter.*`/`tenantId` 取数，`BigDecimal` 精确数值比对；`WorkflowEdge.properties` 无损持久化设计器拐点/标签；SpEL 默认物理关闭，开启时复用 Core `SpelUtil` AST 护栏 | `WorkflowConditionAndFieldPermissionTest` / `ExpenseWorkflowScenarioService` |
| **选人来源与兜底** | 8 类选人来源与 4 态空处理 | `WorkflowAssigneeResolver` / `AssigneeType` / `EmptyAssigneePolicy` | `default-empty-assignee-policy`, `default-fallback-assignees` | 原生求解 `USERS`/`STARTER`/`FORM_FIELD`/`STARTER_SELECT`，SPI 扩展 `ROLES`/`DEPT_LEADER`/`REPORT_LINE`/`CUSTOM`；支持 `FAIL_FAST`/`AUTO_PASS`/`AUTO_REJECT`/`FALLBACK_ASSIGNEE` | `WorkflowTemplateBasicFlowTest` / `SampleOrgAssigneeResolver` |
| **自动节点与护卫** | 白名单服务任务与两级字段权限 | `WorkflowServiceTaskHandler` / `FieldPermissionGuard` / `FieldPermission` / `FieldPermissionMode` | `field-permission-mode`, `max-auto-steps` | `SERVICE_TASK` 按静态 `handlerKey` 同步入事务并注入 `variables`；`FieldPermissionGuard` 支持顶层及两级点分路径 `<parentKey>.<childKey>`（`List<Map>` / 嵌套 `Map`）防越权与防猜值侧信道（`65022`/`65023`），并提供 `stripHiddenFields` 非破坏性双重载裁剪 | `WorkflowServiceTaskConcurrencyAndObservabilityTest`, `WorkflowConditionAndFieldPermissionTest` / `BudgetComplianceServiceTaskHandler` |
| **三轨仓储与前缀** | 动态表前缀 7 表与双库迁移 | `WorkflowTableNames` / `WorkflowTableNameHandler` / `WorkflowTenantIgnoreTableProvider` / `WorkflowStorageMode` / `ProcessDefinitionRepository` / `ProcessDefinitionVersionRepository` / `ProcessInstanceRepository` / `ExecutionTokenRepository` / `WorkflowTaskRepository` / `TaskHistoryRepository` / `CcRecordRepository` | `enabled`, `table-prefix`, `storage-mode`, `in-memory-max-entries`, `flyway.enabled`, `flyway.module-name`, `flyway.history-table` | `自定义 Bean > MyBatis-Plus 7 表 > 内存兜底` 三级装配；表前缀正则 `^[a-z][a-z0-9_]{0,31}$`；协同 `FlywayModuleRegistration` 双库迁移与免全局 `LongValue` 冲突 | `WorkflowMybatisPlusDualDialectIntegrationTest` / `AtengWorkflowAutoConfigurationTest` |
| **短锁、事务与事件** | 并发保护、事务同步与事件 | `WorkflowLockProvider` / `WorkflowTransactionExecutor` / `WorkflowEventPublisher` / `WorkflowTenantProvider` / `WorkflowOperatorProvider` | `lock.wait-timeout`, `lock.lease-time`, `lock.key-prefix` | `Redis`（Lua `SET NX PX` + 持锁 `DEL`）或 JDK 17 `ReentrantLock`；提交后派发 `ProcessStartedEvent`/`ProcessResubmittedEvent`/`ProcessCompletedEvent`/`TaskCreatedEvent`/`TaskCompletedEvent`/`CcCreatedEvent` | `WorkflowServiceTaskConcurrencyAndObservabilityTest` / `SampleWorkflowEventRecorder` |
| **低基数度量错误码** | Micrometer 指标与领域状态码 | `WorkflowMetricsRecorder` / `WorkflowMetrics` / `WorkflowResultCode` | `metrics.enabled` | 注册 `ateng.workflow.instances.started`/`completed`、`ateng.workflow.tasks.actions`、`ateng.workflow.lock.conflicts`（Tag 仅 `status`/`action`）；专属号段 `65001 ~ 65035` | `WorkflowResultCodeAndPropertiesTest` / `WorkflowCcController#getMetricsSnapshot` |

---

## 1. 模块定位与快速起步

传统重型 BPMN 引擎往往带来庞大的 XML 解析器、几十张绑定死组织与用户体系的数据库表以及复杂的全局表名约定，难以快速融入高内聚的微服务或 SaaS 多租户架构。`ateng-boot-workflow` 坚持 **“只保留工作流确定性引擎内核，与业务单据、组织表及控制器彻底解耦”** 设计原则：用纯 JSON DAG 描述流程与节点权限，通过白名单 SPI 衔接组织体系与自动任务，可选联动 `ateng-boot-mybatis-plus` 与 `ateng-boot-flyway` 实现动态前缀 7 表落地，无库环境下亦可平稳回退为可配置容量的有界内存参考实现。模块按需选配，**不捆绑进入 `ateng-boot-all`**。

### Maven 依赖引入

**方式一：已导入 `ateng-boot-bom`（推荐，免写版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-workflow</artifactId>
</dependency>
```

**方式二：独立引入（显式声明当前稳定版本号）**

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-workflow</artifactId>
    <version>1.2.1</version>
</dependency>
```

> **可选协同依赖说明**：
> - 引入 `ateng-boot-mybatis-plus`（及数据源）后，自动将 7 张实体表切换为 MyBatis-Plus 持久仓储，并通过 `SpringWorkflowTransactionExecutor` 管理事务；
> - 引入 `ateng-boot-flyway` 后，前置注册独立模块 `FlywayModuleRegistration` 执行 MySQL / PostgreSQL 双库迁移并自动传入自定义 `table-prefix`；
> - 引入 `spring-boot-starter-data-redis`（存在 `StringRedisTemplate` Bean）后，自动升级实例短锁为 Lua 脚本原子分布式短锁；否则平滑降级为纯 JDK `ReentrantLock`；
> - 引入 `io.micrometer:micrometer-core` 与 Actuator（存在 `MeterRegistry` Bean）后，自动激活低基数指标采集器 `WorkflowMetrics`。

### 60 秒最小起步（1:1 提取自 Sample）

```yaml
ateng:
  boot:
    mybatis-plus:
      tenant:
        enabled: true
    flyway:
      enabled: true
      vendor:
        resolve-h2-compatibility-mode: true
    workflow:
      enabled: true
      table-prefix: oa_
      storage-mode: AUTO
      field-permission-mode: REJECT
      flyway:
        enabled: true
      metrics:
        enabled: true
```

```java
@RestController
@RequestMapping("/sample/workflow/instances")
@RequiredArgsConstructor
public class WorkflowInstanceController {

    private final WorkflowTemplate workflowTemplate;

    @PostMapping("/start")
    public Result<ProcessInstanceVO> startProcess(@Valid @RequestBody StartExpenseInstanceHttpRequest request) {
        StartProcessRequest cmd = StartProcessRequest.builder()
                .processKey(request.getProcessKey())
                .versionNo(request.getVersionNo())
                .businessKey(request.getBusinessKey())
                .title(request.getTitle())
                .formData(request.getFormData())
                .variables(request.getVariables())
                .starterSelectedAssignees(request.getStarterSelectedAssignees())
                .ccUserIds(request.getCcUserIds())
                .comment(request.getComment())
                .preventDuplicateActiveBusinessKey(request.getPreventDuplicateActiveBusinessKey())
                .build();
        return Result.success(workflowTemplate.startProcess(cmd));
    }
}
```

---

## 2. 核心架构与设计不变量

```mermaid
flowchart TB
    APP["宿主 Controller / Service"] --> FACADE["WorkflowTemplate（无状态唯一主门面）"]

    subgraph GUARD["并发短锁与双阶段防线（严格外置）"]
        LOCK["WorkflowLockProvider（Redis Lua 分布式短锁 / JDK ReentrantLock）"]
        TX["WorkflowTransactionExecutor（单物理事务边界）"]
        EVT["WorkflowEventPublisher（TransactionUtil afterCommit 派发）"]
    end

    subgraph ENGINE["纯原生 DAG 状态机内核"]
        VAL["ProcessGraphValidator + ProcessGraphTopology（DAG & 嵌套平衡 Fork-Join）"]
        COND["WorkflowConditionEvaluator（零反射条件树 DSL / 受控 SpEL）"]
        FPM["FieldPermissionGuard（formData 与 variables 物理隔离防越权）"]
        SPI["WorkflowAssigneeResolver · WorkflowServiceTaskHandler"]
    end

    subgraph STORAGE["三级仓储装配（Custom > MyBatis-Plus 7 表 > Bounded InMemory）"]
        REPO["7 大 Repository SPI"]
        INFRA["AtengWorkflowInfrastructureAutoConfiguration（table-prefix · 租户豁免 · Flyway）"]
    end

    FACADE --> LOCK
    LOCK --> TX
    TX --> ENGINE
    TX --> EVT
    ENGINE --> REPO
    REPO --> INFRA
```

### 核心设计不变量

1. **严格 DAG 与嵌套平衡 Fork-Join**：流程图必须且仅有 1 个 `START`、至少 1 个 `END`、全图连通无孤岛与环路；并行 `FORK` 与 `JOIN` 严格成对、作用域栈完全对称，严禁未闭合分支直连外部路径或跨并行域直接汇聚。
2. **主模板与不可变版本快照隔离**：`wf_process_def` 保存可编辑草稿；每次发布在验证全图拓扑合法性后生成不可变 `wf_process_def_version` 快照，在途 `wf_instance` 永久绑定发起版本号，改版零污染在途审批。
3. **锁包事务外置与提交后事件**：实例级并发修改严格遵守 **“获取 `WorkflowLockProvider` 短锁 -> 开启单事务更新多表 + 状态机推进 -> 提交事务并触发 `TransactionUtil.executeAfterCommit` 派发 6 类事件与低基数指标 -> `finally` 安全释放短锁”**。
4. **`formData` 与 `variables` 双域安全隔离**：业务表单载荷 `formData` 在入参合并前受 `FieldPermissionGuard` 按节点权限矩阵（覆盖顶层及 `<parentKey>.<childKey>` 两级集合/嵌套子对象）强制检查或防越权剥离，并通过 `stripHiddenFields` / `getTaskVisibleFormData` / `getInstanceVisibleFormData` 提供读取侧非破坏性 `HIDDEN` 裁剪（`getInstance()` 仍保持内存真明文）；服务端路由决策变量 `variables` 仅受流程发起参数与白名单 `SERVICE_TASK` 控制，表单提交不可覆盖。
5. **三轨优先级零冲突仓储**：仓储 Bean 始终遵循 **`自定义仓储 Bean > MyBatis-Plus 7 表持久化 > 有界内存参考仓储`** 优先级；设为 `MYBATIS_PLUS` 或 `CUSTOM_ONLY` 时严禁悄悄降级回内存模式，缺持久化即启动期 Fail-Fast。
6. **显式 `VARCHAR(64)` 租户与免类型强转豁免**：7 张表强制使用 `VARCHAR(64)` 租户列且在 `MyBatis-Plus` 仓储层显式追加 `tenant_id` 等值约束，同时通过 `WorkflowTenantIgnoreTableProvider` 自动跳过全局租户拦截器对纯数字租户改写为 SQL `LongValue` 导致的 PostgreSQL 类型不兼容故障。

---

## 3. 流程定义治理、拓扑干跑预检与不可变版本

### 3.1 干跑校验、草稿保存与不可变版本发布

#### 专属 YAML 配置

```yaml
# 流程定义校验与乐观锁版本保存依赖核心自动装配，无需额外专用开关
ateng:
  boot:
    workflow:
      enabled: true
```

#### 实战业务示例（提取自 Sample `WorkflowDefinitionController` / `ExpenseWorkflowScenarioService`）

```java
// 1. 干跑预检流程图（只读无持久化副作用）
GraphValidationResult check = workflowTemplate.validateDefinition(graph);

// 2. 保存流程定义草稿并发布为不可变版本快照
SaveProcessDefinitionRequest draftRequest = SaveProcessDefinitionRequest.builder()
        .processKey("expense_reimbursement")
        .name("企业费用报销审批流")
        .category("FINANCE_EXPENSE")
        .graph(graph)
        .formSchema(formSchema)
        .fieldPermissions(fieldPermissions)
        .policy(ProcessPolicy.builder()
                .withdrawPolicy(WithdrawPolicy.BEFORE_FIRST_APPROVAL)
                .preventDuplicateActiveBusinessKey(Boolean.TRUE)
                .build())
        .build();

workflowTemplate.saveDraft(draftRequest);
ProcessDefinitionVersionVO publishedVersion = workflowTemplate.publishDefinition("expense_reimbursement");
```

#### 机制与边界说明

- `validateDefinition` 独立校验全图节点唯一性、出度/入度约束（例如 `EXCLUSIVE_GATEWAY` 必须且仅允许 1 条 `defaultEdge=true` 边、非默认边必须配条件）、无环 DAG 拓扑序、不可达/死端与嵌套并行作用域；发布时同步调用同款硬校验，未通过直接抛出 `WorkflowResultCode.PROCESS_GRAPH_INVALID`（`65011`）。
- 多次修改草稿后再次 `publishDefinition` 时，`latestVersion` 递增并冻结一份全新 `ProcessDefinitionVersion` 记录，已有在途实例仍按其启动版本号执行，互不影响。

### 3.2 流程定义挂起、恢复与安全删除

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      enabled: true
```

#### 实战业务示例（提取自 Sample `WorkflowDefinitionController`）

```java
// 挂起流程主模板：新发起实例被拒（65008），已运行实例可继续批结
ProcessDefinitionVO suspended = workflowTemplate.suspendDefinition("seal_apply");

// 恢复已挂起流程主模板
ProcessDefinitionVO resumed = workflowTemplate.resumeDefinition("seal_apply");

// 分页查询流程定义与全部历史版本快照
ProcessDefinitionQuery query = new ProcessDefinitionQuery();
query.setCurrent(1);
query.setSize(10);
query.setStatus(ProcessDefinitionStatus.PUBLISHED);
PageResult<ProcessDefinitionVO> defs = workflowTemplate.pageDefinitions(query);
List<ProcessDefinitionVersionVO> versions = workflowTemplate.listDefinitionVersions("seal_apply");

// 删除流程定义（仅当无 RUNNING / RETURNED 在途实例时允许软删除）
workflowTemplate.deleteDefinition("seal_apply");
```

#### 机制与边界说明

- 对 `DRAFT` 或 `SUSPENDED` 状态的流程执行 `startProcess` 立即抛出 `PROCESS_DEF_STATE_INVALID`（`65008`）；
- 若存在处于 `RUNNING` 或 `RETURNED` 状态的在途实例，调用 `deleteDefinition` 将被强制阻断并抛出 `PROCESS_DEF_HAS_ACTIVE_INSTANCES`（`65009`）；待全部实例到达终态后执行乐观锁软删（`deleted = id` 主键占位）。

---

## 4. 审批流转引擎、双层条件与并发协同节点

### 4.1 排他网关双层条件求值（结构化 DSL 与受控只读 SpEL）

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      max-condition-depth: 16           # 条件逻辑树 AND/OR/NOT 最大允许嵌套深度（[1, 64]）
      condition:
        spel-enabled: false             # 默认物理关闭 SpEL 兜底（高安全等级场景保持关闭）
        max-spel-length: 512            # 仅 spel-enabled=true 生效：表达式长度硬上限
        max-spel-ast-depth: 32          # 仅 spel-enabled=true 生效：AST 最大嵌套深度
        max-spel-ast-nodes: 128         # 仅 spel-enabled=true 生效：AST 最大节点数
```

#### 实战业务示例（提取自 Sample `ExpenseWorkflowScenarioService`）

```java
// 构造高额报销组合条件：form.amount >= 10000 且 vars.riskLevel == "HIGH"
ConditionGroup highAmountCondition = ConditionGroup.builder()
        .logic(ConditionLogic.AND)
        .rules(List.of(
                ConditionRule.builder()
                        .fieldPath("form.amount")
                        .operator(ConditionOperator.GE)
                        .value(10000)
                        .build(),
                ConditionRule.builder()
                        .fieldPath("vars.riskLevel")
                        .operator(ConditionOperator.EQ)
                        .value("HIGH")
                        .build()
        ))
        .build();

WorkflowEdge highAmountEdge = WorkflowEdge.builder()
        .edgeId("e_high_amount")
        .edgeName("高额费用 (>=10000)")
        .sourceNodeId("amount_gateway")
        .targetNodeId("parallel_fork")
        .priority(10)
        .defaultEdge(Boolean.FALSE)
        .conditionGroup(highAmountCondition)
        .properties(Map.of(
                "pointsList", List.of(Map.of("x", 320, "y", 180), Map.of("x", 480, "y", 120)),
                "labelOffset", Map.of("dx", 12, "dy", -8)
        ))
        .build();
```

#### 机制与边界说明

- **默认纯 Java 条件树 DSL**：零反射点分解析 `form.*`、`vars.*`、`starter.id` 与 `tenantId`（无前缀时先查 `formData` 再查 `variables`），数值比较统一转换 `BigDecimal` 消除浮点与整长型误差，按 `priority` 升序评估，首条命中即短路路由，均未命中则流向唯一 `defaultEdge=true` 默认边；
- **连线扩展元数据对称支持**：`WorkflowEdge.properties`（默认空 `LinkedHashMap`）与 `WorkflowNode.properties` 完全对称，保障前端可视化设计器导出的折线拐点（`pointsList`）、标签偏移（`labelOffset`）及业务扩展属性在 `ProcessGraph` 序列化与数据库持久往返中无损保留，对未传该字段的旧版 JSON 100% 向后兼容；
- **SpEL 安全边界**：仅当连线配置了 `spelExpression` 而无 `conditionGroup` 时触发兜底；若 `condition.spel-enabled=false` 立即抛出 `SPEL_DISABLED`（`65021`）；开启时委托 Core `SpelUtil` 以 `SimpleEvaluationContext.forReadOnlyDataBinding()` 阻断任意类实例化、方法/构造器调用及过深表达式。

### 4.2 嵌套平衡并行 Fork-Join 与同步 `SERVICE_TASK` 自动节点

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      max-auto-steps: 64                # 单次流转推进允许连续自动执行节点上限（[1, 1024]），防止死循环
```

#### 实战业务示例（提取自 Sample `BudgetComplianceServiceTaskHandler` & `ExpenseWorkflowScenarioService`）

```java
// 1. 静态白名单自动服务节点实现（禁止使用全类名反射）
@Component
public class BudgetComplianceServiceTaskHandler implements WorkflowServiceTaskHandler {

    public static final String HANDLER_KEY = "budgetComplianceCheck";

    @Override
    public String getHandlerKey() {
        return HANDLER_KEY;
    }

    @Override
    public Map<String, Object> execute(ServiceTaskContext context) {
        BigDecimal amount = new BigDecimal(context.getFormData().get("amount").toString());
        boolean highAmount = amount.compareTo(new BigDecimal("10000")) >= 0;
        Map<String, Object> outputVars = new LinkedHashMap<>();
        outputVars.put("budgetChecked", Boolean.TRUE);
        outputVars.put("riskLevel", highAmount ? "HIGH" : "NORMAL");
        outputVars.put("auditChannel", highAmount ? "PARALLEL_FINANCE_LEGAL" : "FAST_TRACK");
        return outputVars;
    }
}

// 2. 在图中声明 SERVICE_TASK 与成对闭合的 PARALLEL_GATEWAY (FORK / JOIN)
WorkflowNode.builder()
        .nodeId("budget_check")
        .nodeType(WorkflowNodeType.SERVICE_TASK)
        .handlerKey(BudgetComplianceServiceTaskHandler.HANDLER_KEY)
        .build();
WorkflowNode.builder()
        .nodeId("parallel_fork")
        .nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
        .gatewayRole(ParallelGatewayRole.FORK)
        .build();
```

#### 机制与边界说明

- 进入 `PARALLEL_GATEWAY(FORK)` 时按出边数裂变为多个携带 `parentTokenId` 的子 `ExecutionToken` 各自独立推进；子分支抵达对应 `JOIN` 网关后进入 `WAITING_JOIN`，直到同一父令牌下所有兄弟分支到达汇聚栅栏才唤醒父路径并关闭全部子令牌；
- `SERVICE_TASK` 在当前实例事务内同步执行，返回值自动合并写入 `instance.variables` 供下游网关求值；若 `handlerKey` 未注册抛 `SERVICE_TASK_NOT_FOUND`（`65031`），运行异常转译保留原始 `cause` 抛 `SERVICE_TASK_FAILED`（`65032`）并整体事务回滚；连续自动步数超限立即抛 `MAX_AUTO_STEPS_EXCEEDED`（`65033`）。

### 4.3 `SINGLE` / `OR_SIGN` / `AND_SIGN` 阈值短路与空审批人四态兜底

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      default-empty-assignee-policy: FAIL_FAST    # FAIL_FAST / AUTO_PASS / AUTO_REJECT / FALLBACK_ASSIGNEE
      default-fallback-assignees:
        - mgr_zhang                               # 节点采用 FALLBACK_ASSIGNEE 且未单配列表时回落此处
```

#### 实战业务示例（提取自 Sample `ExpenseWorkflowScenarioService`）

```java
// 1. 高管委员会 3 人会签：支持按 COUNT(2票) 提前短路放行，剩余 ceo_sun 自动置为 CANCELLED
WorkflowNode committeeSign = WorkflowNode.builder()
        .nodeId("committee_sign")
        .nodeName("高管委员会会签（3人过2票短路）")
        .nodeType(WorkflowNodeType.USER_TASK)
        .signType(SignType.AND_SIGN)
        .andSignConfig(AndSignConfig.builder()
                .thresholdType(AndSignThresholdType.COUNT)
                .thresholdValue(2)
                .rejectPolicy(AndSignRejectPolicy.IMPOSSIBLE_TO_PASS)
                .build())
        .assigneeConfig(AssigneeConfig.builder()
                .type(AssigneeType.ROLES)
                .values(List.of("EXEC_COMMITTEE"))
                .build())
        .build();

// 2. 部门领导审批：结合 EmptyAssigneePolicy 防止主数据缺人时卡单
WorkflowNode deptApprove = WorkflowNode.builder()
        .nodeId("dept_approve")
        .nodeType(WorkflowNodeType.USER_TASK)
        .signType(SignType.SINGLE)
        .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.DEPT_LEADER).level(1).build())
        .emptyAssigneePolicy(EmptyAssigneePolicy.FALLBACK_ASSIGNEE)
        .fallbackAssignees(List.of("mgr_zhang"))
        .build();
```

#### 机制与边界说明

- **`OR_SIGN`（或签）**：同轮生成多人 `PENDING` 任务，任一人同意/驳回/退回即结束本轮并将同节点兄弟待办置为 `CANCELLED`；
- **`AND_SIGN`（会签）**：支持 `ALL`（全票）、`PERCENTAGE`（向上取整百分比，如 5 人 `60%` 需 3 票）、`COUNT`（固定票数）；当票数达标时触发提前短路推进并取消剩余待办；驳回时按 `IMPOSSIBLE_TO_PASS`（剩余待办与已通过总和不足阈值即判负终结，仍有可能达标则继续等待）或 `ANY_REJECT`（一票否决）裁决；
- **空审批人四态兜底**：按“节点配置 > 全局 `default-empty-assignee-policy`”生效，`FAIL_FAST` 抛 `ASSIGNEE_EMPTY`（`65018`）回滚；`AUTO_PASS` 写入 `TaskHistory(AUTO_PASS)` 后继续推进；`AUTO_REJECT` 终结实例为 `REJECTED`；`FALLBACK_ASSIGNEE` 优先取节点兜底人列表，其次回落全局 `default-fallback-assignees`。

---

## 5. 表单权限守卫、退回重提与协同治理解析

### 5.1 节点字段权限矩阵与服务端写入防越权守卫

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      field-permission-mode: REJECT     # REJECT: 越权写入 READONLY/HIDDEN 字段报错(65022); IGNORE: 静默剥离
```

#### 实战业务示例（提取自 Sample `ExpenseWorkflowScenarioService`、`WorkflowTaskController`、`WorkflowInstanceController` & `WorkflowDefinitionController`）

```java
// 1. 定义各节点字段交叉权限矩阵（支持顶层字段与 <parentKey>.<childKey> 两级集合/子对象路径）
Map<String, Map<String, FieldPermission>> permissions = new LinkedHashMap<>();
permissions.put("start", Map.of(
        "amount", FieldPermission.REQUIRED,
        "financeRemark", FieldPermission.HIDDEN,
        "items.amount", FieldPermission.REQUIRED,
        "items.internalCostNote", FieldPermission.HIDDEN));
permissions.put("dept_approve", Map.of(
        "amount", FieldPermission.READONLY,
        "deptRemark", FieldPermission.EDITABLE,
        "financeRemark", FieldPermission.HIDDEN,
        "items.unitPrice", FieldPermission.READONLY,
        "items.amount", FieldPermission.REQUIRED,
        "items.internalCostNote", FieldPermission.HIDDEN,
        "items.auditMemo", FieldPermission.EDITABLE));

// 2. 前端动态渲染前：查询当前待办任务权限与按节点裁剪 HIDDEN 字段后的可见表单数据
Map<String, FieldPermission> nodePerms = workflowTemplate.getTaskFieldPermissions(taskId);
Map<String, Object> taskVisibleForm = workflowTemplate.getTaskVisibleFormData(taskId);
Map<String, Object> nodeVisibleForm = workflowTemplate.getInstanceVisibleFormData(instanceId, "dept_approve");
Map<String, Object> strippedManual = workflowTemplate.stripHiddenFields(
        "expense_reimbursement", 1, "dept_approve", rawFormData);

// 3. 审批提交表单：校验顶层及集合行内 READONLY/HIDDEN/REQUIRED（改只读或传隐藏列触发 65022）
workflowTemplate.approveTask(ApproveTaskRequest.builder()
        .taskId(taskId)
        .comment("明细合规")
        .formData(Map.of(
                "deptRemark", "部门主管核实通过",
                "items", List.of(
                        Map.of("itemName", "机票", "unitPrice", 2000.00, "amount", 2000, "auditMemo", "航旅核验一致"),
                        Map.of("itemName", "酒店", "amount", 1000)
                )))
        .build());
```

#### 机制与边界说明

- **两级点分路径与顶层兼容**：支持顶层字段及恰好含一个分隔点的两级路径 `<parentKey>.<childKey>`（同时覆盖 `List<Map>` 明细集合行级子列与单层嵌套 `Map` 子对象；3 级及以上或畸形点键如 `.a`、`a.` 及顶层字面量含点键优先按顶层精确键向后兼容）；
- **行索引对齐与数值精确判等**：明细集合按纯行索引对齐，`READONLY` 子列使用 `BigDecimal` 进行跨数值类型精确判等（容忍 `2000` 与 `2000.00` 浮点/整型往返漂移，严格拒绝 `"2000"` 与 `2000` 类型混用；含受保护子列时删行或重排引起索引错位视为越权）；新增行（或新建嵌套 `Map`）容忍 `null`/空白占位并自动剥离，但严格拦截含 `0`、`false` 在内的任意真实值；
- **`HIDDEN` 防猜值侧信道与受保护列回填**：`HIDDEN` 子列采取**“键出现即违规”**零容忍策略（无论改值、猜中相同原值或传 `null` 均按 `REJECT` 抛 `65022` / `IGNORE` 剥离），杜绝猜值 Oracle 侧信道；`List<Map>` 采用“整行快照 + 受保护列回填”（可编辑单元格省略即清空，既有行未提交或被剥离的 `READONLY`/`HIDDEN` 列自动从原行回填保留），单层嵌套 `Map` 采用 Patch 增量合并保留未提及键；
- **顶层硬门禁、无 Schema 边界与类型混淆防卫**：当顶层 `parentKey` 自身标为 `READONLY` 或 `HIDDEN` 时优先拦截整表写入与整表裁剪并跳过其子列 `REQUIRED` 校验；在无 `formSchema` 约束下 `parentKey` 为 `null`、空 `List` `[]` 或空 `Map` `{}` 时子列 `REQUIRED` 不单独报错（如需强制非空由顶层 `parentKey: REQUIRED` 约束），非空容器任一行/子键缺失立即抛出 `FIELD_REQUIRED_MISSING`（`65023`）；对非空受保护容器提交 `null`、标量、反向容器或非 `Map` 行元素按 `65022` 严格阻断或 `IGNORE` 保留原值；
- **非破坏性读取裁剪与内存真明文**：`FieldPermissionGuard#stripHiddenFields` 双重载与 `WorkflowTemplate` 裁剪门面（`stripHiddenFields` / `getTaskVisibleFormData` / `getInstanceVisibleFormData`）均基于深度克隆返回新可变 Map、绝不篡改入参或持久化明文，而 `getInstance(instanceId)` 继续返回完整内存真明文保持 100% 向后兼容。

### 5.2 退回重提、`transferTask` 转办、`withdraw` 撤回与管理员兜底

#### 专属 YAML 配置

```yaml
# 流程级撤回开关由定义内的 ProcessPolicy.withdrawPolicy 控制，无需额外全局 YAML 项
ateng:
  boot:
    workflow:
      enabled: true
```

#### 实战业务示例（提取自 Sample `WorkflowTaskController` & `WorkflowInstanceController`）

```java
// 1. 查询合法可退回节点清单与执行退回（退至 START 时实例进入 RETURNED 并注销兄弟分支）
List<ReturnableNodeVO> candidates = workflowTemplate.getReturnableNodes(taskId);
workflowTemplate.returnTask(ReturnTaskRequest.builder()
        .taskId(taskId)
        .targetNodeId("start")
        .comment("金额可拆单降档，退回重报")
        .build());

// 2. 仅原发起人可将 RETURNED 实例补充修改表单/自选人后重提（触发条件网关重路由）
workflowTemplate.resubmit(ResubmitProcessRequest.builder()
        .instanceId(instanceId)
        .formData(Map.of("amount", 3000))
        .comment("调减至3000元")
        .build());

// 3. 就地转办（禁止转己及同节点已持有 PENDING 的同僚，抛 65029）
workflowTemplate.transferTask(TransferTaskRequest.builder()
        .taskId(taskId)
        .targetUserId("fin_proxy")
        .comment("休假代办")
        .build());

// 4. 发起人撤回（BEFORE_FIRST_APPROVAL 默认仅未产生 APPROVE 历史或 RETURNED 态允许）与管理员特权兜底
workflowTemplate.withdraw(WithdrawProcessRequest.builder().instanceId(govInstId).comment("主动撤回").build());
workflowTemplate.reassignTask(ReassignTaskRequest.builder().taskId(adminTaskId).targetUserId("backup_mgr").comment("管理员改派").build());
workflowTemplate.terminateInstance(TerminateInstanceRequest.builder().instanceId(adminInstId).comment("管理员强终").build());
```

#### 机制与边界说明

- **退回域安全边界**：`getReturnableNodes` 与 `returnTask` 共享同一拓扑祖先计算器：允许退回当前分支此前真实走过的前置 `USER_TASK` 或跨越整层 `FORK` 回到公共上层 `USER_TASK` / `START`（`START` 暂停为 `RETURNED` 等发起人 `resubmit`）；严禁跨入未归属自己的另一并行兄弟分支，执行后自动注销当前作用域内全部未决兄弟令牌与待办任务；
- **重名事务审计隔离**：普通转办记录 `TRANSFER`，管理员改派独立记录 `ADMIN_REASSIGN`、强终记录 `ADMIN_TERMINATE`，两类特权操作在实例锁与独立方法边界内审计可追溯。

### 5.3 抄送任务与收件箱管理

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      enabled: true
```

#### 实战业务示例（提取自 Sample `WorkflowCcController`）

```java
// 1. 对任意在途或已结流程执行人工抄送
workflowTemplate.ccProcess(CcProcessRequest.builder()
        .instanceId(instanceId)
        .targetUserIds(List.of("boss_liu"))
        .comment("请知悉")
        .build());

// 2. 查询当前操作人未读计数、分页收件箱与单条/批量核销已读
long unread = workflowTemplate.countUnreadCc();
CcRecordQuery ccQuery = new CcRecordQuery();
ccQuery.setCurrent(1);
ccQuery.setSize(10);
ccQuery.setInstanceId(instanceId);
PageResult<CcRecordVO> ccPage = workflowTemplate.pageCcRecords(ccQuery);
workflowTemplate.markCcRead(ccId);
int updatedCount = workflowTemplate.markCcReadBatch(ccIds);
```

#### 机制与边界说明

- 自动节点 `CC_TASK` 以及在 `start` / `resubmit` / `approve` / `reject` / `return` / `transfer` 请求中附带的 `ccUserIds`，均由引擎自动按用户去重生成 `CcRecord(UNREAD)` 并纳入事务提交后 `CcCreatedEvent`；`CC_TASK` 非阻塞，创建记录后立即向后流转。

---

## 6. 持久化表前缀、多租户、外置短锁与 SPI 扩展治理

### 6.1 7 表可配动态表前缀、`Flyway` 双库迁移与显式多租户

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    mybatis-plus:
      tenant:
        enabled: true                    # 即使业务全局开启行级多租户，Workflow 7 表也自动安全豁免
    flyway:
      enabled: true
      vendor:
        resolve-h2-compatibility-mode: true
    workflow:
      table-prefix: oa_                  # 物理表重命名为 oa_process_def ~ oa_cc_record（默认 wf_）
      storage-mode: AUTO                 # AUTO / MYBATIS_PLUS / IN_MEMORY / CUSTOM_ONLY
      in-memory-max-entries: 10000       # IN_MEMORY / AUTO 无数据库降级时的单表容量上限
      flyway:
        enabled: true
        module-name: workflow
        history-table: flyway_schema_history_workflow
```

#### 7 张引擎物理表清单（默认前缀 `wf_`，全表支持任意 `^[a-z][a-z0-9_]{0,31}$` 前缀）

| 逻辑表名 | 实体基类 | 核心职责与并发隔离字段 |
| :--- | :--- | :--- |
| `wf_process_def` | `BaseFullEntity` | 流程主模板定义、草稿 JSON 图/表单/权限、`latest_version`、`published_version`、`version` 乐观锁与 `deleted = id` 逻辑删除 |
| `wf_process_def_version` | `BaseEntity` | 不可变已发布版本快照（完整冻结拓扑、Schema 与策略），`(tenant_id, process_key, version_no)` 唯一约束 |
| `wf_instance` | `BaseFullEntity` | 流程运行实例、状态机终/挂态、`form_data` & `variables` 双 JSON 字段隔离、`version` 乐观锁 |
| `wf_execution_token` | `BaseFullEntity` | DAG 与并行 Fork-Join 执行令牌树（`parent_token_id`/`fork_node_id`/`join_node_id`/`status`） |
| `wf_task` | `BaseFullEntity` | 人工审批任务待/已办工作项、`sign_type`、`status`、`due_time` 及并发防重乐观锁 |
| `wf_task_history` | `BaseEntity` | 全链路只追加审计动作流水（14 类 `WorkflowActionType`、`operator_id`、`target_user_id`、`target_node_id`） |
| `wf_cc_record` | `BaseEntity` | 抄送收件箱记录、`read_status`（`UNREAD`/`READ`）与 `read_time` |

#### 机制与边界说明

- **三步前置零冲突装配**：`AtengWorkflowInfrastructureAutoConfiguration` 在 `AtengMybatisPlusAutoConfiguration` 与 `AtengFlywayAutoConfiguration` 启动之前注册 `WorkflowTenantIgnoreTableProvider`（将逻辑表与前缀后物理表同时豁免于全局多租户 SQL 改写，杜绝纯数字租户 `"10086"` 被改为 `LongValue` 导致 PG `VARCHAR` 报错）、`WorkflowTableNameHandler`（O(1) 路由前缀且与宿主 `DynamicTableNameInnerInterceptor` 多处理器聚合共存）以及 `FlywayModuleRegistration`（使用隔离脚本路径 `classpath:db/ateng-workflow/{vendor}` 与占位符 `${wf_table_prefix}` 执行内置 MySQL 8 与 PostgreSQL `V1__init_workflow_tables.sql`，刻意避开 `classpath:db/migration` 默认递归扫描防止双库 V1 碰撞）。

### 6.2 事务外置实例并发短锁与 `afterCommit` 领域事件

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      lock:
        wait-timeout: 5s                 # 获取实例互斥短锁等待超时（不能为负）
        lease-time: 30s                  # Redis 分布式短锁最大防死锁租约时长（须 > 0）
        key-prefix: "ateng:wf:lock:"     # Redis 短锁键前缀（格式：<prefix><tenantId>:<instanceId>）
```

#### 实战业务示例（提取自 Sample `SampleWorkflowEventRecorder`）

```java
@Component
public class SampleWorkflowEventRecorder {

    @EventListener
    public void onWorkflowEvent(WorkflowEvent event) {
        // 仅当包含状态变更的物理事务成功提交 (TransactionSynchronization.afterCommit) 后触发：
        // ProcessStartedEvent / ProcessResubmittedEvent / ProcessCompletedEvent /
        // TaskCreatedEvent / TaskCompletedEvent / CcCreatedEvent
        if (event instanceof ProcessCompletedEvent completed) {
            // 通知外部单据更新审批终态，不因业务回调异常造成工作流状态回滚
        }
    }
}
```

#### 机制与边界说明

- 存在 `StringRedisTemplate` 时自动启用 `RedisWorkflowLockProvider`（单键 `SET key token NX PX leaseMillis` 加锁与 Lua 比对持锁 `token` 释放）；无 Redis 时自动降级为 `LocalWorkflowLockProvider`（基于分段锁键表与虚拟线程安全 `ReentrantLock`，零 `synchronized` 阻塞 Carrier 线程）；加锁超时或冲突统一计数 `lock.conflicts` 并抛 `LOCK_ACQUIRE_FAILED`（`65026`）；
- 所有 6 类领域事件均在事务成功提交后派发，任何一次回滚均保证 **0 事件、0 指标脏计**；若使用纯内存参考模式，`InMemoryWorkflowTransactionExecutor` 同样提供深拷贝快照级失败回滚保障。

### 6.3 全量 SPI 扩展接管与 Micrometer 低基数指标

#### 专属 YAML 配置

```yaml
ateng:
  boot:
    workflow:
      metrics:
        enabled: true                    # 容器存在 MeterRegistry 时自动启用低基数 Counter 采集
```

#### 全量 SPI 扩展接入点（全部支持注册 Spring `@Bean` 自动接管）

| SPI / 扩展接口 | 默认实现行为 | 生产接管典型场景 |
| :--- | :--- | :--- |
| `WorkflowAssigneeResolver` | 引擎原生仅解算 4 类零组织表类型 | 按需解析 `ROLES`、`DEPT_LEADER`、`REPORT_LINE`、`CUSTOM`，或覆写 `supports(type)` 接管内置选人（示例见 `SampleOrgAssigneeResolver`） |
| `WorkflowServiceTaskHandler` | 按 `handlerKey` 精确路由 | 为每个 `SERVICE_TASK` 编写无状态业务处理 Bean 并将路由键写入实例 `variables`（示例见 `BudgetComplianceServiceTaskHandler`） |
| `WorkflowTenantProvider` | `DefaultWorkflowTenantProvider`（读取 Core `TenantContextHolder`） | 自定义从 JWT / 请求网关 / 会话模型提取显式租户标识 |
| `WorkflowOperatorProvider` | `DefaultWorkflowOperatorProvider`（读取 Core `UserContextHolder`） | 接入 Sa-Token `LoginHelper` 或外部认证上下文提取当前操作人 |
| `WorkflowConditionEvaluator` | `DefaultWorkflowConditionEvaluator`（DSL + 可选只读 SpEL） | 接入自定义风控规则引擎或决策表服务 |
| `WorkflowEventPublisher` | `DefaultWorkflowEventPublisher`（Spring `ApplicationEventPublisher`） | 直接将提交后事件转发至 MQ（Kafka / RocketMQ）或 Webhook 网关 |
| `WorkflowLockProvider` | `RedisWorkflowLockProvider` / `LocalWorkflowLockProvider` | 接入 Redisson Watchdog 锁、Zookeeper 或定制多区协调锁 |
| `WorkflowTransactionExecutor` | `SpringWorkflowTransactionExecutor` / `InMemoryWorkflowTransactionExecutor` | 定制事务传播级别或数据源路由事务包装 |
| `WorkflowMetricsRecorder` | `WorkflowMetrics`（无 `MeterRegistry` 回退 `noop`） | 自定义告警埋点或对接企业专有监控系统 |
| 7 大仓储 SPI (`*Repository`) | `MybatisPlus*Repository` / `InMemory*Repository` | 替换为分库分表、`JdbcTemplate` 或第三方独立审批中心存储 |

#### 实战 SPI 接管示例（提取自 Sample `SampleOrgAssigneeResolver`）

```java
@Component
public class SampleOrgAssigneeResolver implements WorkflowAssigneeResolver {

    @Override
    public List<String> resolve(AssigneeResolveContext context) {
        if (context == null || context.getAssigneeConfig() == null || context.getAssigneeConfig().getType() == null) {
            return Collections.emptyList();
        }
        AssigneeConfig config = context.getAssigneeConfig();
        return switch (config.getType()) {
            case ROLES -> resolveByRoles(config);
            case DEPT_LEADER -> resolveByDeptLeader(context, config);
            case REPORT_LINE -> resolveByReportLine(context, config);
            case CUSTOM -> resolveByCustomRule(config);
            default -> Collections.emptyList();
        };
    }
}
```

#### 机制与边界说明

- **选人接管规则**：默认仅对 `ROLES`/`DEPT_LEADER`/`REPORT_LINE`/`CUSTOM` 委派至 `WorkflowAssigneeResolver`；若业务需覆写内置类型（如接管 `STARTER_SELECT`），只需在自定义实现中覆写 `supports(AssigneeType)` 返回 `true` 即可按 Spring `@Order` 优先级优先拦截；
- **低基数 Micrometer 指标说明**：仅注册 `ateng.workflow.instances.started`、`ateng.workflow.instances.completed`（tag: `status`）、`ateng.workflow.tasks.actions`（tag: `action`）与 `ateng.workflow.lock.conflicts`，严格禁止将 `tenantId`、`instanceId`、`processKey` 或 `nodeId` 作为指标标签，彻底杜绝时序指标基数爆炸（详见 Sample `WorkflowCcController#getMetricsSnapshot`）。

---

## 7. 完整 YAML 配置属性清单与错误码字典

### 7.1 `ateng.boot.workflow.*` 全量配置参考

| 配置键 | 默认值 | 说明与校验范围 |
| :--- | :--- | :--- |
| `ateng.boot.workflow.enabled` | `true` | 工作流模块自动装配总开关 |
| `ateng.boot.workflow.table-prefix` | `wf_` | 7 张物理表动态前缀，须匹配正则 `^[a-z][a-z0-9_]{0,31}$`（非空且启动期强校验） |
| `ateng.boot.workflow.storage-mode` | `AUTO` | 仓储装配模式：`AUTO`（`MyBatis-Plus` 可选回退内存）/ `MYBATIS_PLUS`（禁内存）/ `IN_MEMORY` / `CUSTOM_ONLY` |
| `ateng.boot.workflow.max-auto-steps` | `64` | 单次状态机推进连续经过自动节点/网关最大步数上限（`[1, 1024]`） |
| `ateng.boot.workflow.max-condition-depth` | `16` | 结构化条件逻辑树 `AND`/`OR`/`NOT` 最大嵌套深度（`[1, 64]`） |
| `ateng.boot.workflow.field-permission-mode` | `REJECT` | 越权修改 `READONLY`/`HIDDEN` 表单字段策略：`REJECT`（抛 `65022`）/ `IGNORE`（静默丢弃） |
| `ateng.boot.workflow.default-empty-assignee-policy` | `FAIL_FAST` | 全局默认空审批人兜底策略：`FAIL_FAST` / `AUTO_PASS` / `AUTO_REJECT` / `FALLBACK_ASSIGNEE` |
| `ateng.boot.workflow.default-fallback-assignees` | `[]` | 全局默认兜底审批人用户标识列表 |
| `ateng.boot.workflow.in-memory-max-entries` | `10000` | 内存参考仓储单集合最大保留条数上限（须 `>= 1`） |
| `ateng.boot.workflow.condition.spel-enabled` | `false` | 是否开启受控只读 SpEL 条件兜底（默认关闭防注入） |
| `ateng.boot.workflow.condition.max-spel-length` | `512` | 允许的 SpEL 表达式最大长度（须 `>= 16`） |
| `ateng.boot.workflow.condition.max-spel-ast-depth` | `32` | 允许的 SpEL 语法树最大嵌套深度（须 `>= 1`） |
| `ateng.boot.workflow.condition.max-spel-ast-nodes` | `128` | 允许的 SpEL 语法树最大节点数（须 `>= 1`） |
| `ateng.boot.workflow.lock.wait-timeout` | `5s` | 等待获取流程实例互斥短锁超时（`Duration`，不能为负） |
| `ateng.boot.workflow.lock.lease-time` | `30s` | 分布式短锁最大防死锁租约时长（`Duration`，须为正数） |
| `ateng.boot.workflow.lock.key-prefix` | `ateng:wf:lock:` | Redis 实例分布式短锁键前缀（非空） |
| `ateng.boot.workflow.flyway.enabled` | `true` | 是否自动注册 `ateng-boot-flyway` 双库建表迁移模块 |
| `ateng.boot.workflow.flyway.module-name` | `workflow` | 注册至 `FlywayModuleRegistration` 的唯一模块名称 |
| `ateng.boot.workflow.flyway.history-table` | `flyway_schema_history_workflow` | 独立 Flyway 版本迁移历史表名称 |
| `ateng.boot.workflow.metrics.enabled` | `true` | 当存在 `MeterRegistry` 时是否采集低基数 Micrometer 计数器 |

### 7.2 专属业务错误码字典 (`WorkflowResultCode`: `65001 ~ 65035`)

| 错误码 | 枚举常量 | 默认提示信息 |
| :---: | :--- | :--- |
| `65001` | `INVALID_PARAMETER` | 工作流请求参数非法 |
| `65002` | `CONFIG_INVALID` | 工作流参数配置非法 |
| `65003` | `STORAGE_UNAVAILABLE` | 工作流持久化存储不可用 |
| `65004` | `TENANT_REQUIRED` | 工作流租户标识缺失 |
| `65005` | `OPERATOR_REQUIRED` | 工作流操作人标识缺失 |
| `65006` | `PROCESS_DEF_NOT_FOUND` | 流程定义主模板不存在 |
| `65007` | `PROCESS_DEF_ALREADY_EXISTS` | 流程定义编码已存在 |
| `65008` | `PROCESS_DEF_STATE_INVALID` | 当前流程定义状态不允许执行该操作 |
| `65009` | `PROCESS_DEF_HAS_ACTIVE_INSTANCES` | 流程定义存在在途实例，禁止删除 |
| `65010` | `PROCESS_DEF_VERSION_NOT_FOUND` | 流程定义版本快照不存在 |
| `65011` | `PROCESS_GRAPH_INVALID` | 流程图拓扑结构校验未通过 |
| `65012` | `INSTANCE_NOT_FOUND` | 流程实例不存在 |
| `65013` | `INSTANCE_STATE_INVALID` | 当前流程实例状态不允许执行该操作 |
| `65014` | `DUPLICATE_ACTIVE_BUSINESS_KEY` | 同一业务单据存在在途流程实例，禁止重复发起 |
| `65015` | `TASK_NOT_FOUND` | 待办任务不存在 |
| `65016` | `TASK_STATE_INVALID` | 当前任务状态不允许执行该操作 |
| `65017` | `TASK_OPERATOR_MISMATCH` | 当前操作人无权处理该任务 |
| `65018` | `ASSIGNEE_EMPTY` | 节点审批人解析结果为空 |
| `65019` | `ASSIGNEE_RESOLVE_FAILED` | 节点审批人解析失败 |
| `65020` | `CONDITION_EVALUATION_FAILED` | 分支条件求值失败 |
| `65021` | `SPEL_DISABLED` | 受控只读 SpEL 条件求值未启用 |
| `65022` | `FIELD_PERMISSION_VIOLATION` | 表单字段权限校验违规（越权写入只读或隐藏字段） |
| `65023` | `FIELD_REQUIRED_MISSING` | 表单必填字段缺失 |
| `65024` | `CC_RECORD_NOT_FOUND` | 抄送记录不存在 |
| `65025` | `CC_OPERATOR_MISMATCH` | 当前操作人无权操作该抄送记录 |
| `65026` | `LOCK_ACQUIRE_FAILED` | 获取流程实例并发锁超时或失败 |
| `65027` | `CONCURRENT_MODIFICATION` | 流程并发状态发生冲突，请刷新后重试 |
| `65028` | `RETURN_TARGET_INVALID` | 退回目标节点不合法 |
| `65029` | `TRANSFER_NOT_ALLOWED` | 当前操作不允许转办 |
| `65030` | `WITHDRAW_NOT_ALLOWED` | 当前流程不允许撤回 |
| `65031` | `SERVICE_TASK_NOT_FOUND` | 自动节点处理器未注册 |
| `65032` | `SERVICE_TASK_FAILED` | 自动节点处理器执行失败 |
| `65033` | `MAX_AUTO_STEPS_EXCEEDED` | 流程自动流转步数超过最大安全上限 |
| `65034` | `PERSISTENCE_FAILED` | 工作流数据持久化失败 |
| `65035` | `FEATURE_NOT_SUPPORTED` | 当前阶段或配置不支持该特性 |

> 完整可运行的多控制器 Web 演示工程、双库兼容体验配置与 cURL 测试矩阵，请参阅：[ateng-boot-sample-workflow README](../ateng-boot-samples/ateng-boot-sample-workflow/README.md)。
