# Excel Context

`ateng-boot-excel` 是面向企业级应用的高性能、轻量级流式 Excel Starter，基于 Apache Fesod（ASF 孵化项目）构建，提供覆盖“流式低损耗读写、内存真明文动态脱敏、JSR-303 行级校验与红字批注错误回写、防呆模板智能生成、双向枚举与字典 SPI 转义、复杂报表模板填充、相邻行动态合并与多 Sheet 链式编排”的全场景一体化解决方案。

## Language

**ExcelUtil**:
开箱即用的静态统一门面，封装基于 Apache Fesod 的极简操作接口，支持流式有界同步读取（超过 `maxSyncRows` 实时中断）、行级校验监听导入（含 `readBatchRowsWithValidation` 携带 1-based 物理行号流式回调、进度与取消探针）、普通列表/VO 导出、无实体动态导出（`exportDynamic`）、复杂报表模板填充（`fill` / 多命名列表 `fillMulti` / 横向 `fillHorizontal`，均默认启用公式防注入、脱敏与强制公式重算）、防呆模板下载（`exportTemplate`）、流式差错隔离写入（`streamingFailedRows`）、错误标红批注反馈文件生成（`exportErrorFeedback`，支持加密文件）及一等公民流式 CSV 读写（`openCsvWriter`/`exportCsv`/`exportDynamicCsv`/`readCsv*`）。
_Avoid_: FesodUtil, EasyExcelUtil, ExcelHelper, OfficeManager

**ExcelBuilder**:
Fluent 链式多 Sheet 流式构建器，允许通过极简链式 API 在单次写入会话中为同一个工作簿编排多个工作表（Sheet），独立指定不同的数据源、表头模型、表头样式、自定义倾角暗水印（`watermarkAngle`）、首行/指定行列冻结（`freezePane`）、自动筛选（`autoFilter`）、动态页脚汇总行公式（`summaryLabel`/`summaryFormula`/`summaryValue`）及写入拦截器，支持整工作簿 AES-256 密码加密（`.encrypt(password)`）并安全收敛底层流与受管临时文件生命周期。
_Avoid_: MultiSheetHelper, WorkbookBuilder, ExcelSession

**SensitiveCellWriteHandler**:
导出动态脱敏拦截器，配合属性级注解 `@ExcelSensitive` 或 `ateng-boot-core` 通用 `@FieldSensitive` 在单元格数据转换后（`afterCellDataConverted`）通过 `DesensitizeUtil` 执行动态掩码，并内置并发安全的反射规则元数据缓存。严格遵守 [ADR-0012](../docs/adr/0012-lifecycle-separated-data-security.md) 确立的“内存真明文”不变量，仅改写写出至 Excel 的视图字面量，内存中对象字段值始终保持原始真实明文。
_Avoid_: DesensitizeInterceptor, MaskCellHandler, ExcelMaskProcessor

**BatchValidationListener**:
行级 JSR-303 与业务规则数据校验读取监听器，继承 Fesod 原生 `AnalysisEventListener` 并复用 Core `ValidatorUtil.getValidator()`，提供 Fluent 构建器 `BatchValidationListener.builder(Class<T>)`，基于 Fesod 原生 0-based `readRowHolder().getRowIndex() + 1` 直接对齐真实 1-based Excel 物理行号，支持 `onException` 自动捕获 `ExcelDataConvertException` 转为结构化 `ExcelErrorRow`、`validationGroups` 分组校验、自定义 `RowValidator<T>` 跨列校验、同步有界模式专属的合并单元格向下自动回填（`autoFillMergedRegion`）、同步聚合与流式分批回调（`dataConsumer` / `rowDataConsumer`）、`O(batchSize)` 流式错误消费（`streamingErrorConsumer`）、`ExcelReadProgress` 节流进度与外部取消探针/线程中断即时终止（抛出 `ExcelCancelledException`）。
_Avoid_: ValidateListener, ExcelImportListener, ValidationProcessor

