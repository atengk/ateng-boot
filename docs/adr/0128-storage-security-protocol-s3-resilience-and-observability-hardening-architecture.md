# ADR-0128: Storage 安全防线、预签名协议、S3 生产韧性与可观测性全面加固架构决策

- **状态**：`Accepted`
- **日期**：`2026-12-26`
- **关联模块**：`ateng-boot-storage` / `ateng-boot-observability` / `ateng-boot-samples/ateng-boot-sample-storage` / `ateng-boot-core`
- **前置演进**：[ADR-0030](./0030-storage-module-architecture.md)、[ADR-0061](./0061-cloud-native-s3-production-hardening-and-connection-governance-architecture.md)

---

## 1. 背景与痛点

`ateng-boot-storage` 是全框架承担企业级多源对象存储、大文件分片与端侧预签名直传的核心基础设施底座。围绕安全防线、预签名协议、Local/S3 驱动韧性、多源生命周期与可观测性开展全量源码深度体检后，暴露出以下生产隐患与能力缺口：

1. **安全防线存在多处可绕过缺口**：
   - `LocalDriver.resolveAndVerify` 仅执行 `normalize().startsWith(basePath)` 字符串词法前缀校验，未解析符号链接真实目标路径（`toRealPath()`），存在符号链接目录逃逸风险；路径归一化未过滤 ASCII 控制字符（`\r`/`\n`/`\t`）与 Windows 保留设备名（`CON`/`NUL`/`COM1` 等）；
   - `StorageGuard` 对未知流长（`size < 0`）仅前置校验声明大小而无运行时字节计数熔断；未防御含 `<script>`/`on*`/`javascript:`/`foreignObject` 的主动恶意 SVG XSS 载荷；魔数覆盖缺少现代常见格式（`HEIC`/`AVIF`/`MOV`/`RAR`/`ICO`/`TIFF`/`FLAC`/`OGG`/`MKV`/`MACH_O`）与高危 Webshell 后缀（`.jsp`/`.php`/`.aspx`/`.war`/`.class`/`.hta`）；分片合并（`completeChunkedUpload`）完全绕过魔数与体积复核；
   - `StorageTemplate.downloadAsZip` 未拦截条目名 `..`/绝对路径 Zip Slip 风险，且在验证全部文件存在前已向 `HttpServletResponse` 提前写入 `Content-Type` / `Content-Disposition` 导致报错响应头污染；
   - `LocalStorageUploadController` 未强制叠加全局 `guard.max-file-size`，未校验 `PresignedUploadRequest.headers`（`signedHeaders`）且覆盖写异常时可能删毁既有合法线上文件，同时写入成功未发布 `StorageUploadedEvent`。
2. **协议语义与驱动韧性隐患**：
   - `LocalStorageDownloadController` 缺少 `HEAD` 支持、`X-Content-Type-Options: nosniff`、`Accept-Ranges: bytes`、`ETag`/`Last-Modified`、`If-None-Match` 304 协商与 HTTP Range 206/416 断点续传，且非法 `contentType` 触发 500 而非 400；
   - `LocalDriver` 缺少 `.tmp` 原子替换落盘、扩展元数据/标签仅驻留易失无界 `ConcurrentHashMap`（重启即丢且大对象量引发堆泄漏）、`list()` 对大文件逐个同步算 MD5 导致 CPU/IO 风暴、分片合并无会话级并发锁且未校验会话目标路径绑定；
   - `S3Driver` 在同路径 `move(p, p)` 时先复制再执行 `delete(p)` 导致线上对象自删灾难；`deleteBatch` 未检查 `DeleteObjectsResponse.errors()` 吞咽局部权限拒绝；`copy()` 受 S3 单请求 5GB 协议上限限制；`uploadChunk(size < 0)` 使用 `readAllBytes()` 拉爆堆内存；`initiateChunkedUpload` 丢弃默认 `storageClass`/`SSE`/`kmsKeyId`；缺少 STS `sessionToken`、SSE-KMS `kmsKeyId`、`chunkedEncodingEnabled`/`checksumValidationEnabled` 兼容开关及 `S3ClientCustomizer`/`S3PresignerCustomizer` SPI；各分页循环缺少游标停滞防死循环熔断；`S3ChunkTokenUtil` 依赖 `::` 裸分隔符存在路径拆段碰撞风险；403 `AccessDenied`、`NoSuchUpload`、`EntityTooSmall` 未精准细分转译；
   - `AtengStorageAutoConfiguration` 在单源 `type=s3` 模式下与 `StorageDriverFactory` 重复构建两套 `S3Client`/`S3Presigner` 连接池，且 `S3Driver.close()` 无所有权区分，可能越权关闭 Spring 注入的共享客户端 Bean；
   - `StorageChunkCleaner` / `StorageLifecycleCleaner` 降级分支直接创建野线程 `Executors.newSingleThreadScheduledExecutor()`，违反受管线程池约束且 `StorageChunkCleaner` 缺少 `ReentrantLock` 防重入与分布式锁协同。
