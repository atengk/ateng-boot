# ADR-0118: 轻量显式对象级字段变更 Diff 与三道安全脱敏底座 ateng-boot-audit-diff 架构决策

- **状态 (Status)**: `Accepted`（设计与孵化跟踪 GitHub Issue [`#1234`](https://github.com/atengk/ateng-boot/issues/1234)）
- **日期 (Date)**: `2026-12-14`
- **作者 (Author)**: `Ateng`
- **关联模块 (Modules)**: `ateng-boot-audit-diff`、`ateng-boot-core`、`ateng-boot-bom`、`ateng-boot-samples/ateng-boot-sample-audit-diff`
- **演进溯源 (Relates to)**: 继承并践行 [ADR-0003](./0003-dependency-management-via-bom-import.md)（BOM 统管）、[ADR-0011](./0011-zero-bloat-and-co-located-utilities.md)（纯原生零膨胀）、[ADR-0012](./0012-lifecycle-separated-data-security.md)（内存真明文与数据安全分层）、[ADR-0025](./0025-core-module-expansion-and-future-proof-middleware-foundations.md)（Core 底座原语复用）与 [ADR-0060](./0060-distributed-enum-contract-and-web-dictionary-architecture.md)（`IBaseEnum` 强类型枚举契约），并与 [ADR-0034](./0034-dynamic-query-multidialect-upsert-and-data-audit-architecture.md) 中的 SQL 级 `@AuditChange` 保持正交共存。

---

## 1. 背景与痛点 (Context & Problem Statement)

在企业级后台治理、主数据维护与合规溯源场景中，框架既有两类审计机制均存在明确边界，无法满足“显式领域对象级别变更 Diff 与安全防泄密”的通用诉求：

1. **Web `@OperateLog` 粒度不足**：仅捕获接口入参、出参摘要与 HTTP 元数据，无法在前端局部传参或后端聚合改写多张关联表（如主表资料 + 角色/部门/标签集合）时，回答“某次业务动作具体将哪个字段从什么旧值改成了什么新值”。
2. **MyBatis-Plus `@AuditChange` / `DataChangeAuditInterceptor` 的底层 SQL 路线局限**：
   - 面向单表 SQL 执行前后的物理行拦截，默认跳过 `INSERT` 与空置新值场景，且依托 `Objects.equals` 判等易引发 `BigDecimal("10.0")` 与 `"10.00"` 的误报及嵌套/集合字段盲区；
   - 直接将底层原始值写入 `FieldDiff` 与前后快照，缺乏与 `@FieldSensitive` 脱敏联动、`@FieldEncrypt` 加密列熔断及动态键值遮蔽机制；
   - 按物理单表行拦截存在 N+1 回查开销，难以把同一次业务操作对主实体与关联集合的修改自然聚合成一条自解释业务审计记录，也缺少枚举/字典译文固化与单值/条目防爆库截断护栏。
3. **基础设施边界要求**：各业务系统的审计落库表结构、多租户策略与检索介质（DB / ES / MQ）差异巨大，不能在基础设施 Starter 中硬编码具体审计表名、DDL、Flyway 脚本或管理端 REST 查询 Controller。

为此，决定新建独立按需 Starter **`ateng-boot-audit-diff`**（不进入 `ateng-boot-all`，由 `ateng-boot-bom` 与根 `pom.xml` 统一纳管版本），仅强依赖 `ateng-boot-core` 与 `spring-boot-autoconfigure`（可选依赖 `spring-tx`），保持零 ORM、零 HTTP/Web 强绑定、零隐式 AOP 切面与零数据库建表 DDL，独占空闲状态码号段 **`66001 ~ 66999`**。

---

## 2. 决策内容与落地设计 (Decision & Architecture)

```mermaid
flowchart LR
    CALLER["业务服务层 (显式调用)"] --> FACADE["AuditDiffTemplate (统一主门面)"]
    FACADE --> BUILDER["AuditDiffBuilder (多表及集合聚合)"]
    FACADE --> ENGINE["AuditDiffEngine (无状态计算引擎)"]
    BUILDER --> ENGINE
    ENGINE --> META["ClassValue 元数据缓存 (@DiffObject / @DiffField / @DiffIgnore)"]
    ENGINE --> GUARD["三道 Fail-Safe 防线 + 批量 DiffDictResolver + 截断护栏"]
    GUARD --> RES["AuditDiffResult (纯计算不可变结果)"]
    FACADE --> DISP["AuditDiffDispatcher (主线程冻结上下文)"]
    RES --> DISP
    DISP --> TX["TransactionUtil.executeAfterCommitAsync (四维快照透传)"]
    TX --> SPI["AuditDiffStorageProvider (默认 SLF4J JSON)"]
    TX --> EVT["AuditDiffRecordedEvent (Spring 领域事件)"]
```

### 核心架构决定与真实权衡 (Design & Trade-offs)

1. **门面分层与“零隐式 AOP 切面”边界**：
   - 对外统一以 **`AuditDiffTemplate`** 作为无状态编程式主门面（对齐全仓 `*Template` 规范），对称提供纯计算预览 `diff`、计算并冻结分发 `diffAndRecord`、多来源聚合 `builder`（`AuditDiffBuilder`）与既成结果投递 `record` 能力；同时将底层计算引擎 **`AuditDiffEngine`** 与分发协调器 **`AuditDiffDispatcher`** 作为受管 Bean 暴露，支持独立注入、单测或扩展；
   - **明确非目标与取舍**：严禁引入声明式 AOP 切面（如拦截 Service 的隐式 `@AuditDiff`）或 MyBatis 全表拦截反查逻辑；放弃“自动跨调用 `ThreadLocal` 合并多次 Diff”，改为在单次业务操作内通过 `AuditDiffBuilder` 显式聚合主对象自动比对与关联集合手动追加，消除跨方法生命周期泄漏与隐式边界不确定性。

2. **默认 `ALL_FIELDS` 扫描策略、元数据注解矩阵与 `ClassValue` 防泄漏缓存**：
   - **扫描权衡**：采纳默认 **`DiffScanMode.ALL_FIELDS`** 扫描非 `static`/`transient`/`synthetic` 字段并内置可配审计噪音排除基线（`serialVersionUID`、`createTime`、`updateTime`、`createBy`、`updateBy`、`version`、`deleted`），以保障无注解 DTO/VO 开箱即比；同时支持通过类级 `@DiffObject(scanMode = DiffScanMode.ANNOTATED_ONLY)` 或全局配置切换为严格白名单，满足高合规实体“未审阅字段绝不采集”需求；
   - **注解与语言特性支持**：确立 `@DiffObject`（`bizType` / `name` / `scanMode`）、`@DiffField`（`label` / `order` / `dictType` / `enumClass` / `sensitiveType` 与掩码参数 / `encrypted` / `nested` / `ordered` / `elementKey` / `datePattern` / `maxLength`）与高优先级的 `@DiffIgnore`；原生兼容 Java `record` 组件与父类继承（子类覆盖父类同名字段），并通过 `@DiffField(enumClass = ...)` 支持持久层或 DTO 仅存整型/字符串码值时直接联动 Core `EnumUtil` 翻译标签；底层采用 JDK 原生 **`ClassValue`** 缓存反射元数据，避免热部署或动态代理场景类卸载内存泄漏。

3. **领域术语对齐、双载体分离与空/零变更语义**：
   - **词汇表防冲突**：遵循 `ateng-boot-core` 与 `ateng-boot-mybatis-plus` 词汇表规范，顶层操作动作直接复用 Core **`OperateTypeEnum`**（避免引入列入 `_Avoid_` 的 `AuditActionEnum`/`ActionType`），字段及元素级变更使用新增枚举 **`DiffChangeType`**（`ADDED` / `MODIFIED` / `REMOVED`），明细载体命名为 **`AuditDiffItem`**（避开持久层既有 `FieldDiff`）；
   - **双载体职责分离**：`AuditDiffResult`（`bizType`、`bizName`、`bizId`、`operateType`、`hasChanged`、`changedCount`、`totalChangedCount`、`truncated`、`summary`、`items`）专注纯计算预览；`AuditDiffRecord` 在主线程同步冻结 `recordId`、`traceId`、`tenantId`、`operatorUserId`、`operatorUserName`、`originalUserId`、`runAs`、`occurredAt`（`LocalDateTime`）与不可变 `extra`；
   - **明细值全 `String` 化与单边 `null` / 零变更契约**：`AuditDiffItem` 的 `oldRawValue`/`newRawValue` 与 `oldDisplayValue`/`newDisplayValue` 全部收敛为受安全防线与截断护栏约束后的不可变 `String`（杜绝异步线程序列化裸实体引用触发延迟加载或敏字段外泄）；单边 `null` 对象自动展开受防线约束的 `ADDED` / `REMOVED` 明细；`hasChanged == false` 时 `diffAndRecord`/`record` 默认静默跳过投递（可按需开启 `recordWhenUnchanged`）。

4. **复杂结构遍历规则、精准判等与防爆库截断护栏**：
   - **集合与嵌套对象取舍**：`Set` 与 `List` 默认均按**无序集合差集**按元素拆条产出 `ADDED`/`REMOVED` 明细（避免数据库排序波动产生假 Diff；需关心顺序时显式标注 `@DiffField(ordered = true)`）；复合对象集合标注 `@DiffField(elementKey = "...")` 时按主键值对齐元素并递归下钻子字段变更（路径形如 `items[skuId=A1].quantity`），未标注则按元素整体比较；`Map<String, ?>` 默认按键展开扁平路径；普通嵌套 POJO 默认**显式标注 `@DiffField(nested = true)` 才下钻**（防误扫 ORM 深层关联对象图），并受 `maxDepth`（默认 `5`）与 `IdentityHashMap` 环引用保护双重约束；
   - **数值、空串、时间、二进制与截断归一**：`BigDecimal` 采用 `compareTo == 0` 语义判等，展示统一采用 `stripTrailingZeros().toPlainString()` 去尾零防科学计数法；空串 `""` 与 `null` 默认视为**不相等**并提供 `treat-blank-as-null` 配置项按需抑制表单空白噪音；`LocalDateTime`/`LocalDate`/`LocalTime` 按 `DatePattern` / `@DiffField.datePattern` 归一，`Instant`/`OffsetDateTime`/`ZonedDateTime`/`Date` 按同一瞬间判等并按配置时区格式化；`byte[]` 按内容判等并格式化为受控摘要 `[binary:<len>B]`；单值默认超 `maxValueLength`（`2048`）截断并标注原长，单次条目默认超 `maxDiffItems`（`200`）截断并置 `truncated = true`。

5. **零明文不变量与三道 Fail-Safe 安全防线仲裁顺序**：
   - **零明文覆盖双值载体**：任何字段仅在内存中基于原始值判等以确认是否变更；一旦命中三道防线之一，构造 `AuditDiffItem` 时 **`oldRawValue`/`newRawValue` 与 `oldDisplayValue`/`newDisplayValue` 均严禁写入原始明文或密文**（若某侧原为 `null` 则保留 `null` 以准确表征从无到有或被清空语义），并同步记录 **`DiffProtectionMode`**（`NONE` / `MASKED` / `ENCRYPTED` / `REDACTED`）；
   - **三道防线仲裁优先级**：
     1. **防线 1（PII 脱敏对照）**：字段标有 Core `@FieldSensitive` 或 `@DiffField(sensitiveType != NONE)` 时，经 `SensitiveType` / `DesensitizeUtil` 写入掩码对照值（`MASKED`）；当持久层注解 `@FieldEncrypt`（纯类名反射探测，零 ORM 编译依赖）与显式非 `NONE` PII 脱敏共存时，允许按防线 1 输出脱敏对照，严守 [ADR-0012](./0012-lifecycle-separated-data-security.md) 数据生命周期约定；
     2. **防线 2（加密列与高敏词尾默认熔断）**：标注 `@DiffField(encrypted = true)`、仅标 `@FieldEncrypt` 而未配非 `NONE` PII 脱敏、或字段名命中高敏词表时，确认变更后强制熔断为 **`***[ENCRYPTED_CHANGED]`**（`ENCRYPTED`），且 `SensitiveType.NONE` 绝不可绕过；为防止误杀 `passwordUpdatedAt`、`tokenExpireSeconds`、`secretVersion` 等非敏感元数据，高敏基线采用**驼峰/下划线词元切分后的词尾语义匹配 + 非敏感元数据后缀排除**，并支持通过 `ateng.boot.audit-diff.security.*` 配置追加关键词与精确豁免白名单；
     3. **防线 3（动态条件遮蔽钩子 `DiffFieldRedactor`）**：接收含宿主对象引用的不可变 `DiffFieldContext`，多 Bean 按 `@Order` 顺序执行；任一钩子命中（除非已由防线 2 熔断）**或自身执行抛出异常（Fail-Closed 原则）**时，一律强制覆写为 **`***[PROTECTED]`**（`REDACTED`），守住零明文底线。

6. **批量防 N+1 字典译文固化、模块自治操作人 SPI 与摘要定制**：
   - **`DiffDictResolver` 防 N+1 与双存固化**：引擎在单次 Diff 收敛阶段按 `dictType` 聚合全部待翻译原始值，一次性调用 `resolveBatch(dictType, rawValues)`（默认委托 `resolve`），同时固化 `rawValue` 与 `displayValue`，避免历史上字典改名或删除导致审计回溯失真；
   - **`AuditDiffOperatorProvider` 模块自治解耦**：默认桥接 Core `UserContextHolder` 提取 `operatorUserId`、`originalUserId` 与 `runAs`，由宿主按需提供实现以补齐 `operatorUserName`（同时支持在 `AuditDiffOptions` / `AuditDiffBuilder` 单次显式传入），避免为本模块改写 `ateng-boot-core` `CurrentUserProvider` 接口；
   - **`DiffSummaryFormatter` 可替换聚合摘要**：内置 `@ConditionalOnMissingBean` 的 `DefaultDiffSummaryFormatter`，自动按字段聚合集合增删元素生成可读中文摘要并受 `maxSummaryLength`（默认 `500`）截断约束。

7. **主线程上下文冻结、`afterCommit` 异步双轨分发与双轨异常治理**：
   - **事务边界与零幻影审计**：Diff 计算、安全防线处理、字典译文固化及 `traceId` / `tenantId` / 操作人身份快照均在主业务线程同步完成，再委托 Core `TransactionUtil.executeAfterCommitAsync` 挂接 `TransactionSynchronization#afterCommit` 并通过 `AsyncContext.wrap(...)` 透传上下文异步派发至 `AuditDiffStorageProvider`（默认提供 SLF4J 紧凑 JSON 保底实现 `DefaultAuditDiffStorageProvider`）与 `AuditDiffRecordedEvent`（业务事务回滚零幻影 Diff，无事务时平滑降级就地异步，支持 `async=false` 切同步）；
   - **Fail-Fast vs Fail-Safe 双轨异常**：显式契约违规（如缺 `bizType`/`bizId`、配置非法阈值、`elementKey` 指向不存在属性）通过 `AuditDiffException`（继承 Core `BusinessException` 并保留 `cause`）携带 `AuditDiffResultCode`（`66001 ~ 66999`）立即 Fail-Fast；`DiffDictResolver` 故障平滑回退原值，`AuditDiffStorageProvider` 与事件监听器异常严格旁路隔离记 WARN 绝不反冲主事务，`DiffFieldRedactor` 故障按 Fail-Closed 兜底遮蔽。

---

## 3. 后果与演进考量 (Consequences)

- **正向收益**：上层业务无需背负 ORM 拦截器心智与 N+1 回查成本，引入单个轻量 Starter 即可获得具备安全三道防线、数值/集合/嵌套精确语义、防爆库截断与事务提交后可靠投递的对象级变更审计能力；且因为不绑定具体审计表与 DDL，任何数据库、Elasticsearch 或消息中心均可通过单一函数式 SPI 无缝接入。
- **妥协与约束**：
  1. 词尾语义匹配高敏基线无法穷尽冷门业务秘密别名（如自定义简称字段），此类字段仍需业务显式标注 `@DiffField(encrypted = true)`、加入 `extra-sensitive-keywords` 或接入 `DiffFieldRedactor`；
  2. 多表聚合依赖显式使用 `AuditDiffBuilder`，跨独立方法的变更不会自动合并为单条 `AuditDiffRecord`；
  3. 当调用方不在活跃 Spring 事务中时，`TransactionUtil` 平滑降级为立即投递，不具备回滚撤回语义。
- **演进空间**：后续若 `ateng-boot-core` 的 `CurrentUserProvider` 统一扩充 `getCurrentUserName()` 或 `ateng-boot-satoken` 接入用户姓名，可在 `AuditDiffOperatorProvider` 默认实现中无感回退桥接，公共 API、注解与 `AuditDiffRecord` 契约保持 100% 向后兼容。