**ExcelFeedbackUtil**:
校验失败单元格标红与批注回写工具，面向小文件原工作簿改写场景利用 POI 样式引擎通过工作簿级 `CellStyle` 克隆缓存无损继承原单元格的数字/日期格式与字体边框，支持按 `sheetIndex` 指定目标工作表将校验失败的单元格背景填充为柔和浅红（`IndexedColors.ROSE`）并挂载包含具体失败原因的悬浮批注（`Comment`），输出业务人员可直接修正并重新上传的“错题集”反馈文件；万级以上大数据集改用抗 OOM 的 `StreamingFailSplitWriter`。
_Avoid_: ErrorCellMarker, AnnotationWriter, ErrorFeedbackWriter

**DropdownSheetWriteHandler**:
防呆模板下拉约束拦截器，配合属性级注解 `@ExcelDropdown` 在工作表创建完毕后（`afterSheetCreate`）自动为对应列注册 Excel 原生 `DataValidation` 下拉选单，支持固定字符数组或优先从 Spring 容器获取的动态 `DropdownProvider` SPI。当下拉选项拼接总长度超出 Excel 单行公式上限（255 字符）时，自动创建隐藏字典工作表（Hidden Dictionary Sheet）并通过跨表名称引用突破超长下拉选单限制。
_Avoid_: DropdownHandler, SelectValidationHandler, ComboBoxSheetHandler

**PromptHeadWriteHandler**:
防呆模板表头批注指南拦截器，配合属性级注解 `@ExcelPrompt` 在表头单元格渲染后（`afterCellDispose`）挂载包含填写规范、示例或格式要求的悬浮批注，降低用户手工填报错误率。
_Avoid_: HeadPromptHandler, HeaderCommentHandler, TipHeadWriter

**ExcelEnumConverter**:
双向枚举转义转换器，配合属性级/类型级注解 `@ExcelEnum`，在导出时自动将枚举对象或编码（`codeField`）翻译为易读的文本描述（`textField`），在导入时自动根据中文描述还原为枚举实例或编码，内置并发安全的双向映射缓存。
_Avoid_: EnumConverter, EnumCodeConvert, FastEnumMapping

**ExcelDictConverter**:
业务字典双向转义转换器，配合属性级注解 `@ExcelDict` 与 `DictProvider` SPI，支持在 Spring 容器环境中解耦调用底层字典服务进行类型编码与展示标签的双向映射。
_Avoid_: DictConverter, DictionaryTranslator, DictBridge

**MergeCellWriteHandler**:
相邻行单元格纵向动态合并拦截器，配合属性级注解 `@ExcelMerge`，在工作表写入完毕后（`afterSheetDispose`）自动识别指定列在连续行中的相同数值并实施纵向合并，支持父子列级联约束防误合并。
_Avoid_: CellMergeHandler, AutoMergeProcessor, RowMergeInterceptor

**ExcelTheme**:
声明在实体类上的企业级 Excel 模版主题注解，用于指定主题枚举名称或值（`ExcelThemeEnum`）、是否开启斑马纹交替底色、是否自适应列宽、列宽上下限及正文字体名称。
_Avoid_: SheetThemeAnnotation, StyleAnnotation

**ExcelThemeEnum**:
企业级 Excel 预设多模版主题枚举，封装表头背景色、表头字体颜色、正文字体及斑马纹浅底色等元数据配置。默认推荐为极简白（`MINIMAL_CLEAN`，表头无底色加粗，正文纯白，保留细灰实线网格边框）；并开箱即用支持石墨灰（`CLASSIC_GREY`，厚重工业石墨灰表头 `#B0B7C0` 搭配黑色加粗字体，正文浅灰斑马纹 `#DEE2E6` 规律交替）、商务蓝（`BUSINESS_BLUE`）、清新绿（`FRESH_GREEN`）与暖阳橙（`WARM_ORANGE`）等多模版样式。
_Avoid_: StyleTheme, ColorScheme, ExcelSkin

