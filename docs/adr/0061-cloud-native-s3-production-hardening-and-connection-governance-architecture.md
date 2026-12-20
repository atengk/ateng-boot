# 61. 云原生 S3 企业级对象存储全场景加固与连接治理架构决策 (Cloud-Native S3 Production Hardening & Connection Governance Architecture)

## 状态
`Accepted`

---

## 背景与痛点 (Context & Problem Statement)
在 [ADR-0030](./0030-storage-module-architecture.md) 中，`ateng-boot-storage` 确立了 Local 本地文件与 S3 兼容协议的双核驱动一体化底座。然而在深入高并发生产实践与真实 S3 云原生环境（AWS S3、MinIO、RustFS、阿里云 OSS、腾讯云 COS 等）的落地中，仍暴露出以下关键差距与系统隐患：
1. **连接治理缺失与无界悬挂隐患**：底层 S3Client 仅使用 SDK 默认配置，未暴露针对底层 HTTP 传输引擎（`ApacheHttpClient`）的连接池与强类型超时控制（`connectTimeout`、`socketTimeout`、`maxConnections`、`connectionAcquisitionTimeout`），高并发及网络波动时易引发线程悬挂阻塞。
2. **未知流长上传内存爆破 (OOM)**：当前对未知大小流（`size < 0`）采用 `readAllBytes()` 全量读入堆内存，面对大报表流式生成时存在严重内存溢出风险。
3. **对象生命周期与高阶治理缺失**：缺少对对象冷热分层存储（StorageClass）、服务端加密（SSE-S3 / SSE-KMS）、对象业务标签（Tagging）、字节范围读取（Byte-Range / Partial Download）以及公开桶永久直连链接（PublicUrl / getUrl）的标准支持。
4. **测试架构缺乏双模真实联调**：样例工程仅覆盖 Local 离线场景，缺乏无外部依赖 CI 离线自洽与直连真实 S3/RustFS 服务的双模自适应验证闭环。

---

## 决策内容与架构拓扑 (Decision & Architecture)

```mermaid
flowchart TD
    subgraph ClientLayer["业务调用层"]
        StorageOperations["StorageOperations (高阶完备门面)"]
        S3ScenarioService["S3StorageScenarioService (场景化业务编排)"]
    end

    subgraph FacetLayer["ateng-boot-storage 门面与契约"]
        StorageTemplate["StorageTemplate"]
        PresignedModels["PresignedDownloadRequest / PresignedUploadRequest"]
        UrlModels["PresignedUrl / PublicUrl / ByteRange"]
    end

    subgraph DriverLayer["S3 核心驱动与治理引擎"]
        S3Driver["S3Driver (云原生 S3 协议驱动)"]
        AdaptiveStreamer["自适应流式分片缓冲 (Adaptive Multipart Streamer, <=5MB 内存)"]
        ConnectionManager["生产级连接池与超时治理 (ApacheHttpClient)"]
        BucketPolicyHandler["Bucket 探测与自愈建桶 (autoCreateBucket)"]
    end

    subgraph PhysicalEndpoints["目标对象存储服务"]
        RustFS["RustFS (自建高速 S3 存储)"]
        MinIO["MinIO / AWS S3 / 阿里云 OSS / 腾讯云 COS"]
    end

    ClientLayer --> StorageOperations
    StorageOperations --> StorageTemplate
    StorageTemplate --> S3Driver
    S3Driver --> AdaptiveStreamer
    S3Driver --> ConnectionManager
    S3Driver --> BucketPolicyHandler
    ConnectionManager --> RustFS
    ConnectionManager --> MinIO
```

### 1. 生产级连接池与强类型超时治理 (Connection Pool & Timeout Governance)
- 在 `S3StorageProperties` 中统领强类型时间（`java.time.Duration`）配置：
  - `connectTimeout`：HTTP 连接建立硬超时（默认 10s）；
  - `socketTimeout`：数据流读取等待超时（默认 30s）；
  - `apiCallTimeout`：单次 S3 API 调用总体硬超时（默认 60s）；
  - `maxConnections`：HTTP 连接池最大允许并发连接数（默认 50）；
  - `connectionAcquisitionTimeout`：从连接池获取空闲连接的最长等待租约（默认 10s）；
- 显式引入 `software.amazon.awssdk:apache-client`（optional 依赖，纳管于根 BOM），在 `S3Driver.createS3Client` 中以强类型建造者模式完成装配，彻底杜绝无超时网络悬挂。

### 2. 双阶自适应流式分片缓冲防 OOM (Adaptive In-Memory Multipart Streamer)
- 针对 `upload(path, inputStream, contentType, size)` 中 `size < 0`（未知流长）的高频动态生成场景：
- **零磁盘 IO、内存恒定 $\le 5\,\text{MB}$ 原语**：在内存中维持固定 5MB（S3 规范最小分片阈值）的有界步长缓冲区；
- 若流在 5MB 内读尽，自动回退为单次 `PutObject` 一步上传；若超过 5MB，自动激活 S3 原生 Multipart Upload，边读边切片上传，最后触发 `completeMultipartUpload`；
- 彻底废除 `readAllBytes()`，杜绝堆内存击穿，完全解耦宿主磁盘权限（K8s 只读容器友好）。

