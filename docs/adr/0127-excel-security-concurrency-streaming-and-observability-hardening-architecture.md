# ADR-0127: Excel 安全防线、并发状态机、流式引擎与可观测性全面加固架构决策

- **状态**：`Accepted`
- **日期**：`2026-12-26`
- **关联模块**：`ateng-boot-excel` / `ateng-boot-samples/ateng-boot-sample-excel` / `ateng-boot-core` / `ateng-boot-i18n` / `ateng-boot-all`
- **前置演进**：[ADR-0023](./0023-streaming-excel-engine-and-data-security-architecture.md)、[ADR-0057](./0057-excel-multi-sheet-streaming-and-native-workbook-encryption-architecture.md)、[ADR-0093](./0093-excel-sample-multi-controller-and-production-hardening-architecture.md)

---

## 1. 背景与痛点

`ateng-boot-excel` 是 `ateng-boot-all` 六大核心底座中的最后一个关键 Starter（继 ADR-0122 `core`、ADR-0123 `web`、ADR-0124 `mybatis-plus`、ADR-0125 `redis`、ADR-0126 `satoken` 之后完成六大核心全面收官）。对照 Apache Fesod `2.1.0-incubating`（底层 Apache POI `5.5.1`、`commons-csv:1.14.1`）官方源码深度体检，暴露出以下生产级隐患与高频能力短板：

1. **自动装配与生命周期隐患**：
   - `AtengExcelAutoConfiguration` 中 Redis 条件配置仅判定 `async-export.redis.enabled=true` 而未判定总开关 `async-export.enabled=true`，导致在引入 Redis 且关闭异步导出时因依赖缺失 `ExportFileStorage` 导致容器启动崩溃；
   - `ExcelProperties` 缺少启动期参数合法性校验，非法超时、负容量、倒挂列宽或含 CRLF 的 Redis 前缀直到运行期才暴露；
   - `ExcelUtil`、`DictProviderHolder`、POI `ZipSecureFile`、Fesod `UrlImageConverter` 等静态全局状态缺少容器关闭时的归属权对称复位，在多上下文测试与热重载下易发生配置串扰。
2. **安全防线与加解密短板**：
   - `ExcelSecurityUtil.isEncryptedWorkbook` 仅检查 `FileMagic.OLE2`，将所有未加密普通 `.xls` 误判为加密文件并直接拒读；
   - 缺少 Apache POI `ZipSecureFile` 压缩炸弹防护治理、上传体积与工作表数量硬护栏，且读取入口存在先 `doReadSync()` 拉爆堆再判断 `maxSyncRows` 的后置检查缺陷；
   - `ExcelUtil.fill` 模板填充未挂载公式注入防御与敏感脱敏拦截器；公式防御未覆盖 `\n`、前导空白+触发符与可选 `|` DDE 变体；
   - `SmartImageConverter` 未复用 Core `NetUtil` 分级 SSRF 判定，存在 DNS Rebinding TOCTOU 风险、无域名白名单与图片魔数校验，且纯 Base64 字符串在 `allowLocalImageFile=false` 时被误判阻断；
   - `ExcelWebUtil` 存在未清洗危险下载文件名、`catch (Throwable)` 吞咽 `java.lang.Error`、`isClientAbortException` 无环引用保护以及先写响应头后校验入参的问题。
3. **样式、枚举、模板与校验缺陷**：
   - `ExcelThemeWriteHandler` 在斑马纹模式下覆写整格 `CellStyle`，破坏 `@NumberFormat`、`@DateTimeFormat` 与对齐设置；
   - `SmartAutoColumnWidthWriteHandler` 未按换行符取最长单行、且覆盖显式 `@ColumnWidth`；`WatermarkSheetWriteHandler` 硬编码 `/xl/media/image1.png` 在与 `@ExcelImage` 混用时路径错位；`DropdownSheetWriteHandler`/`ColumnLockSheetWriteHandler` 在动态列投影后列索引错位，且多级表头下 `PromptHeadWriteHandler` 与 `FailSplitRowWriteHandler` 存在偏移或覆盖；
   - 实现了 Core `IBaseEnum` 的枚举与标量 `@ExcelEnum`/`@ExcelDict` 字段仍需反复手工配置 `converter=`，且无法解析 Excel `NUMBER` 数字单元格；
   - `BatchValidationListener` 未覆盖 `onException` 捕获 `ExcelDataConvertException`，缺失分组校验（`validationGroups`）、跨列行级校验钩子（`RowValidator`）与合并单元格向下自动回填；`ExcelHeaderValidator` 未翻译 `{i18n:...}` 且 `LOOSE` 模式漏检重复表头；
   - 缺少一等公民流式 CSV 安全引擎、多命名列表 `FillWrapper` / 横向模板填充，以及报表三件套（冻结窗格、自动筛选、页脚动态汇总公式与打开强制重算）。