**SmartAutoColumnWidthWriteHandler**:
智能自适应列宽拦截器，按中文字符（2.0 字符宽）与英文字符（1.0 字符宽）精准加权计算列宽并预留安全内边距，提供 `minColumnWidth` 与 `maxColumnWidth` 上下限阈值保护，彻底避免短表头截断与长数字 `###` 溢出。
_Avoid_: AutoWidthHandler, ColumnResizeListener, BestFitWidthStrategy

**ExcelThemeWriteHandler**:
企业级主题与无损行级斑马纹样式写入拦截器，基于 `(Workbook, baseStyleIndex)` 克隆缓存构建奇偶行样式，在渲染现代字体、细灰色网格边框与交替底纹的同时 100% 保留 `@NumberFormat`、`@DateTimeFormat` 与单元格原有对齐配置，并实现 `NotRepeatExecutor` 防重复挂载。
_Avoid_: ThemeStyleStrategy, ZebraWriteHandler, SheetColorizer

**AsyncExportTaskService**:
异步海量导出任务中心服务 SPI，定义大报表后台受管异步排队、上下文感知提交（`submit(taskName, ContextualExportTaskExecutor)` 注入 `ExportTaskContext`）、实时进度百分比上报（`updateProgress`）、轮询查询、原子取消与过期清理契约；单机实现 `InMemoryAsyncExportTaskService` 依托 Core `AsyncExecutorFactory`（平台/虚拟线程自适应 + 四维上下文透传）与有界 `ConcurrentLruCache`（淘汰自动删盘），分布式实现 `RedisAsyncExportTaskService` 采用全状态机原子 Lua CAS、跨节点取消心跳传播与分批 `UNLINK` 清理，均强制支持 `AsyncOwnerIsolation` 属主隔离。
_Avoid_: ExportTaskManager, AsyncTaskQueue, BackgroundExcelWorker

**FailSplitFeedback**:
差错数据隔离提取与精简纠错导出能力，在 JSR-303 批量校验导入时，将校验失败的记录自动剥离并生成专属纠错 Excel（包含聚合的错误原因汇总列与出错单元格粉红高亮），实现“成功数据自动入库，失败数据仅下载差错子集修正重传”。
_Avoid_: ErrorSplitter, FailedRowDumper, ErrorSubsetExporter

**FailSplitRowWriteHandler**:
差错数据隔离导出行级样式拦截器，支持全量（`exportFailedRows`）与批感知流式刷新（`StreamingFailSplitWriter` 每次写入前绑定批上下文并在批后清理释放内存）双模式，自动在实体列末尾追加【失败原因】列（流式模式下支持可选追加【原始行号】列），通过工作簿级 `CellStyle` 克隆缓存无损保留原单元格数据格式并将出错单元格背景标色为警示浅粉红，按需受控挂载或关闭悬浮批注以规避 SXSSF 批注堆溢出。
_Avoid_: ErrorRowHighlighter, FailedRowStyler

**SmartImageConverter**:
多媒体图片智能自适应转换器，配合属性级注解 `@ExcelImage`，零配置自动识别并加载网络 HTTP(S) 图片 URL、Base64 编码（纯 Base64 优先于本地文件开关）、本地路径及原始字节流；复用 Core `NetUtil.isInternalOrReservedAddress` 阻断私网/环回/云元数据 SSRF，通过 IP Pinning（HTTP `Host` 头与 HTTPS `PinnedAddressSslSocketFactory` 保留 SNI）根治 DNS Rebinding TOCTOU，支持域名白名单、图片魔数校验、`Proxy.NO_PROXY`、超时/容量上限及 `failOnImageError` 严格失败开关。
_Avoid_: UrlPictureConverter, UniversalImageLoader, PhotoCellAdapter