### 3. 公开桶永久直连链接与公共读授权 (PublicUrl & CannedAcl)
- 暴露 `getUrl(String path)`：针对公开存储桶（Public Bucket）或已挂载 CDN 域名的场景，生成永久直接访问 URL（无临时签名参数）；
  - 优先使用配置的 `domain`；未配置时根据 `pathStyle` 自适应输出（Path-Style: `{endpoint}/{bucket}/{path}`，Virtual-Host Style: `https://{bucket}.{endpointHost}/{path}`）；
- 上传契约扩充 `uploadPublic` 与 `cannedAcl` 支持，支持声明 `ObjectCannedACL.PUBLIC_READ`，实现公开资源的极速直链交付。

### 4. 企业级高阶 S3 能力对称完备性
- **字节范围读取 (Byte-Range Read)**：`download(String path, long startOffset, long length)`，直接基于 S3 `Range: bytes=M-N` 按需拉取部分流；
- **预签名下载响应头重写**：`getPresignedUrl(String path, Duration duration, String downloadFilename)` 与 `PresignedDownloadRequest`，指定 `response-content-disposition` 强制浏览器以友好中文名触发下载；
- **对象标签管理 (Object Tagging)**：`getObjectTags(path)`、`setObjectTags(path, tags)`、`deleteObjectTags(path)`，打通生命周期归档与费用审计；
- **存储分层与服务端加密**：支持指定 `StorageClass`（STANDARD, STANDARD_IA, GLACIER 等）与 `ServerSideEncryption`（AES256/KMS）；
- **存储桶初始化自愈**：`autoCreateBucket: false`（默认 false），开启时首次检测到 404 自动执行 `createBucket`。

### 5. 双模自适应集成测试架构 (Dual-Mode Integration Testing)
- 遵循 ADR-0028 规范，在 `ateng-boot-sample-storage` 建立双模测试沙箱：
  - 默认/CI 模式：使用 Mock 桩自洽秒级运行通过；
  - Local 真实模式（激活 `local` profile）：基于 `application-local.yml`（由 `application-local.example.yml` 模板衍生），直连真实 RustFS（`http://YOUR_S3_ENDPOINT:9000`）进行核心读写、预签名直传、分片合并与全真断言。

### 6. 全场景深度加固：跨源流式复移、事务感知协同、防覆盖上传与九道防线收敛 (Full-Scenario Hardening & Transaction Coordination)
- **跨存储源流式复制与迁移（`copyTo` / `moveTo`）**：
  - 在 `StorageOperations` / `StorageTemplate` 提供原生跨源复移契约，当目标源与当前源驱动相同时自动短路调用底层原生 `copy` / `move`（复用本地 NIO `ATOMIC_MOVE` 或 S3 零带宽 `CopyObject`）；
  - 当跨不同存储源时，通过 `try-with-resources` 流式桥接下载与上传，自动保留 `contentType`、`size` 与 `userMetadata`，`moveTo` 严格遵守“先写目标源成功、后删源对象”安全次序。
- **Spring 事务感知存储协同（`deleteAfterCommit` / `uploadWithRollbackDelete`）**：
  - 深度复用 `ateng-boot-core` 的 `TransactionUtil`，在注册时刻立即捕获绑定当前活动存储源的不可变句柄（`use(getCurrentSourceKey())`），防止 `@Storage` 切面退出后事务回调发生跨源误删；
  - `deleteAfterCommit` / `deleteBatchAfterCommit` 确保仅在数据库事务物理提交成功后才清理旧对象；`uploadWithRollbackDelete` / `registerRollbackDelete` 在数据库事务回滚时自动补偿清理刚上传的孤儿文件（无活跃事务时平滑降级）。
- **防覆盖条件上传（`uploadIfAbsent`）**：
  - 新增 `StorageResultCode.STORAGE_OBJECT_ALREADY_EXISTS (40024)`，结合门面层前置判存与驱动层原子冲突转译（Local `FileAlreadyExistsException`、S3 `412 PreconditionFailed`），防御电子合同与归档凭证被并发静默覆写。
- **本地多源预签名对称性与九道防线底座收敛**：
  - 拉齐 `LocalDriver.getPresignedUrl` 与 `LocalStorageDownloadController` 的多源 `source` 签名及 `StorageDriverFactory` 动态路由能力，并将本地预签名端点开关解耦为 `ateng.boot.storage.local.endpoint-enabled`（默认 `true`），支持 S3 + Local 混合多源拓扑；
  - `StorageContextHolder` 内建注册 `AsyncContextSnapshotProvider` 接入 Core 五维异步透传，并补齐 `executeWith` / `runWith` 编程式安全切源闭包；
  - `StorageChunkCleaner` 取缔 `Executors.newSingleThreadScheduledExecutor` 野线程，改为接入受管 `TaskScheduler` / `ThreadPoolTaskScheduler`；
  - `StorageSecurityUtil` 与 `LocalDriver` 收敛复用 Core `HmacUtil` 与 `StorageHashUtil.md5Hex`；`S3Driver.deleteBatch` 接入 Core `BatchSliceUtil` 按 1,000 条自动分批删除；新增 `ateng.boot.storage.max-chunk-size`（`DataSize`，默认 `100MB`）分片流上限防 OOM 守卫及 `StorageGuardProperties.disallowedExtensions` 自定义黑名单配置。

