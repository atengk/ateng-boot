# ADR-0117: 轻量自研持久化审批工作流引擎底座 ateng-boot-workflow 架构决策

- **状态 (Status)**: `Accepted`（设计与孵化跟踪 GitHub Issue [`#1233`](https://github.com/atengk/ateng-boot/issues/1233)）
- **日期 (Date)**: `2026-12-14`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-workflow`、`ateng-boot-mybatis-plus`、`ateng-boot-flyway`、`ateng-boot-core`、`ateng-boot-bom`、`ateng-boot-samples/ateng-boot-sample-workflow`
- **演进溯源 (Relates to)**: 继承并践行 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 统管）、[ADR-0010](./0010-transport-pagination-contract-decoupling.md)（Zero-Entity-Leakage 分页投影）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（纯原生零膨胀）、[ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md)（虚拟线程防 Pinning）、[ADR-0107](./0107-flyway-database-migration-and-multi-datasource-architecture.md)（`FlywayModuleRegistration` 同库模块双库迁移）、[ADR-0109](./0109-mybatis-plus-orthogonal-contracts-and-dual-entity-ladder-architecture.md)（双轨实体基类分层）与 [ADR-0116](./0116-webhook-isolated-httpclient5-ssrf-pinning-and-stateless-delivery-architecture.md)（`65001 ~ 65999` 号段无缝衔接）。

---

## 1. 背景与痛点 (Context & Problem Statement)

在企业级业务应用中，请假/用印/费用报销等单据审批、多级汇报线会签与或签、动态分支路由及节点级字段权限管控属于高频基础设施诉求。目前 `ateng-boot` 生态已具备轻量化内存无状态业务状态机 `ateng-boot-statemachine` 与规则流编排 `ateng-boot-liteflow`，但仍缺少面向**可视化 JSON 流程图 + JSON Schema 表单**的持久化审批工作流引擎底座：

1. **重型第三方引擎包袱过重**：直接引入 Flowable、Activiti、Camunda 或 Warm-Flow 等第三方工作流框架，会带来数十张遗留表结构、沉重的 BPMN 2.0 XML 解析/序列化体系以及各自独立的事务与会话模型，难以与 `ateng-boot` 统一的多租户上下文、乐观锁基类与纯原生轻量原则对齐。
2. **动态 JSON 流程与表单契约断层**：现代前端可视化审批设计器普遍直接产出结构化 JSON 流程图、表单 Schema 与节点字段权限矩阵，缺少一套兼具版本快照隔离、严格拓扑校验、服务端字段越权防卫及轻量数据库表迁移的统一内核。
3. **架构边界必须严格收敛于通用原语**：工作流引擎一旦耦合具体项目的组织部门表、角色权限编码或管理端 REST Controller，就会丧失作为通用基础设施 Starter 的可复用性。

为此，决定孵化独立按需 Starter **`ateng-boot-workflow`**（不纳入 `ateng-boot-all`，统一在根 `pom.xml` 与 `ateng-boot-bom/pom.xml` 纳管），独占 `WorkflowResultCode`（`65001 ~ 65999`）号段。

### 严格排除范围

- **严禁**引入 Flowable、Activiti、Camunda、Warm-Flow 等重型工作流引擎或完整 BPMN 2.0 XML 解析/序列化引擎；
- **严禁**在条件求值器或表单引擎中执行任意自由脚本（JavaScript、Groovy 或无限制反射 SpEL）；
- **严禁**耦合任何具体业务表结构（用户/部门/角色表）、内置权限编码或管理端/工作台 REST Controller（HTTP 端点、菜单种子与具体组织选人实现由上层业务按需装配）；
- 首期不塞入前加签/后加签、依次顺序会签（`SEQUENTIAL`）、连续同审批人自动跳过、离岗委托代理及节点超时自动催办，留待后续正交演进。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

```mermaid
flowchart LR
    CALLER["宿主业务层"] --> FACADE["WorkflowTemplate 主门面 · 只读查询与预检"]
    FACADE --> LOCK["WorkflowLockProvider · 实例外置短锁"]
    LOCK --> ENGINE["核心流转引擎 · 7 节点与 7 动作状态机"]
    ENGINE --> GUARD["图拓扑校验器与节点字段权限写入守卫"]
    ENGINE --> COND["双层条件求值器 · 结构化 DSL 与可选只读 SpEL"]
    ENGINE --> SPI["零耦合 SPI · 选人/自动节点/租户/操作人"]
    ENGINE --> REPO["WorkflowRepository SPI · 自定义/MP/内存三级装配"]
    REPO --> MP["MyBatis-Plus 7 表 · 动态表前缀定制与显式租户列"]
    MP --> FLYWAY["可选 FlywayModuleRegistration · MySQL 与 PG 双库脚本"]
    ENGINE --> EVENT["WorkflowEventPublisher · afterCommit 事件与低基数指标"]
```

### 核心不可逆架构权衡 (Design & Trade-offs)

1. **统一无状态主门面 `WorkflowTemplate` 与 Zero-Entity-Leakage 契约**
   - **决策**：对外提供单一无状态主门面 **`WorkflowTemplate`**（内部委派给内聚领域服务），对称覆盖流程定义草稿/发布/挂起/恢复/删除与 **`validateDefinition`** 干跑预检、实例发起/重提/撤回/管理员强终、任务同意/驳回/退回/转办/管理员改派、抄送与收件箱分页/已读计数，以及 **`getReturnableNodes`**（动态计算合法可退回前置节点）、**`getTaskFieldPermissions`** 等只读查询；所有对外入出参均为强类型请求模型、DTO/VO 与 `PageResult<T>`，严禁泄漏 ORM 实体。
   - **运维兜底与防重开关**：在保持普通 `transfer` 严格校验“仅当前 `PENDING` 受派人可转办、禁转己、多签禁转给同节点已持待办者”的同时，独立提供显式管理员特权 **`reassignTask`**（写入 `ADMIN_REASSIGN` 流水）与 **`terminateInstance`**（置终态 `TERMINATED` 并注销全部未决任务与令牌）防审批人离职卡死；提供可选开关 `preventDuplicateActiveBusinessKey`（默认 `false`）防止同一 `(tenantId, processKey, businessKey)` 在途重复发起；存在 `RUNNING`/`RETURNED` 在途实例时禁止软删除主模板。
2. **严格 DAG + 嵌套平衡 Fork-Join 拓扑约束与核心流转状态机**
   - **决策**：
     - **不可变版本快照**：`ProcessDefinition`（`DRAFT`/`PUBLISHED`/`SUSPENDED`）与 `ProcessDefinitionVersion` 分离；发布期校验唯一 `START`、至少 1 个 `END`、全图连通无孤岛、**严禁静态环路**，且 `PARALLEL_GATEWAY` 必须成对嵌套平衡闭合（禁止跨分支斜向连线或分支内排他边绕过 `JOIN` 直连外部/终点）；运行中实例永久绑定发起时版本。
     - **7 类节点与 7 类动作**：支持 `START`、`USER_TASK`（`SINGLE`/`OR_SIGN`/`AND_SIGN`）、`CC_TASK`（空抄送人静默跳过、不阻塞流转）、`EXCLUSIVE_GATEWAY`（按边 `priority` 升序短路，发布期强校验必须且仅允许 1 条默认兜底边）、`PARALLEL_GATEWAY`（基于 `ExecutionToken` 树形分叉与 Join 栅栏汇聚）、`SERVICE_TASK`（静态白名单 `handlerKey` 同步事务执行 + `maxAutoSteps=64` 死循环护栏）与 `END`（正常归档 `APPROVED` / 驳回 `REJECTED` / 撤回 `WITHDRAWN`）；支持发起、同意、驳回终止、退回、转办、抄送、撤回。
     - **退回（Return）防死锁规则**：退回至 `START` 时实例切入受管暂停态 **`RETURNED`**（不在 `START` 生成伪待办），保留原 `instanceId` 与轨迹并由发起人调用 `resubmit` 重提或 `withdraw` 撤回；并行分支内退回至本支前置节点仅回退当前令牌；退回至 `FORK` 之前前置节点或 `START` 时安全注销同一 `FORK` 下所有未决兄弟令牌与待办；**严禁跨 `JOIN` 反向退入已闭合并行块内部**；退回后重新前进统一按 `RE_ROUTE` 标准重走重新求值分支与选人。
     - **会签、空审批人与撤回策略**：`AND_SIGN` 支持全票（`ALL`）、比例（`PERCENTAGE` 向上取整）、固定票数（`COUNT` 上限钳位）三种阈值及 `IMPOSSIBLE_TO_PASS`（默认）/`ANY_REJECT` 两种否决模式，达标或不可逆失败立即将剩余待办置为 `CANCELLED`；节点审批人按顺序自动去重，空审批人支持 `EmptyAssigneePolicy`（默认 `FAIL_FAST`、`AUTO_PASS`、`AUTO_REJECT`、`FALLBACK_ASSIGNEE`）；`WithdrawPolicy` 支持 `BEFORE_FIRST_APPROVAL`（默认，含 `RETURNED` 态）、`ANYTIME_RUNNING` 与 `DISABLED`。
3. **显式 `VARCHAR(64)` 租户隔离与 `TenantIgnoreTableProvider` 协同（规避 PostgreSQL 类型冲突）**
   - **决策**：7 张工作流持久化表全部显式持有 `tenant_id VARCHAR(64) NOT NULL DEFAULT ''`，由引擎在所有仓储读写中通过 `WorkflowTenantProvider`（默认桥接 Core `TenantContextHolder`）显式绑定与过滤；同时自动实现 Core `TenantIgnoreTableProvider` SPI，将配置前缀映射后的 7 张表名注册至免拦截清单，彻底排除出 MyBatis-Plus 全局行级多租户插件。
   - **原理与权衡**：经核查，现网 `BaseFullEntity` 不包含 `tenantId` 字段，且 `DefaultTenantLineHandler` 对纯数字租户生成 `LongValue`，在 PostgreSQL `VARCHAR` 列上会直接触发类型不匹配错误；若改用 `BIGINT` 则会丧失字符串租户与空串单租户哨兵的通用性。采用引擎显式 `VARCHAR(64)` 租户绑定 + `TenantIgnoreTableProvider` 豁免，既兼顾 MySQL/PostgreSQL 双库及字符串/数字租户，也保证替换为非 MyBatis-Plus 仓储或关闭全局租户插件时多租户隔离语义 100% 一致。
4. **可配 `table-prefix`（默认 `wf_`）、`ateng-boot-mybatis-plus` 定制扩展点与双库对称迁移**
   - **决策**：
     - **`ateng-boot-mybatis-plus` 增量扩展点**：在 `AtengMybatisPlusAutoConfiguration` 装配 `MybatisPlusInterceptor` 时补齐标准向后兼容的拦截器定制扩展点（如 `TableNameHandler` 聚合与 `MybatisPlusInterceptorCustomizer`），使 `ateng-boot-workflow` 无需反射黑魔法或破坏宿主已有 `DynamicTableNameInnerInterceptor` 即可对自身 7 张逻辑表（`wf_process_def`、`wf_process_def_version`、`wf_instance`、`wf_execution_token`、`wf_task`、`wf_task_history`、`wf_cc_record`）做 O(1) 前缀映射。
     - **前缀防注入与实体双基类分层**：`ateng.boot.workflow.table-prefix`（默认 `wf_`）启动期强制正则校验 `^[a-z][a-z0-9_]{0,31}$`；遵循 ADR-0109，4 张可变状态核心表（`wf_process_def`、`wf_instance`、`wf_execution_token`、`wf_task`）继承 `BaseFullEntity`（含主键占位软删与显式 `version = 0 NOT NULL`，状态跃迁采用 `@Version` + 状态条件原子更新），3 张不可变快照与追加流水表（`wf_process_def_version`、`wf_task_history`、`wf_cc_record`）继承 `BaseEntity`；大 JSON 列在 MySQL 使用 `MEDIUMTEXT`、在 PostgreSQL 使用 `TEXT`，兼容 `AtengJacksonTypeHandler`。
     - **Flyway 同库模块双库迁移**：类路径存在 `ateng-boot-flyway` 且 `ateng.boot.workflow.flyway.enabled=true`（默认）时自动注册 `FlywayModuleRegistration`（模块名 `workflow`，历史表 `flyway_schema_history_workflow`，脚本路径 `classpath:db/ateng-workflow/{vendor}`，对称提供 `mysql/` 与 `postgresql/` 脚本并注入占位符 `${wf_table_prefix}`；刻意隔离于 Spring Boot 默认递归扫描路径 `classpath:db/migration` 之外，避免与宿主主库脚本或原生 Flyway 发生版本碰撞）。
5. **双层安全条件求值、表单权限写入守卫与 `formData`/`variables` 双域隔离**
   - **决策**：
     - **条件求值器**：首选内置零反射纯 Java 结构化条件树 DSL（支持 `form.*`/`vars.*`/`starter.*`/`tenantId` 点分路径、`AND`/`OR`/`NOT` 嵌套深度上限 16、13 类操作符与 `BigDecimal` 精确数值比较）；同时通过 `WorkflowConditionEvaluator` SPI 内置一个**默认关闭**（`ateng.boot.workflow.condition.spel-enabled=false`）的受控只读 SpEL 兜底，**直接复用 `ateng-boot-core` 的 `SpelUtil`**（提供只读 `ReadOnlyMapAccessor`、`SimpleEvaluationContext` 禁写、长度与 AST 深度/节点数上限、禁 `matches` 防 ReDoS 及受管 LRU 缓存），避免重复造轮子。
     - **表单与双域隔离**：引擎原样托管 `formSchema`（不内置重型 JSON Schema 校验引擎），但在发起、重提与审批提交 `formData` 时依据节点字段权限矩阵执行服务端守卫（校验 `REQUIRED` 非空，拦截或按配置忽略对 `READONLY`/`HIDDEN` 字段的越权写入）；`wf_instance` 将业务可写 `form_data` 与仅限服务端/自动节点写入的 `variables` 物理拆列，严防表单提交流入控制变量。
6. **弱依赖三级仓储、内置免组织选人 SPI、锁外置于事务与 `afterCommit` 轻量事件**
   - **决策**：
     - **弱依赖三级装配**：`ateng-boot-mybatis-plus`、`ateng-boot-flyway`、`spring-data-redis` 与 `micrometer-core` 全部声明为 `<optional>true</optional>`；仓储按 `自定义仓储 Bean > MyBatis-Plus 持久仓储 > 有界内存参考仓储（可通过 storage-mode 关闭，启用时打 WARN）` 自动装配，兼顾零 DB 极速单测与开箱即用持久化。
     - **选人 SPI 分工**：内置标准 `AssigneeType`（`USERS`、`STARTER`、`FORM_FIELD`、`STARTER_SELECT`、`ROLES`、`DEPT_LEADER`、`REPORT_LINE`、`CUSTOM`），前 4 类由引擎零组织依赖原生求解，后 4 类及显式覆写委派给 `WorkflowAssigneeResolver` SPI。
     - **并发短锁与事件一致性**：`WorkflowLockProvider`（存在 `StringRedisTemplate` 时使用单键 Lua `SET NX PX` + 属主校验原子 `DEL`，无 Redis 降级为虚拟线程安全分段 `ReentrantLock`）严格包裹于数据库事务之外——遵循 **`获取实例短锁 -> 开启事务(CAS/@Version 落库) -> 事务提交 -> 释放短锁 & afterCommit 派发领域事件`** 时序；`WorkflowEventPublisher` 派发 6 类轻量事件（不含大块表单明文载荷），可选 `WorkflowMetrics` 严格收敛低基数 `status`/`action` 标签。

---

## 3. 后果与演进考量 (Consequences)

- **正向收益**：业务应用无需承受重型工作流框架的数十张表与 XML 包袱，按需引入 `ateng-boot-workflow` 即可在 7 张可配前缀表之上直接支撑 JSON 流程与表单审批、版本隔离、条件/并行网关、服务端表单权限防越权及 MySQL/PostgreSQL 双库迁移；核心状态机与双库脚本均可在 H2 双兼容模式下 100% 离线确定性验证。
- **妥协与约束**：
  - 发布期强制要求平衡 Fork-Join 并行拓扑与禁止跨 Join 退入并行块内部，将非结构化自由网状流程排除在首期之外，以此换取状态机零 Join 死锁与可静态预测的 `getReturnableNodes` 计算；
  - 节点表单 `formSchema` 仅托管元数据并配合 `fieldPermissions` 执行服务端写入守卫，不做完整 JSON Schema Draft 语法树校验，复杂跨字段业务校验仍由上层服务层或业务断言承担；
  - `ateng-boot-mybatis-plus` 需增量补齐向后兼容的拦截器定制扩展点，供 `ateng-boot-workflow` 及后续自带持久表的独立 Starter 规范复用。

---

## 4. 增量演进注记 (Incremental Evolution Notes)

### 4.1 2026-12-15：连线扩展元数据与两级点分字段权限守卫（GitHub Issue [`#1255`](https://github.com/atengk/ateng-boot/issues/1255)）

1. **`WorkflowEdge.properties` 对称扩展**：在 `WorkflowEdge` 增补 `@Builder.Default private Map<String, Object> properties = new LinkedHashMap<>();`，与 `WorkflowNode.properties` 完全对称，确保可视化设计器导出的折线拐点（如 `pointsList`）、标签偏移（如 `labelOffset`）及业务扩展元数据经 `JsonUtil.deepClone` 与 `ProcessGraph` 序列化/反序列化往返无损保留，同时保持未传该字段的旧版 JSON 100% 向后兼容。
2. **两级点分字段路径边界**：`FieldPermissionGuard` 扩展支持恰好包含一个分隔点的两级路径 `<parentKey>.<childKey>`，同时覆盖明细集合 `List<Map<String, Object>>`（行级子列）与单层嵌套 `Map<String, Object>`（子对象属性），暂不做 3 级及以上递归；当顶层 `Map` 自身包含字面量含点键或畸形路径（如 `a.b.c`、`.a`、`a.`）时，保持顶层精确匹配向后兼容。
3. **纯行索引对齐与数值精确判等**：为避免引擎耦合任何上层明细行主键命名（如 `id`/`rowKey`），明细集合采用 **纯行索引对齐** + **数值类型 `BigDecimal` 精确判等**（兼容 `Integer`/`Double`/`BigDecimal` 经 JSON 往返的类型漂移，同时严格区分字符串与数值）；在存在 `READONLY`/`HIDDEN` 受保护子列时，删除或重排行引发的索引错位导致受保护列值变化视为越权，防止删行替换绕过审计。
4. **`READONLY` 与 `HIDDEN` 防猜值侧信道分离**：
   - **`READONLY` 子列**：既有行按“值变更”判定（同值回传放行、省略时自动回填原值不丢失、改值按 `REJECT`/`IGNORE` 处置）；新增行或新建嵌套对象中若仅为前端模板空占位（`isValueMissing` 为 `true`）则放行并从合并结果中剥离，若携带任何非缺失真实值（含 `0` 与 `false`）则拦截或剥离。
   - **`HIDDEN` 子列**：前端本不应获取隐藏列，因此**无论既有行还是新增行，只要客户端提交载荷中出现该键（即便值为 `null` 或与原值相同）一律判定为违规**，彻底封堵反复试值探知隐藏敏感数据的 Oracle 侧信道攻击；既有行未提交该键时则自动从原行回填保留，防止被静默抹除。
5. **双容器差异化合并语义**：明细集合 `List<Map>` 采用 **“整行快照 + 受保护列自动回填”**（以提交行作为可写列真源使单元格清空生效，同时回填原行中未提交或被 `IGNORE` 剥离的 `READONLY`/`HIDDEN` 列）；单层嵌套 `Map` 子对象沿用顶层表单一致的 **“Patch 增量合并”**（以既有 `Map` 为底稿保留未提及列）。
6. **顶层硬门禁、无 Schema `REQUIRED` 与类型混淆防卫**：
   - 顶层 `parentKey` 声明为 `READONLY` 或 `HIDDEN` 时作为外层硬门禁优先拦截整表写入与整表裁剪（子列 `EDITABLE` 不可穿透写口），并跳过其下所有 `parentKey.*` 的 `REQUIRED` 校验，避免无写权限节点被子列必填死锁；
   - 在无 `formSchema` 约束前提下，当合并后 `parentKey` 为 `null`、空 `List` `[]` 或空 `Map` `{}` 时，子列 `REQUIRED` 不单独报错（由顶层 `parentKey: REQUIRED` 约束父容器非空）；只要合并后为非空 `List`（逐行校验）或非空 `Map`（子键校验），任一行/子键缺失即抛出 `FIELD_REQUIRED_MISSING`（`65023`）；
   - 对存在 `READONLY`/`HIDDEN` 子规则的容器提交标量、反向容器、`List` 夹带非 `Map` 元素或将既有非空受保护容器置 `null` 清空，均按容器类型混淆严格拦截（`REJECT` 抛 `65022` / `IGNORE` 保留原值）。
7. **双层对称只读裁剪与真明文不变式**：遵循 `WorkflowTemplate` 唯一对外门面与 Zero-Entity-Leakage 契约，在 `FieldPermissionGuard` 提供 `stripHiddenFields` 双重载（`ProcessDefinitionVersion` 与 `Map<String, FieldPermission>`）并在 `WorkflowTemplate` 对称暴露 `stripHiddenFields`、`getTaskVisibleFormData` 与 `getInstanceVisibleFormData`，全部采用非破坏性深拷贝且永不修改入参或返回 `null`；既有 `WorkflowTemplate#getInstance` 继续返回完整内存真明文以保持 100% 向后兼容。