**ExcelWatermarkUtil**:
工作表水印图像生成工具，基于 Java 2D 与跨 OS CJK 字体自动探测动态绘制半透明防伪文字切片（默认 -30° 倾角，支持自定义角度与尺寸边界 Fail-Fast 校验），供 `WatermarkSheetWriteHandler` 注入背景图层。
_Avoid_: WatermarkHelper, SheetStampUtil

**WatermarkSheetWriteHandler**:
工作表透明防拍照暗水印写入拦截器，通过读取 `XSSFWorkbook#getAllPictures()` 真实 `PackagePartName` 将防伪切片注入工作表底层背景图（彻底避免与 `@ExcelImage` 混用时的图片路径错位），零点击遮挡；支持自定义旋转角度与工作表只读密码保护。
_Avoid_: BackgroundWatermarkHelper, ExcelWatermarkFilter, AntiphotoStamp

**StreamingPageExportTemplate**:
流式大数据分页导出执行模板，解耦内存爆炸风险，基于 `ReentrantLock` 保障虚拟线程友好（防 Carrier Pinning）的并发写入安全，按步长分页拉取数据并实时刷入 Fesod 工作簿流，支持在行数达到单工作表上限时自动无缝跨 Sheet 轮转、导出进度实时回调、批间取消探针（`cancelledChecker` 与线程中断联动，命中即刻停写清理并抛出 `ExcelCancelledException`）以及整工作簿 AES-256 加密封包。
_Avoid_: CursorExcelExporter, ChunkExportHelper, BigDataExporter

**StreamingFailSplitWriter**:
面向大数据集的抗 OOM 流式差错隔离写入器，支持 `OutputStream` 与懒初始化 `Supplier<OutputStream>`（0 错误默认不写空文件，可选 `writeHeaderWhenEmpty`），支持分批追加失败行与【失败原因】列（可选末尾追加【原始行号】列）、出错单元格浅粉红标红、默认关闭 SXSSF 悬浮批注防堆溢出（可按需开启或限行）、`maxPreviewErrors`（剥离 `rowData` 的轻量内存预览）与 `maxWriteRows` 双正交上限保护、跨 Sheet 轮转及可选整工作簿 AES-256 加密。
_Avoid_: StreamErrorExporter, BatchFailWriter, BigErrorExcelWriter

**RedisAsyncExportTaskService**:
基于分布式 Redis 的集中式异步导出任务中心实现，支持任务元数据管理、状态机流转与执行进度跨多实例协同轮询，具备 TTL 自动延期、心跳续期、租约超时自愈以及基于过期索引的分布式存储文件（`ExportFileStorage`）对称回收能力。
_Avoid_: RedisTaskManager, DistributedExportWorker, ClusterTaskCenter

**ExportFileStorage**:
异步海量导出文件持久化与分发 SPI 门面，解耦底层具体存储介质，提供文件暂存、流式读取、预签名直链生成与生命周期清理契约。
_Avoid_: FileRepository, ExcelBlobService, DiskStorageDriver

**ExcelHeaderValidator**:
导入表头契约前置校验监听拦截器，在流式解析初始阶段实施严格（`STRICT`）或宽松（`LOOSE`）的列名与序列一致性比对，首行失配即刻 Fail-Fast 熔断阻断。
_Avoid_: HeaderMatcher, TitleChecker, HeadSchemaValidator

**HeaderValidationStrategy**:
导入表头契约校验策略枚举，定义 `STRICT`（严格比对列名与排列顺序且不允许未知多余列）、`LOOSE`（宽松比对全部必填列名存在性）与 `DISABLED`（跳过表头契约检查）。
_Avoid_: HeaderMode, HeaderCheckType

**ExcelReadResult**:
行级 JSR-303 数据校验综合结果容器载荷，封装成功通过约束的强类型实体集合（`data`）、携带真实 1-based 物理行号的无侵入有效记录视图（`List<ExcelRowData<T>> rowRecords`，`getRowRecords()`）、行级错误明细列表（`List<ExcelErrorRow>`）以及是否触发最大错误阈值熔断状态。
_Avoid_: ValidateResult, ImportResultModel

