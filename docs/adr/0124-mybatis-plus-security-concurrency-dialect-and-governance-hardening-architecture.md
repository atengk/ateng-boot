# ADR-0124: MyBatis-Plus 持久层安全协议、并发隔离、多方言引擎与可观测治理全面加固架构

- **状态 (Status)**: `Accepted`
- **日期 (Date)**: `2026-12-25`
- **关联模块 (Modules)**: `ateng-boot-mybatis-plus`、`ateng-boot-samples/ateng-boot-sample-mybatis-plus`（严格守护 `ateng-boot-flyway` / `workflow` / `observability` / `datasource` / `job-xxl` / `audit-diff` / `sample-smoke-test` 跨模块契约，零修改 `ateng-boot-core`）
- **演进溯源 (Extends / Relates to)**: 全面深化 [ADR-0010](./0010-transport-pagination-contract-decoupling.md)、[ADR-0012](./0012-lifecycle-separated-data-security.md)、[ADR-0017](./0017-multi-tenant-row-level-isolation-architecture.md)、[ADR-0018](./0018-declarative-data-permission-engine-architecture.md)、[ADR-0019](./0019-native-high-performance-batch-insert-engine.md)、[ADR-0031](./0031-external-dynamic-sql-engine-and-hot-reload-architecture.md)、[ADR-0033](./0033-mybatis-plus-production-hardening-and-streaming-architecture.md)、[ADR-0034](./0034-dynamic-query-multidialect-upsert-and-data-audit-architecture.md)、[ADR-0056](./0056-mybatis-plus-lifecycle-completeness-and-concurrency-architecture.md)、[ADR-0092](./0092-sql-operation-spi-and-structured-audit-architecture.md) 与 [ADR-0109](./0109-mybatis-plus-orthogonal-contracts-and-dual-entity-ladder-architecture.md)，对标 [ADR-0118](./0118-audit-diff-lightweight-object-diff-and-fail-safe-masking-architecture.md)（三道审计脱敏防线）、[ADR-0122](./0122-core-security-concurrency-and-reliability-hardening-architecture.md) 与 [ADR-0123](./0123-web-security-concurrency-protocol-and-governance-hardening-architecture.md)。

---

## 1. 背景与痛点 (Context)

`ateng-boot-mybatis-plus` 是全工程核心持久层底座，支撑 `workflow`、`flyway`、`datasource`、`job-xxl`、`observability`、`audit-diff` 与 `all` 全家桶等众多生态模块。经对全部主干源码、配置属性、底层驱动字节码与跨模块调用链进行逐文件深度审计，暴露出四大维度共 24 项 P0 阻断级安全/数据完整性漏洞与 38+ 项 P1 并发/边界隐患：

1. **密码学、脱敏与明文不变量破口**：
   - 透明加解密（`EncryptTypeHandler`）在未配置密钥时静默降级使用源码公开默认密钥（CWE-798），底层仅提供无完整性认证的 AES-CBC（存在位翻转篡改与 Padding Oracle），24 字符 Base64 密钥会被启发式误判为 UTF-8 原文，且缺少多密钥环平滑轮换、国密 SM4-GCM 与启动期实体配置体检；
   - `AtengJacksonTypeHandler` 直接绑定 Spring Web `ObjectMapper`（含 `@FieldSensitive` 脱敏序列化器），导致 JSON 列中的敏感字段在落盘时被星号覆盖损毁真实数据；`AtengBaseService` VO 投影同样经由含脱敏器的默认 `JsonUtil` 转换，违背 ADR-0012“内存真明文”不变量；
   - `DataChangeAuditInterceptor` 在 `catch (Throwable)` 中包裹并二次重放 `invocation.proceed()`（存在资金双扣风险），且无脱敏防线直接将已解密 `@FieldEncrypt` 与 `@FieldSensitive` 明文写入审计记录；`SqlParameterFormatter` 与 `SlowSqlInterceptor` 对 `QueryWrapper`（`MPGENVAL*`）与 `<foreach>`（`__frch_item_*`）参数 100% 漏脱敏，且 `SlowSqlEvent` 遇任意 `NULL` 参数直接抛出 NPE。
