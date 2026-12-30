# ateng-boot-excel 基础设施 Starter

> 基于新一代 Apache Fesod (Incubating) 流式电子表格引擎打造，提供极致内存防爆（OOM 防御）、Web 安全防乱码下载、强类型同步读取与分批流式消费等企业级基础设施能力。

---

## 0. 特性与公共 API 全景速查矩阵

| 特性分类 | 特性名称 | 核心门面 / 注解 / SPI | 关键配置项 (`ateng.boot.excel.*`) | 关键 API 签名 / 核心行为 | 锚定验证源头 (*Test / Sample) |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **基础运维** | 自动装配、启动期强校验与生命周期 | `ExcelProperties`<br>`AtengExcelAutoConfiguration`<br>`ExcelStaticFacadesLifecycle` | `enabled`<br>`default-batch-size`<br>`max-sync-rows`<br>`temp-dir` | 纯 Spring `Validator` 启动期零外部依赖 Fail-Fast 校验全部配置；`ExcelStaticFacadesLifecycle`（`DisposableBean`）在多 Context/关闭时按归属安全复位静态门面；支持 `async-export.enabled=false` + Redis 场景无异常降级 | `AtengExcelAutoConfigurationTest`<br>`ExcelPropertiesValidatorTest`<br>`ExcelAsyncAndObservabilityHardeningTest` |
| **核心导出** | 强类型流式导出与元数据缓存 | `ExcelUtil`<br>`ExcelColumnMetadataResolver` | - | `export(out, list, clazz)` / `export(out, sheetName, list, clazz)`：流式写出并自适应释放底层流与临时资源；`ExcelColumnMetadataResolver.resolve(clazz)` 基于 `ClassValue` 类卸载安全缓存统一对齐实体列序（含父子类同名字段遮蔽、`@ExcelIgnore`、`@ExcelIgnoreUnannotated`、乱序 `index`） | `ExcelUtilTest`<br>`ExcelHardeningSlice1Test`<br>`ExcelRowTrackingAndErrorFactoryTest`<br>`EmployeeRosterController` |
| **动态列裁剪** | 强类型 VO 动态列投影与紧凑裁剪 | `ExcelUtil.export`<br>`ExcelUtil.resolveProjectedColumns` | - | `export(out, sheetName, list, clazz, includeColumns, excludeColumns)`：支持白名单包含与黑名单排除模式，自适应紧凑无缝排列；同步自动重映射 `@ExcelDropdown` 与 `@ExcelColumnLock` 物理列索引 | `ExcelColumnProjectionTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **Web 门面** | Web `ResponseEntity`、CSV 响应与断连防卫 | `ExcelWebUtil` | - | 一等公民对称提供 `toResponseEntity*` 与 `export*` 系列（实体/动态/模板/失败行/加解密错误反馈/`fill`/`fillMulti`/流式分页与游标/暗水印）及全套 CSV 门面（`toCsvResponseEntity*` / `exportCsv` / `prepareCsvWebResponse` / `createCsvDownloadHeaders`）；复用 Core `FileUtil.cleanFilename`、`java.lang.Error` 直通透传、防环路 `isClientAbortException`、写头前参数预检与 RFC 5987 / 6266 防乱码 | `ExcelWebUtilTest`<br>`ExcelSecurityHardeningTest`<br>`EmployeeRosterController`<br>`OnboardingImportController`<br>`WorkbookReportController`<br>`PayrollSecurityController`<br>`OrderStreamingController` |
| **一等公民 CSV** | RFC 4180 流式安全 CSV 读写引擎 | `ExcelCsvEngine`<br>`ExcelUtil.*Csv*`<br>`ExcelWebUtil.*Csv*` | `csv.charset`<br>`csv.with-bom`<br>`csv.delimiter`<br>`csv.formula-protection-enabled` | 基于 Apache Commons CSV 提供的强类型与动态表头 CSV 读写（`exportCsv`/`openCsvWriter`/`exportDynamicCsv`/`readCsv`/`readCsvWithValidation`/`readCsvWithResult`/`readCsvBatch`/`readCsvBatchWithValidation`）；默认 UTF-8 + BOM 防 Windows Excel 中文乱码、公式防注入与对称反转译、`@ExcelSensitive` 脱敏、枚举/字典、`{i18n:...}` 表头、JSR-303 + 转换异常 + `RowValidator` 全闭环 | `ExcelValidationCsvFillHardeningTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **核心读取** | 同步全量与流式分批读取 | `ExcelUtil` | `default-batch-size`<br>`max-sync-rows` | `read(in, clazz)`（改用有界流式监听器在超 `maxSyncRows` 瞬间 Fail-Fast 阻断防 OOM）；`readBatch(in, clazz, batchSize, consumer)`（分批回调并即刻清空引用）；均内置压缩炸弹/上传大小/Sheet 上限防卫并支持 `password` 透明解密重载 | `ExcelUtilTest`<br>`ExcelSecurityHardeningTest`<br>`SampleExcelIntegrationTest` |
| **多表流式读取** | 异构多工作表校验读取构建器 | `ExcelReaderBuilder`<br>`ExcelMultiSheetResult`<br>`ExcelUtil.reader` | `default-batch-size`<br>`max-sync-rows`<br>`validation.header-strategy`<br>`validation.max-error-rows` | `ExcelUtil.reader(in, [password]).validate().validationGroups(...).captureConvertException(true).autoFillMergedRegion(true).sheetWithRowValidator(idx, Class, validator).read()`：按 Sheet 绑定独立 VO 与每 Sheet 专属校验策略；聚合模式保留 1-based 物理行号视图并全模式兼容回填 `ExcelRowAware`；默认全局 `maxTotalRows` 上限 `200,000` 行 | `ExcelReaderBuilderTest`<br>`ExcelValidationCsvFillHardeningTest`<br>`WorkbookReportController`<br>`OnboardingImportController`<br>`SampleExcelIntegrationTest` |
| **数据校验** | JSR-303 分组校验、转换异常捕获、自定义行校验器与流式取消 | `ExcelUtil`<br>`BatchValidationListener`<br>`RowValidator<T>`<br>`ExcelReadResult`<br>`ExcelReadProgress`<br>`ExcelRowData`<br>`ExcelRowAware`<br>`ExcelErrorRow`<br>`ExcelCancelledException` | `default-batch-size`<br>`max-sync-rows`<br>`validation.max-error-rows` | 复用 Core `ValidatorUtil.getValidator()` 零重复建厂；支持 `validationGroups(Class<?>...)`、`captureConvertException(true)` 捕获 `ExcelDataConvertException` 归集为标准 `ExcelErrorRow`、`rowValidator(RowValidator<T>)` 同批次业务规则校验、同步聚合模式 `autoFillMergedRegion(true)` 纵向合并单元格自动回填；保留 `rowDataConsumer`、`streamingErrorConsumer`、`ExcelReadProgress` 与 `cancelledChecker`（`ExcelCancelledException`） | `ExcelValidationTest`<br>`ExcelValidationCsvFillHardeningTest`<br>`BatchValidationStreamingEnhancedTest`<br>`OnboardingImportController`<br>`SampleExcelIntegrationTest` |
| **错题集隔离** | 抗 OOM 流式差错导出与加密原表批注回写 | `ExcelUtil`<br>`ExcelWebUtil`<br>`ExcelFeedbackUtil`<br>`StreamingFailSplitWriter`<br>`FailSplitRowWriteHandler`<br>`TypeConvertUtil` | `streaming-export.max-rows-per-sheet`<br>`security.formula-protection` | `StreamingFailSplitWriter`：懒初始化、`maxPreviewErrors`（默认剥离 `rowData`，按需 `.includeNullRowData(true)` 保留全量失败行）、`maxWriteRows`、末尾 `原始行号` + `失败原因` 列、同单元格多错智能合并（`FailSplitRowWriteHandler`）、默认禁批注防 OOM、自动跨 Sheet 与 AES-256 加密；`ExcelFeedbackUtil` 与 `exportErrorFeedback` 支持带 `password` 密文原表解密标红批注后再加密回写 | `ExcelFailSplitTest`<br>`StreamingFailSplitWriterTest`<br>`ExcelValidationCsvFillHardeningTest`<br>`OnboardingImportController`<br>`SampleExcelIntegrationTest` |
| **数据安全** | 导出动态脱敏 | `@ExcelSensitive`<br>`SensitiveCellWriteHandler` | - | `@ExcelSensitive(type, keepHead, keepTail, maskChar)`：实现高优先级 `order() = 10000` 确保先脱敏后做公式注入转义（`20000`）；源实体在 JVM 堆内存中 100% 保持原始明文不变量，彻底根除掩码脏写 | `ExcelSensitiveTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **企业主题** | 无损模版主题与多行智能列宽 | `@ExcelTheme`<br>`ExcelThemeEnum`<br>`ExcelThemeWriteHandler`<br>`SmartAutoColumnWidthWriteHandler` | `style.enabled`<br>`style.theme`<br>`style.zebra-stripe`<br>`style.auto-column-width`<br>`style.min-column-width`<br>`style.max-column-width`<br>`style.padding-column-width`<br>`style.font-name` | 5 套内置主题；`ExcelThemeWriteHandler` 基于 `(Workbook, baseStyleIndex)` 克隆缓存无损保留字段原有 `@NumberFormat`/`@DateTimeFormat` 与对齐；`SmartAutoColumnWidthWriteHandler` 按多行最长行计算中文加权宽度并显式尊重字段级 `@ColumnWidth` | `ExcelThemeWriteHandlerTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **报表增强** | 冻结窗格、自动筛选、动态汇总公式与强制重算 | `FreezePaneSheetWriteHandler`<br>`AutoFilterSheetWriteHandler`<br>`SummaryRowWriteHandler`<br>`SummaryAggregationType`<br>`ForceFormulaRecalcWorkbookWriteHandler` | - | 通过 `ExcelBuilder` 链式开启：`freezePane([colSplit, rowSplit])`、`autoFilter([firstCol, lastCol])`、`summaryLabel(label, [col])`、`summaryFormula(field\|col, SUM\|AVERAGE\|COUNT\|MAX\|MIN)`、`summaryValue(field\|col, val)`；写入汇总或填充公式后自动装配 `ForceFormulaRecalcWorkbookWriteHandler` 触发客户端打开重算 | `ExcelHandlersAndEnumsHardeningTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **链式编排** | 多 Sheet 链式构建、报表增强与整表加密 | `ExcelBuilder` | - | `ExcelUtil.builder(out, [password]).theme(theme).watermark(text).watermarkAngle(angle).freezePane().autoFilter().summaryFormula(...).encrypt(password).sheet(...).sheetDynamic(...).finish()`：实现 `AutoCloseable`，单工作簿异构混排、独立样式隔离与 AES-256 流式加密闭环 | `ExcelAdvancedFeaturesTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`WorkbookReportController`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **枚举转义** | 零样板通用枚举与字段级枚举映射 | `@ExcelEnum`<br>`IBaseEnum<T>`<br>`ExcelEnumConverter`<br>`AutoEnumDictDelegatingConverter`<br>`EnumMappingCache` | - | `IBaseEnum<T>` 子类零反射快路径 + `ClassValue` 类卸载安全缓存；`AutoEnumDictDelegatingConverter` 自动识别标注 `@ExcelEnum` 的标量（`String`/`Integer`/`Long`）与枚举字段，免手工声明 `converter=`；读写全面兼容数值/布尔型单元格 | `ExcelEnumAndDictTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **字典翻译** | 零样板动态数据字典 SPI | `@ExcelDict`<br>`DictProvider`<br>`DictProviderHolder`<br>`ExcelDictConverter`<br>`AutoEnumDictDelegatingConverter` | - | `@ExcelDict("employee_status")` 经由 `AutoEnumDictDelegatingConverter` 自动委托 `ExcelDictConverter`（免配 `converter=`），通过 `toLabel(dictType, code)` 与 `toCode(dictType, label)` 双向透明翻译，导入兼容文本与数值单元格 | `ExcelEnumAndDictTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **防呆设计** | 表头指南、枚举下拉与超长隐藏字典下拉 | `@ExcelPrompt`<br>`@ExcelDropdown`<br>`DropdownProvider`<br>`DropdownSheetWriteHandler`<br>`PromptHeadWriteHandler` | - | `@ExcelPrompt` 精准落点至多级表头最末叶子表头行；`@ExcelDropdown` 支持静态数组、动态 `DropdownProvider`（优先 Spring Bean）与 `enumClass` 枚举自动提取；超 `200` 字符或含半角逗号自动切换隐藏表 `_ateng_dropdown_dict`；修复 `.xls` 下拉箭头并适配动态列投影重映射与多级表头起始行偏移 | `ExcelTemplateTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`OnboardingImportController`<br>`SampleExcelIntegrationTest` |
| **安全审计** | 自定义倾角暗水印与工作表保护 | `ExcelWatermarkUtil`<br>`ExcelUtil.protectSheet`<br>`WatermarkSheetWriteHandler` | - | 全屏平铺防拍照背景暗水印（默认 `-30°`，支持 `ExcelBuilder.watermarkAngle(double)` 自定义倾角），按 `getAllPictures()` 真实 `PackagePartName` 绑定杜绝多图索引错位；`ExcelWatermarkUtil` 跨 Linux/macOS/Windows 智能匹配中文字体防方框乱码；支持只读密码锁定 | `ExcelWatermarkAndProtectTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`PayrollSecurityController`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **整表强加密与文件防卫** | POI 原生 AES-256 强加解密、压缩炸弹与体量防线 | `ExcelSecurityUtil`<br>`ExcelUtil.export(..., password)` | `temp-dir`<br>`security.zip-bomb-guard-enabled`<br>`security.min-inflate-ratio`<br>`security.max-entry-size`<br>`security.max-text-size`<br>`security.max-upload-size`<br>`security.max-sheet-count`<br>`security.crypto-temp-threshold` | 精确 OLE2 流结构探测区分普通 `.xls`、BIFF8 加密 `.xls` 与 OOXML `.xlsx`；加解密按 `crypto-temp-threshold`（默认 `2MB`）自适应内存快路径或受管临时文件防堆内存翻倍；读前注入 `ZipSecureFile` 压缩炸弹护栏、`SizeBoundedInputStream` 上传体量上限与 Sheet 数量上限防卫 | `ExcelWorkbookEncryptionTest`<br>`ExcelSecurityHardeningTest`<br>`PayrollSecurityController`<br>`WorkbookReportController`<br>`SampleExcelIntegrationTest` |
| **多媒体与 SSRF** | 图片流式导出、IP Pinning 防 DNS 重绑定与魔数校验 | `@ExcelImage`<br>`SmartImageConverter`<br>`ImageRowHeightWriteHandler` | `security.max-image-size`<br>`security.image-connect-timeout`<br>`security.image-read-timeout`<br>`security.block-internal-image-urls`<br>`security.allowed-image-domains`<br>`security.image-use-no-proxy`<br>`security.image-verify-magic-bytes`<br>`security.fail-on-image-error`<br>`security.allow-local-image-file`<br>`security.allowed-image-base-dir` | 复用 Core `NetUtil` 全量 SSRF 防御并采用 **IP Pinning**（HTTP 绑定 `Host`、HTTPS 自定义 `SSLSocketFactory` 保留 SNI）彻底封堵 DNS Rebinding；强制 `Proxy.NO_PROXY` 防代理穿透、支持域名白名单（含通配）、图片头魔数校验、纯 Base64 优先识别与 `fail-on-image-error` 严格失败开关 | `ExcelImageTest`<br>`ExcelSecurityHardeningTest`<br>`WorkbookReportController` |
| **结构排版** | 单元格纵向合并 | `@ExcelMerge`<br>`MergeCellWriteHandler` | - | `@ExcelMerge(value, dependParent)`：对连续相同的数据单元格自动纵向合并，支持依赖前序关联列联动合并 | `ExcelAdvancedFeaturesTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **复杂报表** | 模板单/多列表复合填充与横向填充 | `ExcelUtil.fill` / `fillMulti` / `fillHorizontal`<br>`ExcelWebUtil.fill*` / `toResponseEntityFill*` | `security.formula-protection-in-fill` | 支持单对象 + 单列表（`fill`）、多组命名列表 `FillWrapper`（`fillMulti`/`toResponseEntityFillMulti`）与横向填充（`fillHorizontal`）；默认自动开启公式防注入、`@ExcelSensitive` 脱敏与 `ForceFormulaRecalcWorkbookWriteHandler` 公式重算，支持可选 AES-256 加密 | `ExcelTemplateTest`<br>`ExcelValidationCsvFillHardeningTest`<br>`WorkbookReportController`<br>`SampleExcelIntegrationTest` |
| **动态导出** | 无实体动态流式导出 | `ExcelUtil.exportDynamic`<br>`ExcelWebUtil.exportDynamic` / `toResponseEntityDynamic` | - | `exportDynamic(out, [sheetName], headList, [dataKeys], dataList, [password])` 与 `toResponseEntityDynamic`：支持动态表头与 `List<Map>` / `List<List<?>>` 二维数据直接流式写出与加密 | `ExcelAdvancedFeaturesTest`<br>`WorkbookReportController`<br>`SampleExcelIntegrationTest` |
| **异步中心** | 分布式异步导出任务中心、属主隔离与零孤儿状态机 | `AsyncExportTaskService`<br>`ExportTaskContext`<br>`ContextualExportTaskExecutor`<br>`AsyncOwnerIsolation`<br>`InMemoryAsyncExportTaskService`<br>`RedisAsyncExportTaskService`<br>`ExportFileStorage`<br>`LocalFileSystemStorage`<br>`ExportTask` / `ExportTaskStatus` | `async-export.enabled`<br>`async-export.temp-dir`<br>`async-export.download-url-prefix`<br>`async-export.retention-period`<br>`async-export.lease-timeout`<br>`async-export.max-memory-tasks`<br>`async-export.execution-mode`<br>`async-export.owner-isolation`<br>`async-export.core-pool-size`<br>`async-export.max-pool-size`<br>`async-export.queue-capacity`<br>`async-export.redis.*` | 新增 `submit(taskName, (out, ctx) -> ...)` 零自旋注入 `ExportTaskContext`（`getTaskId`/`updateProgress`/`isCancelled`/`checkCancelled`）；接入 Core `AsyncExecutorFactory`（支持虚拟线程 `execution-mode`）与四维上下文透传；`AsyncOwnerIsolation`（`NONE` / `TENANT` / `USER_AND_TENANT`）严格 Fail-Closed 403 越权拦截；内存引擎基于 Core `ConcurrentLruCache` 有界淘汰并删文件 + 任务级 `ReentrantLock`；`LocalFileSystemStorage` 采用日期分桶相对 `storageKey` 与 `toRealPath()` 防符号链接逃逸；Redis 引擎统一 3 参 Lua CAS、心跳跨节点取消实时中断工作线程、拒绝执行零孤儿 `UNLINK`、拷贝式存储 `finally` 清理暂存文件与分批 `cleanup-batch-size` `UNLINK` 回收 | `AsyncExportTaskServiceTest`<br>`RedisAsyncExportTaskServiceTest`<br>`ExcelAsyncAndObservabilityHardeningTest`<br>`LocalFileSystemStorageTest`<br>`ExcelAsyncExportController`<br>`SampleExcelIntegrationTest`<br>`SampleExcelLocalRedisIntegrationTest` |
| **流式分页** | 海量数据游标分页、进度回调、停滞游标守卫与跨表轮转 | `StreamingPageExportTemplate`<br>`SheetNameFormatter`<br>`ExcelCancelledException`<br>`ExcelUtil.streaming`<br>`ExcelWebUtil.exportStreaming*` / `toResponseEntityStreaming*` | `streaming-export.max-rows-per-sheet`<br>`streaming-export.default-page-size` | 支持 `exportByPage`/`exportByCursor`（内置停滞游标检测防死循环）、31 字符合法化 `SheetNameFormatter.sanitize`、`encrypt(password)`、`onProgress` / `onProgressDetail`、`cancelledChecker`（联动线程中断与 `ExportTaskContext#isCancelled`，命中抛出 `ExcelCancelledException(409, EXPORT, processedRows)`） | `StreamingPageExportTemplateTest`<br>`StreamingExportCancellationTest`<br>`ExcelValidationCsvFillHardeningTest`<br>`OrderStreamingController`<br>`ExcelAsyncExportController`<br>`SampleExcelIntegrationTest` |
| **契约校验** | 导入预读首行表头校验（含 i18n 与重复列检测） | `ExcelUtil.validateHeader`<br>`ExcelHeaderValidator`<br>`HeaderValidationStrategy`<br>`ExcelHeaderValidationException` | `validation.header-strategy` | 解析前轻量预读首行比对 `@ExcelProperty`（支持 `{i18n:...}` 动态表头解析）；`LOOSE` 模式同步拦截重复必需表头防静默丢列；`ExcelHeaderValidationException` 继承 `ExcelValidationException` 统一异常处理层次 | `ExcelHeaderValidatorTest`<br>`ExcelValidationCsvFillHardeningTest`<br>`OnboardingImportController`<br>`SampleExcelIntegrationTest` |
| **错误熔断** | 行级校验错误阈值自动熔断 | `BatchValidationListener`<br>`ExcelValidationException` | `validation.max-error-rows` | `BatchValidationListener` 累计错误行达到阈值时主动中断解析并 `flushIfCircuitBroken()`，防止全量解析垃圾数据耗尽 CPU 与内存 | `ExcelCircuitBreakerTest`<br>`OnboardingImportController`<br>`SampleExcelIntegrationTest` |
| **注入防护** | Excel / CSV / 模板填充公式注入主动防御 | `ExcelSecurityUtil`<br>`FormulaProtectionCellWriteHandler`<br>`@ExcelFormulaAllowed` | `security.formula-protection`<br>`security.formula-protection-in-fill`<br>`security.formula-protection-pipe-char` | 自动拦截 `=,+,-,@,\t,\r,\n`、前导空白+触发符及可选管道符（`\|`）前缀文本并转义为安全单引号 `'`（`order() = 20000` 晚于脱敏执行），导入自动对称反转译；支持 `@ExcelFormulaAllowed` 字段级白名单豁免 | `ExcelFormulaProtectionTest`<br>`ExcelSecurityHardeningTest`<br>`PayrollSecurityController`<br>`SampleExcelIntegrationTest` |
| **列锁防呆** | 模板列级锁定与保护 | `@ExcelColumnLock`<br>`ColumnLockSheetWriteHandler`<br>`ExcelUtil.protectSheet` | - | `@ExcelColumnLock(locked = true)` 配合工作表只读保护密码锁定只读列；自动适配动态列投影重映射并在已受保护工作表上保留既有保护密码不覆盖 | `ExcelColumnLockTest`<br>`ExcelHandlersAndEnumsHardeningTest`<br>`PayrollSecurityController`<br>`SampleExcelIntegrationTest` |
| **多语言表头** | 国际化动态表头解析 | `I18nHeadWriteHandler` | `i18n.enabled` | 拦截 `@ExcelProperty("{i18n:key}")` 占位符，结合 Spring `MessageSource` 与 `LocaleContextHolder.getLocale()` 动态转译 Excel 与 CSV 表头及校验表头契约 | `I18nHeadWriteHandlerTest`<br>`EmployeeRosterController`<br>`SampleExcelIntegrationTest` |
| **低基数可观测性** | 零强依赖 Micrometer 指标采集 | `ExcelMetricsRecorder`<br>`ExcelMetrics`<br>`ExcelMetricsConfiguration` | `metrics.enabled` | 按需探测类路径与容器中 `MeterRegistry` 自动采集 `ateng.excel.operation.duration`、`rows.total`、`validation.events.total`、`security.blocked.total`、`async.tasks.total`；严格低基数标签防 Prometheus 序列爆炸，未引入 Micrometer 零依赖平滑降级为 `NOOP` | `ExcelAsyncAndObservabilityHardeningTest` |

