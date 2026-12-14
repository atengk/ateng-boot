# AuditDiff 轻量显式对象级字段变更与安全脱敏底座

`ateng-boot-audit-diff` 是基于 JDK 17 与 Spring Boot 3 构建的轻量显式对象级字段变更审计底座（仅依赖 `ateng-boot-core`、`spring-boot-autoconfigure` 与可选 `spring-tx`，严禁引入 ORM、HTTP 耦合、隐式 AOP 切面及业务审计表 DDL），专注将新旧业务对象、嵌套属性与关联集合的差异转化为结构化、安全脱敏且双存固化的变更快照，并在事务提交后可靠异步分发。

## Language

**AuditDiffTemplate**:
对象变更审计底座对外唯一无状态编程式主操作门面，对称提供纯差异计算（`diff`）、计算并同步快照分发（`diffAndRecord`）、多来源变更显式聚合构建（`builder`）与既成结果投递（`record`）能力。
_Avoid_: AuditDiffService, DiffUtil, ChangeLogHelper, DiffManager

**AuditDiffEngine**:
纯无状态对象级字段比对计算引擎，负责基于 `ClassValue` 缓存的类元数据解析、类型精确判等、复杂结构遍历、三道 Fail-Safe 安全防线裁决、批量字典译文固化与防爆截断，产出不可变 `AuditDiffResult`。
_Avoid_: DiffCalculator, ObjectComparator, FieldComparer

**AuditDiffDispatcher**:
变更审计分发协调器，负责在主业务线程同步冻结链路追踪、租户与操作人上下文为 `AuditDiffRecord`，并依托 Core `TransactionUtil` 在事务提交后受管异步派发至持久层 SPI 与事件总线。
_Avoid_: DiffPublisher, AuditEventSender, DiffAsyncWriter

**AuditDiffBuilder**:
显式多表及多来源变更聚合构建器，支持在同一次业务操作内将主对象自动比对结果与手动追加的关联字段或集合差集聚合为单条不可变 `AuditDiffResult` 或直接触发分发。
_Avoid_: DiffCollector, ChangeBuilder, AuditAssembler

**AuditDiffOptions**:
单次比对与分发的可选参数覆写值对象，按需覆盖扫描策略、空串判等、嵌套下钻、截断阈值、操作人标识与姓名、零变更记录开关及业务扩展字典 `extra`，缺省项回退全局基线配置。
_Avoid_: DiffConfig, CompareParam, DiffSettings

**AuditDiffResult**:
纯计算产出的不可变对象级变更结果载体，封装 `bizType`、`bizName`、`bizId`、复用 Core `OperateTypeEnum` 的操作类型 `operateType`、变更标记 `hasChanged`、保留明细数 `changedCount`、截断前真实总变更数 `totalChangedCount`、`truncated` 截断标记、可读摘要 `summary` 与不可变 `AuditDiffItem` 列表。
_Avoid_: DiffResponse, CompareOutput, ChangeSummaryVO

**AuditDiffRecord**:
主线程同步冻结的不可变审计分发载体，在完整承载对象级变更明细与摘要基础上附加 `recordId`、`traceId`、`tenantId`、`operatorUserId`、`operatorUserName`、`originalUserId`、`runAs`、发生时间 `occurredAt` 与扩展字典 `extra`，供异步存储与事件订阅方直接消费。
_Avoid_: AuditLogEntity, DiffHistoryPO, ChangeAuditLog

**AuditDiffItem**:
单字段或单集合元素变更明细不可变值对象，承载 `fieldPath`、`fieldName`、`fieldLabel`、`changeType`、`protectionMode`、`truncated`、`order`，以及统一收敛为受安全防线与长度护栏约束的 `String` 类型前后原始值与展示译文。
_Avoid_: FieldDiff, ChangeEntry, PropertyDelta, ColumnChange

**DiffChangeType**:
字段及集合元素级变更类型强类型枚举（`ADDED` / `MODIFIED` / `REMOVED`，实现 Core `IBaseEnum<String>`），用于刻画单条属性或元素级差集的增改删语义。
_Avoid_: ItemAction, DeltaType, FieldOpType

**DiffScanMode**:
POJO 字段默认扫描策略强类型枚举（`DEFAULT` 跟随全局配置 / `ALL_FIELDS` 全字段叠加可配噪音基线排除 / `ANNOTATED_ONLY` 严格白名单，实现 Core `IBaseEnum<String>`）。
_Avoid_: FieldMode, CollectStrategy, InspectPolicy

**DiffProtectionMode**:
字段明细所触发的安全保护级别强类型枚举（`NONE` 无遮蔽 / `MASKED` 防线 1 PII 脱敏 / `ENCRYPTED` 防线 2 加密与高敏熔断 / `REDACTED` 防线 3 动态条件遮蔽，实现 Core `IBaseEnum<String>`），与实际写入值保持严格一致。
_Avoid_: MaskMode, SecurityLevel, RedactType