3. **高频企业能力与可观测性空白**：
   - 缺少海量目录真游标分页（`listCursor` / `forEachObject`）与全量 `list()` 保护护栏（`max-list-keys`）；
   - 缺少断点续传已传分片查询（`listUploadedChunks`）、单遍流式上传完整性哈希校验（`expectedHash` -> `40021`）、对象级 `StorageUploadRequest`（含单 RTT 原生 `tags`）及零样板 `downloadTo(OutputStream/Path)` / `downloadToResponse`；
   - 缺少横切 `StorageInterceptor` SPI、纯 Spring 原生 `Validator` 配置启动期校验、可选低基数 Micrometer 指标（`StorageMetrics`）及健康探针 URL 内嵌账密/Authorization/SigV4 全量脱敏与独立模式防刷缓存。

---

## 2. 核心决策与落地设计

### 2.1 纵深安全防线、预签名协议对称与非破坏写入
- **路径与文件系统防卫**：`StorageSecurityUtil.normalizePath` 拦截 ASCII 控制字符与 Windows 保留设备名，新增 RFC 3986 分段编码 `encodeUrlPath`（保留 `/`），扩容 Webshell 高危扩展名与 MIME 表；`LocalDriver.resolveAndVerify` 统一收敛复用 Core `FileUtil.resolveSafePath`，基于 `toRealPath()` 彻底阻断符号链接逃逸与悬空符号链接（Fail-Closed）。
- **`StorageGuard` 全链路防绕过**：扩展 10 种现代二进制魔数（`HEIC`/`AVIF`/`MOV`/`RAR`/`ICO`/`TIFF`/`FLAC`/`OGG`/`MKV`/`MACH_O`）并收紧 SVG 嗅探边界；新增 `block-active-svg`（默认 `true`）与 `max-svg-inspect-size`（默认 `2MB`，超限 Fail-Closed）主动恶意 SVG 扫描；对 `size < 0` 未知流引入运行时 `BoundedSizeInputStream` 实时超限熔断（`40020`）；新增 `inspect-chunked-complete`（默认 `true`）在分片合并提交前（Local）或合并后（S3 失败自动删档）执行体积/魔数/SVG 安全复核。
- **预签名协议与内置端点加固**：
  - `PresignedUploadRequest.headers` 在 Local 驱动通过规范化 `signedHeaders` 纳入 HMAC-SHA256 签名载荷，空头集合与 V1 载荷字节级一致保持零破坏升级；`max-presign-duration`（默认 `7d`）在模板门面统一强制校验；`PresignedDownloadRequest`/`PresignedUploadRequest.source` 在未绑定模板自动路由至对应驱动，与显式 `use(...)` 冲突时 Fail-Fast；
  - `LocalStorageUploadController` 叠加全局 `guard.max-file-size`、通过 `LocalDriver.createStagingTempFile`/`commitStagingFile` 执行同盘 `.tmp` 非破坏暂存与原子替换（异常绝不破坏旧对象），精准映射 HTTP `400`/`403`/`410`/`413`/`415`/`500` 状态码，并在落盘成功后联动 `StorageInterceptor` 与 `StorageUploadedEvent`；
  - `LocalStorageDownloadController` 支持 `GET`/`HEAD`、强制 `X-Content-Type-Options: nosniff`、`Accept-Ranges: bytes`、`ETag`/`Last-Modified`、`If-None-Match` 304、Range `206`/`416` 及非法 `MediaType` 400 防呆；
  - `downloadAsZip` 增加 Zip Slip 路径校验、CRLF 清洗与全量前置验存，杜绝异常响应头污染；`StorageResource` 写异常标记 `aborted=true` 禁止 `close()` 提交半写脏文件，并严格区分 `OBJECT_NOT_FOUND -> FileNotFoundException` 与其他错误。

