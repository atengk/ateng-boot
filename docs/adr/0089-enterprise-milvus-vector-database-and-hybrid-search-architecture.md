# ADR-0089: 企业级 Milvus 向量数据库、多向量混合检索与 SaaS 租户隔离架构

- **状态**：`Accepted`（演进修订于 `2026-11-20`）
- **日期**：2026-11-04
- **作者**：Ateng
- **归属模块**：`ateng-boot-milvus` / `ateng-boot-bom` / `ateng-boot-ai` / `samples`
- **相关决策**：
  - [ADR-0002: 显式统一返回契约，严禁全局拦截包装](./0002-explicit-result-contract-no-response-body-advice.md)
  - [ADR-0004: HTTP 200 语义错误码与异常安全掩码](./0004-http-200-with-business-code-and-exception-masking.md)
  - [ADR-0010: 传输契约与持久层绝对解耦设计](./0010-transport-pagination-contract-decoupling.md)
  - [ADR-0011: 零重型外部依赖与上下文就近内聚工具集](./0011-zero-bloat-and-co-located-utilities.md)
  - [ADR-0017: 基于 MyBatis-Plus 的行级多租户安全隔离架构设计](./0017-multi-tenant-row-level-isolation-architecture.md)
  - [ADR-0021: 存量核心基线收敛与零冗余封版战略决策](./0021-core-baseline-convergence-and-zero-bloat-freeze-strategy.md)
  - [ADR-0025: 核心基础底座跨中间件解耦与通用原语下沉架构决策](./0025-core-module-expansion-and-future-proof-middleware-foundations.md)
  - [ADR-0026: 生产级基线加固与底层设施大一统架构决策](./0026-production-hardening-and-foundations-unification.md)
  - [ADR-0028: 示例工程多模块解耦与精准增量集成测试架构决策](./0028-samples-modularization-and-incremental-integration-testing.md)
  - [ADR-0029: 基于 Spring Boot 3.3 与 JDK 21+ 的自适应虚拟线程异步运行时架构决策](./0029-virtual-threads-and-adaptive-async-runtime.md)
  - [ADR-0040: 云原生全链路可观测性健康探针与 Actuator 生产加固架构决策](./0040-observability-metrics-health-and-cloud-native-architecture.md)
  - [ADR-0060: 强类型通用枚举契约、出入界双防闭环与 Web 只读字典架构决策](./0060-distributed-enum-contract-and-web-dictionary-architecture.md)
  - [ADR-0087: 基于 LangGraph4j 的认知状态图编排、双模检查点持久化与人机协作 (HITL) 恢复架构决策](./0087-langgraph4j-cognitive-stategraph-and-hitl-architecture.md)
  - [ADR-0088: 企业级 AI 全维可观测审计、SaaS 多租户切源与双模配额风控治理架构](./0088-enterprise-ai-observability-quota-governance-and-production-architecture.md)

---

## 1. 背景与业务痛点 (Context & Problem Statement)

随着大语言模型应用从玩具级对话向企业级真实生产系统（如深度 RAG 检索增强生成、以图搜图、推荐引擎、风控近邻比对）纵深演进，非结构化数据与高维语义向量的存储与检索成为企业级核心基础设施。然而，当前在微服务中集成 Milvus 向量数据库面临以下严峻挑战：

1. **驱动割裂与 API 冗余复杂度**：
   开源 Milvus Java SDK 存在早期基于建造者的 V1 原生客户端与现代面向微服务的 V2 `MilvusClientV2` 双套体系。V1 API 充满大量深层嵌套的 `*Param.newBuilder()` 样板代码，缺乏微服务工程开箱即用的高阶操作门面；
2. **多向量混合检索（Hybrid Search）门槛高**：
   单纯的稠密向量（Dense Vector）检索对特定料号、术语缩写容易发生语义漂移，而稀疏向量（Sparse Vector / BM25）倒排匹配缺乏泛化能力。生产环境急需“稠密向量 + 稀疏/关键词”多向量通道召回，并依托 RRF（Reciprocal Rank Fusion）或加权加分（Weighted Ranker）完成重排序，开源生态缺少声明式 Fluent 请求封装；