4. **异步导出状态机与可观测空白**：
   - 单机 `InMemoryAsyncExportTaskService` 使用无界 `ConcurrentHashMap` 与裸 `ThreadPoolExecutor`，存在 `futureMap.put` 竞态、终态被覆写、双重 `cancel()` 重复返回 `true` 及宿主机绝对路径外泄；
   - `RedisAsyncExportTaskService` 仅对租约超时使用 Lua CAS，其余状态流转无并发守卫、跨节点取消无法中断正在执行的工作线程、队列满在 Redis 残留孤儿键、拷贝型 OSS 存储泄露本地暂存 `.tmp` 文件、`cleanExpiredTasks` 全量 `rangeByScore + delete` 存在阻塞风险；
   - 异步导出执行器无法直接拿到 `taskId` 与取消信号，导致业务代码被迫使用 `AtomicReference + Thread.sleep` 忙等；且缺乏多租户/操作人属主隔离与可选低基数 Micrometer 指标。

---

## 2. 核心决策与落地设计

### 2.1 启动期强校验、条件装配防呆与多上下文归属权生命周期
- **`ExcelProperties` 实现纯 Spring `Validator`**：校验批次大小、同步行数、列宽区间、分表行数上限、ZipBomb 参数、上传与加密阈值、CSV 字符集与分隔符、线程池边界、LRU 容量及 Redis 键前缀防 CRLF，零额外依赖实现启动期 Fail-Fast。
- **修复异步条件装配崩溃**：Redis 异步导出配置显式叠加 `@ConditionalOnProperty(prefix = "ateng.boot.excel.async-export", name = "enabled", havingValue = "true", matchIfMissing = true)`，彻底解决禁用异步导出时的启动异常。
- **`ExcelStaticFacadesLifecycle (DisposableBean)`**：启动期统一桥接 `ExcelUtil`、POI `ZipSecureFile`、Fesod `UrlImageConverter`（仅桥接精确主机白名单，绝不放宽 Fesod Fail-Closed 语义）与 `ExcelMetricsRecorder.Holder`；销毁期基于对象实例归属权（`expectedOwner`）对称复位，确保多 Spring 上下文重叠运行零串扰。

### 2.2 纵深安全防线与加解密双路径
- **精确 OLE2 加密嗅探**：`ExcelSecurityUtil.inspectPoifsEncryption` 精确区分 OOXML 加密容器（`EncryptionInfo` / `EncryptedPackage`）、BIFF8 `.xls` 加密流（扫描 `Workbook`/`Book` 流头 `FilePassRecord` `0x002F`）与普通未加密 `.xls`，彻底根除未加密 `.xls` 误判拒读。
- **阈值双路径与确定性清理**：加解密按 `security.crypto-temp-threshold`（默认 `2MB`）自动分流——小文件走堆内零磁盘 IO 快路径（返回 `CloseableByteArrayInputStream` 严格遵守关闭钩子契约），大文件自动溢写受管临时目录并在 `finally` 确定性销毁；读取入口内置 `SizeBoundedInputStream` 上传体积护栏、`validateSheetCount` 工作表上限、`ZipSecureFile` 压缩炸弹防线与统一异常转译（`translateReadException`）。
- **CWE-1236 全路径公式防护**：扩展识别 `\n`、任意前导空白+触发符与可选管道符 `|`（`formula-protection-pipe-char`），保持幂等防二次转译；默认在 `ExcelUtil.fill` / `fillMulti` / `fillHorizontal` 模板填充与 `ExcelCsvEngine` 中统一启用公式防注入与 `@ExcelSensitive` 脱敏。
- **SSRF IP Pinning 与图片安全**：`SmartImageConverter` 切换复用 Core `NetUtil.isInternalOrReservedAddress`；HTTP 通过 `Host` 头、HTTPS 通过定制 `PinnedAddressSslSocketFactory`（保留原生 TLS SNI 与主机名校验）实现真 IP Pinning 根除 DNS Rebinding TOCTOU；强制 `Proxy.NO_PROXY`、支持 `allowed-image-domains`（精确域名与 `*.domain`）、开启图片魔数头校验（PNG/JPEG/GIF/BMP/WebP），将纯 Base64 识别前置于本地文件开关之前，并支持 `fail-on-image-error` 严格模式。
- **`ExcelWebUtil` 边界加固**：复用 Core `FileUtil.cleanFilename` 清洗下载文件名防路径穿越与 CRLF；`isClientAbortException` 增加 `IdentityHashMap` 环引用与 32 层深度防卫；严禁吞咽 `java.lang.Error`；所有 `HttpServletResponse` 门面前置校验入参再写响应头。