---

## 1. 模块定位与 Maven 坐标

`ateng-boot-excel` 是面向企业级的高内聚、轻量级、开箱即用的 Excel 与 CSV 基础设施模块。
- **技术基线**：JDK 17 LTS（兼容 JDK 21+ 虚拟线程），Spring Boot `3.3.13`，Apache Fesod `2.1.0-incubating`，Apache POI `5.5.1`，Apache Commons CSV `1.14.1`；
- **纯净依赖**：仅必需依赖 `ateng-boot-core`，Servlet/Web、Spring Data Redis 与 `micrometer-core` 均为可选依赖（optional），离线批处理脚本、后台异步导出与 Web 在线导出皆可纯净复用；
- **显式契约驱动**：提供显式静态门面 `ExcelUtil`、`ExcelWebUtil` 与一等公民 `ExcelCsvEngine`，坚决杜绝黑盒切面侵入与隐式类型擦除。

### 方式一：通过 `ateng-boot-bom` 统管版本（推荐）

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-excel</artifactId>
</dependency>
```

### 方式二：未引入 BOM 时显式声明版本号

```xml
<dependency>
    <groupId>io.github.atengk</groupId>
    <artifactId>ateng-boot-excel</artifactId>
    <version>1.2.2</version>
</dependency>
```

---

## 2. 核心架构与设计不变量

```mermaid
flowchart TD
    Client["客户端 / 浏览器 / cURL"]
    
    subgraph WebLayer ["Web 传输边界 (ateng-boot-web)"]
        Controller["业务 Controller<br>(EmployeeRoster / OnboardingImport)"]
        WebFacade["ExcelWebUtil 门面<br>(RFC 5987 / 断连防卫 / 流式响应)"]
    end
    
    subgraph CoreEngine ["核心处理与安全底座 (ateng-boot-excel)"]
        ExcelFacade["ExcelUtil 静态门面"]
        Builder["ExcelBuilder / ExcelReaderBuilder"]
        Security["ExcelSecurityUtil<br>(AES-256 / 公式防注入)"]
        Handlers["拦截器与处理器<br>(脱敏/主题/合并/国际化/校验)"]
    end
    
    subgraph Underpinning ["基础设施引擎"]
        Fesod["Apache Fesod<br>(事件流式逐行解析与写出)"]
        POI["Apache POI<br>(原生 AgileEncryption & 样式)"]
        TempDir["受管隔离目录 (temp-dir)<br>(finally 确定性物理销毁)"]
    end

    Client -->|HTTP GET/POST| Controller
    Controller --> WebFacade
    WebFacade --> ExcelFacade
    ExcelFacade --> Builder
    ExcelFacade --> Handlers
    ExcelFacade --> Security
    Handlers --> Fesod
    Security --> POI
    Security -.->|中转缓冲| TempDir
    Fesod -->|流式刷写| Client
```

### 核心设计不变量 (Architectural Invariants)

1. **“内存真明文”不变量 (In-Memory Plaintext Invariant - ADR-0012)**：
   业务层与实体对象在 JVM 堆内存中始终保持 100% 原始真实明文（严禁在业务逻辑中对实体属性打星号）。动态脱敏通过 `SensitiveCellWriteHandler` 在写入 Excel 单元格时刻流式拦截掩码，彻底杜绝掩码脏数据回写数据库。
2. **显式强类型契约与零黑盒拦截 (ADR-0002)**：
   接口统一显式声明返回强类型 `Result<T>` 或 `ResponseEntity<StreamingResponseBody>`，坚决杜绝引入全局 `@ResponseBodyAdvice` 自动拦截包装；Web 下载文件名自适应装配 RFC 5987 / RFC 6266 标准防乱码响应头。
3. **确定性物理资源生命周期与受管清理 (Deterministic Lifecycle)**：
   凡涉及流、`Workbook`、临时磁盘文件等瞬态物理资源，必须且只能在 `try-with-resources` 或 `finally` 块中完成绝对可靠的释放；工作簿加密中转与大文件读取临时文件统一落入 `ateng.boot.excel.temp-dir` 受管目录并在完成或异常时立即物理销毁。
4. **分层双防校验体系 (Defense-in-Depth Validation - ADR-0027)**：
   导入前置通过 `ExcelHeaderValidator` 在零数据反序列化成本下轻量扫描表头行执行 Fail-Fast 阻断；数据行通过 `BatchValidationListener` 执行 JSR-303 行级格式校验并支持累计错误阈值自动熔断，业务语义校验统一由业务 Service 承接。
5. **防御性自动装配与扩展接管四道铁律**：
   全配置属性统配 `ateng.boot.excel.*` 前缀；对外暴露的公共 `@Bean` 显式标配 `@ConditionalOnMissingBean`（如 `ExportFileStorage`、`AsyncExportTaskService`、`DictProvider`），保障下游开发者能够平滑覆盖接管。

---

## 3. 核心导入导出、Web 流式响应与动态列投影

### 3.1 强类型流式导出与全量/分批同步读取

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      # 流式读取默认批次大小（默认 1000）
      default-batch-size: 1000
      # 同步全量读取最大允许行数上限（默认 100,000；设为 0 或负数时关闭限制，超过时快速失败以防御内存 OOM）
      max-sync-rows: 100000
```

#### 实战业务代码范式
```java
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.sample.excel.vo.EmployeeRosterVO;

// 1. 导出实体集合至任意 OutputStream
try (FileOutputStream out = new FileOutputStream("员工花名册.xlsx")) {
    ExcelUtil.export(out, "员工花名册", rosterList, EmployeeRosterVO.class);
}

// 2. 小数据量同步全量读取（受 max-sync-rows 阈值防护）
try (InputStream in = new FileInputStream("员工花名册.xlsx")) {
    List<EmployeeRosterVO> list = ExcelUtil.read(in, EmployeeRosterVO.class);
}

// 3. 大数据量流式分批读取（每批 1000 条消费入库并即刻释放内存引用）
try (InputStream in = new FileInputStream("海量员工.xlsx")) {
    ExcelUtil.readBatch(in, EmployeeRosterVO.class, 1000, batchList -> {
        employeeService.saveBatch(batchList);
    });
}
```

#### 核心机制与边界防御
- **内存防爆阈值**：`ExcelUtil.read`、`ExcelUtil.readWithValidation` 与 `ExcelUtil.readWithResult` 均内置 `maxSyncRows`（默认 100,000 行，置 `0` 或负数关闭限制；`readWithResult` 另支持按次传入 `maxSyncRows` 重载覆盖全局阈值）防卫；其中 `readWithValidation` 与 `readWithResult` 在 `BatchValidationListener` 解析阶段即对累计非空数据行前置 Fail-Fast 拦截，当总行数超过阈值时立即抛出 `BusinessException(400, ...)`，防止攻击者上传超大文件打爆堆内存；海量数据强制使用 `readBatch` / `readBatchWithValidation` 进行分批流式消费。

---

### 3.2 Web HTTP 流式写出与客户端提前中断防卫 (`ExcelWebUtil`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      # 大文件磁盘溢出临时目录（留空时使用系统默认临时目录）
      temp-dir: /data/tmp/ateng-excel
```

#### 实战业务代码范式（逆向提取自 `EmployeeRosterController`）
```java
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.EmployeeRosterVO;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/sample/excel/roster")
public class EmployeeRosterController {