3. **职责越界与垃圾桶模块风险**：
   部分团队在设计向量数据库组件时，将文档解析（PDF/Word）、图片 OCR 视觉理解、文本滑动分块、大模型 Embedding 向量生成全部捆绑塞入向量客户端模块，导致依赖急剧膨胀数以百兆，严重违背 [ADR-0011](./0011-zero-bloat-and-co-located-utilities.md) 零臃肿与单一职责铁律，使得纯向量业务（以图搜图、特征库）无法轻量化集成；
4. **SaaS 多租户数据越权与隔离痛点**：
   企业私有知识库通常要求多租户严格物理/逻辑隔离。若全靠开发者在业务查询时手工拼接 `expr = "tenant_id == 'xxx'"`，不仅存在运算符优先级逃逸的注入漏洞，而且无法利用 Milvus 2.4+ 原生 `PartitionKey` 物理分区加速；
5. **生命周期割裂与检索崩溃**：
   Milvus 在集合创建后必须建立向量索引并显式装载到内存（`loadCollection`）后方可检索，否则抛出运行时异常。缺乏原子化、自闭环的建表建索引一体化辅助与加载探测机制。

为此，`ateng-boot` 孵化面向生产就绪的工业级独立 Starter **`ateng-boot-milvus`**。

---

## 2. 职责边界与多模块协同矩阵 (Responsibility & Collaboration Matrix)

恪守单一职责原则，知识库 RAG 与向量检索流水线由各专职模块分工协作：

```mermaid
flowchart LR
    subgraph DocModule["文档排版解析底座 (ateng-boot-document / JDK)"]
        RawDoc["原始文档 (PDF / Word / TXT)"] --> TextExtractor["结构化文本流提取 (Apache PDFBox / POI)"]
    end

    subgraph AiModule["大模型认知与 RAG 引擎 (ateng-boot-ai)"]
        TextExtractor --> Splitter["DocumentSplitter<br>滑动窗口分块 (chunk + overlap)"]
        Splitter --> Embedder["EmbeddingTemplate<br>调用大模型 /v1/embeddings 生成向量"]
        Vision["图片/图表流"] --> VisionLLM["AiTemplate.chat(prompt, image)<br>多模态转义为 Markdown 描述"]
        VisionLLM --> Splitter
    end

    subgraph MilvusModule["向量数据库与混合检索底座 (ateng-boot-milvus)"]
        direction TB
        Embedder --> StoreSink["向量写入 / 覆盖<br>(MilvusTemplate.insert / upsert)"]
        StoreSink --> AnnSearch["高并发 ANN 相似度检索<br>(MilvusTemplate.search)"]
        StoreSink --> Hybrid["多向量混合检索 + RRF/Weighted 重排<br>(MilvusTemplate.hybridSearch)"]
        StoreSink --> LC4jBridge["LangChain4j 标准桥接<br>(MilvusEmbeddingStore)"]
    end
```

| 核心工序 | 承载模块 | 依赖核心能力 | 产出物 |
| :--- | :--- | :--- | :--- |
| **文档与排版解析** | `ateng-boot-document` / JDK | Apache PDFBox 3.x / Apache POI / 原生字符流 | 纯文本与内嵌图片二进制流 |
| **图片语义化转义** | `ateng-boot-ai` | `AiTemplate.chat(prompt, image)` 多模态视觉模型 | 结构化 Markdown 表格与语义描述 |
| **文档切块分片** | `ateng-boot-ai` | `DocumentSplitter` 滑动窗口与重叠边界算法 | `List<TextSegment>` 文本片段 |
| **文本向量化生成** | `ateng-boot-ai` | `EmbeddingTemplate` (`/v1/embeddings`) | `List<Float>` 稠密/稀疏向量 |
| **向量存储与检索** | `ateng-boot-milvus` | `MilvusTemplate` / `MilvusEmbeddingStore` | ANN TopK 命中结果 (`MilvusHit<T>`) |

---