### 2.3 样式无损、零样板枚举字典、投影对齐与报表三件套
- **样式与渲染保真**：`ExcelThemeWriteHandler` 基于 `(Workbook, baseStyleIndex)` 克隆缓存斑马纹样式，100% 保留 `@NumberFormat`、`@DateTimeFormat` 与对齐；`SmartAutoColumnWidthWriteHandler` 按换行分段取最大行宽并尊重显式 `@ColumnWidth`；`WatermarkSheetWriteHandler` 读取 `XSSFWorkbook#getAllPictures()` 真实 `PackagePartName` 彻底解决混图错位，支持角度自定义与跨 OS CJK 字体探测；`PromptHeadWriteHandler` 仅挂末级叶子表头行并先清旧批注。
- **动态列投影对齐与元数据 `ClassValue` 化**：`ExcelColumnMetadataResolver`、`EnumMappingCache` 与核心处理器统一迁至 `ClassValue`（不阻止类卸载）；`DropdownSheetWriteHandler`（修复 `.xls` 反转箭头标志、支持 `@ExcelDropdown(enumClass)` 与多级表头起始行自动偏移）与 `ColumnLockSheetWriteHandler`（不覆盖已有保护密码）按 `WriteSheetHolder.headMap` 精准对齐投影后的列索引。
- **零样板 `IBaseEnum` 与标量自动转换**：`EnumMappingCache` 增加 Core `IBaseEnum` 零反射快路径，`ExcelEnumConverter` / `ExcelDictConverter` 兼容 `STRING`/`NUMBER`/`BOOLEAN` 单元格；新增 `AutoEnumDictDelegatingConverter`，实体含标注 `@ExcelEnum`/`@ExcelDict` 的标量字段时按需自动装配，免手工声明 `converter=`。
- **高频报表增强与模板填充升级**：`ExcelBuilder` 新增 `freezePane`（`FreezePaneSheetWriteHandler`）、`autoFilter`（`AutoFilterSheetWriteHandler`）、`summaryLabel`/`summaryFormula`/`summaryValue`（`SummaryRowWriteHandler` + `SummaryAggregationType`）与 `ForceFormulaRecalcWorkbookWriteHandler`（`workbook.setForceFormulaRecalculation(true)`）；`ExcelUtil` / `ExcelWebUtil` 扩展 `fillMulti`（基于 Fesod `FillWrapper` 多命名列表联合填充）与 `fillHorizontal` 横向填充。

### 2.4 读写引擎升级、校验管线与一等公民 CSV 引擎
- **流式有界同步读与校验管线**：`ExcelUtil.read` 彻底替换 `doReadSync()` 为流式有界监听器，超过 `maxSyncRows` 实时中断并计安全指标；`ExcelHeaderValidationException` 改为继承 `ExcelValidationException`；`ExcelHeaderValidator` 支持 `{i18n:...}` 翻译与 `LOOSE` 模式重复表头检测；`BatchValidationListener` 复用 Core `ValidatorUtil.getValidator()`，新增 `validationGroups`、自定义 `RowValidator<T>`、`onException` 捕获 `ExcelDataConvertException`（默认开启）、以及同步有界模式专属的 `autoFillMergedRegion` 合并单元格向下回填（流式模式前置 Fail-Fast）；`ExcelFeedbackUtil` 支持密码解密与同密码再加密；`StreamingFailSplitWriter` 支持 opt-in `includeNullRowData(true)`；`StreamingPageExportTemplate` 增加停滞游标防死循环与 31 字符安全表名清洗（`SheetNameFormatter.sanitize`）。
- **零新依赖一等公民 CSV 引擎 (`ExcelCsvEngine`)**：基于 Fesod 传递引入的 `commons-csv:1.14.1` 构建，完整复用 `@ExcelProperty`/`@ExcelSensitive`/`@ExcelEnum`/`@ExcelDict`/`IBaseEnum`/`{i18n:...}`/`@DateTimeFormat`/`@NumberFormat` 与 `BatchValidationListener`；默认 UTF-8 + BOM 防 Excel 乱码、支持自定义字符集与分隔符、内置 CWE-1236 公式防注入与读取对称反转译、提供 `CsvStreamWriter` 分批流式写出及 `ExcelUtil.*Csv` / `ExcelWebUtil.*Csv*` 完整对称门面。

