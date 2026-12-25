# MyBatis-Plus Context

`ateng-boot-mybatis-plus` 为持久层提供正交实体能力接口、双轨标准化实体继承阶梯、智能审计填充、多数据库方言自适应拦截器链与分布式主键扩展能力。

## Language

**Identifiable**:
声明强类型主键读写契约的正交实体能力接口，用于抽象实体主键访问与统一自愈发号入口。
_Avoid_: IdAware, HasId, PrimaryKeyAware

**TenantAware**:
声明泛型租户标识读写契约的正交多租户能力接口，同时兼容 `Long` 与 `String` 租户类型。
_Avoid_: TenantEntity, TenantModel, HasTenant

**TimeAuditable**:
声明创建与修改时间戳读写契约的正交审计能力接口，供轻量时间流转实体直接接入。
_Avoid_: TimestampAware, HasTimestamps

**Auditable**:
继承 `TimeAuditable` 并追加创建人与修改人标识读写契约的四要素全审计能力接口。
_Avoid_: FullAuditable, OperatorAuditable, AuditAware

**LogicDeletable**:
声明泛型逻辑删除标记读写契约的正交软删能力接口，与实体主键或占位标识类型保持对齐。
_Avoid_: SoftDeletable, DeleteAware, Deletable

**Versioned**:
声明 CAS 乐观锁版本号读写契约的正交并发控制能力接口。
_Avoid_: OptimisticLockable, HasVersion, LockVersioned

**BaseGenericEntity**:
泛型主键实体抽象顶层基类，实现 `Identifiable` 契约，将主键字段定义与生成策略交由具体业务子类声明。
_Avoid_: RootEntity, GenericModel

**BaseGenericTimeEntity**:
泛型主键时间审计实体抽象基类，继承 `BaseGenericEntity` 并实现 `TimeAuditable`，适用于无需操作人审计的自定义主键表。
_Avoid_: GenericTimeModel, BaseGenericTimestampEntity

**BaseGenericAuditEntity**:
泛型主键四要素全审计实体抽象基类，继承 `BaseGenericTimeEntity` 并实现 `Auditable`，适用于自定义主键的物理删除业务表。
_Avoid_: GenericBaseEntity, GenericAuditModel

**BaseGenericLogicEntity**:
泛型主键占位软删实体抽象基类，继承 `BaseGenericAuditEntity` 并实现 `LogicDeletable`，统一采用主键占位消除复合唯一索引冲突（不含乐观锁版本号）。
_Avoid_: GenericSoftDeleteEntity, BaseGenericDeleteIdEntity

**BaseGenericFullEntity**:
泛型主键全要素受管实体抽象基类，继承 `BaseGenericLogicEntity` 并实现 `Versioned`，对称补齐 CAS 乐观锁版本号。
_Avoid_: GenericFullModel, GenericAllInOneEntity

**BaseIdEntity**:
标配 64 位雪花长整型主键的极简实体抽象基类，继承 `BaseGenericEntity<Long>`，适用于关联映射表与无审计日志表。
_Avoid_: IdModel, PrimaryEntity

**BaseTimeEntity**:
提供雪花主键与自动审计创建/修改时间的实体抽象基类，继承 `BaseIdEntity` 并实现 `TimeAuditable`，适用于无需操作人记录的轻量表。
_Avoid_: TimeEntity, TimestampModel

**BaseEntity**:
标准四要素全审计业务实体抽象基类，继承 `BaseTimeEntity` 并实现 `Auditable`，适用于常规物理删除业务表。
_Avoid_: Model, SuperEntity, CommonEntity, RootEntity

**BaseLogicEntity**:
常规软删主表默认实体抽象基类，继承 `BaseEntity` 并实现 `LogicDeletable`，采用 `Long` 型自身主键占位软删标记（`delval = "id"`）并标配 `@JsonIgnore`，不强绑乐观锁版本号。
_Avoid_: BaseDeleteIdEntity, BaseDeleteTimeEntity, SoftDeleteEntity, DeleteModel, TimestampEntity

**BaseFullEntity**:
全要素受管业务实体抽象基类，继承 `BaseLogicEntity` 并实现 `Versioned`，兼具 `Long` 型主键占位软删与 CAS 乐观锁版本号，专供高并发状态流转表。
_Avoid_: FullModel, AllInOneEntity

**DefaultMetaObjectHandler**:
在实体持久化插入与更新时智能感知字段与正交能力接口、执行类型安全多租户填充（不兼容类型快速失败）及防御性审计填充的默认元对象处理器。
_Avoid_: AuditMetaObjectHandler, FieldFiller, AutoFillHandler, MetaHandler

**PaginationInnerInterceptor**:
支持动态探测底层数据库方言（杜绝硬编码 MySQL），并带有单页 500 条上限内存防爆保护的分页内拦截器。
_Avoid_: AdaptivePaginationInterceptor, MybatisPaging, PageHelper

