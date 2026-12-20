# Flyway 数据库版本化迁移底座

`ateng-boot-flyway` 是面向单数据源、动态多数据源、SaaS 物理多租户及同库多可插拔模块独立迁移注册场景的数据库版本化 Schema 迁移基础设施，基于 Flyway 10.x（`10.10.0`）与 Spring Boot 3 原生体系构建，提供生产防误操作硬守卫、隔离式 DDL 迁移连接治理、多数据源/动态租户库与同库模块独立迁移协同、三态运行模式、对称编程式门面 `FlywayTemplate`、启动期持久层顺序屏障及行级多租户历史表自动排除能力。

## Language

**Flyway Template (版本化迁移统一门面)**:
对外暴露的对称编程式迁移操作门面，提供单库、静态多目标库、SaaS 全租户及同库可插拔模块维度的迁移（`migrate` / `migrateTargets` / `migrateAllTenants` / `migrateModule` / `migrateAllModules`）、校验（`validate` / `validateTargets` / `validateAllTenants` / `validateModule` / `validateAllModules`）、待执行脚本预检（`pending` / `pendingTargets` / `pendingAllTenants` / `pendingModule` / `pendingAllModules`）、历史信息探查（`info` / `infoAll` / `infoAllTenants` / `infoModule` / `infoAllModules`）、基线初始化（`baseline` / `baselineTargets` / `baselineAllTenants` / `baselineModule` / `baselineAllModules`）、历史修复（`repair` / `repairTargets` / `repairAllTenants` / `repairModule` / `repairAllModules`）、受守卫控制的清理（`clean`，对共享库模块目标无条件拦截）、受管历史表只读查询（`getManagedHistoryTables`）及最近一次迁移状态快照查询能力，并聚合输出结构化批处理回执。
_Avoid_: FlywayHelper, FlywayUtil, MigrationService, DbMigrator

**Migration Target (迁移目标)**:
经路由规则或模块注册解析后待执行版本化迁移的独立迁移流单元，涵盖独立物理数据库目标（`PRIMARY` / `STATIC_DATASOURCE` / `TENANT` / `CUSTOM`）与共享宿主物理库的同库逻辑模块目标（`MODULE`，命名空间 `module:<name>`），由目标标识 `targetKey`、底层物理 `DataSource`（或隔离式 DDL 凭据）及其专属脚本路径、历史表名、Baseline 与隔离策略组成；读写分离只读从库默认被永久排除于迁移目标之外。
_Avoid_: TargetDb, MigrationNode, DbEndpoint

**Migration Target Resolver (迁移目标路由器)**:
从单数据源、动态路由数据源（`AtengDynamicRoutingDataSource`）、`TenantDataSourceProvider` 及模块注册契约中发现并归类迁移目标的 SPI 契约，负责剔除只读从库与未纳管的第三方辅助库，隔离平台主库、物理租户库与可插拔模块的脚本目录与历史表。
_Avoid_: TargetScanner, DbFilter, MigrationDiscovery, TargetRouter

**Migration Module (迁移模块)**:
共享宿主物理数据库（默认主库，可选指向 L1/L2 静态业务库或独立 DDL 凭据，不自动展开至 L3 物理租户）但拥有独立脚本路径、独立迁移历史表与确定执行顺序（`order`）的可插拔迁移单元；未显式覆写时默认启用 `baselineOnMigrate=true` 与 `baselineVersion="0"` 适配同库非空 Schema，完全隔离全局 `JavaMigration`/`Callback`/`Customizer`/`Strategy`，且无条件禁止整库 `clean`。
_Avoid_: PluginMigration, SubFlyway, ModuleMigrator, FlywayPlugin

**Flyway Module Registration (模块迁移注册 SPI)**:
供可插拔模块声明独立迁移元数据、参数覆写及局部隔离扩展（`javaMigrations` / `callbacks` / `customizers`）的标准注册契约，支持与 `ateng.boot.flyway.modules.<name>` YAML 覆写合并、纯 YAML 需显式配置 `locations` 防孤儿覆写崩溃，以及同库历史表撞名与重复 SPI 的启动期 Fail-Fast 防卫。
_Avoid_: ModuleFlywayConfig, PluginFlywayRegistry, MigrationModuleDescriptor

**Flyway History Table Registry (迁移历史表注册清单)**:
纯元数据驱动的只读迁移历史表名汇总组件（不依赖 `DataSource` 与 `Flyway` 实例，杜绝初始化循环依赖），汇聚主库、静态/租户覆写及全部已注册模块（含已禁用模块滞留表）的迁移历史表名，并默认实现 Core `TenantIgnoreTableProvider` SPI 自动贡献多租户忽略表。
_Avoid_: HistoryTableCollector, FlywayTableProvider, SchemaHistoryRegistry

**Production Safety Guard (生产防误操作硬守卫)**:
在受保护运行环境（如生产 Profile）或安全策略下，对破坏性清库操作（`clean`，含共享库 `MODULE` 目标无条件拦截）、高危隐式清库配置（`clean-on-validation-error=true`，含全局与模块局部 `FlywayConfigurationCustomizer` 后置校验）以及待执行 SQL 脚本中的高危破坏性 DDL 语句（如 `DROP TABLE`、`DROP DATABASE`、`DROP SCHEMA`、`TRUNCATE`）实施 Fail-Fast 物理熔断的纵深安全防线。
_Avoid_: CleanBlocker, SafetyFilter, DropGuard, ProductionCleanGuard