2. **多租户、数据权限、逻辑删除与防灾顺序漏洞**：
   - `DefaultTenantLineHandler` 启发式将含前导零或非 ASCII 数字转为 `LongValue`，引发隐式类型转换跨租户串号；缺失租户上下文时返回 `NullValue` 放行孤儿写；非忽略态 `UPDATE` 未拦阻篡改 `tenant_id`；`TenantLine` 排在 `BlockAttack` 之前导致 `deletePhysically(null)` 在多租户下改写为 `WHERE tenant_id = ?` 后穿透防全表删改拦截器引发整租户物理清库；
   - `DynamicTableNameInnerInterceptor` 排在 `DataPermission` 之前导致逻辑表名匹配失效；带引号表别名绕过 `@DataScope`；外部动态 SQL 默认 100% 绕过数据权限；`DataPermissionAsyncContextSnapshotProvider` 因 SPI 与 `@Bean` 双重注册导致每次异步调用执行 2 遍；
   - `AtengLogicDeleteInnerInterceptor` 在 JSqlParser 5.4 下仍按已废弃 `Parenthesis` 匹配括号（实为 `ParenthesedExpressionList` 死代码），且在 `OrExpression` 中错误剥离右支篡改业务布尔语义、`UNION` 抛 `ClassCastException`、`ThreadLocal.withInitial` 污染池化线程；`restore(new QueryWrapper<>(entity))` 丢失实体条件退化为整表误恢复。
3. **批量注入器、流式游标、并发锁与多方言引擎隐患**：
   - `UpsertBatchSomeColumn` 与 `UpdateBatchSomeColumn` 未排除 `tenant_id`/`@Version`/`FieldStrategy.NEVER`，无主键实体直接炸毁启动，同批重复主键丢弃后写，缺乏单条参数上限切片保护，非 MySQL/PG 方言静默错走 MySQL 语法；`AtengBaseService` 4 个批量别名 `default` 方法自调用绕过 Spring AOP 事务代理；
   - `SelectCursor` 拒绝 `Integer.MIN_VALUE`，导致 MySQL 默认连接串退化为全量拉内存 OOM；`StreamingQueryTemplate` 无默认事务超时；`OptimisticLockTemplate` 缺少外层事务 MVCC 旧读检测与 `REQUIRES_NEW` 独立事务重载，且缺少抖动防惊群；`PessimisticLockUtil` 在 SQL Server / Oracle / MySQL 5.7 等引擎生成非法锁语法且原地篡改调用方 `Wrapper`；`BatchUtil` 发号绕过自定义 `workerId`/`IdentifierGenerator`。
4. **动态查询、外部 SQL 与装配并发治理缺口**：
   - `DynamicQueryHelper` 缺失条件数 / `IN` / OR 组 / 排序项硬上限与 `LIKE` 通配符转义，非法类型静默回退 String；`DynamicQueryTemplate.buildAdaptiveSql` 解析失败 Fail-Open 回退原语句泄露全表；`ResourceExternalSqlLoader` XXE 防御单 `try` 短路 Fail-Open 且剥壳 CDATA 破坏动态标签；`DynamicSqlRegistry` 与 `DynamicQueryTemplate` 并发直改非线程安全 `Configuration.mappedStatements`（`StrictMap`）且热替换/注销误伤跨 Mapper 短名；
   - 全部 5 个 `*Properties` 缺失零 `hibernate-validator` 依赖的 Spring 原生 `Validator` 校验；容器销毁期未对称复位静态全局配置；多 `Executor` Bean 下 `ObjectProvider.getIfAvailable()` 易报 `NoUniqueBeanDefinitionException`；缺少低基数 Micrometer 指标体系。

---

## 2. 决策内容与落地设计 (Decision)

### 2.1 持久层七层治理插件链与装配秩序重构