## 3. 核心架构设计与决策矩阵 (Decisions & Architecture)

```mermaid
flowchart TB
    subgraph Client["业务调用端 (Service / Agent / Controller)"]
        POJO["强类型实体 (@MilvusCollection)"]
        DictMap["灵活字典 Map<String, Object>"]
    end

    subgraph Template["MilvusTemplate 核心门面 (三层立体分工)"]
        direction TB
        subgraph OpsLayer["1. 运维层 (DDL / Lifecycle)"]
            DDL["createCollection / dropCollection<br>createIndex / dropIndex<br>loadCollection / releaseCollection<br>createCollectionAndIndex (一键建表建索引加载)"]
        end
        subgraph DataLayer["2. 极简操作层 (High-Level DML / DQL)"]
            DML["insert / upsert / deleteByIds / deleteByExpr"]
            DQL["search(collection, vector, topK, expr)<br>query(collection, expr, outputFields)"]
        end
        subgraph AdvancedLayer["3. 高阶与原生穿透层 (Advanced / Escape)"]
            HybridOps["hybridSearch (多向量融合 + RRF/Weighted 重排)<br>execute(client -> ...) 底层原生穿透"]
        end
    end

    subgraph MultiTenant["多租户守卫 (MilvusTenantHelper)"]
        TenantCtx["TenantContextHolder (四维上下文)"]
        AstWeaver["表达式安全织入 ((${expr}) and tenant_id == 'xxx')"]
        AutoFill["写入/Upsert 租户字段自动兜底填充"]
        PartitionKey["Milvus 原生 PartitionKey 物理分区加速"]
    end

    subgraph Driver["底座驱动与治理 (Driver & Governance)"]
        V2Client["MilvusClientV2 官方标准客户端"]
        HealthProbe["MilvusHealthIndicator (/actuator/health 存活探针)"]
        ExceptionChain["MilvusExceptionTranslator (100% 原始因果链保留)"]
    end

    POJO --> Template
    DictMap --> Template
    Template --> MultiTenant
    MultiTenant --> Driver
```

### 决策 1：官方 MilvusClientV2 驱动主核与双核透传
- **决策**：以 `milvus-sdk-java` 官方主推的 `MilvusClientV2` 为底座主核，支持原生多向量检索、动态字段（`$meta`）与简洁 Request 体系；同时在 `MilvusTemplate` 中提供 `getClient()` 方法，允许高级开发者无障碍穿透至底层原生客户端，兼顾极简体验与无界扩展。

### 决策 2：三层立体抽象门面（`MilvusTemplate`）
遵循九道防线第一条“对称语义完备性”：
1. **运维层 (Collection & Partition & Index Ops)**：集合生命周期（创建/销毁/装载/释放）、分区管理、一键建索引与预加载（`createCollectionAndIndex`）、集合加载状态安全探针（`isCollectionLoaded`）；
2. **极简操作层 (High-Level DML & DQL)**：单行向量相似度搜索（`search`）、标量过滤查询（`query`）、主键删除（`deleteByIds`）、批量写入与覆盖（`insert` / `upsert`）；
3. **高级与原生穿透层 (Advanced & Escape)**：支持多向量混合检索（`hybridSearch`）与原生客户端回调（`execute`）。

### 决策 3：轻量双模实体映射（POJO 注解 + 动态 Map）
- 提供轻量级实体注解：`@MilvusCollection`、`@MilvusId`、`@MilvusVector`、`@MilvusPartitionKey`，框架解析并缓存元数据，支持实体与 Milvus 数据行的双向反序列化；
- 原生支持自由字典模式 `insert(collection, List<Map<String, Object>>)`，默认开启 `$meta` 动态字段支持，既满足强类型安全，又兼顾大数据无 Schema 快速写入。

### 决策 4：多向量混合检索（Hybrid Search）一级公民支持
- 在 `MilvusTemplate` 中原生提供 `hybridSearch(MilvusHybridSearchRequest)` 门面；
- 提供 Fluent 构造器，聚合多个向量子检索（`AnnSearch`）并挂载重排融合策略（`ReRanker.rrf(k)` 或 `ReRanker.weighted(weights)`）；
- 返回强类型标准化结果 `List<MilvusHit<T>>` 或 `SearchResultsWrapper`。