**DiffObject**:
声明在业务对象类或 Java `record` 上的元数据注解（`@DiffObject`），用于指定业务类型编码 `bizType`、可读中文对象名 `name` 与类级扫描模式 `scanMode`。
_Avoid_: AuditEntity, Diffable, TrackObject

**DiffField**:
声明在实体属性、DTO 字段或 Java `record` 组件上的字段元数据注解（`@DiffField`），用于配置中文标签 `label`、排序权重 `order`、动态字典码 `dictType`、码值枚举类 `enumClass`、PII 脱敏策略 `sensitiveType` 及参数、加密标记 `encrypted`、嵌套下钻 `nested`、集合有序性 `ordered`、复合集合元素主键 `elementKey`、时间格式 `datePattern` 与单值截断上限 `maxLength`。
_Avoid_: AuditField, TrackProperty, DiffColumn

**DiffIgnore**:
显式排除审计比对的字段或类级注解（`@DiffIgnore`），优先级高于 `@DiffField`，用于剔除口令哈希、乐观锁版本号或内部技术字段。
_Avoid_: SkipDiff, NoDiff, ExcludeField

**DiffFieldContext**:
传递给防线 3 动态遮蔽钩子的不可变只读字段上下文载体，封装 `bizType`、`bizId`、`fieldPath`、`fieldName`、`dictType`、`ownerClass`、新旧宿主对象引用及当前待判定新旧值。
_Avoid_: RedactContext, FieldInspectArgs, SensitiveCheckParam

**DiffDictResolver**:
动态字典译文解析 SPI 契约，定义单值 `resolve` 与按 `dictType` 聚合的批量防 N+1 默认方法 `resolveBatch`，在译文缺失或异常时平滑回退原始值并确保历史译文双存固化。
_Avoid_: DictTranslator, CodeLabelProvider, EnumDictLookup

**DiffFieldRedactor**:
防线 3 动态条件遮蔽函数式 SPI 契约，支持多 Bean 按 `@Order` 链式判定敏感键值对或上下文条件遮蔽，命中或执行抛出异常时按 Fail-Closed 原则强制覆写为 `***[PROTECTED]`。
_Avoid_: SensitiveFilter, FieldMasker, DynamicMaskHook

**DiffSummaryFormatter**:
人类可读变更摘要格式化 SPI 契约，默认实现按同字段聚合集合项生成中文可读变更摘要并受 `maxSummaryLength` 截断护栏约束，支持通过 `@ConditionalOnMissingBean` 定制替换。
_Avoid_: SummaryBuilder, DiffTextRenderer, ChangeFormatter

**AuditDiffOperatorProvider**:
模块自治操作人信息解析 SPI 契约，默认桥接 Core `UserContextHolder` 提取 `operatorUserId`、`originalUserId` 与 `runAs`，并允许宿主应用按需接入补齐 `operatorUserName` 而不侵入 `ateng-boot-core`。
_Avoid_: OperatorResolver, ActorSupplier, AuditorProvider

**AuditDiffStorageProvider**:
对象变更审计记录异步持久化与外送函数式 SPI 契约，供业务按需对接审计数据库表、全文检索引擎或消息总线，运行期异常严格旁路隔离。
_Avoid_: AuditDiffRepository, DiffStore, AuditDiffDao

**DefaultAuditDiffStorageProvider**:
开箱即用保底审计记录存储实现，当容器未注册自定义 `AuditDiffStorageProvider` Bean 时依托 SLF4J 输出紧凑 JSON 格式审计日志。
_Avoid_: Slf4jDiffStorage, LoggingAuditDiffStore, FallbackDiffStore

**AuditDiffRecordedEvent**:
承载主线程冻结并完成计算快照的不可变 `AuditDiffRecord` 的 Spring 领域事件，在 `afterCommit` 分发阶段与存储 SPI 旁路协同触发且互不阻断。
_Avoid_: DiffCompletedEvent, FieldChangedEvent, AuditDiffMessage

**AuditDiffResultCode**:
对象变更审计领域专属强类型业务状态码枚举（实现 Core `IResultCode`），独占 `66001 ~ 66999` 号段，精确区分入参非法、配置非法、不支持类型、集合元素主键缺失、计算异常与分发异常等契约违规场景。
_Avoid_: AuditDiffErrorCode, DiffStatusCode, AuditErrorEnum

**AuditDiffException**:
对象变更审计模块受控运行时异常，继承自 Core `BusinessException` 并 100% 保留原始 `cause` 链，专供显式编程契约违规与配置非法场景执行 Fail-Fast 阻断。
_Avoid_: DiffRuntimeException, CompareException, AuditFailException

**AuditDiffProperties**:
配置前缀为 `ateng.boot.audit-diff` 的强类型属性绑定类，统管全局总开关、默认扫描策略、内置噪音排除基线、安全敏感词词表与豁免白名单、空串/时区/截断护栏及异步/事务/事件分发策略。
_Avoid_: DiffConfigProperties, AuditConfig, DiffStarterProperties