```mermaid
flowchart TD
    subgraph OuterExecutor["外层 Executor 链 (数据变更审计)"]
        A1["DataChangeAuditInterceptor (@Order)<br/>主 SQL 与审计物理分离 · 零重放 · 三道脱敏熔断"]
    end

    subgraph InnerChain["MybatisPlusInterceptor 七层确定性内部插件链"]
        direction TB
        I1["1. AtengTenantLineInnerInterceptor<br/>前置 BlockAttack 守卫 · MissingTenantStrategy · 阻断跨租户篡改 tenant_id"]
        I2["2. AtengDataPermissionInnerInterceptor<br/>@DataScope/@DataScopes · 引号归一 · Or/Xor 括号防卫 · 外部 SQL 权限桥接"]
        I3["3. DynamicTableNameInnerInterceptor<br/>CompositeTableNameHandler 有序合并 · 标识符白名单防二阶注入"]
        I4["4. AtengLogicDeleteInnerInterceptor<br/>ParenthesedExpressionList/UNION/CTE 穿透 · 严保 OR/NOT 语义"]
        I5["5. PaginationInnerInterceptor<br/>单页上限防刷 · 多方言物理分页"]
        I6["6. BlockAttackInnerInterceptor<br/>无 WHERE 全表 UPDATE/DELETE 阻断"]
        I7["7. OptimisticLockerInnerInterceptor<br/>@Version CAS 原子递增"]
        I8["8. MybatisPlusInterceptorCustomizer<br/>增量扩展回调 + 启动期安全顺序审计日志"]
        I1 --> I2 --> I3 --> I4 --> I5 --> I6 --> I7 --> I8
    end

    subgraph OuterStatement["外层 StatementHandler 物理终态链"]
        direction TB
        S1["SlowSqlInterceptor<br/>nanoTime 计时 · 冷却窗口防风暴 · 失败现场捕获 · 低基数指标"]
        S2["SqlLogInterceptor<br/>重入防卫 · 采样率 · 统一状态机反填脱敏 · 异步四维透传"]
        S1 --> S2
    end

    OuterExecutor --> InnerChain --> OuterStatement
```

- **纯 Spring 原生配置校验**：`MybatisPlusProperties` 及 4 个嵌套子属性类（`AuditChangeProperties` / `DynamicQueryProperties` / `DynamicSqlProperties` / `SqlLogProperties`）全部接入 `org.springframework.validation.Validator`（不依赖 `hibernate-validator`），在绑定阶段阻断非法 SQL 标识符、单配雪花节点、非法密钥环、负时长/超限阈值与越界采样率；移除 `DynamicSqlProperties` 重复 `@ConfigurationProperties`。
- **容器生命周期对称复位与多线程池安全解析**：`AtengMybatisPlusAutoConfiguration` 实现 `DisposableBean`，容器销毁时确定性复位全部静态治理配置；引入 `resolveManagedExecutor`（`getIfUnique` -> `taskExecutor` -> `applicationTaskExecutor` -> `orderedStream().findFirst()`）杜绝多 `Executor` 冲突；保留 `ExternalSqlLoader`/`DynamicSqlRegistry`/`DynamicSqlExecutor`/`dynamicSqlInitializer` 在 `AtengMybatisPlusAutoConfiguration` 并通过 `ObjectProvider` 延迟解析与 `SmartInitializingSingleton` 桥接，100% 守护 `ateng-boot-flyway` 初始化屏障契约；`DataPermissionAsyncContextSnapshotProvider` 保留 `META-INF/services` SPI 并统一复用 `sharedInstance()` 配合 `AsyncContext` 身份去重彻底根除异步双重执行。

### 2.2 V2 AEAD 透明加密、密钥环轮换与独立明文 JSON 底座

- **V2 AEAD 加密协议 (`CryptoAlgorithm` / `CryptoWriteVersion`)**：
  - 复用 Core `CryptoUtil`、`HkdfUtil` 与 `HmacUtil`，正式引入 `v2:<ALG>:<keyId>:<payload>` 密文协议，支持 `AES_GCM`（默认，AES-256-GCM + 12 字节随机 IV + AAD 绑定 `v2:<ALG>:<keyId>`）与国密 `SM4_GCM`（SM4-128-GCM）；
  - 确定性加密（`DeterministicEncryptTypeHandler`）升级为真验签合成 IV（`AES_SIV` / `SM4_SIV`），经 HKDF 派生独立 MAC 子密钥与加密子密钥，解密强制恒定时间验签；
  - 密钥解析支持显式前缀 `base64:` / `hex:` / `raw:` 并修复 24 字符 Base64 误判；通过 `crypto.keys` 与 `crypto.active-key-id` 实现“新密钥加密写入、旧密钥平滑解密”无停机轮换，100% 向下兼容读取 `v1:` 与无前缀历史明文；提供 `write-version: V1` 供灰度回滚；敏感字节数组用后及时抹零，消除 Log-and-Throw。