### 2.2 LocalDriver 持久化与并发治理、S3Driver 云原生生产韧性
- **`LocalDriver` 工程化升级**：
  - 所有写入（普通上传、复制、分片落盘与合并）统一采用同目录 `.tmp` 临时文件 + `ATOMIC_MOVE`（不支持跨卷时降级 `REPLACE_EXISTING`）原子替换；
  - 新增 `.meta/<sha256(path)>.json` Sidecar 持久化（`metadata-persistence-enabled=true`）与 Core `ConcurrentLruCache` 有界内存缓存（`metadata-cache-max-size=10000`）+ 分段 `ReentrantLock` 并发保护；损坏 JSON 降级为 WARN 绝不阻断读写；孤儿 `.meta/` 支持惰性与周期回收；`list()`/`listCursor()` 按 `list-etag-max-file-size`（默认 `4MB`）跳过超大冷文件即时 MD5 重算；
  - 分片会话写入 `.session.json` 绑定目标路径并由 `chunkMergeLocks` 分段 `ReentrantLock` 互斥保护并发合并，超时清理忽略内部隐藏元文件仅以会话目录及实际分片活跃时间为准；`copy()` 对称复制 `tags` 与 `userMetadata`，同路径 `copy(p,p)`/`move(p,p)` 安全短路。
- **`S3Driver` 云原生生产韧性升级**：
  - 新增 `ownsClient`/`ownsPresigner` 连接池生命周期所有权标志，单源 `type=s3` 在 `AtengStorageAutoConfiguration` 直接复用容器 `S3Client`/`S3Presigner` 彻底消除重复连接池与误关外部 Bean；
  - 新增 STS `sessionToken`（`AwsSessionCredentials`）、SSE-KMS `kmsKeyId`、`chunkedEncodingEnabled`/`checksumValidationEnabled`、ApacheHttpClient `connectionMaxIdleTime`（`60s`）/`connectionTimeToLive`（`5m`）/`tcpKeepAlive`（`true`）、`multipartPartSize`（`5MB`）、`multipartCopyThreshold`（`5GB`）/`multipartCopyPartSize`（`100MB`）及 `S3ClientCustomizer`/`S3PresignerCustomizer` SPI；启动期校验 HTTP/HTTPS endpoint URI 合法性；
  - 修复同路径 `copy(p,p)`/`move(p,p)` 防自删；超过 `multipartCopyThreshold` 自动升阶为服务端 `UploadPartCopy` Multipart Copy；`deleteBatch` 严查 `DeleteObjectsResponse.errors()`（遇 `AccessDenied` 抛 `STORAGE_ACCESS_DENIED 40025`）；未知流长分片（`size < 0`）超过 `4MB` 自动溢写受管临时文件（`RequestBody.fromFile`）并在 `finally` 确定性清理；`initiateChunkedUpload` 自动继承默认 `storageClass`/`SSE`/`kmsKeyId` 并支持元数据重载；`abortChunkedUpload` 遇 404/`NoSuchUpload` 天然幂等；`StorageUploadRequest` 单 RTT 原生下发 `PutObjectRequest.tagging(...)`；全部分页循环植入停滞游标检测防死循环；`S3ChunkTokenUtil` 默认签发 V2 Base64URL 分段编码免疫 `::` 碰撞并 100% 向下兼容 V1 解码；精准细分错误码（`NoSuchUpload -> 40022`、`EntityTooSmall/InvalidPart -> 40013`、`403 AccessDenied -> 40025`）。

