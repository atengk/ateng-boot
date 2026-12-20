# Workflow 轻量持久化审批工作流底座

`ateng-boot-workflow` 是基于 JDK 17、Spring Boot 3 与原生 JSON 流程图及表单 Schema 构建的轻量自研持久化审批工作流引擎 Starter，提供严格无环与嵌套平衡并行网关流转、会签/或签/退回/转办/撤回状态机、零反射结构化条件求值、节点字段权限守卫及双库可配表前缀持久化，并严格保持与具体组织表、业务单据及管理端控制器的架构隔离。

## Language

**WorkflowTemplate**:
工作流引擎对外唯一无状态编程主操作门面，统一封装流程定义管理与干跑预检、实例发起/重提/撤回、任务审批/驳回/退回/转办、管理员特权改派/强终、抄送与收件箱管理以及只读投影查询（含合法可退回节点、有效字段权限推导及节点可见表单裁剪 `stripHiddenFields`/`getTaskVisibleFormData`/`getInstanceVisibleFormData`）。
_Avoid_: WorkflowService, FlowEngine, ApprovalManager, WorkflowHelper, ProcessFacade

**ProcessDefinition**:
流程主模板聚合，在租户内以 `processKey` 唯一标识，承载可编辑草稿、最新已发布版本号及三态生命周期（`DRAFT` / `PUBLISHED` / `SUSPENDED`）。
_Avoid_: FlowTemplate, WorkflowConfig, BpmDefinition

**ProcessDefinitionVersion**:
发布期校验通过后固化的不可变流程版本快照，完整冻结流程图拓扑、表单 Schema、节点字段权限矩阵与流程级策略；运行中实例永久绑定发起时的版本快照且不受后续改版影响。
_Avoid_: VersionSnapshot, PublishedFlow, FlowRevision

**ProcessGraph**:
以原生 JSON 表达的严格无环有向审批流程图（DAG），由 7 类标准节点（`START` / `USER_TASK` / `CC_TASK` / `EXCLUSIVE_GATEWAY` / `PARALLEL_GATEWAY` / `SERVICE_TASK` / `END`，节点与连线均支持扩展元数据 `properties`）及有向连线组成，并满足嵌套平衡 Fork-Join 拓扑不变量。
_Avoid_: BpmnModel, FlowXml, NodeTree, DagSchema

**ProcessInstance**:
基于特定 `ProcessDefinitionVersion` 发起的一次具体业务审批运行实体，独立隔离受权限守卫保护的业务表单载荷 `formData` 与服务端引擎路由变量 `variables`，具备五态生命周期（`RUNNING` / `RETURNED` / `APPROVED` / `REJECTED` / `WITHDRAWN`，另含管理员强终终态 `TERMINATED`）。
_Avoid_: WorkflowOrder, ApprovalRecord, FlowRun

**ExecutionToken**:
驱动流程实例在拓扑图中推进的执行指针，通过树形父子关系与分叉锚点精确管理并行网关分叉、嵌套并行、Join 栅栏汇聚以及退回时的兄弟分支安全注销（状态 `ACTIVE` / `WAITING_JOIN` / `COMPLETED` / `CANCELLED`）。
_Avoid_: BranchCursor, FlowPointer, ParallelBranch

**WorkflowTask**:
挂接于 `USER_TASK` 节点并指派给具体审批人的待办工作项，记录审批模式与处理结果（状态 `PENDING` / `APPROVED` / `REJECTED` / `RETURNED` / `CANCELLED`），依托乐观锁与状态条件原子更新防止并发重复处理。
_Avoid_: TodoItem, ApprovalNodeInstance, UserTodo

**TaskHistory**:
只追加不可变的审批全生命周期审计流水，完整记录发起、重提、同意、驳回、退回、转办、撤回、管理员改派/强终、自动跳过、自动节点执行及抄送的操作轨迹。
_Avoid_: AuditLog, ActionLog, FlowTrace

**CcRecord**:
面向抄送接收人的知会收件箱记录，由 `CC_TASK` 自动节点或人工抄送动作产生，独立维护已读/未读状态与已读时间，且不阻塞主流程流转。
_Avoid_: CopyNotice, CarbonCopy, NotifyInbox

**ConditionGroup & ConditionRule**:
零反射纯 Java 结构化条件树 DSL 模型，支持有界深度的 `AND` / `OR` / `NOT` 逻辑组嵌套及 13 类安全比较算子（数值统一 `BigDecimal` 精确比对），驱动排他网关按优先级短路路由。
_Avoid_: ExprTree, ScriptRule, FilterNode