### 决策 5：SaaS 多租户安全织入与 PartitionKey 协同
- 自动联动 `TenantContextHolder`：当检测到当前租户且未开启穿透时：
  - **检索与过滤**：通过 `MilvusTenantHelper` 以防御性括号包裹原表达式并织入租户条件：`(${expr}) and (tenant_id == 'xxx')`，杜绝运算符优先级逃逸；
  - **写入与覆盖**：若写入实体或字典中缺失租户字段，框架自动从上下文提取并填充；
  - **物理分区加速**：原生支持指定字段为 `partition_key`，享受 Milvus 服务端物理分区路由性能提升；
  - **合法穿透**：严格遵循 `ignoreTenant` 契约，支持显式单次穿透与全局上下文穿透。

### 决策 6：存储底座自治提供 LangChain4j 标准 SPI（`MilvusEmbeddingStore`）弱适配器
- **存储底座自治与单一连接池**：`ateng-boot-milvus` 定位为纯正的通用向量基础设施（覆盖以图搜图、商品推荐、特征比对等通用场景）。为了让上层 `ateng-boot-ai` 构建 RAG 知识库时能够 100% 共享本底座的受管连接池、强类型配置、全链路 Trace 追踪与 SaaS 多租户防越权过滤，由底座通过 `<optional>true</optional>` 弱依赖提供 `MilvusEmbeddingStore`，彻底消除引入官方 `langchain4j-milvus` 导致的双重 gRPC 连接池与租户隔离穿透漏洞；
- **上层 AI 模块零侵入解耦**：`ateng-boot-ai` 专注于大模型对话、Prompt 编排与工作流，通过依赖注入直接接入已装配好的 `EmbeddingStore`，无需在 AI 模块内部反向依赖各种具体的向量底层驱动；
- **条件装配与零污染防御**：基于 `@ConditionalOnClass(EmbeddingStore.class)` 与配置开关 `ateng.boot.milvus.langchain4j.enabled` 守卫，未引入 `langchain4j` 的纯向量微服务保持 100% 零依赖、零装配，主文档 100% 聚焦通用向量场景。

### 决策 7：因果异常体系与云原生健康探针
- 定义专有异常 `MilvusException extends BusinessException` 与结果码枚举 `MilvusResultCode`；
- 通过 `MilvusExceptionTranslator` 统一拦截原生驱动异常，并 **100% 携带原始 cause 链**向上抛出；
- 标配 `MilvusHealthIndicator` 对接 Spring Boot Actuator，提供无损 `testConnection()` / `getServerVersion()` 探针。

### 决策 8：大批量数据透明分批切片（Bulk Ingestion & Batch Slicing）
- 依托 `ateng-boot-core` 的 `BatchSliceUtil` 提供 `insertBatch` / `upsertBatch` 门面；
- 默认按照 500-1000 条切片执行，规避 gRPC 单次传输帧大小（4MB/64MB）超限与服务端内存暴涨；
- 结合 `RetryUtil` 支持单批次可重试与结构化 `BatchResult` 聚合回执。

### 决策 9：多级一致性级别与“写后即查”保障（Consistency Level）
- **[2026-11-20 演进修订]**：受限于 `milvus-sdk-java:2.4.4` 对 `ConsistencyLevel` 的契约定义（仅包含 `STRONG`、`BOUNDED`、`EVENTUALLY`），`MilvusConsistencyLevel` 收敛为实现 `IBaseEnum<String>` 的严格三级枚举（对齐 [ADR-0060](./0060-distributed-enum-contract-and-web-dictionary-architecture.md)），移除虚构 `SESSION` 项，提供 `@JsonValue` 与大小写无关反序列化 `@JsonCreator`，全局默认 `BOUNDED`；
- 检索与查询方法重载支持动态传入 `MilvusConsistencyLevel`，在数据写入后的强敏感业务场景支持单次提升为 `STRONG`。