**BlockAttackInnerInterceptor**:
自动阻断无 WHERE 条件的全表更新与全表物理删除的防灾安全内拦截器。
_Avoid_: BlockAttackInterceptor, SafeDeleteInterceptor, TableAttackBlocker

**OptimisticLockerInnerInterceptor**:
基于实体标记的版本号字段实现并发原子递增与 CAS 防护的乐观锁内拦截器。
_Avoid_: OptimisticLockerInterceptor, VersionInterceptor, ConcurrencyInterceptor

**FieldEncrypt**:
声明在实体敏感属性上的持久化透明加密注解，在落盘写入数据库时自动加密为版本化密文（默认 `v2:` AEAD），在查询读取时自动解密为真实明文；支持 `deterministic` 确定性等值检索与 `failOnDecryptError` 列级严格报错语义，配合 `EncryptTypeHandler`、`DeterministicEncryptTypeHandler`、`StrictEncryptTypeHandler` 或 `StrictDeterministicEncryptTypeHandler` 使用，并由 `CryptoEntityStartupValidator` 在启动期强制校验一致性。
_Avoid_: SecretField, CryptoField, EncryptField

**CryptoAlgorithm**:
持久层透明加解密新写入采用的对称 AEAD 算法枚举（实现 `IBaseEnum<String>`），包含 `AES_GCM`（默认 AES-256-GCM）与国密 `SM4_GCM`（SM4-128-GCM），对应确定性检索模式为真验签 `AES_SIV` / `SM4_SIV`。
_Avoid_: EncryptType, CipherAlgorithm, CryptoMode

**CryptoWriteVersion**:
持久层透明加解密新写入密文的协议版本枚举（实现 `IBaseEnum<String>`），包含 `V2`（默认带完整性认证与 `keyId` 标记的 `v2:<ALG>:<keyId>:<payload>`）与 `V1`（历史 AES-CBC 兼容灰度回滚版本）；读取解密始终全版本自动兼容。
_Avoid_: CipherVersion, EncryptProtocolVersion

**CryptoEntityStartupValidator**:
透明加密启动期实体配置体检与缺密钥 Fail-Fast 守卫组件，扫描容器已注册实体 `TableInfo`，阻断“存在加密字段却未配置密钥”、“标注 `@FieldEncrypt` 漏配加密 TypeHandler”、“挂载加密 TypeHandler 漏开 `autoResultMap = true`”及“确定性注解与概率型 Handler 冲突”四类隐患。
_Avoid_: EncryptConfigChecker, CryptoStartupGuard

**EncryptTypeHandler**:
继承 MyBatis `BaseTypeHandler<String>` 的概率性透明加解密类型处理器，默认写入 `v2:` AEAD（AES-256-GCM / 国密 SM4-GCM，带 AAD 域绑定）并支持多 `keyId` 密钥环无停机轮换；读取兼容 `v2:`、`v1:` 及无前缀历史明文，支持全局与列级 `failOnDecryptError` 严格失败语义。
_Avoid_: AesTypeHandler, SecretHandler, CryptoHandler

**DeterministicEncryptTypeHandler**:
继承 `EncryptTypeHandler` 的确定性透明加解密类型处理器，默认写入基于 HKDF 独立子密钥的真验签合成 IV 协议（`AES_SIV` / `SM4_SIV`），保障相同明文生成恒定密文以支持数据库等值（`=` / `IN`）精确检索，解密强制恒定时间验签并向下兼容历史 `v1:` 与 `EncryptTypeHandler` 双向互解。
_Avoid_: SearchableEncryptHandler, FixedIvTypeHandler, HashEncryptHandler

**StrictEncryptTypeHandler**:
继承 `EncryptTypeHandler` 的列级严格模式加解密类型处理器，在全局 `fail-on-decrypt-error=false` 时对特定高敏列强制开启解密失败快速报错（检测到 `v1:` / `v2:` 密文损坏、篡改或密钥错配立即抛出异常）。
_Avoid_: FailFastEncryptTypeHandler, HardEncryptTypeHandler

**StrictDeterministicEncryptTypeHandler**:
继承 `DeterministicEncryptTypeHandler` 的列级严格模式确定性加解密类型处理器，兼具确定性等值密文检索与单列强制 `failOnDecryptError=true` 解密失败快速报错能力。
_Avoid_: StrictSearchableEncryptHandler, FailFastDeterministicTypeHandler

**FieldSensitive**:
声明在实体或 VO 属性上的出库数据动态脱敏注解，定义于 `ateng-boot-core`，基于 Jackson `SensitiveJsonSerializer` 在序列化为 JSON 响应时动态掩码，确保 Java 内存中始终保持 100% 原始真实明文。
_Avoid_: MaskField, Desensitize, SensitiveData