### 2.5 异步导出中心重构与低基数可观测性
- **上下文感知执行与受管底座**：新增 `ExportTaskContext` 与 `ContextualExportTaskExecutor`，调用方直接在回调中访问 `ctx.getTaskId()`、`ctx.updateProgress(pct)`、`ctx.isCancelled()`/`ctx.checkCancelled()`，彻底消除 `AtomicReference + Thread.sleep` 忙等；统一基于 Core `AsyncExecutorFactory` 构建平台/虚拟线程自适应执行器与调度器，自动透传四维上下文。
- **相对存储键与属主隔离**：`LocalFileSystemStorage` 改按 `yyyy/MM/dd/<taskId>.xlsx` 落盘并返回相对 `storageKey`（严禁暴露宿主机绝对路径）；新增 `AsyncOwnerIsolation`（`NONE` / `TENANT` / `USER_AND_TENANT`），开启后对跨租户/跨用户/匿名访问实施 Fail-Closed `403 FORBIDDEN` 阻断。
- **单机有界 LRU 与 Redis 全状态机 Lua CAS**：
  - `InMemoryAsyncExportTaskService` 底层迁移 Core `ConcurrentLruCache`（上限 `max-memory-tasks`，默认 `10,000`，容量淘汰自动删盘），配合任务级 `ReentrantLock` 彻底消除 `futureMap` 竞态与终态覆写；
  - `RedisAsyncExportTaskService` 将全状态跃迁收敛至统一 3 参数原子 Lua CAS 脚本（`PENDING -> PROCESSING -> SUCCESS/FAILED`、`PENDING|PROCESSING -> CANCELLED`、进度/心跳续租与租约超时自恢复）；心跳探测到跨节点取消后立即中断本机工作线程；队列满拒绝自动 `UNLINK` 清理预写键杜绝孤儿 Key；`finally` 确定性清理本地暂存 `.tmp` 兼容移动型与拷贝型存储；`cleanExpiredTasks` 按 `cleanup-batch-size` 分批 `ZRANGEBYSCORE LIMIT` + 优先 `UNLINK` 非阻塞回收。
- **可选低基数 Micrometer 指标**：`pom.xml` 可选引入 `micrometer-core`（`<optional>true</optional>`），通过 `ExcelMetricsConfiguration` 条件装配 `ExcelMetrics` 上报 5 项低基数核心指标（`ateng.excel.operation.duration`、`ateng.excel.rows.total`、`ateng.excel.validation.events.total`、`ateng.excel.security.blocked.total`、`ateng.excel.async.tasks.total`），无 Micrometer 环境平滑降级为 `NOOP`。

---

## 3. 后果与权衡

### 正向收益
1. **零新增强制依赖**：完整复用 Core 与 Fesod 传递栈（`commons-csv`、`POI 5.5.1`），仅新增可选 `micrometer-core`，继续严守“零臃肿”红线。
2. **安全与并发防线全闭环**：补齐未加密 `.xls` 误杀、ZipBomb、SSRF DNS Rebinding、模板公式注入、异步跨节点取消、宿主机路径外泄与越权查询等全部高危隐患。
3. **验证充分完备**：`ateng-boot-excel` 242 项单测、离线 `sample-excel` 57 项、真机物理 Redis `local` 模式 61 项（含 Lua 5.1 原子 CAS、跨节点取消心跳中断、租约自恢复与分批 `UNLINK`）、`i18n` 15 项、`sample-i18n` 6 项及 `sample-smoke-test` 4 项全部 100% 通过。

### 权衡与向后兼容说明
- `async-export.owner-isolation` 默认为 `NONE` 以保持单机与存量无租户工程 100% 向后兼容；生产多租户系统推荐显式设为 `TENANT` 或 `USER_AND_TENANT`。
- `security.formula-protection-pipe-char` 默认为 `false` 避免误转译业务常规竖线分隔文本，金融/政务高敏场景可按需开启。
- `LocalFileSystemStorage` 默认产出相对 `storageKey`，同时解析路径时仍兼容历史绝对路径（前提是严格位于 `basePath` 沙箱内），保障灰度升级平滑过渡。
- `StreamingFailSplitWriter.includeNullRowData` 默认为 `false` 保持既有跳过语义，需要回写类型转换失败空行时显式链式开启 `.includeNullRowData(true)`。