**ExcelRowData**:
不可变有效导入行与 1-based 物理行号关联载体 Record（`int rowIndex`, `T data`），解耦模型类自身字段定义，供业务层在“前置 JSR-303 格式校验 -> 后置数据库唯一性批量校验 -> 合并回写 `ExcelFeedbackUtil` 标红”闭环中零错位提取每条合法数据的物理 Excel 行号。
_Avoid_: RowRecordVO, ValidRowWrapper, IndexedRowData

**ExcelRowAware**:
可选导入模型物理行号回填契约接口（`setRowIndex(Integer rowIndex)`），供需要导入 DTO/VO 直接持有 1-based 物理行号的场景按需实现（对应属性须标注 `@ExcelIgnore` 防列映射错乱）。
_Avoid_: RowIndexCapable, TrackableExcelModel

**ExcelErrorRow**:
行级与单元格级校验错误详情强类型载荷，记录失败记录对应的 1-based 物理行号、0-based 列索引、最末级列标题、实体属性名、语义化错误信息及未通过校验的原始字段值；内置依托 `ExcelColumnMetadataResolver` 的便捷静态构建方法组 `of(...)`（支持字段名及基于 Core `PropertyFunc` 的类型安全 Lambda 重载，未知字段直接 Fail-Fast 抛出 `IllegalArgumentException` 防 `ExcelFeedbackUtil` 错回 A 列）及整行级业务冲突工厂 `ofRow(...)`。
_Avoid_: ValidationError, CellErrorInfo

**ExcelMultiSheetResult**:
异构多工作表流式解析与校验聚合结果容器载荷，按工作表序号或 Sheet 名称分别存放对应异构实体模型的数据列表、携带真实 1-based 物理行号的有效行视图（`List<ExcelRowData<T>>`，`getSheetRowRecords` / `getIndexedRowRecords` / `getNamedRowRecords`）与行级 JSR-303 校验错误明细（`ExcelErrorRow`），提供强类型泛型安全提取与跨表错误汇总方法，无数据或流式消费模式下保底返回不可变空列表。
_Avoid_: MultiSheetData, MultiSheetResponse

**ExcelValidationException**:
Excel 数据校验与业务契约失配语义化异常，继承自框架统一业务异常体系，用于在快速失败模式或工作簿加密访问密码校验失败时向外抛出。
_Avoid_: SheetValidationException, ExcelBizException

**ExcelCancelledException**:
Excel 流式导出与导入命中外部取消探针或线程中断时抛出的统一受控领域异常，继承 `BusinessException`（409 CONFLICT），携带取消操作类型（`Operation.EXPORT` / `IMPORT`）与取消前已处理行数。
_Avoid_: ExportAbortException, ImportStoppedException, CancelExcelException

**ExcelReadProgress**:
流式导入解析进度不可变快照 Record，封装已解析总行数、合法行数、失败行数及工作表估算总行数，默认按批次步长节流上报并在完结时兜底回调。
_Avoid_: ImportProgressInfo, ReadProgressDTO, ParseStats

**ExcelHeaderValidationException**:
导入表头契约不满足时抛出的专用强类型异常，继承自 `ExcelValidationException`，携带生效策略、期望表头清单、实际提取表头清单及缺失或冗余的列名列表。
_Avoid_: HeaderMismatchException, SchemaValidationException

**FormulaProtectionCellWriteHandler**:
Excel 公式注入（CSV/Formula Injection）安全防御拦截器，配合 `@ExcelFormulaAllowed` 注解，写出时自动对以 `=+-@\t\r` 起始的文本字面量增加防注入前缀单引号并支持合法公式豁免。
_Avoid_: CsvInjectionFilter, FormulaSanitizer, ExcelEscapeHandler, FormulaInjectionWriteHandler