**SensitiveJsonSerializer**:
基于 Jackson `ContextualSerializer` 动态感知 `@FieldSensitive` 配置的动态脱敏序列化器，定义于 `ateng-boot-core`，委托 `DesensitizeUtil` 执行高性能掩码转换。
_Avoid_: MaskSerializer, DesensitizeSerializer

**SensitiveType**:
脱敏策略枚举类，定义于 `ateng-boot-core`，包含 `CHINESE_NAME`、`MOBILE_PHONE`、`FIXED_PHONE`、`ID_CARD`、`EMAIL`、`BANK_CARD`、`PASSWORD`、`ADDRESS`、`CAR_LICENSE`、`IPV4`、`IPV6`、`SOCIAL_CREDIT_CODE`、`KEEP_HEAD_TAIL`、`CUSTOM` 与 `NONE`。
_Avoid_: MaskType, DesensitizeType

**PageUtil**:
用于将持久层 IPage 转换为标准 PageResult，以及将 PageQuery 转换为 MyBatis-Plus Page 的双向映射工具类。
_Avoid_: PageHelper, PaginationUtil, MpPageUtil

**TenantContextHolder**:
维护当前线程租户上下文与租户忽略标志位的上下文持有者，提供受控编程式闭包与跨线程透传能力。
_Avoid_: TenantManager, TenantHolder, TenantSession

**TenantLineHandler**:
MyBatis-Plus 行级租户隔离 SPI 契约处理器，负责根据当前上下文动态生成租户过滤 SQL 表达式与判定忽略表。
_Avoid_: TenantHandler, TenantFilter

**IgnoreTenant**:
声明在 Mapper 接口或方法上的注解，用于细粒度短路绕过行级租户 SQL 拦截改写。
_Avoid_: SkipTenant, NoTenant, DisableTenant

**DataScope**:
声明在 Mapper 接口或方法上的可重复数据权限控制注解（支持 `@Repeatable(DataScopes.class)`），声明目标表名（`table`）、表别名（`alias`）、部门与人员归属字段；外部动态 SQL 亦可通过 XML `dataScope*` 属性等价声明。
_Avoid_: DataFilter, PermissionScope, DataAuth

**DataScopes**:
`@DataScope` 的可重复注解容器，允许在同一 Mapper 方法上针对多张关联表声明多组独立的数据权限规则。
_Avoid_: DataScopeList, MultiDataScope

**MissingTenantStrategy**:
启用行级多租户但当前线程缺失有效租户上下文（且未忽略租户）时的安全兜底策略枚举（实现 `IBaseEnum<String>`），包含 `DENY_ALL`（默认：查询注入 `1 = 0`、写入抛 `BusinessException` 阻断）、`THROW`（读写均立即抛出异常）与 `ALLOW_NULL`（仅作历史过渡兼容）。
_Avoid_: EmptyTenantMode, TenantFallbackPolicy

**TenantIdType**:
行级多租户标识 SQL 字面量类型策略枚举（实现 `IBaseEnum<String>`），包含 `AUTO`（仅无前导零纯 ASCII 数字转长整型）、`LONG`（强制 64 位长整型）与 `STRING`（强制字符串字面量，严防隐式类型转换跨租户串号）。
_Avoid_: TenantColumnType, TenantValueMode

**MysqlStreamingMode**:
MySQL 受管游标流式拉取驱动策略枚举（实现 `IBaseEnum<String>`），包含 `AUTO`（默认：探测连接未开 `useCursorFetch=true` 时自动切换 `Integer.MIN_VALUE` 客户端真流式防 OOM）、`MIN_VALUE`（强制客户端真流式）与 `CURSOR_FETCH`（遵循正整数 `fetchSize` 服务端游标）。
_Avoid_: StreamFetchMode, CursorStrategy

**CompositeTableNameHandler**:
组合动态表名处理器，按 Spring `@Order` 扁平链式合并多个 `TableNameHandler` Bean，并在每次改写后实施严格 SQL 标识符白名单防二阶注入校验与空值防呆。
_Avoid_: MergedTableNameHandler, ChainedTableRouter

**MybatisPlusInterceptorCustomizer**:
MyBatis-Plus 内置插件链增量定制函数式 SPI，允许业务或下游生态模块在不覆盖默认 `MybatisPlusInterceptor` Bean 的前提下增量挂载自定义 `InnerInterceptor`，装配结束后由自动配置执行安全顺序审计。
_Avoid_: InterceptorHook, MpPluginCustomizer

**PersistenceJsonSupport**:
持久层独立明文 `ObjectMapper` 托管基础设施，从 Spring 受管 `ObjectMapper` 派生独立副本（保留 `JavaTimeModule` 与日期格式，彻底剥离 `@FieldSensitive` 脱敏器与 Web `Long->String` 定制器），统一供 JSON TypeHandler 落盘与 `AtengBaseService` VO 投影复用，守卫“内存真明文”不变量。
_Avoid_: PlainJsonMapper, DbObjectMapperHolder