    /**
     * 模式一：基于 ResponseEntity<StreamingResponseBody> 流式回调导出（支持动态列裁剪）
     */
    @GetMapping("/export-response-entity")
    public ResponseEntity<StreamingResponseBody> exportByResponseEntity(
            @RequestParam(value = "includeColumns", required = false) List<String> includeColumns,
            @RequestParam(value = "excludeColumns", required = false) List<String> excludeColumns,
            @RequestParam(value = "fileName", defaultValue = "员工花名册_异步流式.xlsx") String fileName) {
        return ExcelWebUtil.toResponseEntity(fileName, outputStream -> {
            List<EmployeeRosterVO> data = createSampleRoster();
            ExcelUtil.export(outputStream, "员工花名册", data, EmployeeRosterVO.class, includeColumns, excludeColumns);
        });
    }

    /**
     * 模式二：基于 ResponseEntity 快捷实体导出重载（含可选动态列裁剪与整表 AES-256 加密）
     */
    @GetMapping("/export-entity-shortcut")
    public ResponseEntity<StreamingResponseBody> exportEntityShortcut(
            @RequestParam(value = "includeColumns", required = false) List<String> includeColumns,
            @RequestParam(value = "excludeColumns", required = false) List<String> excludeColumns,
            @RequestParam(value = "password", required = false) String password,
            @RequestParam(value = "fileName", defaultValue = "员工花名册_快捷流式.xlsx") String fileName) {
        List<EmployeeRosterVO> data = createSampleRoster();
        return ExcelWebUtil.toResponseEntity(fileName, "员工花名册", data, EmployeeRosterVO.class, includeColumns, excludeColumns, password);
    }

    /**
     * 模式三：基于 HttpServletResponse 原生同步流式写出
     */
    @GetMapping("/export-servlet-response")
    public void exportByServletResponse(
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工花名册_同步流式.xlsx") String fileName) throws IOException {
        List<EmployeeRosterVO> data = createSampleRoster();
        ExcelWebUtil.export(response, fileName, data, EmployeeRosterVO.class);
    }
}
```

#### 核心机制与边界防御
- **客户端提前断开静默抑制 (Client Abort Defense)**：在海量报表导出时，若用户提前关闭浏览器标签页或发生弱网连接重置，底层会抛出 Tomcat `ClientAbortException`、Jetty `EofException` 或携带 `Broken pipe` 特征的异常。`ExcelWebUtil` 自动识别此类异常并优雅降级为 `DEBUG`/`INFO` 日志，坚决杜绝监控系统产生 500 假报警；写出引擎在 `finally` 块中确定性回收流与临时中转文件，杜绝句柄泄露。

---

### 3.3 强类型 VO 动态列投影裁剪 (白名单与黑名单)

#### 实战业务代码范式
```java
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.sample.excel.vo.EmployeeRosterVO;

List<EmployeeRosterVO> rosterList = loadEmployeeData();

// 1. 白名单模式：仅导出工号与姓名列（严格按照 includeColumns 传入的顺序重排）
List<String> includeColumns = List.of("id", "name");
ExcelUtil.export(outputStream, "花名册精简", rosterList, EmployeeRosterVO.class, includeColumns, null);

// 2. 黑名单模式：排除身份证与手机号等敏感字段
List<String> excludeColumns = List.of("phone", "idCard");
ExcelUtil.export(outputStream, "公开花名册", rosterList, EmployeeRosterVO.class, null, excludeColumns);
```

#### 核心机制与边界防御
- **纯物理列裁剪**：裁剪后未选中的字段在生成的 XLSX 物理文件中完全不生成任何数据列与表头，剩余列自动紧凑无缝排列并保留原有列宽样式；坚决杜绝“设列宽为 0 导致客户端拉开即可越权窥视机密数据”的伪隐藏漏洞。

---

### 3.4 无实体动态表头流式导出 (`exportDynamic` & `toResponseEntityDynamic`)

#### 实战业务代码范式（逆向提取自 `WorkbookReportController`）
```java
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

List<List<String>> headList = List.of(
        List.of("部门名称"),
        List.of("年度预算"),
        List.of("实际支出")
);
List<List<Object>> dataList = List.of(
        List.of("研发中心", 5000000, 4820000),
        List.of("市场运营部", 3000000, 2910000)
);

// 1. 流式写出至 OutputStream（支持可选 AES-256 密码重载）
ExcelUtil.exportDynamic(outputStream, "财务预算动态表", headList, dataList);

// 2. Web ResponseEntity 对称导出（支持可选 AES-256 密码参数）
ResponseEntity<StreamingResponseBody> entity = ExcelWebUtil.toResponseEntityDynamic(
        "动态扩展属性报表.xlsx", "财务预算动态表", headList, dataList, password);
```

---

### 3.5 一等公民 CSV 流式安全读写与 Web 下载 (`ExcelCsvEngine`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      csv:
        # 默认读写字符集（默认 UTF-8，支持 GBK / GB18030 / UTF-16LE）
        charset: UTF-8
        # 导出 CSV 时是否写出 UTF-8 BOM 头（默认 true，确保 Windows Excel 双击不乱码）
        with-bom: true
        # 默认单字符分隔符（默认 ","，设为 "\t" 即为 TSV）
        delimiter: ","
        # CSV 导出是否开启 CWE-1236 公式注入防护（默认 true）
        formula-protection-enabled: true
```

#### 实战业务代码范式（逆向提取自 `EmployeeRosterController`）
```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.csv.ExcelCsvEngine;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.EmployeeRosterVO;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

// 1. 一等公民 CSV 流式导出（UTF-8 + BOM + 公式防注入 + @ExcelSensitive 脱敏 + 枚举转义 + 动态列裁剪）
@GetMapping("/export-csv")
public ResponseEntity<StreamingResponseBody> exportCsv(
        @RequestParam(value = "delimiter", defaultValue = ",") String delimiter,
        @RequestParam(value = "includeColumns", required = false) List<String> includeColumns,
        @RequestParam(value = "excludeColumns", required = false) List<String> excludeColumns,
        @RequestParam(value = "fileName", defaultValue = "员工花名册.csv") String fileName) {
    char sep = (delimiter != null && !delimiter.isEmpty()) ? delimiter.charAt(0) : ',';
    ExcelCsvEngine.CsvExportOptions options = ExcelCsvEngine.CsvExportOptions.defaults()
            .delimiter(sep)
            .includeColumns(includeColumns)
            .excludeColumns(excludeColumns);
    return ExcelWebUtil.toCsvResponseEntity(fileName, createSampleRoster(), EmployeeRosterVO.class, options);
}

// 2. 一等公民 CSV 校验导入（自动剥离 UTF-8 BOM、公式对称反转译、枚举还原与 JSR-303 校验）
@PostMapping(value = "/import-csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
public Result<ExcelReadResult<EmployeeRosterVO>> importCsv(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "delimiter", defaultValue = ",") String delimiter) throws IOException {
    char sep = (delimiter != null && !delimiter.isEmpty()) ? delimiter.charAt(0) : ',';
    try (InputStream in = file.getInputStream()) {
        ExcelReadResult<EmployeeRosterVO> result = ExcelUtil.readCsvWithResult(in, EmployeeRosterVO.class,
                ExcelCsvEngine.CsvReadOptions.<EmployeeRosterVO>defaults()
                        .delimiter(sep)
                        .validate(true));
        return Result.success(result);
    }
}
```

#### 核心机制与边界防御
- **全功能平权与 RFC 4180 零漂移**：`ExcelCsvEngine` 基于 Apache Commons CSV 构建，全面复用 `ExcelColumnMetadataResolver` 列序与动态列裁剪、`@ExcelSensitive` 脱敏、`@ExcelEnum`/`@ExcelDict`/`IBaseEnum` 映射、`{i18n:...}` 多语言表头、`ExcelHeaderValidator`、JSR-303 分组校验、`RowValidator` 及 `max-upload-size` / `max-sync-rows` 防护。
- **跨平台防乱码与流式大表支持**：UTF-8 默认写出 `EF BB BF` BOM 头防止 Windows Excel 直接打开中文乱码，读取端自动无损剥离 BOM；海量数据可通过 `ExcelUtil.openCsvWriter(...)` 与 `ExcelUtil.readCsvBatchWithValidation(...)` 保持 `O(batchSize)` 恒定堆内存。

---

## 4. 数据语义转换、企业主题样式与报表模板引擎

### 4.1 业务枚举与数据字典双向映射 (`@ExcelEnum` & `@ExcelDict`)

#### 实战业务代码范式（逆向提取自 `EmployeeRosterVO`、`OnboardingImportVO` 与 `SampleDictProvider`）
```java
import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.annotation.ExcelEnum;
import io.github.atengk.boot.excel.spi.DictProvider;
import io.github.atengk.boot.sample.excel.enums.EmployeeStatusEnum;
import io.github.atengk.boot.sample.excel.enums.SampleGenderEnum;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.springframework.stereotype.Component;

public class EmployeeRosterVO {

    /**
     * 性别（枚举类标注 @ExcelEnum(codeField = "code", textField = "description")）
     */
    @ExcelProperty(value = "性别", index = 2)
    private SampleGenderEnum gender;

    /**
     * 在职状态（枚举类内部通过 @ExcelEnum(codeField = "code", textField = "description") 自动映射）
     */
    @ExcelProperty(value = "在职状态", index = 6)
    private EmployeeStatusEnum status;
}

public class OnboardingImportVO {

    /**
     * 在职状态（数据字典双向转义，依据 "1" -> "正式" 动态翻译）
     */
    @ExcelDict("employee_status")
    @ExcelProperty(value = "在职状态", index = 5)
    private String status;
}

/**
 * 业务数据字典 SPI 适配器
 */
@Component
public class SampleDictProvider implements DictProvider {

    @Override
    public String toLabel(String dictType, Object code) {
        if (code == null) {
            return "";
        }
        String codeStr = String.valueOf(code);
        if ("employee_status".equals(dictType)) {
            return switch (codeStr) {
                case "1" -> "正式";
                case "2" -> "试用";
                case "3" -> "实习";
                default -> codeStr;
            };
        }
        return codeStr;
    }

    @Override
    public String toCode(String dictType, String label) {
        if (label == null || label.isBlank()) {
            return "";
        }
        if ("employee_status".equals(dictType)) {
            return switch (label.trim()) {
                case "正式" -> "1";
                case "试用" -> "2";
                case "实习" -> "3";
                default -> label;
            };
        }
        return label;
    }
}
```

#### 核心机制与边界防御
- **零样板自动委托与 `IBaseEnum` 零反射快路径**：`AutoEnumDictDelegatingConverter` 会自动识别实体中实现 Core `IBaseEnum<T>` 的枚举字段、以及标注 `@ExcelEnum` / `@ExcelDict` 的标量（`String`/`Integer`/`Long`）与枚举字段，开发者**无需在 `@ExcelProperty` 中手工指定 `converter = ...`**；底层 `EnumMappingCache` 迁移为 JDK 原生 `ClassValue` 缓存，彻底杜绝热部署/动态类加载器内存泄漏；读写全面兼容 Excel 数值与布尔型单元格。
- **真实签名规范**：`@ExcelEnum` 真实属性为 `codeField` 与 `textField`（支持挂载于枚举类头部或实体属性字段）；`DictProvider` 真实方法签名为 `toLabel(String dictType, Object code)` 与 `toCode(String dictType, String label)`，导出时将业务代码转为中文标签，导入时反向还原为原始业务代码。

---

### 4.2 企业级五大主题视觉定制与智能列宽 (`@ExcelTheme`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      style:
        # 是否启用全局样式拦截增强（默认 true）
        enabled: true
        # 主题风格名称：minimal-clean（默认）/ business-blue / classic-grey / fresh-green / warm-orange
        theme: business-blue
        # 是否开启奇偶行斑马纹交替底色（默认 true）
        zebra-stripe: true
        # 是否启用加权自适应列宽（默认 true）
        auto-column-width: true
        # 自适应最小/最大列宽字符数（默认 12 / 60）
        min-column-width: 12
        max-column-width: 60
        # 左右安全间距补偿字符数（默认 2，预留左右安全间隙，杜绝数值变 ###）
        padding-column-width: 2
```

#### 实战业务代码范式
```java
import io.github.atengk.boot.excel.annotation.ExcelTheme;
import io.github.atengk.boot.excel.builder.ExcelBuilder;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import jakarta.servlet.http.HttpServletResponse;

// 1. 在实体类声明默认主题
@ExcelTheme(theme = ExcelThemeEnum.BUSINESS_BLUE)
public class EmployeeRosterVO { ... }

// 2. 在 Web Controller 中动态覆盖主题
@GetMapping("/export-theme")
public void exportByTheme(
        HttpServletResponse response,
        @RequestParam(defaultValue = "WARM_ORANGE") ExcelThemeEnum theme) {
    List<EmployeeRosterVO> data = loadEmployeeData();
    try (ExcelBuilder builder = ExcelWebUtil.builder(response, "员工花名册_主题渲染.xlsx")) {
        builder.theme(theme)
                .zebraStripe(true)
                .autoColumnWidth(12, 60)
                .sheet("员工花名册", EmployeeRosterVO.class, data);
    }
}
```

#### 核心机制与边界防御
- **无损格式保留与多行自适应列宽**：`ExcelThemeWriteHandler` 基于 `(Workbook, baseStyleIndex)` 克隆缓存样式，**100% 保留字段原有 `@NumberFormat`、`@DateTimeFormat` 与对齐方式**而不发生样式覆盖或超出 Excel 64,000 样式上限；`SmartAutoColumnWidthWriteHandler` 按换行符拆分取最长行计算中文双字节加权宽度，并在字段显式声明 `@ColumnWidth` 时尊重注解宽度不强行覆盖。

---

### 4.3 国际化多语言动态表头解析 (`I18nHeadWriteHandler`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      i18n:
        # 是否开启多语言国际化表头动态转译（默认开启）
        enabled: true
```

#### 实战业务代码范式
```java
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.fesod.sheet.annotation.ExcelProperty;

public class I18nUserExcelVO {

    @ExcelProperty(value = "{i18n:user.id}", index = 0)
    private Long id;

    @ExcelProperty(value = "{i18n:user.name}", index = 1)
    private String name;
}
```

配套国际化资源文件（`src/main/resources/messages_zh_CN.properties` 与 `messages_en_US.properties`）：
```properties
# messages_zh_CN.properties
user.id=用户标识
user.name=用户名称

# messages_en_US.properties
user.id=User ID
user.name=User Name
```
- **核心机制**：框架拦截 `@ExcelProperty("{i18n:key}")` 占位符，结合 Spring `MessageSource` 与当前线程请求的 `LocaleContextHolder.getLocale()` 动态转译表头文字，客户端通过传入 `Accept-Language: en-US` 即可自动切换为英文表头。

---

### 4.4 声明式相邻行纵向单元格合并 (`@ExcelMerge`)

#### 实战业务代码范式（逆向提取自 `DepartmentAttendanceMergeVO`）
```java
import io.github.atengk.boot.excel.annotation.ExcelMerge;
import io.github.atengk.boot.excel.annotation.ExcelTheme;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import org.apache.fesod.sheet.annotation.ExcelProperty;

@ExcelTheme(theme = ExcelThemeEnum.BUSINESS_BLUE)
public class DepartmentAttendanceMergeVO {

    /**
     * 部门名称（相同部门相邻行自动纵向合并）
     */
    @ExcelMerge
    @ExcelProperty(value = "部门名称", index = 0)
    private String department;

    /**
     * 考勤日期（相同日期相邻行自动纵向合并）
     */
    @ExcelMerge
    @ExcelProperty(value = "考勤日期", index = 1)
    private String attendanceDate;

    @ExcelProperty(value = "员工姓名", index = 2)
    private String employeeName;

    @ExcelProperty(value = "打卡时间", index = 3)
    private String checkInTime;
}
```