**FormulaProtectionStringConverter**:
公式防注入字符串反转译转换器，在读取阶段透明识别并反向剥离前置单引号防注入字符，保障业务层获取到 100% 原始真实明文字符串。
_Avoid_: FormulaUnescapeConverter, InjectionStringCleaner

**ExcelSecurityUtil**:
Excel 安全、公式注入防御与整工作簿 AES-256 原生加解密工具门面，双向识别与转译/还原公式前缀字符，并基于 Apache POI Agile Encryption 算法实现全文件强加解密与透明流式解密。
_Avoid_: ExcelCryptor, WorkbookCipherUtil

**ColumnLockSheetWriteHandler**:
列级可编辑性锁定与部分只读细粒度控制拦截器，配合属性级注解 `@ExcelColumnLock`，在工作表密码锁定生效的前提下精准放行指定列的单元格编辑权限。
_Avoid_: CellLockHandler, ColumnProtectWriter, EditableColumnStrategy, ColumnLockWriteHandler

**I18nHeadWriteHandler**:
国际化多语言表头动态转译拦截器，自动识别 `{i18n:key}` 格式的表头声明，联动 Spring `MessageSource` 与当前请求区域（Locale）动态完成表头本地化翻译。
_Avoid_: LocaleHeaderWriter, MultiLangHeaderHandler, TranslationInterceptor

**ExcelReaderBuilder**:
Fluent 链式多 Sheet 流式读取构建器，允许在单次 I/O 流生命周期内为同一个工作簿编排多个不同工作表（Sheet）的读取契约，支持按索引/表名寻址、异构数据模型映射、多 Sheet 表头契约校验与 JSR-303 行级校验、分批回调与全量聚合双模消费，在聚合模式下同步保留 1-based 物理行号视图（`ExcelRowData`）并在全模式兼容回填 `ExcelRowAware#setRowIndex`（流式分批模式严守 O(1) 恒定内存不累积 `rowRecords`），实现读写对称完备性。默认单表行数上限 `100,000` 行、总行数上限 `200,000` 行防 OOM。
_Avoid_: MultiSheetReader, SheetReaderHelper, ExcelStreamReader, ExcelReadSession

**ExcelColumnMetadataResolver**:
实体列索引与属性元数据统一解析器，收敛跨读写链路（`ExcelUtil`、`BatchValidationListener`、`ExcelHeaderValidator`、`DropdownSheetWriteHandler`、`ColumnLockSheetWriteHandler`）的字段扫描逻辑，严格对齐 `@ExcelIgnore`、`transient`、`static`、类级 `@ExcelIgnoreUnannotated` 以及 `@ExcelProperty(index / value)` 显式列序语义。
_Avoid_: ColumnScanner, FieldIndexHelper, ExcelPropertyReflector

**ColumnProjection**:
强类型 VO 动态列投影能力，支持通过 `includeColumns` / `excludeColumns` 动态裁切需要输出的属性列，未选中的列物理剔除且保留列自动紧凑左移排版，100% 继承实体注解（脱敏、主题、枚举转义与列宽补偿）。
_Avoid_: ColumnFilter, FieldSelector, DynamicColumnFilter, ColumnPruner

**WorkbookEncryption**:
整工作簿工业级 AES-256 原生强加解密体系，基于 POI 原生 `EncryptionInfo` 与 Agile Encryption 算法实现，提供全文件密码加密封包与透明解密流还原，配合磁盘受管临时文件防 OOM 缓冲与确定性销毁。
_Avoid_: ExcelCryptor, PoiEncryptor, FilePasswordProtector, SheetEncryption