**EntityContractHelper**:
基于 `ClassValue` 缓存的正交实体能力接口自愈与发号辅助原语，桥接 Spring 受管 `IdentifierGenerator` 与全局 `IdType`，为 `DefaultMetaObjectHandler` 与 `BatchUtil` 提供零 ClassLoader 泄漏的一致主键、审计、版本与租户填充能力。
_Avoid_: EntityMetaHelper, BaseEntityUtil

**MybatisPlusMetricsRecorder**:
MyBatis-Plus 持久层低基数观测指标记录器抽象接口（内置 `NOOP` 空实现），隔离可选 `micrometer-core` 依赖。
_Avoid_: MpMetricsSpi, SqlMetricsHook

**MybatisPlusMetrics**:
基于 Micrometer 的持久层低基数指标实现，上报 `ateng.mybatis.slow_sql.total` / `duration`、`ateng.mybatis.audit_change.total` 与 `ateng.mybatis.sql_log.total`，标签严格限定低基数枚举维度，杜绝高基数爆炸。
_Avoid_: SqlPrometheusMetrics, MpMeterBinder

**DataPermissionHandler**:
数据权限规则 SPI 契约处理器，负责将业务 RBAC 权限范围转化为 JSqlParser 表达式树安全改写 SQL。
_Avoid_: PermissionHandler, DataScopeHandler

**DataPermissionContextHolder**:
细粒度数据权限上下文持有者，维护当前线程忽略标志与超管标志重入深度，提供受控编程式闭包（`runWithoutPermission` 与 `runAsSuperAdmin`）与跨线程深度快照捕获还原能力（`capture` / `capturePrevious` / `restore`）。
_Avoid_: DataScopeContextHolder, PermissionContext

**DataPermissionAsyncContextSnapshotProvider**:
细粒度数据权限上下文异步全链路快照提供者，实现 Core `AsyncContextSnapshotProvider` SPI 并自动装配至受管线程池，跨线程精确传播并还原 `DataPermissionContextHolder` 免检与超管重入深度，杜绝异步查询权限退化及池化线程污染。
_Avoid_: PermissionSnapshotProvider, DataScopeAsyncProvider, DataAuthPropagator

**AtengDataPermissionInnerInterceptor**:
增强型细粒度数据权限拦截器，继承 MyBatis-Plus `DataPermissionInterceptor`，集成 `@DataScope` 纳秒级元数据缓存、多表别名校验、超管/闭包秒级短路放行、`OrExpression` AST 自动括号优先级防卫与基于 `DataPermissionFailureStrategy` 的可配置异常失败策略（透传显式 `BusinessException`）。
_Avoid_: CustomDataPermissionInterceptor, DataScopeInterceptor

**DataPermissionFailureStrategy**:
数据权限 SPI 生成 AST 条件发生非受控异常时的失败兜底策略枚举（实现 `IBaseEnum<String>`），包含 `DENY_ALL`（安全拒止注入 `1 = 0` 条件，默认）、`THROW`（保留原始 `cause` 链抛出受控异常）与 `FAIL_OPEN`（记录日志降级放行）。
_Avoid_: PermissionFallbackMode, FailOpenFlag, DataAuthErrorPolicy

**AtengBaseMapper**:
继承 MyBatis-Plus `BaseMapper` 的通用增强持久层接口，扩展原生单条多值批量插入（`insertBatchSomeColumn`）、批量/单条 Upsert（`upsertBatchSomeColumn` / `upsertSomeColumn`）、单条 CASE WHEN 批量更新（`updateBatchSomeColumn`）、受管游标查询（`selectCursor`）与穿透 `@TableLogic` 的物理硬删除（`deletePhysicallyById` / `deletePhysicallyBatchByIds` / `deletePhysically`）方法。
_Avoid_: SuperMapper, EnhancedMapper, CustomBaseMapper

**AtengBaseService**:
继承 MyBatis-Plus `IService` 的通用业务增强接口，扩展声明式分批写入门面（批量插/更/Upsert）、受管流式防 OOM 游标直出（`stream` / `streamDynamic`）、动态查询完备直出（`pageDynamic` / `existsDynamic`）、逻辑删除全生命周期闭环（`*WithDeleted` / `restore*` / `removePhysically*`）、VO 强类型安全投影、悲观行锁（`getByIdForUpdate` / `getOneForUpdate` / `listForUpdate`）与乐观锁并发自旋重试契约。
_Avoid_: SuperService, EnhancedService, CustomBaseService