### 7. 演进注记：独立公网预签名终结点（`presignEndpoint`）与单文件精确字节长度锁定（`contentLength`） (2026-12-02)
关联工单：`atengk/ateng-boot#1200`。
- **独立公网预签名终结点与 `applyDomain` 跳过规则**：
  - `S3StorageProperties` 新增可选 `presignEndpoint`（为空时 100% 回退 `endpoint`）；`S3Driver.createS3Presigner` 对非空 `presignEndpoint` 执行 `trim()` 与严格绝对 `http`/`https` URI（非空 `scheme` 与 `host`）Fail-Fast 校验并转译为 `StorageException`，复用现有 `pathStyle`（暂不引入 `presignPathStyle`）。
  - **共存权衡**：只要配置了非空 `presignEndpoint`，三类预签名方法（`getPresignedUrl`、`getPresignedUploadUrl`、`getPresignedUploadPartUrl`）均直接输出 `S3Presigner` 原生签出的 URL 并**跳过 `applyDomain(..., this.domain)`**，避免同时配置公开桶 CDN `domain` 时字符串替换域名破坏 SigV4 `Host` 头签名引发 `SignatureDoesNotMatch (403)`；未配置 `presignEndpoint` 时 100% 保持原行为。
  - **职责正交与诊断**：`getUrl(path)` 永久公开直链严格保持 `domain → endpoint` 优先级，不回退使用 `presignEndpoint`；`S3Driver` 新增向后兼容全参构造重载持有 `presignEndpoint`，并在 `getDiagnostics()` 非空时仅回显该端点地址（不含凭据）。
- **单文件精确字节长度锁定（`contentLength`）与 `maxSizeBytes` 正交解耦**：
  - `PresignedUploadRequest` 新增独立可选包装字段 `Long contentLength`（`null` 表示不锁定），与表示上限配额（`<= N`）的 `maxSizeBytes` 严格分离，避免重演 `maxSizeBytes` 误签为精确 `Content-Length` 导致小文件 403 缺陷。
  - 签发期 Fail-Fast：`contentLength <= 0` 立即抛出 `StorageException`；同时传入 `maxSizeBytes > 0` 且 `contentLength > maxSizeBytes` 时立即抛出 `StorageException(STORAGE_SIZE_EXCEEDED)`。
  - `S3Driver#getPresignedUploadUrl` 在 `contentLength != null` 时写入 `PutObjectRequest.Builder#contentLength` 签入 AWS SigV4；本次范围收敛于单文件预签名直传，暂不扩展 `getPresignedUploadPartUrl` 分片签名方法签名（分片预签名自动享有 `presignEndpoint` 能力）。
- **`PresignedUrl.headers` 刻意不回显 `Content-Length` 与单入口防卫**：
  - 因 `Content-Length` 属于 W3C Fetch/XHR Forbidden Request-Header 且在 JDK `HttpClient` 中属于受限头，**`PresignedUrl.headers` 刻意不写入 `"Content-Length"`**，客户端按实际载荷发起 `PUT` 时由 HTTP 协议栈自动计算并发送；
  - 无条件拦截调用方在 `PresignedUploadRequest.headers` 中手工传入任意大小写的 `Content-Length`（Fail-Fast 抛出 `StorageException(OPERATION_FAILED)`），统一收口至强类型字段 `contentLength`，防止绕过边界校验、泄漏受限头或导致 Local/S3 行为割裂。

---

## 后果与权衡 (Consequences & Trade-offs)

### 正向收益 (Positive Consequences)
1. **生产连接绝对安全**：连接池最大连接数与 3 级强类型超时拦截，杜绝网络假死导致应用线程耗尽；
2. **内存极度安全**：双阶流式分片缓冲确保未知流长上传内存始终被限制在 5MB 以内；
3. **功能对标业界顶级**：Range 读取、公共直链、标签治理、冷热分层、服务端加密一应俱全；
4. **联调无缝且 CI 零污染**：兼顾本地 RustFS 真实实测与 GitHub Actions 100% 离线自洽。

### 妥协与规约 (Trade-offs & Constraints)
1. **LocalDriver 定位保持极简**：LocalDriver 维持基础开发与测试沙箱职责，不实现冷热分层或服务端加密等仅存在于云原生 S3 的特性。
2. **S3 分片最小尺寸约束**：除末片外，S3 分片上传要求每片不小于 5MB，自适应流式缓冲固定使用 5MB 步长。