- **缺密钥 Fail-Fast 与启动体检 (`CryptoEntityStartupValidator`)**：
  - 彻底移除静默默认密钥降级（仅当显式开启 `allow-insecure-dev-key=true` 时允许开发态默认密钥并打印 ERROR 警示横幅）；
  - 启动期扫描 `SqlSessionFactory` 已注册实体 `TableInfo`，强制校验：① 有加密字段未配密钥即阻断；② 标 `@FieldEncrypt` 漏配加密 TypeHandler 即阻断；③ 挂载加密 TypeHandler 漏开 `@TableName(autoResultMap = true)` 即阻断；④ `@FieldEncrypt(deterministic = true)` 与概率型 Handler 冲突即阻断；支持按 `@FieldEncrypt(failOnDecryptError = true)` 或 `Strict*EncryptTypeHandler` 列级 Fail-Closed。
- **持久层独立明文 `ObjectMapper` (`PersistenceJsonSupport`)**：
  - 从 Spring `ObjectMapper` 派生独立明文副本，保留 `JavaTimeModule` 与日期格式，彻底剥离 `@FieldSensitive` 脱敏器与 Web `Long->String` 定制器；同时用于 `JacksonTypeHandler` / `AtengJacksonTypeHandler` / `GenericJsonTypeHandler` 与 `AtengBaseService` VO 投影，100% 守卫 ADR-0012“内存真明文”不变量；
  - `AtengJacksonTypeHandler` 适配 PostgreSQL `jsonb`（`Types.OTHER`），空值返回新建可变空容器（`ArrayList`/`LinkedHashSet`/`LinkedHashMap`），异常脱敏转译为 `BusinessException` 严禁回显完整原始 JSON；`GenericJsonTypeHandler` 切换 Spring `ResolvableType` 支持多层泛型继承。

### 2.3 零信任多租户、数据权限、动态表名与逻辑删除闭环

- **零信任行级多租户 (`TenantIdType` / `MissingTenantStrategy`)**：
  - 显式配置 `tenant.id-type`（`AUTO` / `LONG` / `STRING`），`AUTO` 模式下仅无前导零且在 `Long` 范围内的纯 ASCII 数字转为 `LongValue`，彻底阻断 `"00123"` 截断与非数字隐式转 `0` 越权；
  - 新增 `tenant.missing-tenant-strategy`（默认 `DENY_ALL`：查询注入 `1 = 0`、写入抛 `BusinessException` 阻断；可选 `THROW` 与兼容模式 `ALLOW_NULL`）；
  - 新增 `tenant.block-tenant-column-update`（默认 `true`），在 `beforePrepare` 捕获上下文并核对 `UPDATE SET` 赋值字面量或绑定参数——放行常规实体同租户回写，严格阻断跨租户劫持、`NULL` 置空或表达式篡改；
  - 在 `TenantLine` 执行前内建 `BlockAttack` 无 WHERE 预检，根除多租户下 `deletePhysically(null)` 整租户清库风险；`DefaultTenantLineHandler` 统一清洗反引号/双引号/方括号与 `schema.table`，支持精确名、`*` 通配符与 Core `TenantIgnoreTableProvider` SPI 聚合。
- **细粒度数据权限与动态表名协同**：
  - 调整 `DynamicTableNameInnerInterceptor` 至 `DataPermission` 之后，所有多 `TableNameHandler` 经 `CompositeTableNameHandler` 按 `@Order` 扁平合并并执行严格 SQL 标识符白名单防二阶注入；
  - `@DataScope` 支持 `@Repeatable(@DataScopes)` 与 `table()` 目标表匹配，自动剥离别名引号并补充 `XorExpression` 括号防卫；通过 `ExternalScopeResolver` 桥接外部动态 SQL XML `dataScope*` 属性，彻底消除外部 SQL 权限盲区；
  - `DataPermissionContextHolder` 与 `LogicDeleteContextHolder` 统一增设 `MAX_STACK_DEPTH = 64` 护栏、惰性 `ThreadLocal`（零空读污染）与嵌套 `clear()` 安全恢复；`AtengLogicDeleteInnerInterceptor` 全面适配 JSqlParser 5.4 `ParenthesedExpressionList`、`UNION`（`SetOperationList`）、CTE 与子查询，严守仅剥离顶层 `AND` 链、绝不破坏 `OR`/`NOT` 布尔语义。
- **实体契约与 `DefaultMetaObjectHandler` 统一**：
  - `EntityContractHelper` 迁移至 `ClassValue` 防 ClassLoader 泄漏，同步接入 Spring 受管 `IdentifierGenerator` 与全局 `IdType`，`DefaultMetaObjectHandler` 校验 `getSetterType` 并补齐单条插入 `Versioned(0)`、`LogicDeletable` 及忽略租户感知；`AtengSqlInjector` 占位软删按实体真实主键列名替换 `delval = "id"`。