---

### 4.5 模板单/多列表复合填充与横向填充 (`ExcelUtil.fill` / `fillMulti` / `fillHorizontal`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      security:
        # 模板填充路径默认自动启用公式注入防御与 @ExcelSensitive 敏感字段脱敏（默认 true）
        formula-protection-in-fill: true
```

#### 实战业务代码范式（逆向提取自 `WorkbookReportController`）
```java
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import org.apache.fesod.sheet.write.metadata.fill.FillConfig;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

FillConfig fillConfig = FillConfig.builder().forceNewRow(Boolean.TRUE).build();
Map<String, Object> variables = Map.of("title", "2026年11月差旅报销");

// 1. 流式填充写入 OutputStream（参数顺序：out, templateIn, sheetName, objectData, listData, fillConfig, password）
try (InputStream templateIn = getClass().getResourceAsStream("/templates/报销单模板.xlsx");
     OutputStream out = new FileOutputStream("报销结算单.xlsx")) {
    ExcelUtil.fill(out, templateIn, "费用报销单", variables, items, fillConfig, password);
}

// 2. Web ResponseEntity 对称单列表填充下载（先缓存字节数组，避免延迟执行 StreamingResponseBody 时流已关闭）
byte[] templateBytes = loadOrGenerateTemplate();
return ExcelWebUtil.toResponseEntityFill(
        "费用报销单_流式填充.xlsx",
        "费用报销单",
        new ByteArrayInputStream(templateBytes),
        variables,
        items,
        fillConfig,
        password
);

// 3. 多组命名列表复合模板填充（FillWrapper：模板占位符 {items.name} / {approvals.step} + 自动强制重算公式）
Map<String, Object> headerVars = Map.of(
        "reportTitle", "2026 Q4 采购与审批联合汇总单",
        "department", "平台基础架构部"
);
Map<String, List<Map<String, Object>>> namedLists = new LinkedHashMap<>();
namedLists.put("items", List.of(
        Map.of("name", "云主机集群扩容", "amount", new BigDecimal("42000.00")),
        Map.of("name", "对象存储流量包", "amount", new BigDecimal("8500.00"))
));
namedLists.put("approvals", List.of(
        Map.of("step", "部门主管复核", "operator", "张总监"),
        Map.of("step", "财务终审", "operator", "李会计")
));
return ExcelWebUtil.toResponseEntityFillMulti(
        "季度采购与审批联合报表.xlsx", "Sheet1", new ByteArrayInputStream(tplBytes), headerVars, namedLists, null, null);

// 4. 横向列表模板填充（按季度列横向平铺，自动启用公式重算）
List<Map<String, Object>> quarters = List.of(
        Map.of("quarter", "Q1", "revenue", new BigDecimal("120.50")),
        Map.of("quarter", "Q2", "revenue", new BigDecimal("148.00"))
);
return ExcelWebUtil.toResponseEntityFillHorizontal(
        "年度分季度横向营收报表.xlsx", "Sheet1", new ByteArrayInputStream(horizontalTplBytes),
        Map.of("title", "2026 年度分季度横向营收汇总"), quarters, null);
```

#### 核心机制与边界防御
- **默认安全防线与公式重算**：所有 `fill` / `fillMulti` / `fillHorizontal` 路径均自动装配 `ForceFormulaRecalcWorkbookWriteHandler`（设置 `workbook.setForceFormulaRecalculation(true)`，确保模板中的 `SUM` 等公式在客户端打开时立即重算），并默认受 `security.formula-protection-in-fill` 保护执行公式注入防御与 `@ExcelSensitive` 脱敏。
- **横向扩展与对称门面**：需要按列横向平铺明细时，可直接调用 `ExcelUtil.fillHorizontal` / `ExcelWebUtil.fillHorizontal` / `ExcelWebUtil.toResponseEntityFillHorizontal`；多列表模板通过 `ExcelUtil.fillMulti` / `ExcelWebUtil.fillMulti` / `ExcelWebUtil.toResponseEntityFillMulti` 自动封装 Fesod `FillWrapper` 完成单工作表多区块循环渲染。

---

### 4.6 多媒体图文流式导出、行高联动与 SSRF 安全防护 (`@ExcelImage`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      security:
        # 单张多媒体图片最大允许字节容量（默认 10MB，防止超大图片或恶意分块响应导致 OOM）
        max-image-size: 10MB
        # 远程图片 HTTP 连接与读取超时时间（默认 3s / 10s）
        image-connect-timeout: 3s
        image-read-timeout: 10s
        # 是否拦截内网、环回地址与云元数据链路本地地址的图片 URL（默认 true，防御 SSRF）
        block-internal-image-urls: true
        # 允许下载远程图片的域名白名单（留空时不限域名仅封锁内网；支持精确域名与 *.domain.com 通配）
        allowed-image-domains:
          - "cdn.example.com"
          - "*.oss-cn-hangzhou.aliyuncs.com"
        # 远程图片下载是否强制 Proxy.NO_PROXY 直连，防止内网正向代理绕过 SSRF 防线（默认 true）
        image-use-no-proxy: true
        # 是否校验图片文件头魔数，阻断 HTML/JSON/脚本伪装为图片（默认 true）
        image-verify-magic-bytes: true
        # 图片加载失败或被安全策略拦截时是否直接中断导出（默认 false，降级为经公式防御转译的安全文本）
        fail-on-image-error: false
        # 是否允许从本地文件系统加载路径图片，以及允许访问的受管基目录（留空仅阻断路径穿越）
        allow-local-image-file: true
        allowed-image-base-dir: /data/assets/excel-images
```

#### 实战业务代码范式（逆向提取自 `ProductCatalogVO`）
```java
import io.github.atengk.boot.excel.annotation.ExcelImage;
import org.apache.fesod.sheet.annotation.ExcelProperty;

public class ProductCatalogVO {

    @ExcelProperty(value = "商品编号", index = 0)
    private Long id;

    @ExcelProperty(value = "商品名称", index = 1)
    private String name;

    @ExcelImage(rowHeight = 75, connectTimeout = 5000, readTimeout = 5000)
    @ExcelProperty(value = "商品效果图", index = 4)
    private byte[] image; // 亦支持 String(URL)、Base64、File、InputStream
}
```
- **核心机制与安全边界**：`@ExcelImage` 默认行高为 `60` pt（`connectTimeout` 默认 `3000` ms，`readTimeout` 默认 `10000` ms），`ImageRowHeightWriteHandler` 自动将包含图片的行高调整为注解指定值并居中绘制。`SmartImageConverter` 复用 Core `NetUtil` 执行全量内网/私网/云元数据地址 SSRF 校验并实施 **IP Pinning**（HTTP 绑定已校验 IP + 原始 `Host` 头，HTTPS 通过定制 `SSLSocketFactory` 保留 SNI 与证书主机名验证），彻底杜绝 DNS Rebinding 绕过；同时强制 `Proxy.NO_PROXY`、验证 PNG/JPEG/GIF/BMP/WebP 文件头魔数、纯 Base64 优先识别并支持 `fail-on-image-error` 严格模式。

---

### 4.7 报表增强三件套：冻结窗格、自动筛选、动态汇总与自定义暗水印倾角

#### 本节专属 YAML 配置
```yaml
# 冻结窗格、自动筛选、动态汇总公式与自定义暗水印倾角通过 ExcelBuilder 链式声明启用，免额外强制配置
```

#### 实战业务代码范式（逆向提取自 `EmployeeRosterController`）
```java
import io.github.atengk.boot.excel.builder.ExcelBuilder;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.enums.SummaryAggregationType;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.EmployeeRosterVO;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.util.List;

@GetMapping("/export-summary-report")
public ResponseEntity<StreamingResponseBody> exportSummaryReport(
        @RequestParam(value = "fileName", defaultValue = "员工花名册_冻结汇总报表.xlsx") String fileName) {
    List<EmployeeRosterVO> data = createSampleRoster();
    return ExcelWebUtil.toResponseEntity(fileName, out -> {
        try (ExcelBuilder builder = ExcelUtil.builder(out)) {
            builder.theme(ExcelThemeEnum.BUSINESS_BLUE)
                    .zebraStripe(true)
                    .autoColumnWidth(12, 60)
                    .watermark("内部机密 · 人力财务汇总")
                    .watermarkAngle(-35.0d)
                    .freezePane()
                    .autoFilter()
                    .summaryLabel("薪资合计", 0)
                    .summaryFormula("salary", SummaryAggregationType.SUM)
                    .sheet("花名册汇总", EmployeeRosterVO.class, data);
        }
    });
}
```

#### 核心机制与边界防御
- **自动适配多级表头与公式重算**：`freezePane()` 默认自动识别单级/多级表头行数并冻结在末级表头之下（亦支持 `freezePane(colSplit, rowSplit)` 冻结前 N 列）；`autoFilter()` 自动将筛选箭头挂载至末级表头全列区间；`summaryFormula` 支持按实体字段名或 0-based 列索引生成 `SUM` / `AVERAGE` / `COUNT` / `MAX` / `MIN` 原生 Excel 公式（无数据时跳过生成防 `#DIV/0!`），并自动装配 `ForceFormulaRecalcWorkbookWriteHandler` 确保客户端打开即时重算。

---

## 5. 数据防呆模板、前置契约校验与差错反馈闭环

### 5.1 智能防呆模板生成与超长隐藏字典下拉 (`@ExcelDropdown` & `@ExcelPrompt`)

#### 实战业务代码范式（逆向提取自 `OnboardingImportVO`、`OnboardingLongDropdownVO` 与 `OnboardingImportController`）
```java
import io.github.atengk.boot.excel.annotation.DropdownProvider;
import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.annotation.ExcelDropdown;
import io.github.atengk.boot.excel.annotation.ExcelPrompt;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.enums.SampleGenderEnum;
import io.github.atengk.boot.sample.excel.provider.SampleCostCenterDropdownProvider;
import io.github.atengk.boot.sample.excel.provider.SampleDepartmentDropdownProvider;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.apache.fesod.sheet.annotation.format.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.math.BigDecimal;
import java.time.LocalDate;

public class OnboardingLongDropdownVO {

    @ExcelPrompt("请输入 2-20 位员工真实姓名")
    @ExcelProperty(value = "员工姓名", index = 0)
    private String name;

    @ExcelDropdown({"男", "女", "未知"})
    @ExcelProperty(value = "性别", index = 1)
    private String gender;

    /**
     * 超 255 字符动态下拉：自动切换隐藏工作表 _ateng_dropdown_dict 公式引用
     */
    @ExcelPrompt("请选择超过 255 字符隐藏字典表维护的成本中心编码与名称")
    @ExcelDropdown(source = SampleCostCenterDropdownProvider.class)
    @ExcelProperty(value = "归属成本中心", index = 2)
    private String costCenter;
}

// Controller 一行导出防呆模板（支持 ResponseEntity 快捷重载）
@GetMapping("/template-long-dropdown")
public ResponseEntity<StreamingResponseBody> downloadLongDropdownTemplate(
        @RequestParam(value = "fileName", defaultValue = "入职成本中心_超长下拉隐藏字典模板.xlsx") String fileName) {
    return ExcelWebUtil.toResponseEntityTemplate(fileName, "超长下拉入职模板", OnboardingLongDropdownVO.class);
}
```

#### 核心机制与生产边界
> [!IMPORTANT]
> **自动突破 Excel 255 字符行内下拉上限 (`DropdownSheetWriteHandler`)**：
> 1. **三种候选项来源与优先 Spring Bean 注入**：`@ExcelDropdown` 支持静态数组、`enumClass = MyEnum.class`（自动从 `IBaseEnum` 或 `@ExcelEnum` 提取展示文案）以及动态 `source = Provider.class`（优先从 Spring 容器查找匹配 Bean，支持注入 Mapper / Redis，未注册时回退无参构造反射）；
> 2. **双模自动切换（行内 vs 隐藏字典工作表）与投影/多级表头适配**：合并候选项总长度不超过 `200` 字符且不含半角逗号时采用轻量化行内下拉；一旦超出 `200` 字符或含半角逗号 `,`，自动写入隐藏工作表 `_ateng_dropdown_dict` 并通过 Workbook `Name` 公式引用突破 `255` 字符上限；同时自动适配动态列投影重映射、多级表头数据起始行偏移与 `.xls` 下拉箭头显示；`@ExcelPrompt` 精准落点至多级表头的最末叶子表头行。

---

### 5.2 导入首行表头前置契约静态校验 (`validateHeader`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      validation:
        # 表头契约校验策略：STRICT (严格匹配列名与顺序) / LOOSE (宽松包含必需列) / DISABLED (关闭表头校验)
        header-strategy: STRICT
```

#### 实战业务代码范式（逆向提取自 `OnboardingImportController`）
```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;

@PostMapping("/validate-header")
public Result<String> validateHeader(
        @RequestParam("file") MultipartFile file,
        @RequestParam(defaultValue = "STRICT") HeaderValidationStrategy strategy) throws Exception {
    try (InputStream in = file.getInputStream()) {
        // 轻量预读首行即刻关闭，不解析后续海量数据行；不匹配时抛出 ExcelHeaderValidationException（继承自 ExcelValidationException）
        ExcelUtil.validateHeader(in, OnboardingImportVO.class, strategy);
        return Result.success("表头契约校验通过 [" + strategy.name() + "]");
    }
}
```

#### 核心机制与边界防御
- **多语言表头联动与重复列拦截**：`ExcelHeaderValidator` 会自动解析 `@ExcelProperty("{i18n:...}")` 国际化占位符后执行比对；`LOOSE` 策略下不仅校验必需列存在性，还会主动检测并拦截同名重复表头，杜绝后续反序列化静默丢列；`ExcelHeaderValidationException` 继承自 `ExcelValidationException`，下游全局异常处理可统一捕获校验系异常。

---

### 5.3 JSR-303 复合校验与错误阈值熔断 (`readWithResult`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      # 同步全量读取最大允许行数上限（默认 100000；置 0 或负数表示关闭限制）
      max-sync-rows: 100000
      validation:
        # 错误行数熔断阈值（默认 500 行，达到时触发熔断终止解析，避免 CPU 与内存耗尽）
        max-error-rows: 500
```

#### 实战业务代码范式（逆向提取自 `OnboardingImportController`）
```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;

@PostMapping("/import-result")
public Result<ExcelReadResult<OnboardingImportVO>> importWithResult(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "headerStrategy", defaultValue = "LOOSE") HeaderValidationStrategy headerStrategy,
        @RequestParam(value = "maxErrorRows", defaultValue = "100") int maxErrorRows,
        @RequestParam(value = "maxSyncRows", required = false) Integer maxSyncRows) throws Exception {
    try (InputStream in = file.getInputStream()) {
        // 未传 maxSyncRows 时沿用全局默认阈值；显式传入时按次覆写（<= 0 表示本次不限制；超过本次阈值触发 BusinessException(400)）
        ExcelReadResult<OnboardingImportVO> result = maxSyncRows != null
                ? ExcelUtil.readWithResult(in, OnboardingImportVO.class, headerStrategy, maxErrorRows, maxSyncRows)
                : ExcelUtil.readWithResult(in, OnboardingImportVO.class, headerStrategy, maxErrorRows);
        return Result.success(result);
    }
}
```

#### 核心机制与边界防御
- **同步行数按次覆写与错误阈值双防卫**：`readWithResult` 未传 `maxSyncRows` 时沿用全局 `ateng.boot.excel.max-sync-rows`，亦可通过 `readWithResult(in, clazz, maxSyncRows[, password])` 或 `readWithResult(in, clazz, headerStrategy, maxErrorRows, maxSyncRows[, password])` 按场景覆写本次同步读取行数上限（显式传 `<= 0` 表示本次不限制）；超过生效上限直接抛出 `BusinessException(400)` 防 OOM；连续错误行达到 `maxErrorRows`（传入 `<= 0` 仍回退全局默认值）时标记 `circuitBroken = true` 熔断停止解析；海量导入请使用 `readBatchWithValidation`。