### 决策 10：主键点查与轻量存在性探测门面（Point Lookup & Existence Probe）
- 极简操作层标配对偶的 `getById(collection, id)`、`getByIds(collection, ids)`、`existsById(collection, id)` 与 `count(collection, expr)`；
- 统一转译为原生高效查询，彻底免除业务方手工拼接 `id in [...]` 表达式与语法出错风险。

### 决策 11：流式标量表达式构造器（`MilvusExprHelper`）与 BM25 全文匹配
- 提供轻量流畅的表达式构造工具 `MilvusExprHelper`；
- 原生支持 `MilvusExprHelper.textMatch(field, query)`，对齐 Milvus 2.4+ 内置的文本分词器与倒排关键词匹配（`TEXT_MATCH`），满足标量文本精确检索；
- 辅助生成 `in`、`and`、`or` 等常用条件，并自动处理引号转义。

### 决策 12：大数据游标流式遍历防 OOM 治理（Streaming Cursor Query）
- 针对 Milvus `limit + offset` 超过 16384 的深度分页硬限制，封装底层 `QueryIterator`；
- 提供消费式流式遍历门面 `streamingQuery(collection, expr, batchSize, Consumer<List<Map<String, Object>>> consumer)`；
- 游标生命周期受管并在消费完毕或异常时安全关闭，彻底杜绝全量导出时的 JVM OOM。

### 决策 13：动态切库与多 Database 治理（Multi-Database Governance）
- 支持配置默认数据库 `database: default`，并在运维层提供 `listDatabases`、`createDatabase`、`dropDatabase` 对偶管理；
- 提供 `milvusTemplate.useDatabase(dbName, template -> { ... })` 临时切库执行块与 `MilvusContextHolder` 线程级动态切库，操作完成后自动清理还原上下文，杜绝串库。

### 决策 14：物理分区配置化弹性容错创建（Auto-Create Partition）
- 提供配置项 `ateng.boot.milvus.auto-create-partition`（默认 false 保持严格校验）；
- 开启后，在向特定物理分区（如按月归档分区 `part_202612`）插入数据时，若分区不存在由框架原子自动创建并重试，保障时序归档场景高韧性零中断（注：Milvus 2.4 禁止对声明了 `PartitionKey` 的集合执行手动物理分区操作，故按月归档与手动分区运维须使用未启用 `@MilvusPartitionKey` 的独立集合）。

---

## 3.1 架构演进与生产加固补充决策 (2026-11-20 Evolution)

1. **物理分区键与租户隔离列正交解耦（`tenantField` vs `@MilvusPartitionKey`）**：
   - 将多租户隔离语义显式解耦为 `@MilvusField(tenantField = true)` / `@MilvusPartitionKey(tenantField = true)`（缺省按 `ateng.boot.milvus.tenant-field-name` 推导），彻底消除“将类目 `@MilvusPartitionKey` 误当成租户列”导致的跨类目串读与无法纯物理分区的冲突。
2. **单共享 gRPC 通道与动态 `dbname` 元数据多库路由（`MilvusDatabaseClientManager`）**：
   - 废除每租户/每逻辑库重复创建 `MilvusClientV2` 引发的通道膨胀与 `dbname` 静态绑定缺陷；`AtengMilvusAutoConfiguration` 建立单一共享 gRPC `ManagedChannel`（配置 `keepAliveTime: 55s`、`idleTimeout: 24h`、`rpcDeadline: 30s`），由 `MilvusDynamicRpcInterceptor` 按当前 `MilvusContextHolder` 或 `TenantContextHolder` 在每次 RPC 前剔除旧头并注入单一 `dbname` 元数据；
   - `ManagedMilvusClientV2` 与 `MilvusDatabaseClientManager` 统一纳管共享通道生命周期与原语提取，支撑 `hasDatabase` 轻量探测及原生 gRPC `FlushRequest`（`flush(String/Class<?>/List<String>)`）透传当前逻辑库上下文并在触发异常时保留原始 `cause` 链。