### 2.4 多方言批量引擎、MySQL 真流式游标与高并发锁治理

- **原生批量写入与防死锁 (`UpsertBatchSomeColumn` / `UpdateBatchSomeColumn` / `BatchUtil`)**：
  - 注入器安全跳过无主键/无可更新列实体（杜绝启动崩溃），排除 `tenant_id`、`@Version`、`FieldStrategy.NEVER`，空 `SET` 防御；`UpsertBatchSomeColumn` 支持 MySQL 8.0.20+ 行别名（`mysql-upsert-use-alias`）、PostgreSQL `@ConflictKeys(where = "...")` 部分唯一索引与国产 PG 系方言（Kingbase/OpenGauss/HighGo/GaussDB）、SQLite，对不支持方言（Oracle/SQL Server）快速失败；
  - `UpdateBatchSomeColumn` 对同批重复主键按 Last-Write-Wins 去重，结合 `batch.max-parameters`（默认 30000）动态自适应降切片防击穿数据库参数上限；`BatchUtil` 统一对 `upsertBatch` 主键升序防死锁与过滤 `null` 元素；`AtengServiceImpl` 显式覆写全部批量别名方法标注 `@Transactional` 消除自调用代理绕过。
- **防 OOM 流式游标与并发锁**：
  - `SelectCursor` 显式绑定 `ResultSetType.FORWARD_ONLY` 并联动 `StreamingProperties.mysqlStreamingMode`（默认 `AUTO`：探测未开 `useCursorFetch` 时自动采用 `Integer.MIN_VALUE` 触发 MySQL 客户端真流式）；`StreamingQueryTemplate` 新增默认 10 分钟只读事务超时、`maxBatchSize` 防 OOM 上限、线程中断响应、`forEachBatchWhile` 批次短路、`executeInNewTransaction` 与 `executeWritable`；
  - `OptimisticLockTemplate` 接入 Equal Jitter 防惊群、外层活跃事务 MVCC 旧读预警/快速失败开关（`fail-on-active-transaction`）、`[1, 100]` 重试上限及 `executeInNewTransaction`（每轮 `REQUIRES_NEW` 刷新快照）；
  - `PessimisticLockUtil` 补齐按方言与精确版本校验（SQL Server / Oracle / MySQL 5.7 精准 Fail-Fast）、`requireTransaction` 活跃事务校验与调用方 `Wrapper` 无副作用保护，`getOneForUpdate` 追加物理 `LIMIT 1` 防全表行锁膨胀；`restore*` 强制限定仅更新已软删行且 `restore(wrapper)` 兼容 `QueryWrapper<>(entity)`，`removePhysicallyByIds` 支持去空与分批切片。

### 2.5 抗 DoS 动态查询、防 XXE 外部 SQL 与可观测审计防线