**ExcelWebUtil**:
Web HTTP 文件导出专职门面工具，复用 Core `FileUtil.cleanFilename` 净化危险文件名并封装符合 RFC 5987 / RFC 6266 标准的 UTF-8 中文下载头，统一覆盖 XLSX 与 CSV（`toCsvResponseEntity` / `exportCsv` / `exportDynamicCsv`）及多列表填充（`toResponseEntityFillMulti` / `fillMulti`）的一等公民 `ResponseEntity<StreamingResponseBody>` 与 `HttpServletResponse` 门面；内置带环引用与深度护栏的客户端中断（`ClientAbortException`）抑制，且严格透传 `java.lang.Error`。
_Avoid_: ExcelHttpUtil, WebExportHelper, DownloadUtil, ServletExcelWriter

**ExcelCsvEngine**:
基于 Apache Commons CSV（随 Fesod 传递引入，零新依赖）的一等公民 CSV 流式安全读写引擎，100% 复用 `ateng-boot-excel` 既有注解体系（`@ExcelProperty`、`@ExcelSensitive`、`IBaseEnum`/`@ExcelEnum`/`@ExcelDict`、`{i18n:...}`、`@DateTimeFormat`/`@NumberFormat` 与 `BatchValidationListener`），默认 UTF-8 + BOM 防乱码、支持自定义字符集/分隔符与分批流式 `CsvStreamWriter`，并内置 CWE-1236 公式防注入与读取对称反转译。
_Avoid_: CsvHelper, CsvParserUtil, PlainCsvWriter

**ExportTaskContext**:
上下文感知异步导出任务运行时句柄（配合 `ContextualExportTaskExecutor` 注入），直接提供 `getTaskId()`、`updateProgress(int)`、`isCancelled()`/`checkCancelled()` 及提交期属主/追踪元数据，彻底消除手工 `AtomicReference + Thread.sleep` 忙等模式。
_Avoid_: AsyncJobContext, ExportRunContext

**AsyncOwnerIsolation**:
异步导出任务查询与取消的属主隔离策略枚举，提供 `NONE`（默认兼容）、`TENANT`（同租户隔离）与 `USER_AND_TENANT`（同租户且同操作人隔离），越权或匿名访问执行 Fail-Closed `403 FORBIDDEN` 阻断并记录安全指标。
_Avoid_: TaskAccessMode, ExportScopePolicy

**RowValidator**:
导入行级自定义业务规则校验函数式接口（`validate(ExcelRowData<T>, Consumer<ExcelErrorRow>)`），与 JSR-303 注解校验互补，用于承载跨字段关联与文件内去重等业务规则并将错误统一汇入聚合、流式消费、熔断与可视化反馈闭环。
_Avoid_: CustomRowChecker, BizLineValidator

**SummaryRowWriteHandler**:
工作表页脚动态汇总行写入拦截器（配套 `SummaryAggregationType`：`SUM`/`AVERAGE`/`COUNT`/`MAX`/`MIN`，以及同组报表增强拦截器 `FreezePaneSheetWriteHandler`、`AutoFilterSheetWriteHandler`、`ForceFormulaRecalcWorkbookWriteHandler`），在数据区末尾自动追加原生 Excel 公式或服务端静态合计值并强制工作簿打开即重算。
_Avoid_: FooterTotalHandler, SheetFooterWriter

**AutoEnumDictDelegatingConverter**:
零样板标量字段自动双向委托转换器，当实体类存在标注 `@ExcelEnum` 或 `@ExcelDict` 的 `String`/`Integer`/`Long`/`Short`/`Byte` 字段时按需自动注册，免去手工编写 `@ExcelProperty(converter = ...)`，未标注同类字段透明回退至 Fesod 原生默认转换器。
_Avoid_: SmartScalarConverter, AutoDictAdapter

**ExcelMetricsRecorder**:
Excel 低基数可观测性指标 SPI（默认 `NOOP`，存在 Micrometer 时由 `ExcelMetricsConfiguration` 条件装配 `ExcelMetrics` 上报操作耗时、读写行数、校验事件、安全阻断与异步任务状态 5 项低基数指标，并由 `ExcelStaticFacadesLifecycle` 随容器生命周期归属权复位）。
_Avoid_: ExcelTelemetry, ExcelMonitorBridge