### 2.3 对称门面扩展、横切拦截、配置强校验与低基数可观测闭环
- **高频企业门面与对称工厂**：`StorageDriver`/`StorageOperations`/`StorageTemplate` 新增向后兼容方法：`upload(StorageUploadRequest)`（支持单遍流式 `HashingInputStream` `expectedHash` 完整性校验，不匹配抛 `40021` 且 Local 不破坏旧档 / S3 自动清理脏档）、`listCursor`、`forEachObject`、`listUploadedChunks`、`initiateChunkedUpload(path, contentType, userMetadata, publicRead)`、`downloadTo(OutputStream/Path)` 与 `downloadToResponse`；全量 `list()` 挂载 `max-list-keys`（默认 `10000`）护栏；`StorageDriverFactory` 补齐对称 `unregisterDriver(sourceKey)` 并在覆盖注册时优雅关闭旧驱动。
- **切面、上下文与受管守护**：`StorageAspect` 升级 `AopUtils.getMostSpecificMethod` + `AnnotatedElementUtils.findMergedAnnotation` 完整支持组合元注解（`@AliasFor`），并配套 `@Role(ROLE_INFRASTRUCTURE)` 静态 `storageInterfaceAnnotationAdvisor` 补齐 JDK 动态代理下仅标注于接口契约的切源场景且零双重拦截；`StorageContextHolder.wrap*` 引入继承自 Core `AsyncContext.Wrapped*` 的幂等标记并在已注册 `StorageAsyncContextSnapshotProvider` 时直接委派单次五维快照捕获；`StorageChunkCleaner` 与 `StorageLifecycleCleaner` 降级调度器全部迁移至 Core `AsyncExecutorFactory.createScheduledExecutor`，前者补齐 `ReentrantLock`、可选 `StorageLifecycleLockProvider` 分布式锁协同、`VirtualMachineError` 穿透与清理指标埋点。
- **纯 Spring 原生配置校验、拦截器 SPI、低基数指标与双探针加固**：
  - `StorageProperties` 实现 `org.springframework.validation.Validator`（零额外 Bean Validation 依赖），严格仅校验活跃存储源配置（纯 Local 模式不校验未启用的 S3 字段）；
  - 新增 `StorageInterceptor` SPI（`@Order` 排序、前置 Fail-Fast、后置 Fail-Safe）覆盖 `StorageTemplate` 与本地预签名端点；
  - `pom.xml` 可选引入 `micrometer-core`，新增 `StorageMetricsConfiguration` 与 `StorageMetrics` 上报 4 项严格低基数核心指标（`ateng.storage.operation.duration`、`ateng.storage.bytes.total`、`ateng.storage.security.blocked.total`、`ateng.storage.cleanup.objects.total`），无 Micrometer 环境零开销回退 `NOOP`；
  - 同步加固 `ateng-boot-storage` 与 `ateng-boot-observability` 两处 `StorageHealthIndicator`，新增 URL 内嵌账密、`Authorization`、`X-Amz-Signature`/`X-Amz-Credential`/`X-Amz-Security-Token` 与 `sessionToken` 全量脱敏、放行 `VirtualMachineError`，并为独立模式探针新增可选 `ateng.boot.storage.health.cache-ttl`（默认 `0s`）防刷缓存。

---

## 3. 后果与权衡

### 正向收益
1. **安全与协议闭环**：系统性消除符号链接逃逸、主动恶意 SVG XSS、未知长流与分片安全绕过、Local 预签名覆盖毁档、S3 同路径自删、批量删错吞咽、>5GB 复制上限与游标死循环等全部生产级隐患。
2. **零新增必选依赖与虚拟线程合规**：严格收敛 Core 原语（`FileUtil.resolveSafePath`、`ConcurrentLruCache`、`AsyncExecutorFactory`），仅引入 `<optional>true</optional>` 的 `micrometer-core`，全链路并发控制采用 `ReentrantLock` 兼容 JDK 21+ 虚拟线程。
3. **双模真实验证全绿**：`ateng-boot-storage` 306 项单测、`ateng-boot-observability` 176 项单测、离线 `ateng-boot-sample-storage` 44 项（含 `StorageLifecycleCleaner` 全链路闭环）、`ateng-boot-sample-smoke-test` 4 项以及 `local` Profile 直连真实物理 RustFS 的 13 项端到端测试（覆盖单 RTT 标签、SHA-256 校验、防覆盖、游标分页、分片清单与幂等中止）全部 100% 通过。

### 权衡与向后兼容说明
- `LocalDriver` `.meta/` Sidecar 持久化与 `StorageGuard` 主动 SVG 拦截/分片复核默认随主开关协同开启，但保持既有无参数/旧签名构造函数与 `StorageDriver`/`StorageOperations` `default` 方法 100% 源码及二进制向后兼容。
- `ateng.boot.storage.health.cache-ttl` 默认保持 `0s`（实时探测），避免破坏既有单元测试与强实时探测预期，高频 K8s 探活集群可按需配置如 `10s`~`30s`。
- `S3ChunkTokenUtil` 签发切换为 V2 编码但同步保留 V1 验签解码路径，确保多节点滚动升级期间存量分片会话零中断。