---

### 5.4 差错数据独立剥离与抗 OOM 流式差错导出 (`exportFailedRows` & `StreamingFailSplitWriter`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      streaming-export:
        # 差错清单单工作表最大行数上限（达到上限自动跨 Sheet 轮转，默认 1,000,000）
        max-rows-per-sheet: 1000000
      security:
        # 对写出文本及【失败原因】说明列启用 CSV/Excel 公式注入前导单引号转译（默认 true）
        formula-protection: true
```

#### 实战业务代码范式（逆向提取自 `OnboardingImportController`）
```java
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.streaming.StreamingFailSplitWriter;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

// 1. 中小文件一次性剥离导出失败行
@PostMapping("/export-failed-rows-entity")
public ResponseEntity<StreamingResponseBody> exportFailedRowsEntity(
        @RequestParam("file") MultipartFile file) throws Exception {
    try (InputStream in = file.getInputStream()) {
        ExcelReadResult<OnboardingImportVO> result = ExcelUtil.readWithResult(in, OnboardingImportVO.class);
        // 仅将校验失败的数据提取生成独立纠错 Excel，并在最后一列追加校验失败原因（亦支持 HttpServletResponse 同步重载）
        return ExcelWebUtil.toResponseEntityFailedRows(
                "入职导入失败明细.xlsx", OnboardingImportVO.class, result.getFailedData(), result.getErrors());
    }
}

// 2. 万级以上大数据集：磁盘临时转储 + 抗 OOM 流式差错隔离导出（含【原始行号】+【失败原因】+ ROSE 标红）
@PostMapping(value = "/export-streaming-failed-rows", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
public ResponseEntity<StreamingResponseBody> exportStreamingFailedRows(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "batchSize", defaultValue = "100") int batchSize,
        @RequestParam(value = "maxWriteRows", defaultValue = "10000") long maxWriteRows,
        @RequestParam(value = "fileName", defaultValue = "员工入职流式差错清单.xlsx") String fileName) throws IOException {
    Path tempUpload = ExcelUtil.createTempFile("ateng-excel-upload-", ".xlsx");
    try {
        file.transferTo(tempUpload);
        return ExcelWebUtil.toResponseEntity(fileName, out -> {
            Set<String> seenPhones = new HashSet<>();
            try (InputStream in = Files.newInputStream(tempUpload);
                 StreamingFailSplitWriter<OnboardingImportVO> failWriter = ExcelUtil.streamingFailedRows(out, OnboardingImportVO.class)
                         .includeRowIndexColumn(true)   // 末尾排布为 [实体列..., 原始行号, 失败原因]，0-based 列索引零偏移
                         .writeHeaderWhenEmpty(true)    // 下载流场景下 0 错也输出合法带表头空工作簿（文件落盘默认 false 不建空文件）
                         .maxWriteRows(maxWriteRows)) {
                ExcelUtil.readBatchRowsWithValidation(
                        in,
                        OnboardingImportVO.class,
                        batchSize,
                        HeaderValidationStrategy.LOOSE,
                        0,
                        null,
                        validBatch -> {
                            List<ExcelErrorRow> bizDuplicates = new ArrayList<>();
                            for (ExcelRowData<OnboardingImportVO> rec : validBatch) {
                                OnboardingImportVO vo = rec.data();
                                if (vo.getPhone() != null && !seenPhones.add(vo.getPhone())) {
                                    bizDuplicates.add(ExcelErrorRow.of(
                                            OnboardingImportVO.class,
                                            rec.rowIndex(),
                                            OnboardingImportVO::getPhone,
                                            vo.getPhone(),
                                            "手机号与前序有效行重复",
                                            vo
                                    ));
                                }
                            }
                            if (!bizDuplicates.isEmpty()) {
                                failWriter.writeErrors(bizDuplicates);
                            }
                        },
                        failWriter::writeErrors
                );
            }
        }, () -> {
            try {
                Files.deleteIfExists(tempUpload);
            } catch (IOException e) {
                throw new UncheckedIOException("清理流式上传临时文件失败: " + tempUpload.getFileName(), e);
            }
        });
    } catch (Throwable t) {
        try {
            Files.deleteIfExists(tempUpload);
        } catch (IOException cleanupEx) {
            t.addSuppressed(cleanupEx);
        }
        throw t;
    }
}
```

#### 核心机制与边界防御
- **抗 OOM 流式批感知与默认禁批注**：Apache POI 在 SXSSF 流式写模式下会将单元格悬浮批注（`Comment`）全量驻留堆内存（`XSSFCommentsTable`）。`StreamingFailSplitWriter` 默认仅保留 `O(1)` 工作簿级样式缓存的浅粉红标红与末尾【失败原因】列并关闭悬浮批注（如需批注可通过 `.enableCellComments(true)` 或 `.maxCommentRows(n)` 限行开启），配合 `FailSplitRowWriteHandler#prepareBatch`/`clearBatch` 批后即刻释放元数据，严守 `O(batchSize)` 恒定堆内存。
- **懒初始化与双正交上限**：通过 `ExcelUtil.streamingFailedRows(Supplier<OutputStream>, Class<T>)` 延迟打开目标流，全程 0 错误默认不创建流与空文件（通过 `hasWrittenRows()` 判定）；`.maxPreviewErrors(n)` 留存的轻量预览（`getPreviewErrors()`）自动将 `rowData` 置为 `null` 防大对象驻留；对于仅携带行号与报错消息且无原始实体（如类型转换失败场景 `rowData == null`）的错误行，默认跳过写空实体行，可显式开启 `.includeNullRowData(true)` 保留并回填【原始行号】+【失败原因】；`FailSplitRowWriteHandler` 会将同一单元格的多条错误智能合并展示；`.maxWriteRows(limit)` 超限静默截断写盘并置位 `isTruncated()`（`getTotalFailedRowCount()` 仍精确累计总失败行数）。

---

### 5.5 原表浅红高亮与浮动批注错题集回写 (`exportErrorFeedback` & 两阶段行号闭环)

#### 实战业务代码范式（逆向提取自 `OnboardingImportController`）
```java
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@PostMapping(value = "/import-two-phase-feedback", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
public ResponseEntity<StreamingResponseBody> importTwoPhaseFeedback(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "fileName", defaultValue = "员工入职两阶段校验反馈.xlsx") String fileName) throws IOException {
    byte[] bytes = file.getBytes();
    ExcelReadResult<OnboardingImportVO> result;
    try (InputStream in = new ByteArrayInputStream(bytes)) {
        result = ExcelUtil.readWithResult(in, OnboardingImportVO.class);
    }

    // 阶段一错误 + 阶段二（依托 ExcelRowData 1-based 物理行号与 ExcelErrorRow.of 自动定位）
    List<ExcelErrorRow> mergedErrors = new ArrayList<>(result.getErrors());
    Set<String> seenPhones = new HashSet<>();
    for (ExcelRowData<OnboardingImportVO> record : result.getRowRecords()) {
        OnboardingImportVO vo = record.data();
        String phone = vo.getPhone();
        if (phone != null && !seenPhones.add(phone)) {
            mergedErrors.add(ExcelErrorRow.of(
                    OnboardingImportVO.class,
                    record.rowIndex(),
                    OnboardingImportVO::getPhone,
                    phone,
                    "手机号与前序有效行重复，请修改后重传",
                    vo
            ));
        }
    }

    // 原表无损回写：通过 ExcelFeedbackUtil 保留原字体与边框，仅填充浅粉底色（ROSE）并精确落点批注
    return ExcelWebUtil.toResponseEntityErrorFeedback(fileName, new ByteArrayInputStream(bytes), mergedErrors);
}
```
> 提示：若导入 DTO/VO 需要直接在模型内部持有物理行号，可实现 `ExcelRowAware`（推荐配套 `@ExcelIgnore`），`BatchValidationListener` 将为所有解析行自动回填 1-based `rowIndex`；若需构造整行级错误（不绑定特定属性列），请使用 `ExcelErrorRow.ofRow(rowIndex, message)`，未知字段传入 `ExcelErrorRow.of(...)` 将立即抛出 `IllegalArgumentException` 防止错标至 A 列。针对加密原表反馈，可调用 `ExcelUtil.exportErrorFeedback(..., password)` / `ExcelWebUtil.toResponseEntityErrorFeedback(..., password)` 自动解密标红批注后按同密码重新 AES-256 加密回写；多工作表场景可传入 `sheetIndex` 精准定位；万级以上大数据集请改用 `StreamingFailSplitWriter`。

---

### 5.6 大数据量分批流式校验、物理行号回调与取消探针 (`readBatchWithValidation` / `readBatchRowsWithValidation`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      # 流式读取默认批次大小（默认 1000）
      default-batch-size: 1000
      validation:
        # 导入表头契约校验策略（STRICT / LOOSE / DISABLED，默认 LOOSE）
        header-strategy: LOOSE
        # 传统聚合/普通流式默认错误行数熔断阈值（默认 500；streamingErrorConsumer 默认不限错误行数）
        max-error-rows: 500
```

#### 实战业务代码范式（逆向提取自 `OnboardingImportController`）
```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.listener.BatchValidationListener;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadProgress;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.streaming.StreamingFailSplitWriter;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;

// 1. 基础分批流式校验消费（纯实体回调）
@PostMapping("/import-batch")
public Result<Map<String, Object>> importBatch(
        @RequestParam("file") MultipartFile file,
        @RequestParam(defaultValue = "100") int batchSize) throws Exception {
    AtomicInteger totalSuccess = new AtomicInteger(0);
    List<ExcelErrorRow> errorRows = new CopyOnWriteArrayList<>();

    try (InputStream in = file.getInputStream()) {
        ExcelUtil.readBatchWithValidation(
                in,
                OnboardingImportVO.class,
                batchSize,
                batchList -> {
                    employeeService.saveBatch(batchList);
                    totalSuccess.addAndGet(batchList.size());
                },
                errorRows::addAll
        );
    }

    return Result.success(Map.of("totalSuccess", totalSuccess.get(), "totalErrors", errorRows.size()));
}