**AtengServiceImpl**:
继承 MyBatis-Plus `ServiceImpl` 并实现 `AtengBaseService` 的通用实现基类，提供声明式事务守护的分片多值批量写入、流式查询调度与动态直出门面。
_Avoid_: SuperServiceImpl, EnhancedServiceImpl

**BatchUtil**:
面向正交实体能力接口与元数据的批量操作静态门面工具类，提供无侵入的原生多值分批读写与主键正序防死锁自愈能力（版本号默认初始为 `0`）。
_Avoid_: BatchHelper, BulkUtil

**OptimisticLockTemplate**:
基于 core 底座 RetryUtil 实现的乐观锁并发自旋重试模板门面，针对 @Version 并发冲突（更新行数 = 0）提供自动重新加载最新版本实体与自旋退避守护。
_Avoid_: OptimisticLockHelper, VersionRetryTemplate

**ExternalSqlLoader**:
外部 SQL 脚本加载器 SPI 契约接口，定义从外部媒介（数据库配置表、分布式配置中心、远程 HTTP 或文件系统）拉取与监听动态 SQL 元数据的标准扩展规范。
_Avoid_: SqlFetcher, SqlProvider, ExternalSqlReader

**DynamicSqlDefinition**:
外部动态 SQL 元数据模型契约，用于承载 SQL 唯一标识（StatementId）、MyBatis XML 脚本片段、命令类型（SELECT/INSERT/UPDATE/DELETE）与目标结果映射类型。
_Avoid_: SqlModel, SqlEntity, DynamicSqlMeta

**DynamicSqlRegistry**:
动态 SQL 运行时编排与热替换注册中心，负责将 `DynamicSqlDefinition` 编译并原子注入或刷新至 MyBatis `Configuration` 的 `MappedStatement` 映射容器中。
_Avoid_: StatementManager, DynamicSqlManager, SqlRegistry

**DynamicSqlExecutor**:
通用编程式动态 SQL 执行门面组件，依托 `SqlSession` 与已注册的 `MappedStatement`，提供免建 Mapper 接口的增删改查以及符合 ADR-0010 规范的标准分页执行能力。
_Avoid_: UniversalSqlExecutor, CommonDao, DynamicSqlDao

**StreamingQueryTemplate**:
受管游标流式查询模板门面，结合 MyBatis Cursor 与声明式只读事务，提供逐条流式或分批遍历消费能力，彻底防御堆内存 OOM 与数据库连接池句柄悬挂泄漏。
_Avoid_: CursorHelper, StreamUtil, BatchQueryUtil

**SlowSqlInterceptor**:
慢 SQL 性能审计拦截器，基于 MyBatis Statement 拦截器精确统计包含网络 IO 的真实执行耗时，捕获美化 SQL、真实绑定参数与调用栈行号，预留告警 SPI。
_Avoid_: SqlMonitor, QueryProfiler, PerformanceInterceptor

**SlowSqlAlertProvider**:
慢 SQL 告警通知 SPI 契约，支持下游自由扩展推送到钉钉、飞书、企业微信或外部 APM 系统。
_Avoid_: SqlNotifier, SlowSqlHandler, SlowSqlConsumer

**DynamicDatasourceGuard**:
多数据源环境协同守卫探针，校验与防御跨数据源切换时租户与数据权限上下文的隔离有效性。
_Avoid_: MultiDataSourceHelper, RoutingGuard

**DynamicQueryRequest**:
标准动态查询请求契约对象，继承 PageQuery，承载前端或服务间传递的结构化过滤条件、受控操作符与排序字段。
_Avoid_: UniversalQuery, SearchParam, QueryDto

**DynamicQueryHelper**:
动态查询与排序安全转译门面，基于实体元数据物理白名单将动态条件安全构建为 MyBatis-Plus LambdaQueryWrapper，杜绝 SQL 注入与未授权列探测。
_Avoid_: QueryBuilder, WrapperHelper, AutoQuery

**QueryField**:
声明在业务特定 DTO 字段上的动态条件注解，用于显式映射目标实体属性与操作符。
_Avoid_: SearchColumn, CriteriaField, QueryCondition

**DynamicQueryIgnore**:
声明在实体敏感属性上的安全防卫注解，显式禁止外部动态查询条件与排序访问该字段。
_Avoid_: SkipQuery, NoSearch, ForbidQuery

**DataChangeRecord**:
数据变更增量记录实体，承载实体在 UPDATE/DELETE 时的变更前/后快照与字段级 Diff 明细。
_Avoid_: AuditLog, ChangeHistory, DiffRecord

**AuditChange**:
声明在实体类或 Mapper 方法上的变更追踪审计注解，声明触发快照对比与 Diff 抓取。
_Avoid_: TrackChange, DiffAudit, LogChange