- **动态查询与外部 SQL**：
  - `DynamicQueryHelper` 落实全维度 DoS 硬上限（`maxConditions=50`、`maxInSize=1000`、`maxOrGroups=10`、`maxSorts=20`、`maxLikeValueLength=256`）、默认开启 `LIKE` 通配符（`%`/`_`/`\`）转义、可选关闭前导模糊匹配（`allowLeftLike`）、开启 `strictTypeConversion=true` 杜绝隐式转 `0` 误查、支持 `IBaseEnum`/`OffsetDateTime`/原始数组并修复空 OR 组与 5 处密文旁路；
  - `DynamicQueryTemplate.buildAdaptiveSql` 改为 **Fail-Closed**（解析失败抛 `BusinessException` 绝不回退全表），精准定位 `GROUP BY`/`HAVING`/`ORDER BY`/`LIMIT`/`FOR UPDATE` 前插入条件；`DynamicSqlProjectionResolver` 扩展 CTE（`WITH`）与 `UNION` 投影解析并拦截聚合/窗口函数误入 `WHERE`；
  - `ResourceExternalSqlLoader` 落实 OWASP XXE Fail-Closed 防御、CDATA 原样保真、`allowedResultTypePackages` 类加载白名单及 XML `dataScope*` 属性解析；`DynamicSqlRegistry` 统一 `ReentrantLock` 串行化 `StrictMap` 写操作、精准保护跨 Mapper 短名归属、支持 `refreshAll()` 回收过期语句、`removeStatementChangeListener`、`clear` 与失败原子回滚；`DynamicSqlExecutor` 校验 `SqlCommandType` 与 `selectOne` 防 OOM。
- **审计、慢 SQL、SQL 日志与低基数指标**：
  - `DataChangeAuditInterceptor` 彻底分离主 SQL 执行与后置审计（绝不二次重放 `invocation.proceed()`），落地与 ADR-0118 对齐的三道安全防线（`@FieldEncrypt` 熔断、`@FieldSensitive` 脱敏、单值长度截断与 `includeFields` 快照对齐）、`BigDecimal.compareTo` 精准判等、`FieldStrategy.ALWAYS` 置空识别、支持多 `DataChangeAuditProvider` 隔离及线程池拒绝同步兜底；
  - `SqlParameterFormatter` 统一词法状态机支持 PG `$tag$` 与 JSONB `?|`/`?&`、支持 `YearMonth`/`OffsetDateTime`、新增 `MPGENVAL*` 列上下文反推脱敏与 `InvocationTargetException` 根因解包截断；
  - `SlowSqlInterceptor` 补齐 `NULL` 参数安全封装、冷却窗口防告警风暴（`cooldown=60s`）、`maxSqlLength` 截断、失败 SQL 捕获与 `traceId`/`tenantId` 透传；`SqlLogInterceptor` 新增重入防卫（防审计落库死循环）、`sampleRate` 降采样与低开销早停；新增条件装配低基数 Micrometer 指标 `MybatisPlusMetrics`（`ateng.mybatis.slow_sql.total` / `duration`、`audit_change.total`、`sql_log.total`，严禁高基数标签）。

---

## 3. 后果与权衡 (Consequences & Trade-offs)

### 正向收益
1. **安全底线全域 Fail-Closed**：从 V2 AEAD / 国密 SM4 / 启动密钥体检，到空租户默认拒止、跨租户 `UPDATE` 防劫持、外部 SQL 权限桥接与 XXE 阻断、自适应查询 Fail-Closed 及变更审计零重放三道脱敏，彻底消灭全部 24 项 P0 高危漏洞；
2. **多方言与高并发生产韧性**：原生覆盖 MySQL 5.7/8.0+、PostgreSQL / 国产 PG 系、SQLite、H2 及 Oracle/SQL Server 精确防呆边界，MySQL 真流式游标防 OOM、防惊群/防 MVCC 旧读乐观锁与无副作用悲观锁全面闭环；
3. **100% 跨模块平滑兼容与全真验证**：零修改 `ateng-boot-core`，严格守卫 `flyway` / `workflow` / `observability` / `datasource` / `job-xxl` / `audit-diff` / `sample-smoke-test` 全部跨模块回归，`ateng-boot-mybatis-plus` 单测扩充至 542 例、`ateng-boot-sample-mybatis-plus` 扩充至 79 项全真集成用例全绿通过。

### 妥协与迁移注意事项
1. **加密密钥缺省 Fail-Fast**：当实体存在 `@FieldEncrypt` 字段或加密 TypeHandler 但未配置 `crypto.secret-key` 或 `crypto.keys` 时，启动期将直接阻断（不再静默使用弱默认密钥）；本地临时开发若确需免密体验可显式配置 `ateng.boot.mybatis-plus.crypto.allow-insecure-dev-key=true`；
2. **空租户默认策略收紧为 `DENY_ALL`**：启用多租户但当前线程缺失租户上下文且未豁免时，查询返回空集、写入快速失败；存量若依赖旧版 `NULL` 放行行为，需显式配置 `ateng.boot.mybatis-plus.tenant.missing-tenant-strategy=ALLOW_NULL` 或在合法系统任务中使用 `TenantContextHolder.runWithoutTenant(...)`；
3. **动态查询严格类型校验与 LIKE 转义默认开启**：传入无法转换为目标字段类型的非法查询参数时立即返回 400 `BusinessException`（可通过 `dynamic-query.strict-type-conversion=false` 回退兼容），`LIKE` 参数中的 `%`/`_`/`\` 默认按字面量转义（可通过 `dynamic-query.escape-like-wildcards=false` 关闭）；
4. **JSON 空集合返回可变空容器**：`AtengJacksonTypeHandler` 与 `GenericJsonTypeHandler` 遇到 `NULL` 时改为返回新建可变 `ArrayList`/`LinkedHashSet`/`LinkedHashMap`（避免业务直接 `.add()` 抛 `UnsupportedOperationException`），不再返回共享不可变空集合单例。