// 2. 高阶流式全闭环：无侵入 1-based 物理行号回调 + O(batchSize) 流式错题写出 + 节流进度 + 取消探针
@PostMapping(value = "/import-streaming-rows", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
public Result<Map<String, Object>> importStreamingRows(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "batchSize", defaultValue = "50") int batchSize,
        @RequestParam(value = "maxPreviewErrors", defaultValue = "20") int maxPreviewErrors,
        @RequestParam(value = "maxWriteRows", defaultValue = "1000") long maxWriteRows,
        @RequestParam(value = "progressInterval", defaultValue = "0") int progressInterval,
        @RequestParam(value = "cancelAtRow", defaultValue = "0") int cancelAtRow) throws IOException {
    List<Map<String, Object>> validRowSummaries = new ArrayList<>();
    List<ExcelReadProgress> progressSnapshots = new ArrayList<>();
    Set<String> seenPhones = new HashSet<>();
    AtomicBoolean cancelSignal = new AtomicBoolean(false);
    ByteArrayOutputStream failOut = new ByteArrayOutputStream();

    try (InputStream in = file.getInputStream()) {
        StreamingFailSplitWriter<OnboardingImportVO> failWriter = ExcelUtil.streamingFailedRows(failOut, OnboardingImportVO.class)
                .includeRowIndexColumn(true)
                .maxPreviewErrors(maxPreviewErrors)
                .maxWriteRows(maxWriteRows);
        try (failWriter) {
            var listenerBuilder = BatchValidationListener.builder(OnboardingImportVO.class)
                    .batchSize(batchSize)
                    .headerStrategy(HeaderValidationStrategy.LOOSE)
                    .rowDataConsumer(batch -> {
                        for (ExcelRowData<OnboardingImportVO> record : batch) {
                            OnboardingImportVO vo = record.data();
                            if (vo.getPhone() != null && !seenPhones.add(vo.getPhone())) {
                                failWriter.writeErrors(List.of(ExcelErrorRow.of(
                                        OnboardingImportVO.class,
                                        record.rowIndex(),
                                        OnboardingImportVO::getPhone,
                                        vo.getPhone(),
                                        "手机号在导入批次中重复",
                                        vo
                                )));
                            } else {
                                validRowSummaries.add(Map.of(
                                        "rowIndex", record.rowIndex(),
                                        "name", vo.getName() != null ? vo.getName() : "",
                                        "phone", vo.getPhone() != null ? vo.getPhone() : ""
                                ));
                            }
                            if (cancelAtRow > 0 && record.rowIndex() >= cancelAtRow) {
                                cancelSignal.set(true);
                            }
                        }
                    })
                    .streamingErrorConsumer(failWriter::writeErrors)
                    .progressConsumer(progressSnapshots::add)
                    .cancelledChecker(cancelSignal::get);

            if (progressInterval > 0) {
                listenerBuilder.progressInterval(progressInterval);
            }

            try {
                ExcelUtil.read(in, OnboardingImportVO.class, listenerBuilder.build());
            } catch (ExcelCancelledException ex) {
                Map<String, Object> cancelledResult = new LinkedHashMap<>();
                cancelledResult.put("cancelled", true);
                cancelledResult.put("code", ex.getCode());
                cancelledResult.put("operation", ex.getOperation().name());
                cancelledResult.put("processedRows", ex.getProcessedRows());
                cancelledResult.put("validRows", validRowSummaries);
                cancelledResult.put("progressSnapshots", progressSnapshots);
                return Result.success(cancelledResult);
            }

            failWriter.finish();
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cancelled", false);
        result.put("validRows", validRowSummaries);
        result.put("failedRows", failWriter.getTotalFailedRowCount());
        result.put("writtenFailRows", failWriter.getWrittenRowCount());
        result.put("truncated", failWriter.isTruncated());
        result.put("hasFailFile", failWriter.hasWrittenRows());
        result.put("failFileBytes", failOut.size());
        result.put("previewErrors", failWriter.getPreviewErrors());
        result.put("progressSnapshots", progressSnapshots);
        return Result.success(result);
    }
}
```

#### 核心机制与边界防御
- **互斥校验与默认解除 500 行熔断**：`BatchValidationListener.builder(clazz)` 对 `dataConsumer` vs `rowDataConsumer` 及 `errorConsumer` vs `streamingErrorConsumer` 实施构建期互斥 Fail-Fast；当接入 `streamingErrorConsumer` 且未显式调用 `maxErrorRows(n)` 时默认不限错误行数（亦支持 `unlimitedErrorRows()` 显式开启），避免万级差错导出在 500 行时意外停滞；触发 `maxErrorRows` 熔断时自动执行 `flushIfCircuitBroken()` 确保末批数据与错误不丢失。
- **节流进度与即时取消**：`ExcelReadProgress` 默认按 `batchSize`（可配 `progressInterval`）在合法与失败两条路径均匀节流回调并在正常完结时兜底上报最终计数；`cancelledChecker` 与 `Thread.currentThread().isInterrupted()` 联动在 `hasNext()` / `invoke()` 命中后立即终止读取、丢弃未满批缓冲、跳过终态错误与完结进度回调，并抛出统一领域异常 `ExcelCancelledException(409, IMPORT, processedRows)`。

---

### 5.7 转换异常捕获、JSR-303 分组校验、自定义行校验器与合并单元格回填

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      validation:
        # 表头契约校验策略（默认 LOOSE）
        header-strategy: LOOSE
        # 校验错误行数熔断阈值（默认 500）
        max-error-rows: 500
```

#### 实战业务代码范式（逆向提取自 `OnboardingImportController`）
```java
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@PostMapping(value = "/import-advanced", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
public Result<Map<String, Object>> importAdvancedValidation(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "autoFillMerged", defaultValue = "false") boolean autoFillMerged) throws IOException {
    Set<String> seenEmails = new HashSet<>();
    try (InputStream in = file.getInputStream()) {
        var multiResult = ExcelUtil.reader(in)
                .validate()
                .headerStrategy(HeaderValidationStrategy.LOOSE)
                .captureConvertException(true)
                .autoFillMergedRegion(autoFillMerged)
                .sheetWithRowValidator(0, OnboardingImportVO.class, (rowData, errorCollector) -> {
                    OnboardingImportVO vo = rowData.data();
                    if (vo.getEmail() != null && !vo.getEmail().isBlank() && !seenEmails.add(vo.getEmail().toLowerCase())) {
                        errorCollector.accept(ExcelErrorRow.builder()
                                .rowIndex(rowData.rowIndex())
                                .fieldName("email")
                                .columnName("电子邮箱")
                                .invalidValue(vo.getEmail())
                                .message("文件中存在重复电子邮箱: " + vo.getEmail())
                                .rowData(vo)
                                .build());
                    }
                })
                .read();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("validCount", multiResult.getSheetData(0, OnboardingImportVO.class).size());
        summary.put("errorCount", multiResult.getAllErrors().size());
        summary.put("errors", multiResult.getAllErrors());
        return Result.success(summary);
    }
}
```

#### 核心机制与边界防御
- **零重复建厂与转换异常归集**：`BatchValidationListener` 直接复用 Core `ValidatorUtil.getValidator()` 单例，支持通过 `.validationGroups(ValidationGroups.Create.class)` 执行分组校验；开启 `.captureConvertException(true)` 后，`onException(...)` 会自动捕获日期/数值/枚举转换失败触发的 `ExcelDataConvertException`，将其转为带 1-based 行号与列名的标准 `ExcelErrorRow` 而非直接中断整批解析。
- **`RowValidator<T>` 与合并单元格回填边界**：自定义 `RowValidator<T>` 在单行通过 JSR-303 后立即触发，可将跨字段校验或批内唯一性错误并入统一错误集合；`.autoFillMergedRegion(true)` 启用 Fesod `ExtraRead.MERGE` 在同步聚合读取模式下将合并单元格首行值自动回填至下方空行，在流式分批消费模式下若启用该选项会立即 Fail-Fast 报错，避免破坏流式恒定内存不变量。

---

## 6. 多维安全防线：脱敏、公式防注入、暗水印与 AES-256 整工作簿加密

### 6.1 导出动态脱敏与内存真明文 (`@ExcelSensitive`)

#### 本节专属 YAML 配置
```yaml
# 依托 ateng-boot-core 脱敏模块原生驱动，写出阶段透明拦截
```

#### 实战业务代码范式
```java
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.excel.annotation.ExcelSensitive;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.annotation.ExcelProperty;

public class EmployeeSensitiveVO {

    @ExcelProperty("员工姓名")
    @ExcelSensitive(SensitiveType.CHINESE_NAME)
    private String name;

    @ExcelProperty("手机号码")
    @ExcelSensitive(SensitiveType.MOBILE_PHONE)
    private String phone;

    @ExcelProperty("身份证号")
    @ExcelSensitive(SensitiveType.ID_CARD)
    private String idCard;

    @ExcelProperty("首尾保留脱敏")
    @ExcelSensitive(type = SensitiveType.KEEP_HEAD_TAIL, keepHead = 2, keepTail = 2, maskChar = '#')
    private String secretCode;
}
```

---

### 6.2 CSV / Excel 公式注入主动防御 (`@ExcelFormulaAllowed`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      security:
        # 是否开启公式注入安全防御（默认 true，覆盖 =,+,-,@,\t,\r,\n 及前导空白+触发符）
        formula-protection: true
        # 模板填充路径是否默认开启公式注入防御与脱敏（默认 true）
        formula-protection-in-fill: true
        # 是否将管道符 | 纳入公式/DDE 注入触发字符（默认 false，高敏环境可显式开启）
        formula-protection-pipe-char: false
```

#### 实战业务代码范式
```java
import io.github.atengk.boot.excel.annotation.ExcelColumnLock;
import io.github.atengk.boot.excel.annotation.ExcelFormulaAllowed;
import org.apache.fesod.sheet.annotation.ExcelProperty;

public class SecurityFormulaVO {

    /**
     * 默认被 FormulaProtectionCellWriteHandler 拦截并在开头自动转义为单引号（如 '=cmd -> ''=cmd）
     */
    @ExcelProperty("外部输入文本")
    private String userInput;

    /**
     * 显式白名单豁免：允许合法公式计算（如 =SUM(A1:B1)）
     */
    @ExcelFormulaAllowed
    @ExcelProperty("计算公式")
    private String formula;

    /**
     * 列级只读锁定（支持动态列裁剪自动重映射，并保留既有工作表保护密码）
     */
    @ExcelColumnLock(locked = true)
    @ExcelProperty("系统只读备注")
    private String remark;
}
```
- **处理器确定性时序**：`SensitiveCellWriteHandler`（`order() = 10000`）严格先于 `FormulaProtectionCellWriteHandler`（`order() = 20000`）执行，确保脱敏产物随后仍受公式注入防御兜底。

---

### 6.3 防拍照全屏暗水印与工作表只读保护 (`ExcelWebUtil` & `ExcelUtil`)

#### 本节专属 YAML 配置
```yaml
# 水印与工作表保护为编程式与注解声明式驱动，免额外强制配置
```

#### 实战业务代码范式（逆向提取自 `PayrollSecurityController`）
```java
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.FileOutputStream;
import java.io.OutputStream;

// 1. Web 场景导出：ResponseEntity 对称流式带全屏防拍照背景暗水印（-30° 倾斜、半透明）与只读保护
ResponseEntity<StreamingResponseBody> watermarkEntity = ExcelWebUtil.toResponseEntityWithWatermark(
        "薪酬机密_暗水印保护.xlsx",
        "薪酬机密",
        dataList,
        EmployeeRosterVO.class,
        "绝密 · 张三 (E1001) · 内部审计",
        "YOUR_SHEET_PROTECT_PASSWORD"
);

// 2. Web HttpServletResponse 与本地 OutputStream 场景导出
ExcelWebUtil.exportWithWatermark(
        response, "绝密花名册.xlsx", dataList, EmployeeRosterVO.class,
        "绝密 · 张三 (E1001) · 内部审计", "YOUR_SHEET_PROTECT_PASSWORD"
);

try (OutputStream out = new FileOutputStream("绝密花名册.xlsx")) {
    ExcelUtil.exportWithWatermark(
            out, "员工花名册", dataList, EmployeeRosterVO.class,
            "内部机密 · 请勿外传", "YOUR_SHEET_PROTECT_PASSWORD"
    );
}
```
- **核心机制**：暗水印基于 POI 底层关系按 `getAllPictures()` 真实 `PackagePartName` 注入全屏平铺背景（Background Picture），杜绝多图片同工作簿索引错位，默认倾角 `-30°` 并支持 `ExcelBuilder.watermarkAngle(double)` 自定义；`ExcelWatermarkUtil` 跨 Linux/macOS/Windows 自动探测系统中文字体防方框乱码；工作表保护启用后，仅允许用户选中单元格查看，禁止编辑、插入行或格式调整。

---

### 6.4 整工作簿 AES-256 强加解密、压缩炸弹与上传体量防卫 (`ExcelSecurityUtil`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      # 大文件加密磁盘中转隔离目录（留空使用系统默认临时目录）
      temp-dir: /data/tmp/ateng-excel-security
      security:
        # 启用 Apache POI ZipSecureFile 压缩炸弹防线（默认 true）
        zip-bomb-guard-enabled: true
        # Zip 最小允许压缩比（默认 0.01，即最多 100 倍膨胀）
        min-inflate-ratio: 0.01
        # 单个 Zip 解压条目最大允许大小（默认 256MB）
        max-entry-size: 256MB
        # 单个 XML 文本节点最大允许字符数（默认 10,485,760）
        max-text-size: 10485760
        # 单次读取/上传文件最大字节容量上限（默认 50MB；设为 0 关闭限制）
        max-upload-size: 50MB
        # 单工作簿最大允许解析 Sheet 数量上限（默认 100；设为 0 关闭限制）
        max-sheet-count: 100
        # 工作簿加解密内存快路径与受管临时文件切换阈值（默认 2MB）
        crypto-temp-threshold: 2MB
```

#### 实战业务代码范式（逆向提取自 `PayrollSecurityController` & `PayrollSecurityVO`）
```java
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.PayrollSecurityVO;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

String password = "YOUR_EXCEL_PASSWORD";

// 1. 导出生成原生 AES-256 强加密工作簿（支持 ResponseEntity、HttpServletResponse 与本地 OutputStream）
ResponseEntity<StreamingResponseBody> encryptedEntity = ExcelWebUtil.toResponseEntity(
        "薪酬机密_AES256流式加密.xlsx", "薪酬机密", payrollList, PayrollSecurityVO.class, password);

ExcelWebUtil.export(response, "薪酬机密_AES256加密.xlsx", "薪酬机密", payrollList, PayrollSecurityVO.class, password);

try (FileOutputStream out = new FileOutputStream("薪酬机密_AES256加密.xlsx")) {
    ExcelUtil.export(out, "薪酬机密", payrollList, PayrollSecurityVO.class, null, null, password);
}

// 2. 密文工作簿流式解密输出
try (InputStream cipherIn = new FileInputStream("薪酬机密_AES256加密.xlsx");
     OutputStream plainOut = new FileOutputStream("薪酬机密_解密.xlsx")) {
    ExcelSecurityUtil.decryptWorkbook(cipherIn, plainOut, password);
}

// 3. 探针快速探测是否为加密工作簿（底层亦提供 decryptWorkbookToTempFile / decryptIfEncrypted）
try (InputStream in = new BufferedInputStream(new FileInputStream("薪酬机密_AES256加密.xlsx"))) {
    boolean encrypted = ExcelSecurityUtil.isEncryptedWorkbook(in); // true
}

// 4. 对称解密读取重载（加密工作簿自动解密并经由 JSR-303 防卫校验）
try (InputStream in = new FileInputStream("薪酬机密_AES256加密.xlsx")) {
    ExcelReadResult<PayrollSecurityVO> result = ExcelUtil.readWithResult(in, PayrollSecurityVO.class, password);
}
```

#### 核心机制与临时文件安全边界
> [!IMPORTANT]
> **精确 OLE2 加密探针、双路径阈值中转与全链路防爆护栏**：
> 1. **精确区分 `.xls` 与密文工作簿**：`ExcelSecurityUtil.isEncryptedWorkbook` 深度解析 OLE2 容器流目录，精确区分普通未加密 `.xls`、BIFF8 加密 `.xls` 与 Agile AES-256 加密 `.xlsx`，杜绝普通 `.xls` 被误判为加密文件；
> 2. **2MB 阈值双路径与确定性清理**：加解密按 `crypto-temp-threshold`（默认 `2MB`）自动分流——小文件走堆内 `CloseableByteArrayInputStream` 快路径，大文件自动切至 `ateng.boot.excel.temp-dir` 受管磁盘临时文件防内存翻倍，所有中转资源通过 `try-finally` 与清理钩子即刻物理删除，绝不依赖 `File.deleteOnExit()`；
> 3. **压缩炸弹与文件体量防卫**：所有读取入口均前置应用 `ZipSecureFile` 参数、通过 `SizeBoundedInputStream` 限制上传字节上限（`max-upload-size`）并核验工作簿 Sheet 数量上限（`max-sheet-count`），阻断 ZipBomb / 超大恶意文件打垮服务。

---

## 7. 异构多 Sheet 编排、流式游标与异步大报表任务中心

### 7.1 Fluent 链式多 Sheet 独立编排、AES-256 加密与校验聚合读取 (`ExcelBuilder` & `ExcelReaderBuilder`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      # 同步全量读取最大允许行数上限（默认 100,000，多 Sheet 累计超过 maxTotalRows 时快速失败防御 OOM）
      max-sync-rows: 100000
      validation:
        header-strategy: LOOSE
        max-error-rows: 500
```

#### 实战业务代码范式（逆向提取自 `WorkbookReportController`）
```java
import io.github.atengk.boot.excel.builder.ExcelBuilder;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelMultiSheetResult;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.DepartmentAttendanceMergeVO;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;
import jakarta.servlet.http.HttpServletResponse;

// 1. 写出多工作表（支持独立主题、动态表头与整工作簿 AES-256 加密）
try (ExcelBuilder builder = ExcelWebUtil.builder(response, "企业综合报表_AES256.xlsx", "YOUR_REPORT_PASSWORD")) {
    builder.theme(ExcelThemeEnum.BUSINESS_BLUE)
           .zebraStripe(true)
           .autoColumnWidth(12, 60)
           .sheet("入职审批清单", OnboardingImportVO.class, onboardingData)
           .theme(ExcelThemeEnum.MINIMAL_CLEAN)
           .sheet("部门考勤", DepartmentAttendanceMergeVO.class, attendanceData)
           .sheetDynamic("财务动态流水", dynamicHeaders, dynamicRows);
}

// 2. 带密码解密的异构多 Sheet 链式校验读取（按 Sheet 聚合合法数据、1-based 物理行号视图与 JSR-303 错误明细）
try (InputStream in = file.getInputStream()) {
    ExcelMultiSheetResult result = ExcelUtil.reader(in, "YOUR_REPORT_PASSWORD")
            .maxTotalRows(200000) // 防御内存爆仓，累计总行数上限（默认 200,000）
            .validate()           // 开启 JSR-303 行级校验
            .headerStrategy(HeaderValidationStrategy.STRICT)
            .maxErrorRows(100)
            .sheet(0, OnboardingImportVO.class)
            .sheet(1, DepartmentAttendanceMergeVO.class)
            .read();

    List<OnboardingImportVO> onboardingValidList = result.getSheetData(0);
    List<DepartmentAttendanceMergeVO> attendanceList = result.getSheetData(1);
    List<ExcelRowData<OnboardingImportVO>> onboardingRowRecords = result.getSheetRowRecords(0, OnboardingImportVO.class);
    List<ExcelRowData<DepartmentAttendanceMergeVO>> attendanceRowRecords = result.getSheetRowRecords(1, DepartmentAttendanceMergeVO.class);
    List<ExcelErrorRow> sheet0Errors = result.getSheetErrors(0);
    boolean hasErrors = result.hasErrors();
    boolean broken = result.isCircuitBroken();
    List<ExcelErrorRow> allErrors = result.getAllErrors();
}
```

#### 核心机制与防卫边界
- **样式隔离与整表加密**：各工作表之间的单元格样式与配色方案相互隔离；通过 `ExcelBuilder.encrypt(password)` 或 `ExcelWebUtil.builder(response, fileName, password)` 在 `finish()` 阶段原生执行 Agile AES-256 流式加密并在 `finally` 清理临时中转文件。
- **全量行数熔断、物理行号保留与单 Sheet 规则覆盖**：`ExcelReaderBuilder` 支持全局与每 Sheet 单独覆盖 `validate` / `failFast` / `headerStrategy`；内置 `maxTotalRows` 生产防卫阈值（默认 `200,000` 行），累计超出时抛出 `BusinessException`，杜绝恶意大文件击穿堆内存；在校验与非校验聚合读取模式下均通过 `getSheetRowRecords` / `getIndexedRowRecords` / `getNamedRowRecords` 保留 1-based 物理行号（自动对齐跳过空行与多级表头），并在全模式兼容回填 `ExcelRowAware#setRowIndex`（流式分批消费模式为严守 `O(1)` 堆内存，不在 `ExcelMultiSheetResult` 累积 `rowRecords`）。

---

### 7.2 海量数据流式分页、实时进度与跨 Sheet 轮转 (`StreamingPageExportTemplate` & `readBatch`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      streaming-export:
        # 单个工作表最大允许写入行数（超过时自动换 Sheet，默认 1,000,000）
        max-rows-per-sheet: 1000000
        # 分页拉取步长（默认 1000）
        default-page-size: 1000
```

#### 实战业务代码范式（逆向提取自 `OrderStreamingController`）
```java
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.excel.streaming.SheetNameFormatter;
import io.github.atengk.boot.excel.streaming.StreamingPageExportTemplate;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.vo.OrderBillVO;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

// 1. ResponseEntity 流式分页与主键游标导出（彻底消除深分页性能雪崩）
@GetMapping("/export-page-entity")
public ResponseEntity<StreamingResponseBody> exportStreamingByPageEntity() {
    return ExcelWebUtil.toResponseEntityStreaming(
            "订单流水_分页流式实体.xlsx",
            "订单流水",
            OrderBillVO.class,
            pageNum -> orderService.fetchOrdersByPage(pageNum, 100) // 返回 PageResult<OrderBillVO>
    );
}

@GetMapping("/export-cursor-entity")
public ResponseEntity<StreamingResponseBody> exportStreamingByCursorEntity() {
    return ExcelWebUtil.toResponseEntityStreamingByCursor(
            "订单流水_游标流式实体.xlsx",
            "交易账单",
            OrderBillVO.class,
            0L,   // 初始游标
            100,  // 批次步长
            (cursorId, limit) -> orderService.fetchOrdersByCursor(cursorId, limit),
            OrderBillVO::getId
    );
}

// 2. 显式模板流式写控制（支持自定义表名格式、AES-256 加密、进度回调与取消探针）
try (StreamingPageExportTemplate<OrderBillVO> template = ExcelWebUtil.streaming(response, "订单流水_模板控制导出.xlsx", OrderBillVO.class)) {
    template.baseSheetName("交易账单")
            .sheetNameFormatter(SheetNameFormatter.DEFAULT)
            .maxRowsPerSheet(500000)
            .encrypt("YOUR_STREAM_PASSWORD"); // 可选：流式导出加密

    List<OrderBillVO> batch;
    while (!(batch = fetchNextBatch()).isEmpty()) {
        template.writeBatch(batch);
    }
}

// 3. 批间取消探针中断导出（逆向提取自 OrderStreamingController#exportCancelDemo）
AtomicBoolean cancelRequested = new AtomicBoolean(false);
try (StreamingPageExportTemplate<OrderBillVO> template = ExcelUtil.streaming(out, OrderBillVO.class)) {
    template.baseSheetName("订单流水")
            .cancelledChecker(cancelRequested::get);
    template.exportByPage(pageNum -> {
        if (pageNum > 1) {
            cancelRequested.set(true); // 写完第 1 页后置位取消，第 2 页写入前立即终止
        }
        return fetchOrdersByPage(pageNum, 100, 300);
    });
} catch (ExcelCancelledException ex) {
    // 统一返回 409 CONFLICT 状态码并携带取消前已导出的 processedRows
    log.info("流式导出任务已取消: code={}, processedRows={}", ex.getCode(), ex.getProcessedRows());
}

// 4. 大文件常量内存分批流式解析（readBatch）
try (InputStream in = file.getInputStream()) {
    ExcelUtil.readBatch(in, OrderBillVO.class, 1000, batchList -> {
        // 常量内存消费：每 1000 条消费一次并即刻释放对象引用，有效防御 OOM
        orderService.saveBatch(batchList);
    });
}
```

#### 核心机制与生产边界
- **平滑换表与停滞游标守卫**：`StreamingPageExportTemplate` 内部维护行计数器，当累加行数达到 `maxRowsPerSheet` 时，借助 `SheetNameFormatter`（内置 `SheetNameFormatter.sanitize` 强制清洗非法字符并严格截断至 Excel `31` 字符物理上限）自动创建新 Sheet 并重新渲染表头；`exportByCursor` 内置停滞游标检测，当回调返回的下一页游标与当前游标完全相同时立即 Fail-Fast 抛错，杜绝业务 SQL 写错导致无限死循环导出。
- **取消探针与确定性停写**：`cancelledChecker` 与 `Thread.currentThread().isInterrupted()` 在每轮拉取前后及 `writeBatch` 切片循环内即时检测；命中取消后立即抛出 `ExcelCancelledException(409, EXPORT, processedRows)`，并在 `finish()` 中自动跳过空表初始化、AES-256 加密封包与 `100%` 进度上报，确保受管临时文件零泄漏。`onProgress(AsyncExportTaskService, String)` 保持纯写入上报语义，不隐式轮询 Redis。
- **内存零膨胀**：`readBatch` 每次仅保留 `batchSize` 批次大小的数据，并在回调结束后清空缓冲区，GC 能够即时回收已消费对象。

---

### 7.3 海量数据异步导出任务中心 (`AsyncExportTaskService` & `ExportFileStorage`)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      async-export:
        # 是否启用异步导出中心（默认 true）
        enabled: true
        # 异步导出产物物理文件落盘目录（留空时使用 java.io.tmpdir/ateng-excel-async）
        temp-dir: /data/tmp/ateng-excel-async
        # 异步文件下载前缀（用于拼接生成的 downloadUrl，默认 "/api/excel/async-download?taskId="）
        download-url-prefix: "/api/excel/async-download?taskId="
        # 核心/最大线程池大小与等待队列容量
        core-pool-size: 4
        max-pool-size: 8
        queue-capacity: 200
        # 单机内存任务中心最大保留任务数（基于 Core ConcurrentLruCache 淘汰并清理磁盘文件，默认 10000）
        max-memory-tasks: 10000
        # 异步执行器线程模型：AUTO（JDK 21+ 虚拟线程自适应） / PLATFORM / VIRTUAL（默认 AUTO）
        execution-mode: AUTO
        # 任务查询/取消/下载的属主隔离策略：NONE（默认）/ TENANT / USER_AND_TENANT（严格 Fail-Closed 403）
        owner-isolation: NONE
        # 产物保留过期时长（支持 24h、1d 等 Duration 标准单位，默认 24h）
        retention-period: 24h
        # 单任务执行租约超时时间（默认 30m，执行期间自动心跳续期并检测跨节点取消，防宕机悬挂）
        lease-timeout: 30m
        # Redis 分布式集群模式（当引入 spring-boot-starter-data-redis 时自适应激活）
        redis:
          enabled: true
          key-prefix: "ateng:excel:async-task:"
          ttl: 24h
          # 单次定时巡检清理过期任务索引的最大分批条数（默认 200，采用 UNLINK 异步回收防阻塞）
          cleanup-batch-size: 200
```

#### 实战业务代码范式（逆向提取自 `ExcelAsyncExportController`）
```java
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.async.AsyncExportTaskService;
import io.github.atengk.boot.excel.async.ExportTask;
import io.github.atengk.boot.excel.async.ExportTaskStatus;
import io.github.atengk.boot.excel.async.storage.ExportFileStorage;
import io.github.atengk.boot.excel.streaming.StreamingPageExportTemplate;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.sample.excel.vo.AsyncExportStatusVO;
import io.github.atengk.boot.sample.excel.vo.OrderBillVO;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/sample/excel/async")
public class ExcelAsyncExportController {

    private final AsyncExportTaskService taskService;
    private final ExportFileStorage fileStorage;

    public ExcelAsyncExportController(AsyncExportTaskService taskService, ExportFileStorage fileStorage) {
        this.taskService = taskService;
        this.fileStorage = fileStorage;
    }

    // 1. 提交异步海量导出任务（通过 ExportTaskContext 零自旋获取 taskId 与取消探针，自动透传四维上下文）
    @PostMapping("/submit")
    public Result<Map<String, Object>> submitTask(
            @RequestParam(defaultValue = "海量交易账单异步导出") String taskName,
            @RequestParam(defaultValue = "300") int count) {

        String taskId = taskService.submit(taskName, (out, ctx) -> {
            String tid = ctx.getTaskId();
            int batchSize = Math.max(1, Math.min(50, Math.max(1, count / 4)));
            try (StreamingPageExportTemplate<OrderBillVO> template = ExcelUtil.streaming(out, OrderBillVO.class)) {
                template.baseSheetName("交易账单")
                        .expectedTotalRows(count)
                        .onProgress(taskService, tid)       // 写出每批次自动计算进度 0~99%，完成后归位 100%
                        .cancelledChecker(ctx::isCancelled); // 联动跨节点心跳取消与线程中断
                template.exportByCursor(0L, batchSize, (cursorId, limit) -> fetchOrders(cursorId, limit, count), OrderBillVO::getId);
            }
        });

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("taskId", taskId);
        resp.put("taskName", taskName);
        resp.put("status", ExportTaskStatus.PENDING.name());
        return Result.success(resp);
    }

    // 2. 完整状态详情与实时进度百分比轮询
    @GetMapping("/status")
    public Result<AsyncExportStatusVO> getTaskStatus(@RequestParam("taskId") String taskId) {
        ExportTask task = taskService.getTask(taskId);
        if (task == null) {
            throw new BusinessException("异步导出任务不存在: " + taskId);
        }
        AsyncExportStatusVO vo = AsyncExportStatusVO.builder()
                .taskId(task.getTaskId())
                .taskName(task.getTaskName())
                .status(task.getStatus() != null ? task.getStatus().name() : null)
                .progress(task.getProgress())
                .fileSize(task.getFileSize())
                .downloadUrl(task.getDownloadUrl())
                .errorMsg(task.getErrorMsg())
                .createTime(task.getCreateTime())
                .finishTime(task.getFinishTime())
                .build();
        return Result.success(vo);
    }

    @GetMapping("/progress")
    public Result<Map<String, Object>> getTaskProgress(@RequestParam("taskId") String taskId) {
        ExportTask task = taskService.getTask(taskId);
        if (task == null) {
            throw new BusinessException("异步导出任务不存在: " + taskId);
        }
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("taskId", task.getTaskId());
        resp.put("taskName", task.getTaskName());
        resp.put("status", task.getStatus() != null ? task.getStatus().name() : null);
        resp.put("progress", task.getProgress());
        resp.put("fileSize", task.getFileSize());
        resp.put("downloadUrl", task.getDownloadUrl());
        return Result.success(resp);
    }

    // 3. 取消排队中或执行中的任务
    @PostMapping("/cancel")
    public Result<Map<String, Object>> cancelTask(@RequestParam("taskId") String taskId) {
        boolean cancelled = taskService.cancel(taskId);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("taskId", taskId);
        resp.put("cancelled", cancelled);
        return Result.success(resp);
    }

    // 4. 受管流式文件下载（校验终态并配置 RFC 5987 兼容文件名响应头与文件长度）
    @GetMapping("/download")
    public void downloadExportFile(@RequestParam("taskId") String taskId, HttpServletResponse response) throws Exception {
        ExportTask task = taskService.getTask(taskId);
        if (task == null) {
            throw new BusinessException("异步导出任务不存在: " + taskId);
        }
        if (task.getStatus() != ExportTaskStatus.SUCCESS) {
            throw new BusinessException("异步导出任务尚未完成，当前状态: " + task.getStatus());
        }
        try (InputStream in = fileStorage.getInputStream(taskId, task.getStorageKey())) {
            if (in == null) {
                throw new BusinessException("异步导出文件不存在或已被自动清理: " + taskId);
            }
            String downloadFileName = (task.getTaskName() != null && !task.getTaskName().isBlank())
                    ? task.getTaskName() : "异步导出报表";
            if (!downloadFileName.endsWith(".xlsx")) {
                downloadFileName += ".xlsx";
            }
            String encodedFileName = URLEncoder.encode(downloadFileName, StandardCharsets.UTF_8).replace("+", "%20");
            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setHeader("Content-Disposition", "attachment; filename=\"" + encodedFileName + "\"");
            if (task.getFileSize() != null && task.getFileSize() > 0) {
                response.setContentLengthLong(task.getFileSize());
            }
            in.transferTo(response.getOutputStream());
            response.flushBuffer();
        }
    }
}
```

#### 核心机制与架构边界
- **`ExportTaskContext` 零自旋与四维上下文透传**：`taskService.submit(taskName, (out, ctx) -> ...)` 直接向任务执行器注入 `ExportTaskContext`（提供 `getTaskId()`、`updateProgress(int)`、`isCancelled()` 与 `checkCancelled()`），彻底消除 `AtomicReference` 竞态自旋；底层统一接入 Core `AsyncExecutorFactory`（支持 `execution-mode` 自动适配 JDK 21+ 虚拟线程）与 `AsyncContext.wrap(...)` 透传 MDC（`traceId`）、`UserContext`、`TenantContext`、`IgnoreTenant` 四维快照并在 `finally` 清理现场；
- **属主隔离（严格 Fail-Closed 403）与有界防爆**：配置 `owner-isolation` 为 `TENANT` 或 `USER_AND_TENANT` 时，提交期快照记录任务 `userId` / `tenantId`，在 `getTask`、`cancel` 与下载时前置只读比对当前上下文，任务或调用方任一方缺失归属上下文或归属不匹配立即 Fail-Closed 抛出 `403 FORBIDDEN` 且不产生写副作用；单机内存引擎底层采用 Core `ConcurrentLruCache`（上限 `max-memory-tasks`），淘汰时自动级联清理关联磁盘文件，并通过任务级 `ReentrantLock` 消除 `cancel` 与提交竞态；
- **Redis 统一 Lua CAS、跨节点取消心跳与零孤儿清理**：`RedisAsyncExportTaskService` 的所有状态跃迁（`PENDING -> PROCESSING`、`PROCESSING -> SUCCESS/FAILED/CANCELLED`、超时收敛）均由统一 3 参数原子 Lua CAS 脚本执行；心跳续期同步探测远端 `CANCELLED` 状态并实时中断本节点工作线程；线程池拒绝时立即通过 `UNLINK` 清理 Redis 元数据零孤儿残留并保留原始 `cause` 异常链；拷贝式外部存储（如 OSS/MinIO）在 `finally` 中确定性清理本地暂存文件；过期回收按 `cleanup-batch-size` 分批 `ZRANGEBYSCORE` + `ZREM` 抢占并用 `UNLINK` 异步释放 Key；
- **相对路径 `storageKey` 与 `ExportFileStorage` SPI 扩展**：`LocalFileSystemStorage` 统一生成日期分桶相对路径 `storageKey`（`yyyy/MM/dd/<taskId>.xlsx`），严禁暴露宿主机绝对路径，读取与删除均经 `ExcelSecurityUtil.resolveContainedPath` 与 `Path#toRealPath` 双重沙箱防路径穿越与符号链接逃逸校验；注册自定义 `ExportFileStorage` Bean 即可无缝对接 MinIO / OSS / COS。

---

### 7.4 低基数可观测性指标集成 (`ExcelMetricsRecorder` & Micrometer)

#### 本节专属 YAML 配置
```yaml
ateng:
  boot:
    excel:
      metrics:
        # 是否启用 ateng.excel.* 低基数 Micrometer 指标采集（默认 true；未引入 Micrometer 时零依赖自动降级为 NOOP）
        enabled: true
```

#### 实战业务代码范式（自定义观测记录器与 Micrometer 注册读取）
```java
import io.github.atengk.boot.excel.metrics.ExcelMetrics;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

// 1. 默认模式：引入 micrometer-core / spring-boot-starter-actuator 后由 ExcelMetricsConfiguration 自动激活，
//    直接通过 Prometheus / Actuator / MeterRegistry 采集 5 项低基数指标
double securityBlockedCount = meterRegistry
        .counter(ExcelMetrics.SECURITY_BLOCKED_METRIC, ExcelMetrics.TAG_REASON, "ssrf")
        .count();

// 2. 自定义扩展模式：注册自定义 ExcelMetricsRecorder Bean（受 @ConditionalOnMissingBean 保护）对接企业 APM
@Configuration
public class CustomExcelMetricsConfig {

    @Bean
    public ExcelMetricsRecorder excelMetricsRecorder(MeterRegistry meterRegistry) {
        ExcelMetrics delegate = new ExcelMetrics(meterRegistry);
        return new ExcelMetricsRecorder() {
            @Override
            public void recordOperation(String operation, String outcome, Duration duration) {
                delegate.recordOperation(operation, outcome, duration);
            }

            @Override
            public void recordSecurityBlocked(String reason) {
                delegate.recordSecurityBlocked(reason);
                // 追加接入安全告警通道
            }
        };
    }
}
```

#### 内置低基数指标字典

| 指标名称 | 指标类型 | 受控低基数标签 | 核心业务语义 |
| :--- | :--- | :--- | :--- |
| `ateng.excel.operation.duration` | `Timer` | `op`, `outcome` | Excel / CSV 导入导出与模板填充执行耗时及结果分布（`success`/`error`/`cancelled`） |
| `ateng.excel.rows.total` | `Counter` | `op`, `status` | 读写与校验累计处理行数（`valid`/`error`/`exported`） |
| `ateng.excel.validation.events.total` | `Counter` | `type` | 校验异常、转换失败、表头不符、自定义行校验与错误熔断计数 |
| `ateng.excel.security.blocked.total` | `Counter` | `reason` | 安全防线拦截事件（`ssrf`/`zip_bomb`/`size_limit`/`sheet_limit`/`formula`/`owner_denied`/`path_traversal`） |
| `ateng.excel.async.tasks.total` | `Counter` | `backend`, `outcome` | 异步导出任务生命周期状态跃迁计数（`memory`/`redis` × `submitted`/`rejected`/`success`/`failed`/`cancelled`/`timeout`） |

#### 核心机制与边界防御
- **零强依赖按需激活与防基数爆炸**：`ExcelMetricsConfiguration` 通过 `@ConditionalOnClass(MeterRegistry.class)` 与 `@ConditionalOnBean(MeterRegistry.class)` 仅在应用引入 `micrometer-core` / Actuator 时自动装配 `ExcelMetrics`，否则静默降级为 `ExcelMetricsRecorder.NOOP`；所有标签值均经过低基数字符白名单归一化，严禁写入 `taskId`、`fileName`、`userId`、`tenantId` 等高基数维度，杜绝 Prometheus 序列爆炸。

---

## 8. 模块全量配置属性清单

与 `ExcelProperties` 及其 9 个嵌套配置类逐字段 100% 对齐的全量 YAML 字典（启动期由纯 Spring `Validator` 执行 Fail-Fast 强校验）：

```yaml
ateng:
  boot:
    excel:
      # 是否启用自动装配（默认 true）
      enabled: true
      # 流式读取默认批次大小（默认 1000，必须 > 0）
      default-batch-size: 1000
      # 同步全量读取最大允许行数上限（默认 100,000；设为 0 表示关闭限制，不允许负数）
      max-sync-rows: 100000
      # 大文件磁盘溢出与加解密临时隔离目录（留空时使用系统默认临时目录）
      temp-dir: /data/tmp/ateng-excel

      # 样式与模版主题配置
      style:
        # 是否启用企业级优雅样式体系（设为 false 则完全还原为 Fesod 原生裸输出，默认 true）
        enabled: true
        # 全局预设主题名称（minimal-clean, business-blue, classic-grey, fresh-green, warm-orange，默认 minimal-clean）
        theme: minimal-clean
        # 是否开启正文奇偶行斑马纹交替浅底纹（默认 true）
        zebra-stripe: true
        # 是否开启中英文智能自适应列宽（默认 true）
        auto-column-width: true
        # 自适应最小列宽字符数（默认 12，范围 [1, 255] 且 <= max-column-width）
        min-column-width: 12
        # 自适应最大列宽字符数（默认 60，范围 [1, 255]）
        max-column-width: 60
        # 自适应内边距补偿字符数（默认 2，范围 [0, 50]）
        padding-column-width: 2
        # 全局字体族名称（默认 "微软雅黑"）
        font-name: "微软雅黑"

      # 异步导出任务中心配置
      async-export:
        # 是否启用异步导出中心（默认 true）
        enabled: true
        # 异步导出产物物理文件落盘目录（留空时使用 java.io.tmpdir/ateng-excel-async）
        temp-dir: /data/tmp/ateng-excel-async
        # 异步文件下载前缀（用于拼接生成的 downloadUrl，默认 "/api/excel/async-download?taskId="）
        download-url-prefix: "/api/excel/async-download?taskId="
        # 产物保留过期时长（支持 24h、1d 等 Duration 标准单位，默认 24h，必须为正数）
        retention-period: 24h
        # 单任务执行租约超时时间（默认 30m，必须为正数，执行期间自动心跳续期并同步跨节点取消）
        lease-timeout: 30m
        # 单机内存任务中心最大保留任务数上限（默认 10,000，基于 Core ConcurrentLruCache 有界淘汰）
        max-memory-tasks: 10000
        # 异步执行器线程模型（AUTO / PLATFORM / VIRTUAL，默认 AUTO）
        execution-mode: AUTO
        # 任务查询、取消与下载的属主隔离策略（NONE / TENANT / USER_AND_TENANT，默认 NONE）
        owner-isolation: NONE
        # 核心线程池大小（默认 4，必须 >= 1）
        core-pool-size: 4
        # 最大线程池大小（默认 8，必须 >= core-pool-size）
        max-pool-size: 8
        # 任务等待队列容量（默认 200，必须 >= 0）
        queue-capacity: 200
        # Redis 分布式任务中心配置
        redis:
          # 是否启用基于 Redis 的分布式异步导出任务中心（默认 true）
          enabled: true
          # 任务在 Redis 中的键前缀（默认 "ateng:excel:async-task:"，非空且禁止 CRLF）
          key-prefix: "ateng:excel:async-task:"
          # 任务元数据在 Redis 中的保留与有效时长（默认 24h，必须为正数）
          ttl: 24h
          # 单次定时巡检清理过期任务索引的最大分批条数（默认 200，范围 [1, 10000]）
          cleanup-batch-size: 200

      # 海量数据流式分页导出配置
      streaming-export:
        # 单个工作表最大允许写入行数（超过时自动换 Sheet，默认 1,000,000，上限 1,048,570）
        max-rows-per-sheet: 1000000
        # 分页拉取步长（默认 1000，必须 >= 1）
        default-page-size: 1000

      # 导入数据校验与错误熔断配置
      validation:
        # 导入表头契约校验策略（LOOSE / STRICT / DISABLED，默认 LOOSE）
        header-strategy: LOOSE
        # 错误行数熔断阈值（默认 500 行，必须 >= 1）
        max-error-rows: 500

      # 安全防护、压缩炸弹、公式注入与图片 SSRF 防护配置
      security:
        # 是否开启公式注入安全防御（默认 true）
        formula-protection: true
        # 模板填充路径是否默认开启公式注入防御与敏感字段脱敏（默认 true）
        formula-protection-in-fill: true
        # 是否将管道符 | 纳入公式/DDE 注入触发字符（默认 false）
        formula-protection-pipe-char: false
        # 是否启用 Apache POI ZipSecureFile 压缩炸弹防线（默认 true）
        zip-bomb-guard-enabled: true
        # Zip 压缩炸弹最小允许压缩比阈值（默认 0.01，范围 [0.0, 1.0]）
        min-inflate-ratio: 0.01
        # 单个 Zip 解压条目最大允许字节数（默认 256MB）
        max-entry-size: 256MB
        # 单个 XML 文本节点最大允许字符数（默认 10,485,760）
        max-text-size: 10485760
        # 读取/上传 Excel 文件允许的最大字节容量上限（默认 50MB；设为 0 表示不限制）
        max-upload-size: 50MB
        # 单工作簿最大允许解析的 Sheet 数量上限（默认 100；设为 0 表示不限制）
        max-sheet-count: 100
        # 工作簿加解密内存/磁盘切换阈值（默认 2MB；低于该阈值走堆内快路径，超出切受管临时文件）
        crypto-temp-threshold: 2MB
        # 单张多媒体图片最大允许字节容量（默认 10MB）
        max-image-size: 10MB
        # 远程图片 HTTP 连接与读取超时时间（默认 3s / 10s）
        image-connect-timeout: 3s
        image-read-timeout: 10s
        # 是否拦截内网、环回地址与云元数据链路本地地址的图片 URL（默认 true，防御 SSRF）
        block-internal-image-urls: true
        # 允许下载远程图片的域名白名单（留空时不按域名拦截，支持精确域名与 *.domain.com 通配）
        allowed-image-domains: []
        # 远程图片下载是否强制 Proxy.NO_PROXY 绕过 JVM 系统代理（默认 true）
        image-use-no-proxy: true
        # 是否校验远程/本地/Base64 图片文件头魔数（默认 true）
        image-verify-magic-bytes: true
        # 图片加载失败或被安全策略拦截时是否直接失败中断导出（默认 false，降级为安全文本）
        fail-on-image-error: false
        # 是否允许从本地文件系统加载 @ExcelImage 本地路径图片（默认 true）
        allow-local-image-file: true
        # 本地图片允许访问的受管基目录（留空则仅阻断路径穿越与系统敏感目录）
        allowed-image-base-dir:

      # 国际化多语言表头转译配置
      i18n:
        # 是否开启多语言国际化表头动态转译（默认 true）
        enabled: true

      # CSV 流式安全读写配置
      csv:
        # 默认 CSV 读写字符集名称（默认 UTF-8，支持 GBK / GB18030 / UTF-16LE）
        charset: UTF-8
        # 导出 CSV 时是否写出 UTF-8 BOM 头（默认 true，防 Windows Excel 中文乱码）
        with-bom: true
        # 默认单字符字段分隔符（默认 ","）
        delimiter: ","
        # CSV 导出是否启用 CWE-1236 公式注入防护（默认 true）
        formula-protection-enabled: true

      # 低基数可观测性指标配置
      metrics:
        # 是否启用 ateng.excel.* 低基数 Micrometer 指标采集（默认 true）
        enabled: true
```

---

## 9. 生产扩展与高阶定制 (Customization & Extensibility)

`ateng-boot-excel` 遵循模块解耦与 SPI 扩展原则，对外暴露的所有公共 `@Bean` 均挂载了 `@ConditionalOnMissingBean` 守卫：

1. **自定义动态数据字典提供者 (`DictProvider` SPI)**：注册实现 `toLabel(dictType, code)` 与 `toCode(dictType, label)` 的 Bean 即可无缝桥接系统字典中心，配合 `AutoEnumDictDelegatingConverter` 实现零样板翻译；
2. **自定义行级业务校验器 (`RowValidator<T>` SPI)**：在 `BatchValidationListener`、`ExcelReaderBuilder#sheetWithRowValidator` 或 `ExcelCsvEngine` 中注入 Lambda 实现，在单行通过 JSR-303 后立即补充跨字段校验或批内唯一性校验并归集至统一错误列表；
3. **自定义异步产物存储适配器 (`ExportFileStorage` SPI)**：注册实现 `store`、`getInputStream`、`getDownloadUrl`、`delete` 的 Bean 即可平滑将导出产物推送到 MinIO / OSS / COS 等对象存储（异步中心 `finally` 自动清理拷贝式上传的本地暂存文件）；
4. **上下文感知异步任务执行器 (`ContextualExportTaskExecutor` & `ExportTaskContext`)**：使用 `taskService.submit(taskName, (out, ctx) -> ...)` 直接获取 `getTaskId()`、`updateProgress(int)`、`isCancelled()` 与 `checkCancelled()`，实现零自旋进度回报与跨节点实时取消；
5. **自定义工作表下拉提供者 (`DropdownProvider` SPI)**：实现 `getOptions()` 返回动态候选文本数组并标注 `@Component`，支持通过 Spring 容器自动注入依赖业务服务并无缝接入超过 200 字符自动隐藏字典表能力；
6. **自定义可观测性指标记录器 (`ExcelMetricsRecorder` SPI)**：注册自定义 `ExcelMetricsRecorder` Bean 可替代默认 Micrometer `ExcelMetrics` 对接企业自研 APM / 埋点系统；
7. **自定义流式分表命名格式化器 (`SheetNameFormatter`)**：向 `StreamingPageExportTemplate.sheetNameFormatter(...)` 传入 Lambda 实现（框架内部经 `SheetNameFormatter.sanitize` 保障 31 字符安全截断与非法字符清洗）。

---

## 10. 核心生产边界与非功能语义 (Production Boundary & Failure Modes)

1. **逐行事件流解析与有界防爆守卫**：底层基于 Apache Fesod 事件流与 Apache Commons CSV 逐行调度；同步全量读取内置 `max-sync-rows` 有界流式 Fail-Fast 拦截，读前统一施加 `ZipSecureFile` 压缩炸弹、`max-upload-size` 体量上限与 `max-sheet-count` 工作表数量上限防线；
2. **单工作表物理行数极限与停滞游标守卫**：Microsoft Excel 单 Sheet 物理容量上限为 1,048,576 行，`StreamingPageExportTemplate` 逼近 `maxRowsPerSheet` 时自动触发跨 Sheet 轮转（表名经 31 字符合法化），并在游标分页中主动阻断停滞游标防死循环；
3. **CSV / Excel / 模板填充公式注入沙箱防御**：写出文本单元格时主动拦截 `=`, `+`, `-`, `@`, `\t`, `\r`, `\n`、前导空白+触发符及可选 `|` 前缀并转义为安全单引号 `'`（`SensitiveCellWriteHandler` 优先于 `FormulaProtectionCellWriteHandler` 执行），导入端对称反转译；
4. **图片 SSRF IP Pinning 与魔数验真**：远程图片下载基于 Core `NetUtil` 拦截全部私网/环回/云元数据地址，结合 **IP Pinning**（HTTPS 保留 SNI 与证书校验）、`Proxy.NO_PROXY`、域名白名单与文件头魔数校验彻底封堵 DNS Rebinding 与伪造资源；
5. **确定性物理资源清理、多 Context 生命周期与安全闭环**：所有加解密（`2MB` 阈值双路径）、中转落盘与异步暂存文件均在 `try-finally` 确定性物理删除；`ExcelStaticFacadesLifecycle` 在 Spring 容器关闭时按归属安全复位静态门面，防止多 Context 测试与热重启互相污染；流式取消统一抛出 `ExcelCancelledException`（`409 CONFLICT`）；
6. **异步中心属主 Fail-Closed 与相对路径隔离**：`LocalFileSystemStorage` 严禁暴露宿主机绝对路径，统一持久化 `yyyy/MM/dd/<taskId>.xlsx` 相对 `storageKey`；开启 `owner-isolation` 后缺失上下文或越权访问强制返回 `403 FORBIDDEN`；
7. **SXSSF 流式差错隔离防堆溢出与客户端断连静默抑制**：`StreamingFailSplitWriter` 默认关闭 SXSSF 悬浮批注严守 `O(batchSize)` 堆内存；`ExcelWebUtil` 防环路识别客户端提前断连异常并降级为调试日志，同时保证 `java.lang.Error` 绝不被静默吞没。