**DataChangeAuditProvider**:
数据变更审计日志消费与异步持久化 SPI 契约接口，支持业务自由对接存盘、ES 或消息总线。
_Avoid_: AuditConsumer, ChangeHandler, DiffListener

**ConflictKeys**:
声明在实体类或关键属性上的冲突键注解，用于 PostgreSQL 原生 Upsert `ON CONFLICT (keys)` 复合唯一索引匹配。
_Avoid_: ConflictColumn, UniqueConflict, UpsertKeys

**DataChangeAuditContextHolder**:
数据变更审计上下文持有者，提供编程式闭包（`runWithoutAudit`）用于临时绕过变更快照抓取与 Diff 计算。
_Avoid_: AuditContext, ChangeSession, AuditHolder

**UpdateBatchSomeColumn**:
原生单条 ANSI CASE WHEN 批量更新 SQL 注入器节点，具备并发防死锁（AntiDeadlockSqlSource 内存主键正序重排）与动态列空值回退保护能力。
_Avoid_: BatchUpdater, CaseWhenUpdater, FastBatchUpdate

**DataChangeAuditInterceptor**:
MyBatis 原生 Executor 拦截器，捕获物理与逻辑删除（`DELETE`）及更新（`UPDATE`）前置快照并计算字段级 Diff 增量，集成超限熔断降级与事务提交后四维上下文异步分发。
_Avoid_: AuditInterceptor, ChangeTracker, DiffInterceptor
**DynamicQueryTemplate**:
通用受管动态查询执行模板组件，作为 Spring 单例 Bean 注入持久层容器，提供跨实体单表与多表外部/XML SQL 的强类型转译执行与 VO 投影转换能力。
_Avoid_: UniversalQueryExecutor, DynamicQueryManager, QueryRunner

**DynamicSqlProjectionResolver**:
外部/XML 动态 SQL 的 AST 投影解析引擎，依托 JSqlParser 提取 SELECT 列别名与底层物理表别名/表达式映射字典并纳秒级缓存，实现多表查询表别名自愈抹平。
_Avoid_: SqlAliasParser, ColumnExtractor, ProjectionMapper

**SelectCursor**:
继承 MyBatis-Plus `AbstractMethod` 的受管游标查询 SQL 注入器节点，为 Mapper 动态注入生成原生 `Cursor<T>` 游标的 MappedStatement，显式配置建议 FetchSize（1000），赋予持久层原生分批拉取防 OOM 能力。
_Avoid_: CursorInjector, StreamMethod, SelectCursorMethod

**SqlLogInterceptor**:
持久层物理终态 SQL 日志打印与可执行带参诊断拦截器，拦截 MyBatis 原生 StatementHandler 物理执行，输出带参可执行 SQL、毫秒耗时、影响行数与业务代码行号看板，内建批量防刷屏、游标只读防卫与失败现场捕获；同时作为结构化 SQL 审计数据源，驱动受管异步 SPI 持久化派发与事件广播。
_Avoid_: P6SpyInterceptor, SqlPrintPlugin, MybatisLogInterceptor, DruidLogFilter

**SqlLogStorageProvider**:
持久层物理 SQL 操作审计日志存储解耦 SPI 函数式契约接口，定义结构化 SQL 日志模型持久化与外部投递契约，支持下游无缝对接数据库、Elasticsearch、Kafka 或 APM。
_Avoid_: SqlStorageProvider, SqlAuditProvider, SqlLogDao, SqlAuditStore

**DefaultSqlLogStorageProvider**:
默认物理 SQL 操作日志存储提供者，当无自定义外部 SPI 实现时基于 SLF4J 打印标准紧凑 JSON 作为开箱即用保底。
_Avoid_: SimpleSqlLogStorageProvider, Slf4jSqlLogProvider, FallbackSqlLogStorage

**SqlLogEvent**:
Spring 原生应用层 SQL 操作审计事件，继承 `ApplicationEvent`，支持在单体应用内基于 `@EventListener` 解耦监听与异步消费。
_Avoid_: SqlEvent, SqlAuditEvent, SqlOperationEvent

**IgnoreSqlLog**:
声明式 SQL 日志与审计忽略注解，支持标注于 Mapper 接口或方法上，指示拦截器对特定心跳或内部操作跳过控制台诊断与 SPI 存储。
_Avoid_: SkipSqlLog, NoSqlLog, DisableSqlLog, IgnoreSqlAudit

**SqlParameterFormatter**:
纯原生字符流 SQL 参数安全反填与敏感脱敏引擎，采用零依赖 Token 状态机流式逐字符扫描，智能跳过字符串常量与注释内的占位符，安全映射 JDBC 字面量，彻底杜绝正则替换特殊字符异常；内置属性提取 Fail-Safe 容错兜底、缓存容量上限守卫、超长 SQL 性能熔断旁路与 PII 个人敏感凭据脱敏。
_Avoid_: SqlFormatter, ParamReplacer, RegexSqlPaster, P6SpyFormatter