3. **物理分区状态精确探测（`isPartitionsLoaded`）**：
   - `MilvusTemplate#isPartitionsLoaded(String, List<String>)` 对集合名、分区列表及元素执行 Fail-Fast 校验，并按分区逐个执行 `GetLoadStateReq` 探测，全部分区均处于已加载状态方返回 `true`。
4. **并发与虚拟线程防 Carrier Pinning 治理**：
   - `MilvusDatabaseClientManager` 基于 `ConcurrentHashMap` 无锁缓存多库客户端视图，全模块零 `synchronized` 块；`MilvusEmbeddingStore` 集合懒初始化采用 `ReentrantLock` 替代监视器锁，严格遵循 [ADR-0029](./0029-virtual-threads-and-adaptive-async-runtime.md) 在 JDK 21+ 虚拟线程运行时杜绝载体线程钉死。
5. **`MilvusClientCustomizer` 非破坏性 SPI 与精细化批量重试配置**：
   - 新增 `@FunctionalInterface` 扩展点 `MilvusClientCustomizer`（`customize(ConnectConfig.ConnectConfigBuilder<?, ?>, AtengMilvusProperties)`），在构建 `ConnectConfig` 时按序回调定制（SSL、超时、KeepAlive），避免覆写整个 `MilvusClientV2` Bean；
   - 将分批大小、重试次数与初始退避延迟收敛至强类型配置（`batch-size: 1000`、`max-retries: 3`、`retry-delay: 200ms` 及 `Duration rpcDeadline: 30s`）。
6. **多向量与稀疏向量强类型检索闭环（`search` / `searchSparse`）**：
   - 补齐指定向量列名 `annsField` 的强类型实体检索重载 `search(Class<T>, String annsField, List<Float>, ...)` 与稀疏检索重载 `searchSparse(Class<T>, String annsField, Map<Long, Float>, ...)`，全面贯通 `SampleMultimodalEntity` 与 `ateng-boot-sample-milvus` 9 大领域控制器双模全真回归沙箱。
7. **按需无抢占隔离、动态多集合工厂与静态 `tenant_id` `PartitionKey`（`#1270` 增量演进）**：
   - 支持 `ateng.boot.milvus.only-when-configured=true` 与 `enabled=false` 时自动跳过客户端、`MilvusHealthIndicator` 与 `@Primary MilvusEmbeddingStore` 装配（停用或按需未配置时探针安全返回 `UNKNOWN` 而非 `DOWN`），避免在无 Milvus 环境下劫持主 `EmbeddingStore`；
   - 新增 `MilvusEmbeddingStoreFactory` 按 `(collectionName, dimension, metricType, indexType)` 缓存与按需建立多集合多维度实例（提供 `evict`/`clear` 对称清理）；
   - 新增 `enable-tenant-partition-key`（默认 `false` 保向后兼容），开启后在 `MilvusTemplate#createCollectionAndIndex` 中显式构建包含 `tenant_id VARCHAR(128)` `isPartitionKey(true)` 的静态 `CollectionSchema` 提升多租户分区剪枝性能。

---

## 4. 影响与后效 (Consequences)

### 正向收益 (Positive)
- **单一职责与底座纯粹**：文档解析、图片视觉、分块向量化与向量存储严格解耦，`ateng-boot-milvus` 可独立服务于人脸比对、以图搜图、商品推荐等多场景；
- **微服务接入极速化**：消除原生 SDK 冗长的 gRPC 样板代码，单行即可完成相似度搜索与混合检索；
- **多租户安全固若金汤**：上下文透明注入结合 AST 括号防逃逸，根除租户越权漏洞并支持原生 PartitionKey 加速；
- **平滑支持 RAG 闭环**：通过 `MilvusEmbeddingStore` SPI 与后续 `ateng-boot-ai` 的 `VectorContentRetriever` 无感对接。

### 规避的风险 (Mitigations)
- 严禁在 `ateng-boot-milvus` 中引入 Apache PDFBox、POI、LangChain4j 强依赖；
- 单测与 Sample 遵循双模自适应规范，CI 环境以 TestDouble 纯内存桩保证 100% 离线自洽与构建极速全绿。
