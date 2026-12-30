# ateng-boot-mybatis-plus 持久层增强底座

> 提供正交能力契约与实体双轨继承阶梯、V2 AEAD / 国密 SM4 透明加解密与密钥环轮换、独立明文 JSON/JSONB 转换、零信任行级多租户与 AST 声明式数据权限、多方言原生批量与 MySQL 真流式游标、抗 DoS 动态查询与防 XXE 外部 SQL 热更新，以及不重放主 SQL 的三道脱敏变更 Diff 审计、防风暴慢 SQL 告警与低基数 Micrometer 可观测体系。

---

## 0. 特性与公共 API 全景速查矩阵 (Feature & API Panorama Matrix)

| 特性分类 | 特性名称 | 核心门面 / 注解 / 枚举 / SPI | 关键配置项 (`ateng.boot.mybatis-plus.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (*Test / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **正交契约** | 六大正交能力接口与发号自愈辅助 | `Identifiable<ID>` / `TenantAware<T>` / `TimeAuditable` / `Auditable` / `LogicDeletable<T>` / `Versioned` / `EntityContractHelper` | `snowflake.*`<br>`audit.*` | 面向接口识别自愈并基于 `ClassValue` 零泄漏缓存；桥接 Spring 受管 `IdentifierGenerator` 与全局 `IdType`，支持 `TenantAware<Long/String>`（Fail-Fast 校验） | `BaseEntityTest` / `DefaultMetaObjectHandlerTest` / `BatchUtilTest` |
| **泛型阶梯** | 泛型内核五阶实体基类（无 `id` 字段） | `BaseGenericEntity<ID>` -> `BaseGenericTimeEntity<ID>` -> `BaseGenericAuditEntity<ID>` -> `BaseGenericLogicEntity<ID>` -> `BaseGenericFullEntity<ID>` | `audit.*`<br>`optimistic-locker.*` | 不声明物理 `id` 字段，子实体自定 `@TableId` 类型与策略；`BaseGenericLogicEntity<ID>` 标配 `@TableLogic(value = "0", delval = "id") @JsonIgnore private ID deleted`，联合 `AtengSqlInjector` 自动按真实主键列名剥离引号 | `BaseEntityTest` / `AtengSqlInjectorTest` / `BaseLogicEntityAndGenericSoftDeleteTest` / `MpLifecycleAndSecurityControllerTest` |
| **雪花阶梯** | 64 位雪花主键五阶零泛型基类 | `BaseIdEntity` -> `BaseTimeEntity` -> `BaseEntity` -> `BaseLogicEntity` -> `BaseFullEntity` | `snowflake.enabled`<br>`snowflake.worker-id`<br>`snowflake.datacenter-id` | 默认标配 64 位雪花 `@TableId(type = IdType.ASSIGN_ID) Long id`；`BaseLogicEntity` 统一 `BIGINT` 主键占位软删（无 `version`）；`BaseFullEntity` 追加 `@Version Integer version`（默认 `0`）；`worker-id`/`datacenter-id` 成对强校验 | `BaseEntityTest` / `MybatisPlusPropertiesValidationTest` / `BaseLogicEntityAndGenericSoftDeleteTest` / `UserDomainIntegrationTest` |
| **自动填充** | 类型安全防御性审计填充 | `DefaultMetaObjectHandler` / `CurrentUserProvider` | `audit.enabled`<br>`audit.default-operator` | 插入/更新校验 `getSetterType` 安全填充审计字段、单条插入对称补齐 `Versioned(0)` 与 `LogicDeletable`、感知 `TenantContextHolder.isIgnoreTenant()`，显式赋值绝不覆盖 | `DefaultMetaObjectHandlerTest` / `UserDomainIntegrationTest` / `MpLifecycleAndSecurityControllerTest` |
| **透明加解密** | V2 AEAD / 国密 SM4 透明加密与密钥环轮换 | `@FieldEncrypt` / `CryptoAlgorithm` / `CryptoWriteVersion` / `EncryptTypeHandler` / `DeterministicEncryptTypeHandler` / `StrictEncryptTypeHandler` / `StrictDeterministicEncryptTypeHandler` | `crypto.algorithm`<br>`crypto.write-version`<br>`crypto.active-key-id`<br>`crypto.keys.*`<br>`crypto.secret-key`<br>`crypto.fail-on-decrypt-error` | 默认写入 `v2:<ALG>:<keyId>:<payload>`（`AES_GCM` / 国密 `SM4_GCM` 与真验签 `AES_SIV` / `SM4_SIV`），支持 `base64:`/`hex:`/`raw:` 前缀与多密钥平滑轮换；读取兼容 `v2:`/`v1:`/历史明文；支持全局与列级 `Strict*` 解密失败 Fail-Closed | `CryptoHardeningTest` / `EncryptTypeHandlerTest` / `DeterministicEncryptTypeHandlerTest` / `MpLifecycleAndSecurityControllerTest` |
| **加密体检** | 启动期加密一致性校验与防裸奔守卫 | `CryptoEntityStartupValidator` | `crypto.allow-insecure-dev-key`<br>`crypto.validate-entities-on-startup` | 启动扫描已注册实体 `TableInfo`：阻断有加密字段却未配密钥、标 `@FieldEncrypt` 漏配 Handler、配加密 Handler 漏开 `autoResultMap=true` 及确定性注解与 Handler 策略冲突 | `CryptoHardeningTest` / `AtengMybatisPlusAutoConfigurationTest` |
| **JSON 映射** | 独立明文 JSON/JSONB 转换与深层泛型 | `PersistenceJsonSupport` / `AtengJacksonTypeHandler<T>` / `GenericJsonTypeHandler<T>` | - | 从 Spring `ObjectMapper` 派生独立明文副本（保留 `JavaTimeModule`，剥离 `@FieldSensitive` 防星号落盘）；兼容 PostgreSQL `jsonb`（`Types.OTHER`）；空值返回新建可变空容器；`GenericJsonTypeHandler` 基于 `ResolvableType` 支持多层泛型；异常脱敏转译为 `BusinessException` | `AtengJacksonTypeHandlerTest` / `JsonFieldScenarioTest` / `MpLifecycleAndSecurityControllerTest` |
| **多租户隔离** | 零信任行级多租户拦截与处理 | `AtengTenantLineInnerInterceptor` / `DefaultTenantLineHandler` / `@IgnoreTenant` / `TenantIdType` / `MissingTenantStrategy` | `tenant.enabled`<br>`tenant.column`<br>`tenant.id-type`<br>`tenant.missing-tenant-strategy`<br>`tenant.block-tenant-column-update`<br>`tenant.ignore-tables` | 显式 `TenantIdType` 防前导零截断与隐式转 `0` 越权；空租户默认 `DENY_ALL`（读 `1=0`、写抛异常）；阻断跨租户 `UPDATE SET tenant_id` 篡改（放行同租户回写）；内置前置防全表删改守卫；支持通配符、`schema.table` 与 Core `TenantIgnoreTableProvider` SPI 聚合 | `GovernanceHardeningTest` / `AtengTenantLineInnerInterceptorTest` / `DefaultTenantLineHandlerTest` / `TenantOrderDomainIntegrationTest` / `MpGovernanceAndQueryControllerTest` |
| **数据权限** | AST 声明式细粒度数据权限与异步透传 | `AtengDataPermissionInnerInterceptor` / `@DataScope` / `@DataScopes` / `DataPermissionHandler` / `DefaultDataPermissionHandler` / `DataPermissionFailureStrategy` / `DataPermissionContextHolder` / `DataPermissionAsyncContextSnapshotProvider` | `data-permission.enabled`<br>`data-permission.failure-strategy` | 支持 `@Repeatable(@DataScopes)` 与 `table()` 目标表定位；剥离表别名引号防绕过；对裸 `OrExpression`/`XorExpression` 自动加括号；支持外部动态 SQL XML `dataScope*` 桥接；`DENY_ALL`（默认 `1=0`）/`THROW`/`FAIL_OPEN` 失败策略；Spring 单例异步快照透传零重复执行，栈深上限 64 | `GovernanceHardeningTest` / `AtengDataPermissionInnerInterceptorTest` / `DataPermissionContextHolderTest` / `DataPermissionAsyncContextSnapshotProviderTest` / `MpGovernanceAndQueryControllerTest` |
| **插件链定制** | 动态表名防注入合并与增量定制 SPI | `CompositeTableNameHandler` / `MybatisPlusInterceptorCustomizer` | - | 固定七层安全时序（`Tenant -> DataPermission -> DynamicTableName -> LogicDelete -> Pagination -> BlockAttack -> OptimisticLocker`）；按 `@Order` 扁平合并多 `TableNameHandler` 并校验 SQL 标识符防二阶注入；定制后执行安全顺序体检日志 | `GovernanceHardeningTest` / `MybatisPlusInterceptorCustomizationTest` / `MpGovernanceAndQueryControllerTest` |
| **逻辑删除闭环** | AST 穿透、安全恢复与物理硬删除 | `AtengLogicDeleteInnerInterceptor` / `LogicDeleteContextHolder` / `DeletePhysicallyById` / `DeletePhysicallyBatchByIds` / `DeletePhysically` | `logic-delete.enabled`<br>`logic-delete.columns` | 适配 JSqlParser 5.4 `ParenthesedExpressionList`/UNION/CTE 穿透且严保 `OR`/`NOT` 布尔语义；惰性 `ThreadLocal`（深限 64）；`restore*` 限定仅恢复已删行且兼容 `QueryWrapper<>(entity)`；`removePhysically*` 支持去空切片与防全表删除 | `GovernanceHardeningTest` / `AtengLogicDeleteInnerInterceptorTest` / `AtengBaseServiceLogicDeleteAndPhysicalPurgeTest` / `SoftDeleteUniqueKeyScenarioTest` / `MpLifecycleAndSecurityControllerTest` |
| **多方言批量** | 原生单条多值插入、Upsert 与防死锁更新 | `AtengSqlInjector` / `UpsertBatchSomeColumn` / `UpdateBatchSomeColumn` / `@ConflictKeys` / `BatchUtil` | `batch.default-size`<br>`batch.max-parameters`<br>`batch.mysql-upsert-use-alias` | 跳过无主键实体防启动崩溃、排除 `tenant_id`/`@Version`/`FieldStrategy.NEVER`；Upsert 支持 MySQL 8 行别名、PG `@ConflictKeys(where)` 部分索引、国产 PG 系、SQLite 及不支持方言 Fail-Fast；`updateBatch` 同批重复主键 Last-Write-Wins 去重 + 参数上限自适应降切片 + 主键升序防死锁 | `BatchStreamLockHardeningTest` / `BatchUtilTest` / `BatchUpsertTest` / `BatchUpdateTest` / `AtengSqlInjectorTest` / `MpBatchLockAndObservabilityControllerTest` |
| **流式游标** | MySQL 真流式游标与受管防 OOM 模板 | `SelectCursor` / `StreamingQueryTemplate` / `MysqlStreamingMode` | `streaming.fetch-size`<br>`streaming.mysql-streaming-mode`<br>`streaming.transaction-timeout`<br>`streaming.max-batch-size` | `ResultSetType.FORWARD_ONLY` + `AUTO` 探测未开 `useCursorFetch` 自动切 `Integer.MIN_VALUE` 真流式；默认 10 分钟只读事务超时、`maxBatchSize` 防 OOM、中断检测；对称提供 `forEach`/`forEachWhile`/`forEachBatch`/`forEachBatchWhile`/`execute`/`executeInNewTransaction`/`executeWritable` | `BatchStreamLockHardeningTest` / `StreamingQueryTemplateTest` / `AtengBaseServiceStreamTest` / `MpBatchLockAndObservabilityControllerTest` |
| **乐观/悲观锁** | 乐观锁自旋重试与方言感知悲观锁 | `OptimisticLockTemplate` / `LockMode` / `PessimisticLockUtil` | `optimistic-locker.*`<br>`pessimistic-lock.require-transaction` | `OptimisticLockTemplate.execute` / `executeInNewTransaction`（Equal Jitter 防惊群、外层事务 MVCC 预警/Fail-Fast、`[1,100]` 上限）；`PessimisticLockUtil` 精确探测方言与 MySQL 版本阻断非法语法、无副作用保留调用方 `Wrapper`、`getOneForUpdate` 追加 `LIMIT 1` | `BatchStreamLockHardeningTest` / `OptimisticLockTemplateTest` / `PessimisticLockUtilTest` / `AtengBaseServiceOptimisticLockTest` / `AtengBaseServicePessimisticLockTest` / `PessimisticLockScenarioTest` |
| **分页与防灾** | 零实体泄露分页、安全排序与防全表删改 | `PageUtil` / `PaginationInnerInterceptor` / `BlockAttackInnerInterceptor` | `pagination.*`<br>`block-attack.enabled` | `PageUtil.toPage(query, Entity.class)` 防偏移溢出、截断 `MAX_SORTS`、拦截 `@TableLogic`/`@TableField(select=false)`/`@FieldEncrypt`/高敏词表（含 `apiKey`）；`BlockAttack` 与多租户前置双防线阻断无 `WHERE` 全表更新删除 | `BatchStreamLockHardeningTest` / `PageUtilTest` / `AtengMybatisPlusAutoConfigurationTest` / `MpGovernanceAndQueryControllerTest` |
| **基础增强门面** | 通用 Mapper / Service 增强与明文 VO 投影 | `AtengBaseMapper<T>` / `AtengBaseService<T>` / `AtengServiceImpl<M, T>` | - | 全部 VO 投影经由 `PersistenceJsonSupport` 明文副本防内存早脱敏；显式覆写全部批量别名方法标注 `@Transactional` 防自调用代理绕过；覆盖批量、流式、动态查询、软删闭环与悲观/乐观锁全系门面 | `AtengBaseServiceBatchTest` / `AtengBaseServiceStreamTest` / `AtengBaseServiceDynamicTest` / `AtengBaseServiceMultiTableDynamicTest` |
| **动态查询引擎** | 抗 DoS 动态查询转译、多表别名自愈与解析 | `DynamicQueryHelper` / `DynamicQueryParser` / `DynamicQueryTemplate` / `DynamicSqlProjectionResolver` / `DynamicQueryRequest` / `QueryCondition` / `QueryOperator` / `@QueryField` / `@DynamicQueryIgnore` / `DynamicLambdaHelper` / `DynamicMapperPageMethod` / `DynamicMapperListMethod` / `DynamicQueryProperties` | `dynamic-query.enabled`<br>`dynamic-query.max-conditions`<br>`dynamic-query.max-in-size`<br>`dynamic-query.max-or-groups`<br>`dynamic-query.max-sorts`<br>`dynamic-query.escape-like-wildcards`<br>`dynamic-query.allow-left-like`<br>`dynamic-query.max-like-value-length`<br>`dynamic-query.strict-type-conversion` | 14 种受控操作符、全维 DoS 硬上限、`LIKE` 通配符转义与前导通配符开关、严格类型转换（支持 `IBaseEnum`/`OffsetDateTime`/原始数组）；`DynamicQueryTemplate` 自适应改写 Fail-Closed 且精准定位 `GROUP BY`/`LIMIT`/`FOR UPDATE`；`DynamicSqlProjectionResolver` 支持 CTE/UNION 与聚合/窗口函数 `WHERE` 阻断 | `DynamicQueryAndSqlHardeningTest` / `DynamicQueryHelperTest` / `DynamicQueryHelperDeterministicEncryptTest` / `DynamicQueryParserTest` / `DynamicQueryTemplateTest` / `DynamicSqlProjectionResolverTest` / `DynamicLambdaHelperTest` / `MultiTableDynamicQueryScenarioTest` |
| **外部动态 SQL** | 防 XXE 外部动态 SQL 加载、热替换与执行 | `ExternalSqlLoader` / `ResourceExternalSqlLoader` / `DynamicSqlDefinition` / `DynamicSqlRegistry` / `DynamicSqlExecutor` / `DynamicSqlProperties` | `dynamic-sql.enabled`<br>`dynamic-sql.auto-script-wrap`<br>`dynamic-sql.locations`<br>`dynamic-sql.allowed-result-type-packages`<br>`dynamic-sql.fail-fast-on-load-error` | OWASP XXE Fail-Closed、CDATA 保真、`resultType` 包前缀白名单、XML `dataScope*` 解析；`ReentrantLock` 串行化 `StrictMap` 热替换并保护跨 Mapper 短名、`refreshAll()` 回收过期语句、`removeStatementChangeListener`/`clear` 对称管理；`DynamicSqlExecutor` 校验 `SqlCommandType` 与防 OOM | `DynamicQueryAndSqlHardeningTest` / `ResourceExternalSqlLoaderTest` / `DynamicSqlRegistryTest` / `DynamicSqlExecutorTest` / `DynamicSqlExecutorDynamicTest` / `DynamicSqlInterceptorTransparencyTest` / `DynamicSqlScenarioTest` |
| **数据变更审计** | 零重放三道脱敏 Diff 审计与事务后分发 | `@AuditChange` / `DataChangeAuditInterceptor` / `DataChangeAuditProvider` / `DataChangeAuditContextHolder` / `DataChangeEvent` / `DataChangeRecord` / `FieldDiff` / `ChangeType` / `AuditChangeProperties` | `audit-change.enabled`<br>`audit-change.max-diff-rows`<br>`audit-change.async`<br>`audit-change.publish-event`<br>`audit-change.mask-sensitive`<br>`audit-change.max-snapshot-value-length` | 主 SQL 与审计彻底物理分离（绝不异常重放写 SQL）；对齐 ADR-0118 三道脱敏熔断防线（`@FieldEncrypt` 熔断、`@FieldSensitive` 脱敏、单值截断与 `includeFields` 对齐）；`BigDecimal.compareTo` 判等、`FieldStrategy.ALWAYS` 置空检测、多 Provider 隔离与线程池拒绝同步兜底 | `ObservabilityAuditAndMetricsHardeningTest` / `DataChangeAuditInterceptorTest` / `MpBatchLockAndObservabilityControllerTest` |
| **慢 SQL 审计** | 冷却防风暴慢 SQL 监控与告警 SPI | `SlowSqlInterceptor` / `SlowSqlAlertProvider` / `SlowSqlEvent` | `slow-sql.enabled`<br>`slow-sql.threshold`<br>`slow-sql.cooldown`<br>`slow-sql.max-sql-length`<br>`slow-sql.format-sql`<br>`slow-sql.mask-sensitive`<br>`slow-sql.async-enabled` | `System.nanoTime()` 零损耗计时；`NULL` 参数安全封装；按 `statementId` 冷却聚合防告警风暴；捕获失败 SQL 与 `traceId`/`tenantId`；支持多 `SlowSqlAlertProvider` 隔离；严禁线上自动 `EXPLAIN` | `ObservabilityAuditAndMetricsHardeningTest` / `SlowSqlInterceptorTest` / `SlowSqlAlertScenarioTest` / `MpSlowSqlAsyncSampleTest` / `MpBatchLockAndObservabilityControllerTest` |
| **物理 SQL 审计** | 状态机带参诊断看板与 SPI 结构化存储 | `SqlLogInterceptor` / `SqlParameterFormatter` / `SqlLogStorageProvider` / `DefaultSqlLogStorageProvider` / `SqlLogEvent` / `@IgnoreSqlLog` / `SqlLogProperties` / `MybatisInterceptorUtil` | `sql-log.enabled`<br>`sql-log.console-enabled`<br>`sql-log.level`<br>`sql-log.format-sql`<br>`sql-log.mask-sensitive`<br>`sql-log.show-call-location`<br>`sql-log.max-sql-length`<br>`sql-log.exclude-statements`<br>`sql-log.storage.*` | 统一词法状态机支持 PG `$tag$`/JSONB `?|`/`?&`、`YearMonth`/`OffsetDateTime`、`MPGENVAL*` 列上下文反推脱敏与 `InvocationTargetException` 根因解包；内建重入防卫（防审计库死循环）、`sample-rate` 降采样、游标只读防卫与 `StackWalker` 业务行号穿透 | `ObservabilityAuditAndMetricsHardeningTest` / `SqlLogInterceptorTest` / `SqlParameterFormatterTest` / `MybatisInterceptorUtilTest` / `SqlLogIntegrationTest` / `MpBatchLockAndObservabilityControllerTest` |
| **守卫与可观测** | 多源隔离守卫与低基数 Micrometer 指标 | `DynamicDatasourceGuard` / `MybatisPlusMetricsRecorder` / `MybatisPlusMetrics` / `MybatisPlusMetricsConfiguration` / `MybatisPlusProperties` / `AtengMybatisPlusAutoConfiguration` / `AtengMybatisPlusDynamicQueryAutoConfiguration` | `guard.dynamic-datasource`<br>`metrics.enabled`<br>`enabled` | `DynamicDatasourceGuard` 校验事务假切源与上下文污染；`MybatisPlusMetrics` 按需上报 4 项低基数指标（`slow_sql.total`/`duration`、`audit_change.total`、`sql_log.total`）；纯 Spring 原生 `Validator` 启动配置校验与容器 `DisposableBean` 对称复位 | `ObservabilityAuditAndMetricsHardeningTest` / `MybatisPlusPropertiesValidationTest` / `DynamicDatasourceGuardTest` / `DynamicDatasourceGuardScenarioTest` / `AtengMybatisPlusAutoConfigurationTest` |

---

## 1. 模块定位、Maven 坐标与极速上手

`ateng-boot-mybatis-plus` 深度融合 MyBatis-Plus `3.5.19` 与 `ateng-boot-core` 原生底座，面向企业级 SaaS、高并发分布式系统与金融合规持久层提供纯原生、零实体泄露、全链路可观测的工业级 ORM 基础设施。完整可运行体验工程与 50+ 交互式 cURL 命令见 [ateng-boot-sample-mybatis-plus README](../ateng-boot-samples/ateng-boot-sample-mybatis-plus/README.md)。

### 1.1 引入 Maven 坐标

```xml
<!-- 方式一：已引入 ateng-boot-bom 时由 BOM 统一纳管版本 -->
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-mybatis-plus</artifactId>
</dependency>

<!-- 方式二：未引入 BOM 时显式声明版本号（与根 pom.xml 保持一致） -->
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-mybatis-plus</artifactId>
    <version>1.2.2</version>
</dependency>
```

### 1.2 最小开箱配置 (`application.yml`)

```yaml
ateng:
  boot:
    mybatis-plus:
      audit:
        enabled: true
        default-operator: SYSTEM
      pagination:
        enabled: true
        max-limit: 500
      block-attack:
        enabled: true
      optimistic-locker:
        enabled: true
      slow-sql:
        enabled: true
        threshold: 1s
        cooldown: 60s
```

### 1.3 最小可用实体、Mapper 与 Service

```java
// 1. 继承双轨实体阶梯（自动具备 64 位雪花主键、四要素审计、主键占位软删与乐观锁）
@TableName("product_sku")
public class ProductSkuEntity extends BaseFullEntity {
    private String skuCode;
    private String skuName;
    private BigDecimal price;
}

// 2. 继承 AtengBaseMapper 自动挂载原生批量、游标流式与物理硬删除
public interface ProductSkuMapper extends AtengBaseMapper<ProductSkuEntity> {}

// 3. 继承 AtengServiceImpl 一步直出强类型 VO 分页与受管批处理
@Service
public class ProductSkuServiceImpl extends AtengServiceImpl<ProductSkuMapper, ProductSkuEntity> {
    public PageResult<ProductSkuVO> pageSkus(PageQuery query) {
        return PageUtil.toPageResult(page(PageUtil.toPage(query, ProductSkuEntity.class)), ProductSkuVO::fromEntity);
    }
}
```

---

## 2. 核心架构与设计不变量 (Architecture & Design Invariants)

### 2.1 内外双层拦截器链与七层确定性执行时序

模块严格区分 **外层 `Executor` 变更审计链**、**`MybatisPlusInterceptor` 七层确定性内部 AST 改写链** 与 **外层 `StatementHandler` 物理终态可观测链**，确保多租户、数据权限、动态表名、逻辑删除穿透、分页、防全表删改与乐观锁按绝对安全的先后秩序协同工作：

```mermaid
flowchart TD
    subgraph FacadeLayer["业务与门面层 (Service & Template Facades)"]
        direction LR
        S1["AtengBaseService / AtengServiceImpl"]
        S2["DynamicQueryTemplate / DynamicSqlExecutor"]
        S3["BatchUtil / StreamingQueryTemplate / OptimisticLockTemplate"]
    end

    subgraph OuterExecutor["外层 Executor 链 (数据变更审计)"]
        E1["DataChangeAuditInterceptor<br/>主 SQL 与审计分离 · 零重放 · 三道脱敏熔断 · afterCommit 异步分发"]
    end

    subgraph InnerMpChain["MybatisPlusInterceptor 七层确定性内部插件链"]
        direction TB
        I1["1. AtengTenantLineInnerInterceptor<br/>前置 BlockAttack 守卫 · MissingTenantStrategy · 阻断跨租户篡改 tenant_id"]
        I2["2. AtengDataPermissionInnerInterceptor<br/>@DataScope/@DataScopes · 引号归一 · Or/Xor 括号防卫 · 外部 SQL 权限桥接"]
        I3["3. DynamicTableNameInnerInterceptor<br/>CompositeTableNameHandler 有序合并 · SQL 标识符防二阶注入"]
        I4["4. AtengLogicDeleteInnerInterceptor<br/>ParenthesedExpressionList/UNION/CTE 穿透 · 严保 OR/NOT 语义"]
        I5["5. PaginationInnerInterceptor<br/>单页上限防刷 · 多方言物理分页"]
        I6["6. BlockAttackInnerInterceptor<br/>无 WHERE 全表 UPDATE/DELETE 阻断"]
        I7["7. OptimisticLockerInnerInterceptor<br/>@Version CAS 乐观锁原子递增"]
        I8["8. MybatisPlusInterceptorCustomizer<br/>增量定制回调 + 启动期安全顺序审计"]
        I1 --> I2 --> I3 --> I4 --> I5 --> I6 --> I7 --> I8
    end

    subgraph OuterStatement["外层 StatementHandler 物理终态链"]
        direction TB
        ST1["SlowSqlInterceptor<br/>nanoTime 计时 · 冷却窗口防风暴 · 失败捕获 · 低基数指标"]
        ST2["SqlLogInterceptor<br/>重入防卫 · sampleRate · 统一状态机反填脱敏 · SPI 异步存储"]
        ST1 --> ST2
    end

    FacadeLayer --> OuterExecutor --> InnerMpChain --> OuterStatement
```

### 2.2 五大核心架构不变量

1. **传输契约绝对解耦 (Zero-Entity-Leakage, ADR-0010)**：Controller 边界 **100% 严禁接收或返回 ORM 实体（Entity）**；批量列表入参强制使用 `ValidList<E>` 触发 JSR-303 元素级联校验，出参统一使用强类型 VO / `PageResult<VO>`。
2. **数据安全三态分离与“内存真明文”不变量 (ADR-0012 & ADR-0124)**：
   - **持久层 AEAD 密文落盘**：由 `@FieldEncrypt` 配合 `EncryptTypeHandler` 系列执行 `v2:`（`AES_GCM`/`SM4_GCM` 与真验签 `AES_SIV`/`SM4_SIV`）加解密与密钥环平滑轮换；
   - **持久层 JSON 与 VO 投影明文隔离**：`PersistenceJsonSupport` 从 Spring `ObjectMapper` 派生独立明文副本（剥离 `@FieldSensitive` 脱敏器与 Web `Long->String` 定制器），确保 JSON 列写入与 `AtengBaseService` VO 投影均保持 100% 原始明文，绝不将星号掩码写入数据库；
   - **出站视图动态脱敏**：仅在 HTTP JSON 响应序列化最后一公里由 `@FieldSensitive` 动态打码。
3. **安全底线默认 Fail-Closed**：缺加密密钥启动即阻断（`CryptoEntityStartupValidator`）、空租户默认 `DENY_ALL`（读 `1 = 0`、写抛异常）、数据权限异常默认 `DENY_ALL`、自适应动态查询解析失败绝不回退全表、外部 XML 解析器 OWASP XXE 严格阻断、变更审计异常绝不二次重放写 SQL。
4. **对称语义与确定性生命周期清理**：逻辑删除成对提供 `*WithDeleted`、`restore*` 与 `removePhysically*`；所有线程上下文压栈（`TenantContextHolder`、`DataPermissionContextHolder`、`LogicDeleteContextHolder`、`DataChangeAuditContextHolder`）均带栈深上限护栏与闭包自动恢复；容器关闭经 `DisposableBean` 确定性复位静态治理配置。
5. **纯原生配置校验与无界防呆**：全部 5 个强类型配置类实现纯 Spring 原生 `org.springframework.validation.Validator`（不依赖 `hibernate-validator`），在属性绑定阶段直接 Fail-Fast 阻断非法标识符、负超时、越界采样率与单配雪花节点。

---

## 3. 实体双轨继承阶梯、正交能力接口与逻辑删除闭环

> **对应样例控制器**：`MpEntityLifecycleController`（路由前缀 `/sample/mybatis-plus/lifecycle`）  
> **锚定集成测试**：`MpLifecycleAndSecurityControllerTest`、`SoftDeleteUniqueKeyScenarioTest`、`UserDomainIntegrationTest`、`BaseLogicEntityAndGenericSoftDeleteTest`

### 3.1 六大正交能力接口与双轨继承阶梯 (`BaseGeneric*` & `BaseIdEntity` -> `BaseFullEntity`)

#### 场景痛点
若各业务实体重复手写 `id`/`createTime`/`version`/`deleted`，极易出现字段命名分裂、漏加 `@JsonIgnore` 泄露软删标记、或因父类写死 `Long id` 无法复用时间/审计/软删能力；同时自愈发号器若与容器 `IdentifierGenerator` 割裂，会导致显式配置的 `worker-id`/`datacenter-id` 失效。

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      snowflake:
        enabled: true             # 启用雪花发号器并同步至 EntityContractHelper（默认 true）
        worker-id: 1              # 工作机器 ID（0~31，须与 datacenter-id 成对配置或同时留空自动推导）
        datacenter-id: 1          # 数据中心 ID（0~31，须与 worker-id 成对配置）
```

#### 双轨继承体系与正交能力矩阵

| 业务表类型 | 推荐基类 / 接口组合 | 内置受管字段与核心行为 |
| :--- | :--- | :--- |
| 静态字典表、纯关联表 | `BaseIdEntity` / `BaseGenericEntity<ID>` | 实现 `Identifiable<ID>`，`BaseIdEntity` 默认 `64` 位雪花 `@TableId(type = IdType.ASSIGN_ID) Long id` |
| 不可变流水表、日志表 | `BaseTimeEntity` / `BaseGenericTimeEntity<ID>` | 实现 `TimeAuditable`，自动维护 `createTime` / `updateTime` |
| 常规物理删除主表 | `BaseEntity` / `BaseGenericAuditEntity<ID>` | 实现 `Auditable`，四要素全审计（`createBy`/`updateBy`/`createTime`/`updateTime`） |
| 常规软删除主表（无乐观锁） | `BaseLogicEntity` / `BaseGenericLogicEntity<ID>` | 实现 `LogicDeletable<ID>`，标配 `@TableLogic(value = "0", delval = "id") @JsonIgnore deleted`，`AtengSqlInjector` 按实体真实主键列名替换 `delval = "id"` 并剥离 `String` 引号 |
| 高并发全要素主表 | `BaseFullEntity` / `BaseGenericFullEntity<ID>` | 在软删基类上追加 `Versioned`（`@Version Integer version`，默认初值 `0`） |
| SaaS 行级多租户表 | 组合实现 `TenantAware<Long>` 或 `TenantAware<String>` | 强类型租户标识，类型不兼容立即 Fail-Fast |

#### 实战代码示例（提取自 Sample `UserEntity` 与 `TenantVoucherEntity`）
```java
// 1. 64 位雪花全要素实体（组合 V2 透明加解密与防越权动态查询注解）
@TableName(value = "sys_user", autoResultMap = true)
public class UserEntity extends BaseFullEntity {
    private String name;
    private Integer age;

    @FieldEncrypt(deterministic = true)
    @TableField(typeHandler = DeterministicEncryptTypeHandler.class)
    private String email;

    @FieldEncrypt
    @TableField(typeHandler = EncryptTypeHandler.class)
    private String phone;

    private Long deptId;

    @DynamicQueryIgnore
    private String internalRemark;
}

// 2. 泛型内核实体：String UUID 主键 + String 占位软删 + Long 数值租户（无 version 字段）
@TableName("tenant_voucher")
public class TenantVoucherEntity extends BaseGenericLogicEntity<String> implements TenantAware<Long> {
    @TableId(type = IdType.ASSIGN_UUID)
    private String id;
    private String voucherNo;
    private String title;
    private Long tenantId;
}
```

---

### 3.2 类型安全防御性审计自动填充 (`DefaultMetaObjectHandler` & `CurrentUserProvider`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      audit:
        enabled: true               # 启用自动审计填充（同步联动 BatchUtil，默认 true）
        default-operator: "SYSTEM"  # 无登录上下文时的兜底操作人标识（不允许空白，默认 SYSTEM）
```

#### 实战代码示例（提取自 Sample `MpEntityLifecycleController`）
```java
@PostMapping("/user")
public Result<UserVO> createUser(@Valid @RequestBody UserCreateDTO dto) {
    boolean boundContext = StringUtils.hasText(dto.getOperator());
    if (boundContext) {
        UserContextHolder.set(dto.getOperator());
    }
    try {
        UserEntity entity = new UserEntity(
                dto.getName(), dto.getAge(), dto.getEmail(), dto.getPhone(),
                dto.getDeptId() != null ? dto.getDeptId() : 100L
        );
        // 防御性不覆盖：若业务显式指定 createBy，DefaultMetaObjectHandler 绝不覆盖
        if (StringUtils.hasText(dto.getExplicitCreateBy())) {
            entity.setCreateBy(dto.getExplicitCreateBy());
        }
        userService.save(entity);
        return Result.success(UserVO.fromEntity(userService.getById(entity.getId())));
    } finally {
        if (boundContext) {
            UserContextHolder.clear();
        }
    }
}
```

#### 核心机制与生产边界
- **写前类型校验防 `ReflectionException`**：填充 `createTime`/`updateTime`/`createBy`/`updateBy` 前均先校验目标属性 `getSetterType()` 与值类型兼容（兼容 `LocalDateTime`/`Instant`/`String` 等），遇到非预期自定义列类型平滑跳过而不崩溃；
- **单条插入与批量自愈语义对齐**：`insertFill` 自动补齐未赋值的 `Versioned(0)` 与 `LogicDeletable` 未删初值，并在 `TenantContextHolder.isIgnoreTenant() == true` 时尊重忽略租户状态；
- **JVM 致命错误不吞咽**：解析 `CurrentUserProvider` SPI 异常仅捕获 `Exception` 并记录诊断日志，绝不吞咽 `Error`。

---

### 3.3 主键占位软删除、AST 穿透检索、安全恢复与物理硬删除闭环

#### 场景痛点
1. 联合唯一索引 `(sku_code, deleted)` 在 `0/1` 软删模型下二次删除同一编码必触发唯一键碰撞；
2. MyBatis-Plus 对 `String` 主键 `delval = "id"` 会误加单引号生成 `SET deleted = 'id'`；
3. 原生逻辑删除难以查询回收站与恢复误删记录，而粗暴剥离 `WHERE` 中的 `deleted = 0` 又容易在 JSqlParser 5.4 的 `ParenthesedExpressionList`、`OR` 条件或 `UNION` 查询上破坏布尔语义。

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      logic-delete:
        enabled: true             # 启用逻辑删除穿透拦截器（默认 true）
        columns:                  # 允许穿透剥离的逻辑删除列名白名单（须为合法 SQL 标识符）
          - deleted
          - is_deleted
          - del_flag
```

#### 实战代码示例（提取自 Sample `MpEntityLifecycleController` & `ProductSkuEntity`）
```java
@TableName("product_sku")
@ConflictKeys({"sku_code", "deleted"})
@AuditChange(description = "商品SKU档案审计")
public class ProductSkuEntity extends BaseFullEntity {
    private String skuCode;
    private String skuName;
    private String category;
    private BigDecimal price;
}

// 1. 循环“上架 -> 软删除(SET deleted = id) -> 同编码重建”零唯一键冲突
@PostMapping("/sku/cycle-soft-delete")
public Result<List<ProductSkuVO>> cycleSoftDelete(@RequestParam(defaultValue = "SKU-999") String skuCode) {
    return Result.success(softDeleteService.executeCycleSoftDelete(skuCode));
}

// 2. 回收站穿透分页与强类型 VO 投影（底层经 PersistenceJsonSupport 明文转换，零实体泄露）
@GetMapping("/sku/recycle-bin/vo-page")
public Result<PageResult<ProductSkuVO>> pageSkuRecycleBinVO(PageQuery pageQuery) {
    return Result.success(softDeleteService.pageRecycleBinVO(pageQuery));
}

// 3. 按主键或主键集合分批安全恢复（仅更新 deleted <> 0 的已删行，刷新 updateBy/updateTime）
@PostMapping("/sku/{id}/restore")
public Result<ProductSkuVO> restoreSkuById(@PathVariable Long id,
                                           @RequestParam(defaultValue = "admin-restorer") String operator) {
    return Result.success(softDeleteService.restoreSkuById(id, operator));
}

// 4. 彻底物理硬删除粉碎（无视 @TableLogic，执行真实 DELETE FROM）
@PostMapping("/sku/{id}/purge")
public Result<Boolean> purgeSkuPhysically(@PathVariable Long id) {
    return Result.success(softDeleteService.purgeSkuPhysically(id));
}
```

#### 核心机制与生产边界
- **JSqlParser 5.4 AST 精准穿透**：`AtengLogicDeleteInnerInterceptor` 全面适配 `ParenthesedExpressionList`、`SetOperationList`（`UNION`/`UNION ALL`）、CTE（`WITH`）及子查询，仅剥离顶层 `AND` 链中的逻辑删除过滤谓词，**严禁破坏 `OR` 与 `NOT` 表达式布尔语义**；
- **惰性栈深上下文 (`LogicDeleteContextHolder`)**：未激活穿透时不向池化/虚拟线程写入任何 `ThreadLocal`，内置 `MAX_STACK_DEPTH = 64` 递归防呆，支持任意层嵌套 `runWithDeleted` / `callWithDeleted`；
- **防全表误恢复与实体条件兼容**：`restore(wrapper)` 强制校验非空条件且正确序列化 `new QueryWrapper<>(entity)` 的实体条件，并额外追加 `deleted <> 0` 仅恢复已删除记录；`removePhysicallyByIds` 自动去空并按 `batch.default-size` 切片。

---

## 4. V2 AEAD 透明加解密、密钥环轮换与受管 JSON/JSONB 映射

> **对应样例控制器**：`MpSecurityAndJsonController`（路由前缀 `/sample/mybatis-plus/security-json`）  
> **锚定集成测试**：`CryptoHardeningTest`、`MpLifecycleAndSecurityControllerTest`、`JsonFieldScenarioTest`、`UserDomainIntegrationTest`

### 4.1 V2 AEAD / 国密 SM4 透明加密、密钥环轮换与启动期体检

#### 场景痛点
1. 传统 AES-CBC 无完整性校验（易受位翻转与 Padding Oracle 攻击），未配置密钥时若静默回退公开默认密钥更会埋下 CWE-798 脱库直解灾难；
2. 单一静态密钥无法做到生产零停机轮换；业务实体漏配 `autoResultMap = true` 或标注 `@FieldEncrypt` 漏挂 `typeHandler` 往往到线上才暴露密文直接透出或明文裸存。

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      crypto:
        algorithm: AES_GCM              # 新写入算法：AES_GCM（默认）或国密 SM4_GCM
        write-version: V2               # 新写入协议版本：V2（默认 AEAD）或 V1（灰度回滚兼容）
        active-key-id: k2               # 当前激活的写入主密钥 ID（默认 default）
        keys:                           # 多版本密钥环：新密钥加密写入，旧密钥平滑解密，支持 base64:/hex:/raw: 前缀
          k1: "${MP_CRYPTO_KEY_K1}"
          k2: "${MP_CRYPTO_KEY_K2}"
        # 兼容读取历史 v1: 密文时可保留单密钥配置（环境变量注入）
        secret-key: "${MP_CRYPTO_LEGACY_SECRET_KEY:}"
        fail-on-decrypt-error: false    # 全局解密失败快速报错开关（默认 false；单列可用 Strict* Handler 强制开启）
        allow-insecure-dev-key: false   # 严禁生产裸奔，默认 false；未配密钥存在加密列时启动直接阻断
        validate-entities-on-startup: true  # 启动期实体 TableInfo 一致性体检（默认 true）
```

#### 加密模式与协议对照

| 维度 | 概率型 AEAD (`EncryptTypeHandler` / `StrictEncryptTypeHandler`) | 确定性真验签 SIV (`DeterministicEncryptTypeHandler` / `StrictDeterministicEncryptTypeHandler`) |
| :--- | :--- | :--- |
| **密文格式** | `v2:AES_GCM:<keyId>:<base64(iv+ct+tag)>` 或 `v2:SM4_GCM:...` | `v2:AES_SIV:<keyId>:<base64(siv+ct+tag)>` 或 `v2:SM4_SIV:...` |
| **密码学原语** | Core `CryptoUtil`（AES-256-GCM / SM4-128-GCM + 12B 随机 IV + AAD 域绑定） | Core `HkdfUtil` 派生独立 MAC 密钥 + 加密密钥，合成固定 IV 并在解密时恒定时间验签 |
| **等值检索** | 禁止动态查询过滤与排序（防止密文探测） | 支持 `EQ`/`NE`/`IN`/`NOT_IN`/`IS_NULL`/`IS_NOT_NULL` 密文精确匹配（禁止 `LIKE`/范围/排序） |
| **兼容与轮换** | 全版本互解（`v2:` / `v1:` / 无前缀历史明文），自动按 `keyId` 从密钥环选钥 | 同左；不同算法/版本/密钥写入的旧数据均平滑解密，新写自动收敛至 `active-key-id` |

#### 三态数据安全流转架构与实战代码（提取自 Sample `MpSecurityAndJsonController`）

```mermaid
flowchart LR
    DB[("1. 数据库物理列 (sys_user)<br/>随机 AEAD: phone=v2:AES_GCM:k2:...<br/>确定性 SIV: email=v2:AES_SIV:k2:...")]
    MEM["2. Service 内存实体 (UserEntity)<br/>100% 原始真明文:<br/>phone=13812345678<br/>email=zhangsan@example.com"]
    JSON["3. HTTP 响应视图 (UserVO)<br/>@FieldSensitive 动态掩码:<br/>phone=138****5678<br/>email=z***n@example.com"]

    DB -- "出库自动解密与验签" --> MEM
    MEM -- "入库透明 AEAD 加密" --> DB
    MEM -- "PersistenceJsonSupport 明文拷贝<br/>HTTP Jackson 出站脱敏" --> JSON
```

```java
// 1. 数据安全三态对比端点（锚定 Sample: MpSecurityAndJsonController）
@PostMapping("/crypto-compare")
public Result<CryptoLifecycleCompareVO> createAndCompareCryptoLifecycle(@Valid @RequestBody UserCreateDTO dto) {
    return Result.success(jsonFieldScenarioService.createAndCompareCryptoLifecycle(dto));
}

// 2. 确定性密文等值与 IN 精确检索（DynamicQueryHelper 自动按 active-key-id 与算法确定性加密入参）
// GET /sample/mybatis-plus/query/dynamic/url?email:eq=zhangsan@example.com
// GET /sample/mybatis-plus/query/dynamic/url?email:in=zhangsan@example.com,lisi@example.com
```

#### 启动期体检四条红线 (`CryptoEntityStartupValidator`)
应用启动完成 `SqlSessionFactory` 装载后自动体检全部已注册实体，命中以下任意一项立即抛出 `IllegalStateException` 阻断带病启动：
1. 实体含加密字段但未配置任何 `secret-key` 或 `keys`（且 `allow-insecure-dev-key=false`）；
2. 字段标注 `@FieldEncrypt` 却未配置对应的加密 `TypeHandler`；
3. 字段挂载了加密 `TypeHandler` 却漏开 `@TableName(..., autoResultMap = true)`（会导致查询出库不解密）；
4. `@FieldEncrypt(deterministic = true)` 与概率型 `EncryptTypeHandler` 策略冲突，或反之。

---

### 4.2 独立明文 JSON/JSONB 转换器与深层泛型 (`PersistenceJsonSupport` / `AtengJacksonTypeHandler` / `GenericJsonTypeHandler`)

#### 场景痛点
若直接将 Spring Web `ObjectMapper` 注入 MyBatis-Plus `JacksonTypeHandler`，JSON 对象内部标注了 `@FieldSensitive` 的字段在写入数据库时会被星号永久覆盖；硬编码 `ps.setString` 在 PostgreSQL `jsonb` 列下直接报类型错；数据库 `NULL` 返回不可变空集合单例又会导致业务 `.add()` 抛 `UnsupportedOperationException`。

#### 实战代码示例（提取自 Sample `MemberProfileEntity`）
```java
@TableName(value = "member_profile", autoResultMap = true)
public class MemberProfileEntity extends BaseEntity {
    private String memberName;

    // 1. 标准 List / Set / Map：绑定 AtengJacksonTypeHandler，NULL 时保底返回新建可变空容器
    @TableField(typeHandler = AtengJacksonTypeHandler.class)
    private List<String> tags;

    @TableField(typeHandler = AtengJacksonTypeHandler.class)
    private Set<String> roles;

    @TableField(typeHandler = AtengJacksonTypeHandler.class)
    private Map<String, Object> extraInfo;

    // 2. 含 LocalDateTime 的复杂 POJO：复用独立明文副本的 JavaTimeModule，不触发 @FieldSensitive 星号落盘
    @TableField(typeHandler = AtengJacksonTypeHandler.class)
    private UserProfile profile;

    // 3. 深层嵌套泛型集合 List<ShippingAddress>：基于 Spring ResolvableType 支持多层继承泛型保真
    @TableField(typeHandler = ShippingAddressListTypeHandler.class)
    private List<ShippingAddress> shippingAddresses;

    public static class ShippingAddressListTypeHandler extends GenericJsonTypeHandler<List<ShippingAddress>> {
        public ShippingAddressListTypeHandler() { super(); }
        public ShippingAddressListTypeHandler(Class<?> type) { super(type); }
        public ShippingAddressListTypeHandler(Class<?> type, java.lang.reflect.Field field) { super(type, field); }
    }
}
```

#### 核心机制与生产边界
- **持久层明文副本隔离 (`PersistenceJsonSupport`)**：自动克隆 Spring `ObjectMapper` 并移除 `SensitiveJsonSerializer` 及 Web `Long->String` 定制器，同时供 JSON TypeHandler 与 `AtengBaseService` VO 投影复用；
- **PostgreSQL `jsonb` 自适应**：写参数时自动感知目标 JDBC 类型，对 `Types.OTHER` 兼容写入，避免 PG `column is of type jsonb but expression is of type character varying`；
- **可变空容器与异常脱敏**：`NULL`/空白/`"null"` 分别返回新建 `ArrayList` / `LinkedHashSet` / `LinkedHashMap`；反序列化失败转译为 `BusinessException` 且绝不在异常消息中暴露完整原始 JSON 明文。

---

## 5. SaaS 零信任多租户隔离、AST 细粒度数据权限、扩展点与多源守卫

> **对应样例控制器**：`MpTenantAndPermissionController`（路由前缀 `/sample/mybatis-plus/governance`）  
> **锚定集成测试**：`GovernanceHardeningTest`、`MpGovernanceAndQueryControllerTest`、`TenantOrderDomainIntegrationTest`、`DynamicDatasourceGuardScenarioTest`

### 5.1 零信任行级多租户安全隔离 (`AtengTenantLineInnerInterceptor` & `DefaultTenantLineHandler`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      tenant:
        enabled: true                    # 是否启用行级多租户插件（默认 false，需显式开启）
        column: tenant_id                # 物理租户列名（须为合法 SQL 标识符，默认 tenant_id）
        id-type: AUTO                    # 字面量策略：AUTO（无前导零纯 ASCII 数字转 Long）/ LONG / STRING（生产建议显式指定）
        missing-tenant-strategy: DENY_ALL # 缺失租户上下文策略：DENY_ALL（默认，读 1=0 写阻断）/ THROW / ALLOW_NULL
        block-tenant-column-update: true # 非忽略态阻断 UPDATE SET 篡改 tenant_id 为异租户/NULL/表达式（默认 true）
        ignore-tables:                   # 静态公共忽略表清单（支持精确表名、schema.table 与 * 通配符，如 sys_*）
          - sys_user
          - member_profile
          - task_queue
          - product_sku
```

#### 实战代码示例（提取自 Sample `TenantOrderMapper`、`TenantOrderServiceImpl` & `SampleGovernanceExtensionConfig`）
```java
// 1. 跨模块 / 业务模块通过 Core TenantIgnoreTableProvider SPI 动态贡献忽略表（锚定 SampleGovernanceExtensionConfig）
@Bean
public TenantIgnoreTableProvider sampleTenantIgnoreTableProvider() {
    return () -> Set.of("sys_dept");
}

// 2. Mapper 声明 @IgnoreTenant 绕过多租户过滤（锚定 TenantOrderMapper）
public interface TenantOrderMapper extends AtengBaseMapper<TenantOrderEntity> {
    @IgnoreTenant
    @Select("SELECT * FROM tenant_order")
    List<TenantOrderEntity> selectAllOrdersIgnoreTenant();
}

// 3. Service 层行级隔离与双轨豁免对比（锚定 TenantOrderServiceImpl）
TenantContextHolder.setTenantId(currentTenantId);
try {
    List<TenantOrderEntity> scopedOrders = list();                                      // AST 自动注入 WHERE tenant_id = ?
    List<TenantOrderEntity> byAnnotation = baseMapper.selectAllOrdersIgnoreTenant();    // @IgnoreTenant 放行
    List<TenantOrderEntity> byClosure = TenantContextHolder.runWithoutTenant(this::list); // 可重入闭包放行
} finally {
    TenantContextHolder.clear();
}
```

#### 核心机制与生产边界
- **防前导零与跨类型越权 (`TenantIdType`)**：`AUTO` 模式严格校验纯 ASCII 数字且不以 `'0'` 开头（除 `"0"` 本身）才生成 `LongValue`，彻底阻断 `"00123"` 变 `123` 串号或非数字隐式转 `0`；生产强烈推荐按表列 DDL 显式指定 `LONG` 或 `STRING`；
- **缺失租户上下文默认 `DENY_ALL`**：非豁免路径下若 `TenantContextHolder.getTenantId()` 为空，查询注入 `1 = 0` 返回空集，写操作（`INSERT`/`UPDATE`/`DELETE`）立即抛出 `BusinessException(FORBIDDEN)` 杜绝孤儿脏写；
- **防跨租户 `UPDATE` 劫持 (`block-tenant-column-update`)**：拦截器在 `beforePrepare` 捕获 `BoundSql` 绑定参数，对常规 `entity = getById(id); updateById(entity)` 的同租户回写平滑放行，一旦检测到将 `tenant_id` 改写为其他租户、`NULL` 或任意列/函数表达式即刻抛 `BusinessException(FORBIDDEN)` 阻断；
- **多租户前置防全表删改守卫**：在注入 `tenant_id = ?` 之前即前置校验 `UPDATE`/`DELETE` 是否携带合法 `WHERE` 条件，彻底消除“多租户补上 `tenant_id` 后绕过 `BlockAttackInnerInterceptor` 导致整租户清库”的灾难漏洞；
- **全方言表名归一与通配符**：`DefaultTenantLineHandler` 统一剥离 `` ` `` / `"` / `[...]` 引号与 `schema.` 前缀，合并静态 `ignore-tables`（支持 `*` 通配符）与容器内全部 `TenantIgnoreTableProvider` SPI（含 `ateng-boot-flyway` 历史表）。

---

### 5.2 AST 声明式细粒度数据权限、外部 SQL 桥接与异步快照透传 (`@DataScope` / `@DataScopes`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      data-permission:
        enabled: true              # 启用基于 AST 的声明式细粒度数据权限拦截器（默认 false）
        failure-strategy: DENY_ALL # SPI 非受控异常策略：DENY_ALL（默认注入 1 = 0）/ THROW / FAIL_OPEN
```

#### 实战代码示例（提取自 Sample `UserMapper`、`SampleDataPermissionHandler` & `MpTenantAndPermissionController`）
```java
// 1. Mapper 声明 @DataScope（支持 @Repeatable(@DataScopes) 与 table() 目标表匹配）
@DataScope(deptColumn = "dept_id", userColumn = "create_by")
@Select("SELECT * FROM sys_user ${ew.customSqlSegment}")
List<UserEntity> selectAccessibleUsers(@Param(Constants.WRAPPER) Wrapper<UserEntity> wrapper);

// 2. 实现 DataPermissionHandler SPI（返回裸 OrExpression 由底座自动加括号防 AND/OR 优先级穿透）
@Component
public class SampleDataPermissionHandler implements DataPermissionHandler {
    @Override
    public Expression getSqlSegment(Table table, Expression where, String mappedStatementId, DataScope dataScope) {
        // ... 构造 dept_id IN (...) 与 create_by = ? 表达式
        if (deptExpression != null && selfExpression != null) {
            return new OrExpression(deptExpression, selfExpression);
        }
        return deptExpression != null ? deptExpression : selfExpression;
    }
}

// 3. 异步线程池自动透传 DataPermissionContextHolder 超管/忽略深度快照（锚定 MpTenantAndPermissionController）
@GetMapping("/permission/async-propagation")
public Result<Map<String, Object>> verifyAsyncDataPermissionPropagation() {
    Map<String, Object> result = DataPermissionContextHolder.runAsSuperAdmin(() ->
            CompletableFuture.supplyAsync(() -> {
                DataPermissionContextHolder.DataPermissionSnapshot snap = DataPermissionContextHolder.capture();
                return Map.of(
                        "superAdminPropagated", DataPermissionContextHolder.isSuperAdmin(),
                        "superAdminDepth", snap.getSuperAdminDepth()
                );
            }, taskExecutor).join()
    );
    return Result.success(result);
}
```

#### 核心机制与生产边界
- **防引号绕过与 `OrExpression`/`XorExpression` 括号防卫**：自动剥离表别名反引号/双引号/方括号后再与 `@DataScope(alias = ...)` 匹配；对顶层及子节点内裸 `OrExpression` / `XorExpression` 自动包裹 `ParenthesedExpressionList`，杜绝优先级穿透；
- **外部动态 SQL 权限桥接**：在外部 XML `<select dataScopeAlias="u" dataScopeDeptColumn="dept_id" dataScopeUserColumn="create_by">` 声明后，自动经 `ExternalScopeResolver` 接入 `AtengDataPermissionInnerInterceptor`；
- **零重复异步透传**：`DataPermissionAsyncContextSnapshotProvider` 以 Spring 单例注册至 Core 受管线程池，杜绝 SPI + Bean 双重执行，且内建 `MAX_STACK_DEPTH = 64` 护栏。

---

### 5.3 插件链增量定制、安全动态表名合并与多数据源守卫 (`MybatisPlusInterceptorCustomizer` / `CompositeTableNameHandler` / `DynamicDatasourceGuard`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      guard:
        dynamic-datasource: true  # 启用多数据源协同诊断探针（默认 true）
```

#### 实战代码示例（提取自 Sample `SampleGovernanceExtensionConfig` & `DynamicDatasourceGuardScenarioServiceImpl`）
```java
// 1. 注册 TableNameHandler Bean：框架自动按 @Order 归并进 CompositeTableNameHandler 并校验防 SQL 注入
@Bean
public TableNameHandler sampleVirtualTableNameHandler() {
    return (sql, tableName) -> "t_virtual_user".equalsIgnoreCase(tableName) ? "sys_user" : tableName;
}

// 2. 注册 MybatisPlusInterceptorCustomizer：零覆盖扩展/观测插件链拓扑
@Bean
public MybatisPlusInterceptorCustomizer sampleInterceptorCustomizer() {
    return interceptor -> interceptor.getInterceptors()
            .forEach(item -> assembledInterceptors.add(item.getClass().getSimpleName()));
}

// 3. 多数据源切源前校验上下文隔离（锚定 DynamicDatasourceGuardScenarioServiceImpl）
DynamicDatasourceGuard.validateContextIsolated();                   // 阻断活跃事务假切源与权限残留
DynamicDatasourceGuard.validateContextIsolated(expectedTenantId);   // 额外强校验当前租户一致性
```

---

## 6. 动态查询安全转译、多表别名自愈与外部动态 SQL 引擎

> **对应样例控制器**：`MpDynamicQueryAndSqlController`（路由前缀 `/sample/mybatis-plus/query`）  
> **锚定集成测试**：`DynamicQueryAndSqlHardeningTest`、`MpGovernanceAndQueryControllerTest`、`MultiTableDynamicQueryScenarioTest`、`DynamicSqlScenarioTest`

### 6.1 零实体泄露分页与安全排序 (`PageUtil`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      pagination:
        enabled: true             # 启用原生物理分页插件（默认 true）
        max-limit: 500            # 单页最大条数软上限（>= 1，默认 500）
        overflow: false           # 溢出总页数后是否回首页（默认 false）
        # db-type: MYSQL          # 可选显式指定方言，留空自动探测
```

#### 实战代码示例（提取自 Sample `UserServiceImpl`）
```java
Page<UserEntity> page = PageUtil.toPage(pageQuery, UserEntity.class);
return PageUtil.toPageResult(page(page), UserVO::fromEntity);
```

- **多重安全防卫**：自动防 `current * size` 偏移乘法溢出、按 `PageQuery.MAX_SORTS` 截断并去重排序列、自动拦截 `@DynamicQueryIgnore` / `@FieldEncrypt` / `@TableLogic` / `@TableField(select = false)` 及高敏词表（`password`/`secret`/`salt`/`token`/`apikey` 等）。

---

### 6.2 抗 DoS 动态查询安全转译、URL 冒号语法与 `@QueryField` (`DynamicQueryHelper` & `DynamicQueryParser`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      dynamic-query:
        enabled: true                 # 启用动态查询转译引擎（默认 true）
        max-conditions: 50            # 单次查询最大条件数上限（防恶意大条件树 DoS）
        max-in-size: 1000             # 单个 IN / NOT_IN 元素数上限（防 ORA-01795 与参数溢出）
        max-or-groups: 10             # 单次查询最大 OR 分组数上限
        max-sorts: 20                 # 单次查询最大排序项数量上限
        escape-like-wildcards: true   # 默认转义 LIKE 入参中的 % / _ / \ 通配符防全表扫与盲测
        allow-left-like: true         # 是否允许前导通配符 LIKE / LIKE_LEFT（高并发核心表可设 false）
        max-like-value-length: 256    # LIKE 匹配词最大字符长度上限
        strict-type-conversion: true  # 非法类型入参立即抛 BusinessException 快速失败（防 MySQL 隐式转 0）
```

#### 实战代码示例（提取自 Sample `MpDynamicQueryAndSqlController` & `UserSearchDTO`）
```java
// URL 冒号语法支持 14 种受控操作符、~ 范围切分与 or_组号: 嵌套分组
// GET /sample/mybatis-plus/query/dynamic/url?current=1&size=10&age:between=20~32&or_1:name:like=张&or_1:deptId:eq=20&sort=age:asc
@GetMapping("/dynamic/url")
public Result<PageResult<UserVO>> queryUsersByDynamicUrl(HttpServletRequest request) {
    return Result.success(userService.pageUsersByDynamicUrl(request.getQueryString()));
}

// @QueryField 声明式 DTO 检索（受实体 @DynamicQueryIgnore 物理白名单约束）
@PostMapping("/dynamic/dto")
public Result<PageResult<UserVO>> queryUsersBySearchDto(@RequestBody UserSearchDTO searchDTO) {
    return Result.success(userService.pageUsersBySearchDto(searchDTO));
}
```

- **14 种受控 `QueryOperator`**：`EQ`、`NE`、`GT`、`GE`、`LT`、`LE`、`LIKE`、`LIKE_LEFT`、`LIKE_RIGHT`、`IN`、`NOT_IN`、`BETWEEN`、`IS_NULL`、`IS_NOT_NULL`；
- **增强类型转换与防空组**：支持 `IBaseEnum`、标准 `Enum`、`OffsetDateTime`/ISO-8601 `Z` 与原始数组（如 `int[]`）；空 OR 分组自动跳过杜绝 `AND ( OR ... )` 语法错；封堵 DTO/别名/VO 全部密文查询旁路。

---

### 6.3 多表 JOIN 方法引用直出、CTE/UNION 投影自愈与 Fail-Closed 自适应 (`DynamicQueryTemplate` & `DynamicSqlProjectionResolver`)

#### 实战代码示例（提取自 Sample `MultiTableDynamicQueryScenarioServiceImpl`）
```java
// 前端传入：deptName:like=研发&age:ge=26&sort=userId:asc -> 自动自愈为 d.dept_name / u.age / u.id
public PageResult<UserDeptDetailVO> pageUserDeptByUrl(String queryString) {
    DynamicQueryRequest request = DynamicQueryParser.parse(queryString);
    return pageDynamic(baseMapper::selectUserDeptPage, request, UserDeptDetailVO.class);
}

public boolean existsUserDeptByUrl(String queryString) {
    DynamicQueryRequest request = DynamicQueryParser.parse(queryString);
    return existsDynamic(baseMapper::selectUserDeptPage, request); // 单页 Page(1, 1, false) 物理短路
}
```

- **Fail-Closed 自适应注入**：当 `DynamicQueryTemplate.buildAdaptiveSql` 无法安全改写目标 SQL 时立即抛出 `BusinessException`，绝不静默回退原 `statementId` 泄露全表；精准定位 `GROUP BY`/`HAVING`/`ORDER BY`/`LIMIT`/`FOR UPDATE` 前插入条件；
- **CTE / UNION 与聚合防卫**：`DynamicSqlProjectionResolver` 支持 `WITH`（CTE）与 `UNION` 投影解析，并对映射为聚合或窗口函数的列阻断误入 `WHERE` 子句。

---

### 6.4 防 XXE 外部动态 SQL 引擎与运行时零停机热更新 (`DynamicSqlExecutor` & `DynamicSqlRegistry`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      dynamic-sql:
        enabled: true                                   # 启用外部动态 SQL 引擎（默认 false，按需开启）
        auto-script-wrap: true                          # 自动为动态标签 SQL 包裹 <script>（默认 true）
        locations:                                      # 外部 XML 脚本扫描路径清单
          - classpath*:dynamic-sql/**/*.xml
        allowed-result-type-packages:                   # resultType 类加载包前缀白名单（防恶意触发任意类静态初始化）
          - io.github.atengk.boot.sample.mybatisplus.model
        fail-fast-on-load-error: false                  # 解析异常是否启动快速失败（默认 false）
```

#### 实战代码示例（提取自 Sample `dynamic-sql/user-dynamic-sql.xml` & `DynamicSqlScenarioServiceImpl`）
```xml
<!-- src/main/resources/dynamic-sql/user-dynamic-sql.xml -->
<?xml version="1.0" encoding="UTF-8"?>
<dynamic-sql>
    <select id="user.findUsersDynamic" description="动态条件查询系统用户列表">
        SELECT id, name, age, email, phone, dept_id, create_time, update_time
        FROM sys_user
        <where>
            <if test="name != null and name != ''">AND name LIKE CONCAT('%', #{name}, '%')</if>
            <if test="minAge != null">AND age &gt;= #{minAge}</if>
            <if test="deptId != null">AND dept_id = #{deptId}</if>
        </where>
        ORDER BY id ASC
    </select>

    <!-- 声明 XML 级数据权限属性，自动桥接 AtengDataPermissionInnerInterceptor 执行 AST 过滤 -->
    <select id="user.findUsersScoped"
            resultType="io.github.atengk.boot.sample.mybatisplus.model.UserDynamicVO"
            dataScopeAlias="u" dataScopeDeptColumn="dept_id" dataScopeUserColumn="create_by">
        SELECT u.id, u.name, u.age, u.email, u.phone, u.dept_id, u.create_time, u.update_time
        FROM sys_user u
        ORDER BY u.id ASC
    </select>
</dynamic-sql>
```

```java
// 免 Mapper 分页、XML 数据权限过滤与零停机原子热替换（锚定 DynamicSqlScenarioServiceImpl）
PageResult<UserDynamicVO> page = executor.selectPage("user.findUsersDynamic", params, pageQuery, UserDynamicVO.class);
List<UserDynamicVO> scoped = executor.selectList("user.findUsersScoped", Collections.emptyMap(), UserDynamicVO.class);

DynamicSqlDefinition definition = DynamicSqlDefinition.builder()
        .id(dto.getStatementId())
        .sqlScript(dto.getSqlScript())
        .commandType(SqlCommandType.SELECT)
        .description(dto.getDescription())
        .autoScriptWrap(true)
        .build();
boolean registered = registry.register(definition); // 沙箱预编译校验 + ReentrantLock 原子替换 + 保护跨 Mapper 短名
```

- **安全与并发加固**：`ResourceExternalSqlLoader` 逐项落实 OWASP XXE Fail-Closed 防御、CDATA 原样保真与 `allowedResultTypePackages` 白名单；`DynamicSqlRegistry` 支持 `refreshAll()` 自动卸载已移除的过期语句、`removeStatementChangeListener` 与 `clear()` 对称管理；`DynamicSqlExecutor` 在执行前校验 `SqlCommandType` 匹配，杜绝用 `select*` 误执行 DML。

---

## 7. 多方言原生批处理、MySQL 真流式游标与高并发锁控制

> **对应样例控制器**：`MpBatchStreamAndLockController`（路由前缀 `/sample/mybatis-plus/high-perf`）  
> **锚定集成测试**：`BatchStreamLockHardeningTest`、`MpBatchLockAndObservabilityControllerTest`、`PessimisticLockScenarioTest`、`BatchUpsertTest`、`BatchUpdateTest`

### 7.1 多方言原生批量插入、Upsert 与防死锁批量更新 (`BatchUtil` / `UpsertBatchSomeColumn` / `UpdateBatchSomeColumn`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      batch:
        default-size: 1000           # 原生批量插入/更新/Upsert 默认切片大小（默认 1000）
        max-parameters: 30000        # 单条 CASE WHEN 批量更新最大 JDBC 参数上限（防击穿 PG 65535 / SQL Server 2100）
        mysql-upsert-use-alias: false # MySQL 8.0.20+ 可开启 AS _ateng_new 行别名消除 Warning 1287（默认 false 兼容 5.7/H2）
```

#### 实战代码示例（提取自 Sample `MpBatchStreamAndLockController` & `HighPerfBatchScenarioServiceImpl`）
```java
// Controller 批量入口强制使用 ValidList<E> 触发 JSR-303 元素级联校验（ADR-0027）
@PostMapping("/batch/insert")
public Result<List<ProductSkuVO>> insertBatch(@Valid @RequestBody ValidList<BatchSkuDTO> dtoList) {
    return Result.success(highPerfService.insertBatchSkus(dtoList));
}

// Service 层事务守护分批写入（锚定 HighPerfBatchScenarioServiceImpl）
@Transactional(rollbackFor = Exception.class)
public List<ProductSkuVO> insertBatchSkus(List<BatchSkuDTO> dtoList) {
    // ... DTO -> Entity 转换
    insertBatch(entityList); // 单条多值 INSERT，自动补齐雪花 ID、审计字段与版本 0
    return entityList.stream().map(ProductSkuVO::fromEntity).toList();
}

@Transactional(rollbackFor = Exception.class)
public int upsertBatchSkus(List<BatchSkuDTO> dtoList) {
    return upsertBatch(entityList); // 自适应 MySQL / PG / 国产 PG / SQLite；不支持方言立即 Fail-Fast
}

@Transactional(rollbackFor = Exception.class)
public List<ProductSkuVO> updateBatchSkus(List<BatchSkuDTO> dtoList) {
    updateBatch(entityList); // 主键升序防死锁 + 重复主键 Last-Write-Wins + CASE WHEN 空值保护 + 参数上限动态降切片
    return listByIds(ids).stream().map(ProductSkuVO::fromEntity).toList();
}
```

- **多方言 Upsert 矩阵**：MySQL 5.7/H2/MariaDB（`ON DUPLICATE KEY UPDATE col = VALUES(col)`）、MySQL 8.0.20+（开启 `mysql-upsert-use-alias: true` 输出 `AS _ateng_new ON DUPLICATE KEY UPDATE col = _ateng_new.col`）、PostgreSQL / Kingbase / OpenGauss / HighGo / GaussDB（支持 `@ConflictKeys(value = {...}, where = "deleted = 0")` 部分唯一索引）、SQLite（`ON CONFLICT DO UPDATE SET`），Oracle / SQL Server 立即抛出 `UnsupportedOperationException` Fail-Fast；更新分支严格排除主键、`tenant_id`、`@Version`、`create_time`/`create_by` 与 `FieldStrategy.NEVER`；
- **事务代理闭环**：`AtengServiceImpl` 显式覆写全部批量别名方法并标注 `@Transactional(rollbackFor = Exception.class)`，彻底消除 `default` 方法自调用绕过 Spring AOP 事务代理的隐患。

---

### 7.2 MySQL 真流式游标与防 OOM 模板 (`SelectCursor` & `StreamingQueryTemplate`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      streaming:
        fetch-size: 1000             # 游标拉取建议批次（默认 1000；可设为 Integer.MIN_VALUE）
        mysql-streaming-mode: AUTO   # AUTO（默认：未开 useCursorFetch 自动切 MIN_VALUE 真流式）/ MIN_VALUE / CURSOR_FETCH
        transaction-timeout: 10m     # 受管只读流式事务默认超时（默认 10m，防大表导出无界挂死连接池）
        max-batch-size: 10000        # forEachBatch / forEachBatchWhile 单批缓冲上限防 OOM（默认 10000）
```

#### 实战代码示例（提取自 Sample `HighPerfBatchScenarioServiceImpl`）
```java
// 1. 分批流式大表导出（try-with-resources 确定性闭合游标并归还连接）
getStreamingQueryTemplate().forEachBatch(
        () -> getBaseMapper().selectCursor(Wrappers.emptyWrapper()),
        effectiveBatchSize,
        batch -> {
            batchCount.incrementAndGet();
            totalCount.addAndGet(batch.size());
            batchSummaries.add(batch.stream().map(ProductSkuEntity::getSkuCode).toList());
        }
);

// 2. 带 Predicate 提前短路退出（同步支持批次级 forEachBatchWhile）
getStreamingQueryTemplate().forEachWhile(
        () -> getBaseMapper().selectCursor(query),
        sku -> {
            collected.add(ProductSkuVO.fromEntity(sku));
            return collected.size() < effectiveLimit;
        }
);
```

- **多事务变体完备**：除默认 `readOnly = true` + `PROPAGATION_REQUIRED` 外，对称提供 `executeInNewTransaction(...)`（独立只读新事务防污染外层写事务）与 `executeWritable(...)`（可写事务支持边读边更新），迭代循环内置 `Thread.currentThread().isInterrupted()` 中断响应。

---

### 7.3 乐观锁并发自旋重试 (`OptimisticLockTemplate` & `updateWithOptimisticRetry`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      optimistic-locker:
        enabled: true                   # 启用 CAS 乐观锁插件（默认 true）
        fail-on-active-transaction: false # 处于外层活跃事务时是否直接 Fail-Fast（默认 false 仅打印 WARN）
        default-max-attempts: 3         # 默认最大尝试次数（[1, 100]，默认 3）
        default-initial-delay: 50ms     # 默认初始退避等待时长（默认 50ms）
        jitter: true                    # 启用 Equal Jitter 随机抖动防高并发惊群（默认 true）
```

#### 实战代码示例（提取自 Sample `HighPerfBatchScenarioServiceImpl`）
```java
// 方式一：Service 层一行式无全局事务自旋更新（锚定 HighPerfBatchScenarioServiceImpl）
public ProductSkuVO deductSkuPriceWithOptimisticRetry(Long skuId, BigDecimal deductAmount) {
    ProductSkuEntity updated = updateWithOptimisticRetry(skuId, sku -> {
        BigDecimal currentPrice = sku.getPrice() != null ? sku.getPrice() : BigDecimal.ZERO;
        sku.setPrice(currentPrice.subtract(deductAmount));
    });
    return ProductSkuVO.fromEntity(updated);
}

// 方式二：若调用方已处于外层 @Transactional 中，使用 executeInNewTransaction 每轮独立 REQUIRES_NEW 刷新 MVCC 快照
ProductSkuEntity updated = OptimisticLockTemplate.executeInNewTransaction(
        transactionManager,
        () -> productSkuMapper.selectById(skuId),
        sku -> {
            sku.setPrice(sku.getPrice().subtract(deductAmount));
            return productSkuMapper.updateById(sku) > 0;
        }
);
```

---

### 7.4 方言版本感知悲观排队锁与防全表删改 (`LockMode` / `PessimisticLockUtil` / `BlockAttackInnerInterceptor`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      pessimistic-lock:
        require-transaction: false # 是否强制要求 *ForUpdate 必须在活跃事务内执行（生产推荐 true）
      block-attack:
        enabled: true              # 启用防全表无 WHERE 更新/删除插件（默认 true）
```

#### 实战代码示例（提取自 Sample `PessimisticLockScenarioServiceImpl` & `HighPerfBatchScenarioServiceImpl`）
```java
// 1. 强类型 SKIP_LOCKED 悲观跳锁抢单并直接投影为 VO（锚定 PessimisticLockScenarioServiceImpl）
@Transactional(rollbackFor = Exception.class)
public List<TaskQueueVO> listTasksForUpdate(String status, int limit) {
    LambdaQueryWrapper<TaskQueueEntity> wrapper = Wrappers.lambdaQuery(TaskQueueEntity.class)
            .eq(status != null && !status.isBlank(), TaskQueueEntity::getStatus, status)
            .orderByAsc(TaskQueueEntity::getId)
            .last(limit > 0 ? "LIMIT " + limit : "");
    return listForUpdate(wrapper, LockMode.SKIP_LOCKED, TaskQueueVO.class);
}

// 2. 条件悲观锁单条投影（底层自动追加物理 LIMIT 1 防全表行锁膨胀）
@Transactional(rollbackFor = Exception.class)
public TaskQueueVO getOneTaskForUpdate(String taskName) {
    return getOneForUpdate(
            Wrappers.lambdaQuery(TaskQueueEntity.class).eq(TaskQueueEntity::getTaskName, taskName),
            LockMode.FOR_UPDATE,
            TaskQueueVO.class
    );
}

// 3. 防全表无 WHERE 更新拦截（锚定 HighPerfBatchScenarioServiceImpl#triggerBlockAttackFullTableUpdate）
UpdateWrapper<ProductSkuEntity> emptyUpdate = new UpdateWrapper<>();
emptyUpdate.set("price", new BigDecimal("9999.00"));
update(null, emptyUpdate); // 触发 BlockAttackInnerInterceptor 拦截阻断
```

- **方言版本精准防呆**：启动期携带确切方言类型探测产品版本，MySQL < 8.0 拒止 `SKIP_LOCKED`/`NOWAIT`、Oracle 拒止 `FOR_SHARE`、SQL Server 拒止全部尾部 `FOR UPDATE` 语法，并确保底层加锁操作不污染调用方原始 `Wrapper` 状态。

---

## 8. 持久层全链路可观测：SQL 诊断看板、防风暴慢 SQL、变更 Diff 审计与低基数指标

> **对应样例控制器**：`MpObservabilityAndAuditController`（路由前缀 `/sample/mybatis-plus/observability`）  
> **锚定集成测试**：`ObservabilityAuditAndMetricsHardeningTest`、`MpBatchLockAndObservabilityControllerTest`、`SlowSqlAlertScenarioTest`、`SqlLogIntegrationTest`

### 8.1 终态带参 SQL 诊断看板、重入防卫与结构化存储 (`SqlLogInterceptor` / `SqlParameterFormatter` / `@IgnoreSqlLog`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      sql-log:
        enabled: true             # SQL 日志与诊断总开关（默认 false，生产按需静默配合 storage 开启）
        console-enabled: true     # 是否输出控制台 ASCII 看板（默认 true）
        level: INFO               # 仅允许 INFO 或 DEBUG（启动期 Validator 校验，默认 INFO）
        format-sql: true          # 多行缩进美化（默认 true）
        mask-sensitive: true      # 对 @FieldEncrypt / @FieldSensitive / 凭据词与 MPGENVAL* 列上下文脱敏（默认 true）
        show-call-location: true  # 依托 JDK 17 StackWalker 穿透框架栈定位业务代码行号（默认 true）
        max-sql-length: 4096      # 控制台最大字符截断上限（默认 4096，0 不限）
        exclude-statements:       # 通配排除清单
          - "*.pingHeartbeat"
        storage:
          enabled: true           # 开启结构化 SPI 持久化与 SqlLogEvent 广播（默认 false）
          include-select: true    # 是否包含只读 SELECT（默认 false 仅审计写操作防存储暴涨）
          async: false            # 受管异步派发（默认 true，Sample 设 false 便于同步断言）
          max-sql-length: 8192    # 存储 SQL 最大截断长度（默认 8192）
          sample-rate: 1.0        # 采样率 [0.0, 1.0]（默认 1.0；失败 SQL 恒 100% 保留不受降采样丢弃）
```

#### 实战代码示例（提取自 Sample `MemorySqlLogStorageProvider`、`UserMapper` & `MpObservabilityAndAuditController`）
```java
// 1. 实现 SqlLogStorageProvider SPI 收集结构化 SqlLogModel（锚定 MemorySqlLogStorageProvider）
@Component
public class MemorySqlLogStorageProvider implements SqlLogStorageProvider {
    private final List<SqlLogModel> logs = new CopyOnWriteArrayList<>();

    @Override
    public void store(SqlLogModel logModel) {
        if (logModel != null) {
            logs.add(logModel);
        }
    }
}

// 2. 心跳探针标注 @IgnoreSqlLog 同时豁免控制台与 SPI 存储（锚定 UserMapper）
@IgnoreSqlLog
@Select("SELECT 1")
Integer pingHeartbeat();
```

- **核心加固点**：`SqlParameterFormatter` 统一词法状态机原生跳过字符串常量、注释、PostgreSQL `$tag$...$tag$` 与 JSONB `?|`/`?&` 操作符，支持 `YearMonth`/`OffsetDateTime`，自动反推 `QueryWrapper`（`MPGENVAL*`）与 `<foreach>` 对应物理列脱敏，并递归解包 `InvocationTargetException` 输出真实数据库根因；`SqlLogInterceptor` 内建 `ThreadLocal` 重入防卫，即使自定义 `SqlLogStorageProvider` 将审计日志写回同库也绝不死循环。

---

### 8.2 冷却防风暴慢 SQL 审计与失败捕获 (`SlowSqlInterceptor` / `SlowSqlAlertProvider` / `SlowSqlEvent`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      slow-sql:
        enabled: true             # 启用慢 SQL 拦截器（默认 true）
        threshold: 40ms           # 判定阈值（强类型 Duration，默认 1s，允许 0ms 全量诊断）
        cooldown: 60s             # 同 statementId 告警冷却防风暴窗口（默认 60s，0s 关闭冷却）
        max-sql-length: 4096      # 告警 SQL 截断上限（默认 4096）
        format-sql: true          # SQL 多行美化（默认 true）
        mask-sensitive: true      # 凭据与敏感参数脱敏（默认 true）
        async-enabled: false      # 受管线程池异步派发告警与事件（默认 false）
```

#### 实战代码示例（提取自 Sample `SampleSlowSqlAlertProvider` & `MpObservabilityAndAuditController`）
```java
// 1. 实现 SlowSqlAlertProvider SPI 接收慢 SQL 告警（锚定 SampleSlowSqlAlertProvider）
@Component
public class SampleSlowSqlAlertProvider implements SlowSqlAlertProvider {
    private final List<SlowSqlEvent> events = new CopyOnWriteArrayList<>();

    @Override
    public void onSlowSql(SlowSqlEvent event) {
        if (event != null) {
            events.add(event);
        }
    }
}

// 2. 真实触发慢 SQL 与密码参数脱敏（锚定 MpObservabilityAndAuditController）
@GetMapping("/slow-sql/trigger")
public Result<List<UserDynamicVO>> triggerSlowSql(
        @RequestParam(defaultValue = "admin") String username,
        @RequestParam(defaultValue = "SAMPLE_PASSWORD_PLACEHOLDER") String password,
        @RequestParam(defaultValue = "80") long delayMs) {
    return Result.success(slowSqlService.triggerSlowSqlWithPasswordParam(username, password, delayMs));
}
```

- **核心加固点**：`SlowSqlEvent` 彻底修复 `NULL` 参数 NPE，新增 `failed`、`errorMessage`、`traceId`、`tenantId` 与 `suppressedCount` 字段；同 `statementId` 在 `cooldown` 窗口内自动聚合计数防止高频慢 SQL 触发告警风暴与抓栈二次雪崩；严禁线上自动执行 `EXPLAIN`。

---

### 8.3 零重放三道脱敏数据变更 Diff 审计 (`@AuditChange` / `DataChangeAuditInterceptor` / `DataChangeAuditProvider`)

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      audit-change:
        enabled: true                    # 启用数据变更 Diff 审计拦截器（默认 false）
        max-diff-rows: 100               # 单次更新最大 Diff 行数，超限自动熔断降级为摘要（默认 100）
        async: false                     # 事务提交后受管异步投递（默认 true，Sample 设 false 便于同步断言）
        publish-event: true              # 广播 Spring DataChangeEvent 事件（默认 true）
        mask-sensitive: true             # 启用三道安全脱敏/加密熔断防线（默认 true）
        max-snapshot-value-length: 1024  # 单字段值最大保留长度（>= 16，默认 1024）
```

#### 实战代码示例（提取自 Sample `TenantOrderEntity`、`MemoryDataChangeAuditProvider` & `MpObservabilityAndAuditController`）
```java
// 1. 实体声明变更审计注解（锚定 TenantOrderEntity）
@TableName("tenant_order")
@ConflictKeys({"order_no"})
@AuditChange(description = "订单变更审计")
public class TenantOrderEntity extends BaseEntity implements TenantAware<String>, Versioned {
    private String orderNo;
    private String orderTitle;
    private String skuCode;
    private BigDecimal amount;
    private String status;
    private String tenantId;
    @Version
    private Integer version;
}

// 2. 编程式闭包跳过变更审计（锚定 MpObservabilityAndAuditController）
DataChangeAuditContextHolder.runWithoutAudit(() -> {
    transactionTemplate.execute(status -> {
        TenantOrderEntity toUpdate = tenantOrderService.getById(finalTargetId);
        toUpdate.setOrderTitle("闭包更新无审计标题");
        toUpdate.setAmount(new BigDecimal("188.00"));
        tenantOrderService.updateById(toUpdate);
        return true;
    });
});
```

- **核心加固点**：
  1. **绝对零重放**：前置快照与后置 Diff 均处于独立异常隔离边界，主 `invocation.proceed()` 严格只执行一次，绝不在任何异常下二次重放业务写 SQL；
  2. **三道安全脱敏熔断防线**：`@FieldEncrypt` 字段输出固定加密熔断占位符不泄露明文，`@FieldSensitive` 与凭据词按策略脱敏，超长文本按 `max-snapshot-value-length` 截断，且 `beforeSnapshot`/`afterSnapshot` 严格遵循 `includeFields`/`excludeFields`；
  3. **精准判等与多 Provider 容错**：`BigDecimal` 采用 `compareTo` 消除 `100.0` vs `100.00` 假 Diff，识别 `FieldStrategy.ALWAYS` 显式置空；支持多个 `DataChangeAuditProvider` 有序隔离投递，线程池触发 `RejectedExecutionException` 时降级同步兜底保审计不丢。

---

### 8.4 可选低基数 Micrometer 指标体系 (`MybatisPlusMetrics` & `MybatisPlusMetricsRecorder`)

#### 场景痛点
线上监控需要实时感知慢 SQL 飙升、变更审计熔断降级或 SQL 审计线程池背压，但传统将 `statementId`、表名或 `tenantId` 直接作为指标 Tag 的方案极易引发 Prometheus 时间序列基数爆炸。

#### 本特性配置片段 (`application.yml`)
```yaml
ateng:
  boot:
    mybatis-plus:
      metrics:
        enabled: true # 类路径与容器同时存在 MeterRegistry 时自动装配低基数指标（默认 true）
```

> 说明：`micrometer-core` 在 `ateng-boot-mybatis-plus` 中为 `<optional>true</optional>` 依赖；引入 `spring-boot-starter-actuator` 或 `ateng-boot-observability` 即可自动激活。

#### 暴露指标全景（严禁高基数标签）

| 指标名称 | 类型 | 低基数标签 | 说明 |
| :--- | :---: | :--- | :--- |
| `ateng.mybatis.slow_sql.total` | `Counter` | `sql_type`, `status`, `suppressed` | 慢 SQL 命中与冷却抑制统计 |
| `ateng.mybatis.slow_sql.duration` | `Timer` | `sql_type`, `status` | 慢 SQL 真实执行耗时分布 |
| `ateng.mybatis.audit_change.total` | `Counter` | `change_type`, `degraded`, `outcome` | 数据变更 Diff 审计派发、熔断降级与拒绝统计 |
| `ateng.mybatis.sql_log.total` | `Counter` | `sql_type`, `outcome` | 物理 SQL 结构化存储派发、降采样与失败统计 |

#### 生产扩展接管：自定义 `MybatisPlusMetricsRecorder` SPI
若需对接自研监控或 OpenTelemetry 自定义采集器，只需注册自定义 `MybatisPlusMetricsRecorder` Bean（装配类标配 `@ConditionalOnMissingBean`）：
```java
@Component
public class CustomMybatisPlusMetricsRecorder implements MybatisPlusMetricsRecorder {
    @Override
    public void recordSlowSql(String sqlType, boolean failed, boolean suppressed, Duration duration) {
        // 自定义上报至企业内部监控平台
    }
}
```

---

## 9. 生产级扩展接管与非功能边界

### 9.1 全量 SPI 与扩展接管点清单

所有核心组件均标配 `@ConditionalOnMissingBean`，支持按需零侵入替换或增量扩展：

| 扩展接口 / 机制 | 装配语义 | 典型业务落地场景 |
| :--- | :--- | :--- |
| `CurrentUserProvider` (Core SPI) | 单例覆盖 | 对接 Sa-Token / Spring Security 注入审计操作人 |
| `TenantIgnoreTableProvider` (Core SPI) | 多 Bean 聚合 | 跨模块（如 `flyway` / `workflow`）自动声明公共免租户表 |
| `TenantLineHandler` | 单例覆盖 | 自定义动态租户提取或复杂表忽略逻辑 |
| `DataPermissionHandler` | 单例覆盖 | 对接企业 RBAC 组织树构建 JSqlParser AST 条件 |
| `TableNameHandler` | 多 Bean 有序合并 | 按月分表、前缀路由（自动归并至 `CompositeTableNameHandler`） |
| `MybatisPlusInterceptorCustomizer` | 多 Bean 有序回调 | 在不覆写 `MybatisPlusInterceptor` 前提下增量扩展插件链 |
| `ExternalSqlLoader` | 单例覆盖 | 从数据库配置表、Nacos 或 Apollo 拉取与热刷新动态 SQL |
| `SlowSqlAlertProvider` | 多 Bean 隔离通知 | 推送慢 SQL 告警至飞书/钉钉群机器人或内部 APM |
| `SqlLogStorageProvider` | 单例覆盖 | 将 `SqlLogModel` 写入 Elasticsearch、ClickHouse 或 Kafka |
| `DataChangeAuditProvider` | 多 Bean 隔离投递 | 将 `DataChangeRecord` 持久化至合规审计库或消息队列 |
| `MybatisPlusMetricsRecorder` | 单例覆盖 | 自定义对接非 Micrometer 监控体系 |
| `SqlLogEvent` / `SlowSqlEvent` / `DataChangeEvent` | Spring `@EventListener` | 进程内零耦合订阅持久层全链路领域事件 |

### 9.2 并发、虚拟线程与资源治理边界
- **JDK 21+ 虚拟线程友好**：`DynamicSqlRegistry` 等并发临界区统一采用 `ReentrantLock` 替代 `synchronized`，杜绝 Carrier Pinning；异步审计与慢 SQL 告警通过 `resolveManagedExecutor` 自动接入 Core 受管线程池并透传四维上下文 + `DataPermissionContextHolder` 快照；
- **有界内存与连接防泄漏**：流式游标采用 `try-with-resources` + 默认 10 分钟事务超时 + `maxBatchSize` 上限；动态查询强制 5 项 DoS 硬上限；批量更新按 `maxParameters` 自适应降切片；SQL 与变更快照均配置字符截断上限；
- **容器重建零静态污染**：`AtengMybatisPlusAutoConfiguration` 实现 `DisposableBean`，容器关闭时确定性复位加密密钥环、明文 `ObjectMapper`、实体发号器、方言缓存及批量/锁/分页/动态查询静态配置。

---

## 10. 模块全量配置属性清单 (Configuration Properties Reference)

以下配置 100% 逆向提取对齐自 `MybatisPlusProperties` 及全部嵌套子属性类（绑定阶段由纯 Spring 原生 `Validator` 自动校验）：

```yaml
ateng:
  boot:
    mybatis-plus:
      enabled: true                         # 模块自动装配总开关（默认 true）

      # 1. 审计自动填充 (AuditProperties)
      audit:
        enabled: true                       # 是否启用自动审计填充（同步联动 BatchUtil，默认 true）
        default-operator: "SYSTEM"          # 无上下文时的兜底操作人（不允许空白，默认 SYSTEM）

      # 2. 分页插件 (PaginationProperties)
      pagination:
        enabled: true                       # 是否启用分页拦截器（默认 true）
        max-limit: 500                      # 单页最大条数限制（>= 1，默认 500）
        overflow: false                     # 溢出总页数后是否回第一页（默认 false）
        db-type:                            # 可选显式方言（如 MYSQL / POSTGRE_SQL），留空自动探测

      # 3. 防全表更新/删除 (BlockAttackProperties)
      block-attack:
        enabled: true                       # 是否启用防全表删改插件（含多租户前置守卫，默认 true）

      # 4. 乐观锁与并发重试 (OptimisticLockerProperties)
      optimistic-locker:
        enabled: true                       # 是否启用乐观锁插件（默认 true）
        fail-on-active-transaction: false   # 外层活跃事务内执行重试是否直接 Fail-Fast（默认 false 仅 WARN）
        default-max-attempts: 3             # 默认最大重试次数（[1, 100]，默认 3）
        default-initial-delay: 50ms         # 默认初始退避等待时长（>= 0，默认 50ms）
        jitter: true                        # 是否开启 Equal Jitter 随机抖动（默认 true）

      # 5. 悲观行锁治理 (PessimisticLockProperties)
      pessimistic-lock:
        require-transaction: false          # 是否强制 *ForUpdate 在活跃事务内执行（生产推荐 true，默认 false）

      # 6. 原生批量操作 (BatchProperties)
      batch:
        default-size: 1000                  # 批量插入/更新/Upsert 默认切片大小（>= 1，默认 1000）
        max-parameters: 30000               # 单条 CASE WHEN 批量更新最大绑定参数上限（>= 100，默认 30000）
        mysql-upsert-use-alias: false       # MySQL 8.0.20+ 启用 AS _ateng_new 行别名消除 Warning 1287（默认 false）

      # 7. 受管游标流式查询 (StreamingProperties)
      streaming:
        fetch-size: 1000                    # JDBC FetchSize（> 0 或 Integer.MIN_VALUE，默认 1000）
        mysql-streaming-mode: AUTO          # MySQL 流式驱动模式：AUTO / MIN_VALUE / CURSOR_FETCH（默认 AUTO）
        transaction-timeout: 10m            # 只读流式事务默认超时（0s 表示驱动默认，默认 10m）
        max-batch-size: 10000               # 分批流式消费单批最大缓冲上限（>= 1，默认 10000）

      # 8. 雪花发号器 (SnowflakeProperties)
      snowflake:
        enabled: true                       # 是否注册雪花发号器并同步至 EntityContractHelper（默认 true）
        worker-id:                          # 工作机器 ID（0~31，须与 datacenter-id 成对配置）
        datacenter-id:                      # 数据中心 ID（0~31，须与 worker-id 成对配置）

      # 9. V2 AEAD / 国密 SM4 透明加解密 (CryptoProperties)
      crypto:
        algorithm: AES_GCM                  # 新写入算法：AES_GCM（默认）/ SM4_GCM
        write-version: V2                   # 新写入协议版本：V2（默认）/ V1
        active-key-id: "default"            # 当前写入主密钥 ID（[a-zA-Z0-9_-]{1,32}，默认 default）
        secret-key:                         # 单密钥配置（支持 base64:/hex:/raw: 前缀，生产请用环境变量注入）
        keys: {}                            # 多版本密钥环 Map<keyId, secret>
        fail-on-decrypt-error: false        # 解密失败是否快速抛异常（默认 false）
        allow-insecure-dev-key: false       # 未配密钥时是否允许开发态默认密钥（严禁生产开启，默认 false）
        validate-entities-on-startup: true  # 启动期实体加密一致性体检开关（默认 true）

      # 10. 行级多租户隔离 (TenantProperties)
      tenant:
        enabled: false                      # 是否启用行级多租户插件（默认 false）
        column: "tenant_id"                 # 数据库租户物理列名（合法 SQL 标识符，默认 tenant_id）
        id-type: AUTO                       # 租户字面量策略：AUTO / LONG / STRING（默认 AUTO）
        missing-tenant-strategy: DENY_ALL   # 空租户兜底策略：DENY_ALL（默认）/ THROW / ALLOW_NULL
        block-tenant-column-update: true    # 是否阻断 UPDATE SET 篡改租户列（默认 true）
        ignore-tables: []                   # 静态忽略表清单（支持精确表名、schema.table 与 * 通配符）

      # 11. 细粒度数据权限 (DataPermissionProperties)
      data-permission:
        enabled: false                      # 是否启用 AST 数据权限拦截器（默认 false）
        failure-strategy: DENY_ALL          # SPI 非受控异常策略：DENY_ALL（默认）/ THROW / FAIL_OPEN

      # 12. 逻辑删除穿透与恢复 (LogicDeleteProperties)
      logic-delete:
        enabled: true                       # 是否启用逻辑删除穿透插件（默认 true）
        columns:                            # 逻辑删除列名白名单（启用时不能为空）
          - deleted
          - is_deleted
          - del_flag

      # 13. 动态查询安全转译引擎 (DynamicQueryProperties)
      dynamic-query:
        enabled: true                       # 是否启用动态查询引擎（默认 true）
        max-conditions: 50                  # 单次最大过滤条件数（>= 1，默认 50）
        max-in-size: 1000                   # 单个 IN/NOT_IN 最大元素数（>= 1，默认 1000）
        max-or-groups: 10                   # 单次最大 OR 分组数（>= 1，默认 10）
        max-sorts: 20                       # 单次最大排序项数（>= 1，默认 20）
        escape-like-wildcards: true         # 是否转义 LIKE 入参通配符 % / _ / \（默认 true）
        allow-left-like: true               # 是否允许前导通配符 LIKE / LIKE_LEFT（默认 true）
        max-like-value-length: 256          # LIKE 匹配词最大长度（>= 1，默认 256）
        strict-type-conversion: true        # 非法类型入参是否快速失败抛 BusinessException（默认 true）

      # 14. 外部动态 SQL 引擎 (DynamicSqlProperties)
      dynamic-sql:
        enabled: false                      # 是否启用外部动态 SQL 引擎（默认 false）
        auto-script-wrap: true              # 是否自动包裹 <script>（默认 true）
        locations:                          # 默认外部 XML 扫描路径
          - "classpath*:dynamic-sql/**/*.xml"
        allowed-result-type-packages: []    # resultType 包前缀白名单（配置后仅放行白名单与 java.*）
        fail-fast-on-load-error: false      # 外部 XML 解析失败是否启动快速失败（默认 false）

      # 15. 慢 SQL 性能审计 (SlowSqlProperties)
      slow-sql:
        enabled: true                       # 是否启用慢 SQL 拦截器（默认 true）
        threshold: 1s                       # 慢 SQL 耗时阈值（>= 0ms，默认 1s）
        cooldown: 60s                       # 同 statementId 防风暴冷却窗口（>= 0s，默认 60s）
        max-sql-length: 4096                # 告警 SQL 最大长度（>= 0，默认 4096）
        format-sql: true                    # SQL 多行美化（默认 true）
        mask-sensitive: true                # 敏感参数脱敏（默认 true）
        async-enabled: false                # 是否异步派发告警与事件（默认 false）

      # 16. 物理 SQL 日志与结构化存储 (SqlLogProperties)
      sql-log:
        enabled: false                      # 是否启用 SQL 日志拦截器（默认 false）
        console-enabled: true               # 是否输出控制台诊断看板（默认 true）
        level: "INFO"                       # 控制台日志级别：INFO 或 DEBUG（默认 INFO）
        format-sql: true                    # SQL 多行美化（默认 true）
        mask-sensitive: true                # 敏感参数脱敏（默认 true）
        show-call-location: true            # 是否输出业务调用栈位置（默认 true）
        max-sql-length: 4096                # 控制台最大长度（>= 0，默认 4096）
        exclude-statements: []              # 排除拦截的 statementId 通配规则
        storage:
          enabled: false                    # 是否启用结构化 SPI 存储派发（默认 false）
          include-select: false             # 是否纳入只读 SELECT（默认 false）
          async: true                       # 是否受管异步派发（默认 true）
          max-sql-length: 8192              # 存储 SQL 最大长度（>= 0，默认 8192）
          sample-rate: 1.0                  # 存储采样率 [0.0, 1.0]（默认 1.0，失败恒 100% 捕获）

      # 17. 数据变更 Diff 审计 (AuditChangeProperties)
      audit-change:
        enabled: false                      # 是否启用变更 Diff 审计（默认 false）
        max-diff-rows: 100                  # 单次最大 Diff 行数上限，超限降级摘要（>= 1，默认 100）
        async: true                         # 事务提交后是否受管异步投递（默认 true）
        publish-event: true                 # 是否广播 Spring DataChangeEvent（默认 true）
        mask-sensitive: true                # 是否启用三道脱敏/加密熔断防线（默认 true）
        max-snapshot-value-length: 1024     # 单字段快照最大保留长度（>= 16，默认 1024）

      # 18. 多数据源守卫与低基数指标 (GuardProperties / MetricsProperties)
      guard:
        dynamic-datasource: true            # 是否启用多数据源协同诊断探针（默认 true）
      metrics:
        enabled: true                       # 是否启用低基数 Micrometer 指标（默认 true）
```