**Migration Execution Mode (迁移执行模式)**:
控制应用启动及受管触发迁移行为的三态枚举契约，包含 `MIGRATE`（自动执行版本迁移）、`VALIDATE_ONLY`（仅校验数据库状态与脚本 Checksum 一致性，严禁变更表结构）与 `DISABLED`（跳过自动迁移仅保留编程式门面）。
_Avoid_: FlywayMode, MigrationStrategy, RunMode

**Isolated DDL Credential (隔离式 DDL 迁移凭据)**:
专用于 Schema 迁移的高权限数据库连接配置（支持复用 `CryptoUtil` 解密 SM4/AES 密文），仅在迁移执行期间构造短生命周期物理连接并在迁移完成后确定性关闭，严禁向 Spring 容器注册持久化业务 `DataSource` Bean 或暴露闭池 `Flyway` Bean。
_Avoid_: FlywayDataSourceBean, AdminDataSource, MigrationPool

**Tenant Migration Router (物理租户迁移路由器)**:
联动 `ateng-boot-datasource` 物理多租户拓扑与生命周期监听器，将静态或动态挂载的租户物理库自动映射至独立于公共主库的租户专用迁移脚本目录，并按 `BatchExecutionPolicy` 容错策略隔离各租户迁移执行。
_Avoid_: TenantMigrator, MultiDbSync, TenantSchemaRunner

**Dynamic Mount Failure Policy (动态挂载迁移失败策略)**:
运行时通过生命周期监听器自动迁移新挂载租户库发生失败时的处置策略，包含 `KEEP_AND_REPORT`（默认，保留数据源并记录错误与失败事件便于重试补迁）与 `ROLLBACK_DATASOURCE`（同一生命周期锁内主动摘除未建表数据源以防流量误入）。
_Avoid_: MountErrorPolicy, TenantRollbackMode, DynamicFailStrategy

**Context Placeholder (上下文迁移占位符)**:
执行目标迁移时自动注入的只读上下文占位符（`ateng_ds_key` 与 `ateng_tenant_id`，同库模块场景保留宿主 `ateng_ds_key` 并新增只读 `ateng_module_name`），用于共享脚本识别当前物理目标或逻辑模块且绝不覆盖用户显式声明的同名占位符。
_Avoid_: TenantSqlVar, DynamicVar, ScriptMacro

**Batch Migration Result (批量迁移聚合回执)**:
承载多数据源或 SaaS 多租户批量迁移与校验执行后的结构化汇总回执，包含成功/跳过/失败计数、各目标耗时、已脱敏的失败明细列表及失败策略执行结果；非迁移类批量操作（`pendingTargets` / `pendingAllTenants`、`repairTargets` / `repairAllTenants`、`baselineTargets` / `baselineAllTenants`、`infoTargets` / `infoAllTenants`）统一复用泛型不可变回执 `BatchOperationResult<T>`。
_Avoid_: MigrationReport, MultiMigrateRes, BatchMigrateInfo, BatchResultMap

**Flyway Lock Provider (分布式并发迁移锁 SPI)**:
多实例并发启动或运行期并发触发迁移/修复/基线操作时的协调锁扩展契约，缺省实现（`DefaultFlywayLockProvider`）内置按 `targetKey` 隔离的进程内 `ReentrantLock` 超时互斥锁（防虚拟线程 Pinning）并协同 Flyway 原生数据库表级/咨询锁保证并发安全，按需支持接入自定义分布式互斥锁实现。
_Avoid_: MigrationMutex, ClusterLock, DbUpgradeLock

**Database Initialization Barrier (持久层初始化顺序屏障)**:
在 Spring 容器启动阶段声明并强制保障 Flyway 版本化迁移严格早于 MyBatis-Plus `SqlSessionFactory`、`SqlSessionTemplate`、外部动态 SQL 预热及 DDL Runner 初始化的启动依赖屏障。
_Avoid_: StartupOrderHack, BeanOrderFix, InitWaiter

**Migration Health Indicator (迁移健康探针)**:
对接 Spring Boot Actuator 的多目标感知健康检查组件，基于最近一次迁移执行快照、可配置探查范围（`ObservabilityTargetScope`：`PRIMARY` / `PRIMARY_AND_STATIC` / `ALL`）与可控 TTL 缓存暴露受管目标库的迁移就绪状态、失败统计与待执行脚本门禁（`fail-on-pending`），并在 Micrometer 度量层默认启用租户低基数标签聚合（`aggregate-tenant-metrics`），避免高频轮询压垮数据库与 TSDB 指标爆炸。
_Avoid_: FlywayProbe, MigrationCheck, SchemaHealth

**Flyway Exception (迁移专有业务异常)**:
继承 `BusinessException` 并绑定 `FlywayResultCode`（`IResultCode`，含破坏性 DDL 拦截码 `DESTRUCTIVE_DDL_FORBIDDEN`）的受管异常，完整保留底层 JDBC 与 Flyway 原生异常因果链（`cause`），并对连接 URL 与凭据执行脱敏处理。
_Avoid_: MigrationError, DbUpgradeException, FlywayRuntimeError