**MybatisInterceptorUtil**:
持久层底层拦截器基础设施工具类，提供兼容 JDK 17 强封装模块化的递归代理拆包（Plugin 物理目标还原）、智能穿透切面/容器的真实业务调用栈位置解析，以及衍生 `MappedStatement` 方法名归一化与 Mapper 级注解反射缓存解析能力。
_Avoid_: InterceptorHelper, ProxyUnwrapper, StackTraceLocator

**LockMode**:
强类型持久层悲观加锁模式枚举，包含 `FOR_UPDATE`（独占排他锁）、`NOWAIT`（非阻塞加锁失败即报）、`SKIP_LOCKED`（排队消费跳过已锁行）与 `FOR_SHARE`（共享读锁）。
_Avoid_: LockType, LockOption, PagingLock

**PessimisticLockUtil**:
悲观锁语法糖与转译工具类，提供将强类型 `LockMode` 安全无缝绑定至 MyBatis-Plus QueryWrapper 与 LambdaQueryWrapper 的编译期校验、受控方言上下文闭包与方言防护门面。
_Avoid_: LockHelper, PessimisticHelper, ForUpdateHelper

**AtengJacksonTypeHandler**:
继承 MyBatis-Plus `JacksonTypeHandler` 的生产加固型 JSON/JSONB 字段类型处理器，绑定 `PersistenceJsonSupport` 独立明文 `ObjectMapper`（绝不触发 `@FieldSensitive` 星号落盘），兼容 PostgreSQL `jsonb`（`Types.OTHER`），对 `List`/`Set`/`Map` 空值保底返回新建可变空容器，异常脱敏转译为 `BusinessException`。
_Avoid_: FastjsonTypeHandler, JsonFieldHandler, GsonTypeHandler

**LogicDeleteContextHolder**:
逻辑删除穿透审计上下文持有者，提供受控编程式闭包（`runWithDeleted` 与 `callWithDeleted`），支持在数据审计、归档排查与回收站管理场景下临时绕过逻辑删除 SQL 自动注入改写。
_Avoid_: SoftDeleteHolder, DeleteContext, LogicContext

**GenericJsonTypeHandler**:
泛型增强型 JSON 字段类型转换抽象基类，基于 Jackson JavaType 与 TypeReference 精确捕获复杂深层嵌套泛型，支持空值安全保底返回与 Spring 受管 ObjectMapper 绑定。
_Avoid_: TypeReferenceJsonHandler, JacksonGenericHandler, ComplexJsonHandler

**AtengLogicDeleteInnerInterceptor**:
基于 JSqlParser AST 语法树动态解耦的逻辑删除穿透拦截器，集成于 MyBatis-Plus 拦截器插件链，当 `LogicDeleteContextHolder` 激活时自动定位并安全剥离 WHERE 子句中的逻辑删除过滤表达式，支持回收站查询与安全恢复。
_Avoid_: LogicDeleteInterceptor, CustomLogicDeleteHandler, BypassDeletePlugin

**AtengTenantLineInnerInterceptor**:
基于 JSqlParser AST 语法树的增强型行级多租户内拦截器，支持 `@IgnoreTenant` 声明式豁免与 `TenantContextHolder` 闭包短路放行。
_Avoid_: CustomTenantInterceptor, TenantSqlInterceptor

**DefaultTenantLineHandler**:
默认行级多租户处理器，桥接 `TenantContextHolder` 动态提取当前租户标识，并合并静态配置白名单与 Core `TenantIgnoreTableProvider` SPI 贡献表名以判定行级租户忽略规则。
_Avoid_: SimpleTenantHandler, CustomTenantLineHandler

**AtengSqlInjector**:
全局增强型 SQL 注入器，自动向持久层 Mapper 注入 `insertBatchSomeColumn`、`upsertBatchSomeColumn`、`updateBatchSomeColumn`、`selectCursor` 及物理硬删除（`deletePhysicallyById` / `deletePhysicallyBatchByIds` / `deletePhysically`）原生高性能方法，并修正字符型主键下占位软删 `delval = "id"` 的列引用语义。
_Avoid_: CustomSqlInjector, BatchSqlInjector

**DeletePhysicallyById**:
继承 MyBatis-Plus `AbstractMethod` 的按主键物理硬删除 SQL 注入器节点，无视实体 `@TableLogic` 声明直接生成 `DELETE FROM table WHERE id = ?` 物理清除语句，用于回收站彻底清理与 GDPR 合规擦除。
_Avoid_: HardDeleteById, ForceDeleteById, PhysicalRemoveById