**FieldPermission**:
声明在流程节点与表单字段交叉矩阵上的权限枚举（`EDITABLE` / `READONLY` / `HIDDEN` / `REQUIRED`，实现 `IBaseEnum<String>`），支持顶层字段与两级点分路径（`<parentKey>.<childKey>`，覆盖 `List<Map>` 明细集合子列与单层嵌套 `Map` 子对象），同时驱动前端只读渲染裁剪（剥离 `HIDDEN` 字段）与服务端表单写入防越权守卫。
_Avoid_: FormFieldAuth, ColumnPrivilege, FieldAccess

**SignType**:
人工审批节点多人协同模式枚举（`SINGLE` 单人 / `OR_SIGN` 或签 / `AND_SIGN` 会签，实现 `IBaseEnum<String>`），其中会签支持全票、比例与固定票数阈值及提前短路裁决。
_Avoid_: ApproveMode, MultiInstanceType, CounterSignMode

**EmptyAssigneePolicy**:
审批人解析结果为空时的节点级兜底策略枚举（`FAIL_FAST` 默认回滚 / `AUTO_PASS` / `AUTO_REJECT` / `FALLBACK_ASSIGNEE`，实现 `IBaseEnum<String>`）。
_Avoid_: NullApproverStrategy, MissingUserPolicy

**WithdrawPolicy**:
控制发起人撤回权限的流程级策略枚举（`BEFORE_FIRST_APPROVAL` 默认 / `ANYTIME_RUNNING` / `DISABLED`，实现 `IBaseEnum<String>`）。
_Avoid_: CancelRule, RecallMode

**AssigneeType**:
标准节点审批人与抄送人选人来源枚举（`USERS` / `STARTER` / `FORM_FIELD` / `STARTER_SELECT` 四类引擎原生内置解析，以及 `ROLES` / `DEPT_LEADER` / `REPORT_LINE` / `CUSTOM` 四类委派上层 SPI 解析，实现 `IBaseEnum<String>`）。
_Avoid_: ApproverSource, CandidateKind

**WorkflowAssigneeResolver**:
与具体组织表解耦的审批人/抄送人解析 SPI，负责将角色、部门负责人、多级汇报线及自定义选人规则解析为有序用户标识集合，并支持按需覆写内置类型。
_Avoid_: OrgUserService, ApproverFinder, DeptLeaderProvider

**WorkflowConditionEvaluator**:
条件分支求值 SPI，默认由纯 Java 结构化条件树 DSL 实现，支持按需接入默认关闭的受控只读 SpEL 兜底或业务自定义求值器。
_Avoid_: ExpressionRunner, ScriptEvaluator, BranchDecider

**WorkflowServiceTaskHandler**:
面向 `SERVICE_TASK` 自动节点的静态白名单处理器 SPI，按注册 `handlerKey` 精确路由（严禁类名反射），在当前事务内同步执行并可将输出变量合并至实例 `variables`。
_Avoid_: AutoNodeBean, JavaDelegate, ServiceCallback

**WorkflowEventPublisher**:
工作流生命周期领域事件发布 SPI，默认委托 Spring `ApplicationEventPublisher` 并在事务提交后（`afterCommit`）派发 6 类轻量事件（`ProcessStartedEvent` / `ProcessResubmittedEvent` / `ProcessCompletedEvent` / `TaskCreatedEvent` / `TaskCompletedEvent` / `CcCreatedEvent`）。
_Avoid_: WorkflowNotifier, FlowMessageBus

**WorkflowLockProvider**:
按流程实例标识加锁的并发协调短锁 SPI，存在 `StringRedisTemplate` 时自动装配单键 Lua 分布式短锁，无 Redis 时平滑降级为纯 JDK 17 虚拟线程安全 `ReentrantLock` 本地锁，且严格外包于数据库事务边界之外。
_Avoid_: InstanceMutex, WorkflowLocker, FlowRedisLock

**WorkflowTenantProvider & WorkflowOperatorProvider**:
租户与操作人上下文抽象 SPI，默认分别桥接 Core `TenantContextHolder` 与 `UserContextHolder`，支撑引擎 7 张表的显式 `VARCHAR(64)` 租户隔离与严格操作人权限校验。
_Avoid_: ContextBridge, CurrentActorResolver

**WorkflowRepository SPI Suite**:
与底层存储解耦的纯仓储 SPI 集合（覆盖流程主模板、不可变版本、实例、执行令牌、任务、审计流水与抄送记录），按 `自定义仓储 Bean > MyBatis-Plus 7 表实现 > 可关闭有界内存兜底` 三级条件装配。
_Avoid_: WorkflowDao, FlowMapperService

**WorkflowResultCode**:
工作流领域专属强类型业务错误码枚举（实现 `IResultCode`），独占 `65001 ~ 65999` 号段，精确涵盖图拓扑校验、状态冲突、越权操作、空审批人、条件/自动节点失败、表单字段权限违规与并发锁冲突等场景。
_Avoid_: WorkflowErrorCode, FlowStatusCode