**DeletePhysicallyBatchByIds**:
继承 MyBatis-Plus `AbstractMethod` 的按主键集合批量物理硬删除 SQL 注入器节点，无视实体 `@TableLogic` 声明直接生成 `DELETE FROM table WHERE id IN (...)` 批量物理清除语句。
_Avoid_: HardDeleteBatchByIds, ForceDeleteByIds, PhysicalBatchRemove

**DeletePhysically**:
继承 MyBatis-Plus `AbstractMethod` 的按条件包装器物理硬删除 SQL 注入器节点，无视实体 `@TableLogic` 声明直接生成带 `WHERE` 守卫的物理清除语句。
_Avoid_: HardDeleteByWrapper, ForceDelete, PhysicalRemove

**UpsertBatchSomeColumn**:
双方言原生单条多值 Upsert SQL 注入器节点，自适应生成 MySQL `ON DUPLICATE KEY UPDATE` 与 PostgreSQL `ON CONFLICT DO UPDATE` 语句。
_Avoid_: BatchUpsertMethod, UpsertInjector

**SlowSqlEvent**:
慢 SQL 性能审计 Spring 领域事件，承载超时 SQL 文本、脱敏参数、执行耗时与业务调用栈位置。
_Avoid_: SlowQueryEvent, SqlTimeoutEvent

**DataChangeEvent**:
事务提交后触发的数据变更 Diff 审计 Spring 领域事件，承载本次事务捕获的 `DataChangeRecord` 列表。
_Avoid_: AuditChangeEvent, EntityDiffEvent

**FieldDiff**:
单字段变更前后对比明细值对象，包含属性名、旧值与新值。
_Avoid_: ColumnChange, PropertyDiff

**SqlLogModel**:
定义于 `ateng-boot-core` 的结构化物理 SQL 操作审计元数据模型，承载可执行 SQL、耗时、影响行数、四维上下文与状态信息。
_Avoid_: SqlAuditEntity, SqlLogRecord

**ChangeType**:
数据变更 Diff 审计记录的操作类型枚举，严格划分为 `UPDATE` 与 `DELETE`（含 `@TableLogic` 逻辑删除归类）。
_Avoid_: AuditAction, DiffOperation

**QueryCondition**:
动态查询过滤条件标准契约值对象，封装目标字段名、受控操作符 `QueryOperator` 及单值或区间多值参数。
_Avoid_: SearchFilter, ConditionItem

**QueryOperator**:
动态查询受控安全操作符枚举，严格收敛 14 种标准比较、区间、模式匹配与空值判等操作符（`EQ`/`NE`/`GT`/`GE`/`LT`/`LE`/`LIKE`/`LIKE_LEFT`/`LIKE_RIGHT`/`IN`/`NOT_IN`/`BETWEEN`/`IS_NULL`/`IS_NOT_NULL`），杜绝非法 SQL 运算符注入。
_Avoid_: FilterOp, CompareType

**DynamicMapperPageMethod**:
`Serializable` 函数式 Mapper 分页方法引用契约接口，支持基于 `SerializedLambda` 纳秒级推导自定义联表分页 `MappedStatement` 标识。
_Avoid_: PageMapperFn, DynamicPageFunction

**DynamicMapperListMethod**:
`Serializable` 函数式 Mapper 列表方法引用契约接口，支持基于方法引用极速直出多表联表列表与 VO 投影。
_Avoid_: ListMapperFn, DynamicListFunction

**ResourceExternalSqlLoader**:
基于 Spring `ResourcePatternResolver` 的默认外部动态 SQL 加载器实现，自动扫描并解析 `locations` 路径下的 XML 片段。
_Avoid_: XmlSqlFileLoader, DefaultScriptScanner

**DefaultDataPermissionHandler**:
默认数据权限 SPI 兜底处理器实现，在未装配业务自定义数据权限规则时返回 `null` 以平滑透传原 SQL。
_Avoid_: EmptyDataScopeHandler, NoopPermissionHandler

**AuditChangeProperties**:
数据变更 Diff 审计强类型配置属性，集中定义开关状态、`maxDiffRows` 熔断上限及事务提交后异步投递策略。
_Avoid_: DiffAuditConfig, ChangeTrackerProperties

**SqlLogProperties**:
SQL 执行诊断看板与 SPI 结构化存储强类型配置属性，管控控制台开关、脱敏掩码、SQL 长度上限及忽略规则清单。
_Avoid_: SqlPrintConfig, SqlAuditProperties

**DynamicSqlProperties**:
外部动态 SQL 引擎强类型配置属性，纳管 `enabled` 开关、`autoScriptWrap` 容错包裹及外部 XML 扫描路径清单。
_Avoid_: ExternalSqlConfig, DynamicXmlProperties

**DynamicQueryProperties**:
动态查询转译引擎强类型配置属性，提供 `ateng.boot.mybatis-plus.dynamic-query.enabled` 全局开关治理。
_Avoid_: QueryEngineConfig, FilterProperties
