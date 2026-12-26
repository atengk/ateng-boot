package io.github.atengk.boot.sample.excel.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.listener.BatchValidationListener;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadProgress;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.streaming.StreamingFailSplitWriter;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.enums.SampleGenderEnum;
import io.github.atengk.boot.sample.excel.vo.OnboardingImportVO;
import io.github.atengk.boot.sample.excel.vo.OnboardingLongDropdownVO;
import io.github.atengk.boot.web.annotation.WebLog;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 员工入职导入与校验防呆控制器（入职防呆域示例）
 * <p>
 * 覆盖智能防呆模板生成、纯 cURL 体验样本下载、严格/宽松表头契约校验、
 * JSR-303 行级校验复合结果、差错剥离导出、红字批注错误回写及大数据量分批消费。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-08
 */
@RestController
@RequestMapping("/sample/excel/onboarding")
public class OnboardingImportController {

    /**
     * 端点 1：下载员工入职防呆导入模板（含下拉选单 @ExcelDropdown 与表头悬浮批注 @ExcelPrompt）
     *
     * @param response HTTP Servlet 响应对象
     * @param fileName 模板文件名
     * @throws IOException IO 异常
     */
    @GetMapping("/template")
    @WebLog(value = "下载入职防呆导入模板", printParams = false, printResult = false, printCostTime = true)
    public void downloadTemplate(
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工入职防呆导入模板.xlsx") String fileName) throws IOException {
        ExcelWebUtil.exportTemplate(response, fileName, OnboardingImportVO.class);
    }

    /**
     * 端点 1B：下载突破 255 字符限制的隐藏字典工作表防呆模板（_ateng_dropdown_dict + ResponseEntity 流式响应）
     *
     * @param fileName 模板文件名
     * @return 包含超长动态下拉与隐藏字典表的流式响应实体
     */
    @GetMapping("/template-long-dropdown")
    @WebLog(value = "下载超长下拉隐藏字典表模板", printParams = false, printResult = false, printCostTime = true)
    public ResponseEntity<StreamingResponseBody> downloadLongDropdownTemplate(
            @RequestParam(value = "fileName", defaultValue = "入职成本中心_超长下拉隐藏字典模板.xlsx") String fileName) {
        return ExcelWebUtil.toResponseEntityTemplate(fileName, "超长下拉入职模板", OnboardingLongDropdownVO.class);
    }

    /**
     * 端点 2：下载纯合规模拟数据 Excel 文件（供客户端或 cURL 一键体验校验成功导入）
     *
     * @param response HTTP Servlet 响应对象
     * @param fileName 数据文件名
     * @throws IOException IO 异常
     */
    @GetMapping("/sample-valid")
    @WebLog(value = "下载合规测试样本", printParams = false, printResult = false, printCostTime = true)
    public void downloadValidSample(
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工入职合规测试样本.xlsx") String fileName) throws IOException {
        List<OnboardingImportVO> data = createValidSampleList();
        ExcelWebUtil.export(response, fileName, data, OnboardingImportVO.class);
    }

    /**
     * 端点 3：下载包含脏数据的模拟测试 Excel 文件（供客户端或 cURL 一键体验校验失败与错误回写）
     *
     * @param response HTTP Servlet 响应对象
     * @param fileName 数据文件名
     * @throws IOException IO 异常
     */
    @GetMapping("/sample-dirty")
    @WebLog(value = "下载脏数据测试样本", printParams = false, printResult = false, printCostTime = true)
    public void downloadDirtySample(
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工入职含错测试样本.xlsx") String fileName) throws IOException {
        List<OnboardingImportVO> data = createDirtySampleList();
        ExcelWebUtil.export(response, fileName, data, OnboardingImportVO.class);
    }

    /**
     * 端点 4：快速前置表头契约校验（仅扫描表头行即刻关闭，不解析后续数据行）
     *
     * @param file     上传的 Excel 文件
     * @param strategy 校验策略（STRICT / LOOSE / DISABLED，默认 STRICT）
     * @return 校验通过提示
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/validate-header", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "前置表头契约校验", printParams = true, printResult = true, printCostTime = true)
    public Result<String> validateHeader(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "strategy", defaultValue = "STRICT") HeaderValidationStrategy strategy) throws IOException {
        try (InputStream in = file.getInputStream()) {
            ExcelUtil.validateHeader(in, OnboardingImportVO.class, strategy);
            return Result.success("表头契约校验通过 [" + strategy.name() + "]");
        }
    }

    /**
     * 端点 5：强类型同步读取与 JSR-303 格式校验（返回合法数据与错误明细，支持按次覆写 maxSyncRows）
     *
     * @param file           上传的 Excel 文件
     * @param headerStrategy 表头校验策略（默认 LOOSE）
     * @param maxErrorRows   最大错误熔断行数（默认 100）
     * @param maxSyncRows    本次调用覆写的同步读取安全行数上限（可选；{@code <= 0} 表示本次不限制）
     * @return 复合校验读取结果
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/import-result", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "入职数据读取与行级校验", printParams = false, printResult = true, printCostTime = true)
    public Result<ExcelReadResult<OnboardingImportVO>> importWithResult(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "headerStrategy", defaultValue = "LOOSE") HeaderValidationStrategy headerStrategy,
            @RequestParam(value = "maxErrorRows", defaultValue = "100") int maxErrorRows,
            @RequestParam(value = "maxSyncRows", required = false) Integer maxSyncRows) throws IOException {
        try (InputStream in = file.getInputStream()) {
            ExcelReadResult<OnboardingImportVO> result = maxSyncRows != null
                    ? ExcelUtil.readWithResult(in, OnboardingImportVO.class, headerStrategy, maxErrorRows, maxSyncRows)
                    : ExcelUtil.readWithResult(in, OnboardingImportVO.class, headerStrategy, maxErrorRows);
            return Result.success(result);
        }
    }

    /**
     * 端点 6：提取导入失败行并单独导出为纯数据报表（差错剥离）
     *
     * @param file     上传的 Excel 文件
     * @param response HTTP Servlet 响应对象
     * @param fileName 导出文件名
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/export-failed-rows", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "导入差错数据剥离导出", printParams = false, printResult = false, printCostTime = true)
    public void exportFailedRows(
            @RequestParam("file") MultipartFile file,
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工入职导入失败明细.xlsx") String fileName) throws IOException {
        try (InputStream in = file.getInputStream()) {
            ExcelReadResult<OnboardingImportVO> result = ExcelUtil.readWithResult(in, OnboardingImportVO.class);
            ExcelWebUtil.exportFailedRows(response, fileName, OnboardingImportVO.class, result.getFailedData(), result.getErrors());
        }
    }

    /**
     * 端点 7：生成带红字高亮与悬浮批注的原样反馈错误 Excel（回写错题集）
     *
     * @param file     上传的 Excel 文件
     * @param response HTTP Servlet 响应对象
     * @param fileName 导出文件名
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/export-feedback", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "导入错误原样标红批注回写反馈", printParams = false, printResult = false, printCostTime = true)
    public void exportErrorFeedback(
            @RequestParam("file") MultipartFile file,
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工入职导入错误反馈_标红批注.xlsx") String fileName) throws IOException {
        byte[] bytes = file.getBytes();
        ExcelReadResult<OnboardingImportVO> result;
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            result = ExcelUtil.readWithResult(in, OnboardingImportVO.class);
        }
        try (InputStream originalIn = new ByteArrayInputStream(bytes)) {
            ExcelWebUtil.exportErrorFeedback(response, fileName, originalIn, result.getErrors());
        }
    }

    /**
     * 端点 6B：基于 ResponseEntity&lt;StreamingResponseBody&gt; 剥离导出导入失败行报表
     *
     * @param file     上传的 Excel 文件
     * @param fileName 导出文件名
     * @return 包含失败行差错明细的流式响应实体
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/export-failed-rows-entity", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "差错数据 ResponseEntity 剥离导出", printParams = false, printResult = false, printCostTime = true)
    public ResponseEntity<StreamingResponseBody> exportFailedRowsEntity(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "fileName", defaultValue = "员工入职导入失败明细_流式.xlsx") String fileName) throws IOException {
        ExcelReadResult<OnboardingImportVO> result;
        try (InputStream in = file.getInputStream()) {
            result = ExcelUtil.readWithResult(in, OnboardingImportVO.class);
        }
        return ExcelWebUtil.toResponseEntityFailedRows(fileName, OnboardingImportVO.class, result.getFailedData(), result.getErrors());
    }

    /**
     * 端点 7B：基于 ResponseEntity&lt;StreamingResponseBody&gt; 原样标红并回写错误批注
     *
     * @param file     上传的 Excel 文件
     * @param fileName 导出文件名
     * @return 包含原表标红与批注反馈的流式响应实体
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/export-feedback-entity", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "错误反馈 ResponseEntity 标红回写", printParams = false, printResult = false, printCostTime = true)
    public ResponseEntity<StreamingResponseBody> exportErrorFeedbackEntity(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "fileName", defaultValue = "员工入职导入错误反馈_流式.xlsx") String fileName) throws IOException {
        byte[] bytes = file.getBytes();
        ExcelReadResult<OnboardingImportVO> result;
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            result = ExcelUtil.readWithResult(in, OnboardingImportVO.class);
        }
        return ExcelWebUtil.toResponseEntityErrorFeedback(fileName, new ByteArrayInputStream(bytes), result.getErrors());
    }

    /**
     * 端点 7C：两阶段校验（JSR-303 格式校验 + 物理行号追踪下的批内唯一性业务校验）并精确标红回写
     *
     * @param file     上传的 Excel 文件
     * @param fileName 反馈文件名
     * @return 包含两阶段合并错题批注的流式响应实体
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/import-two-phase-feedback", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "两阶段校验与精确行号回写", printParams = false, printResult = false, printCostTime = true)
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
        return ExcelWebUtil.toResponseEntityErrorFeedback(fileName, new ByteArrayInputStream(bytes), mergedErrors);
    }

    /**
     * 端点 8：大数据量分批流式校验与消费（防内存溢出 OOM）
     *
     * @param file      上传的 Excel 文件
     * @param batchSize 单批次消费大小（默认 100）
     * @return 批处理聚合摘要统计
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/import-batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "入职数据流式分批校验消费", printParams = true, printResult = true, printCostTime = true)
    public Result<Map<String, Object>> importBatch(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "batchSize", defaultValue = "100") int batchSize) throws IOException {
        AtomicInteger totalSuccess = new AtomicInteger(0);
        List<ExcelErrorRow> errorRows = new CopyOnWriteArrayList<>();

        try (InputStream in = file.getInputStream()) {
            ExcelUtil.readBatchWithValidation(
                    in,
                    OnboardingImportVO.class,
                    batchSize,
                    batchList -> totalSuccess.addAndGet(batchList.size()),
                    errorRows::addAll
            );
        }

        return Result.success(Map.of(
                "totalSuccess", totalSuccess.get(),
                "totalErrors", errorRows.size(),
                "errors", errorRows
        ));
    }

    /**
     * 端点 9：流式物理行号回调（ExcelRowData）、进度节流（ExcelReadProgress）、取消探针与轻量错误预览闭环
     *
     * @param file             上传的 Excel 文件
     * @param batchSize        分批消费大小（默认 50）
     * @param maxPreviewErrors 内存错误预览上限（默认 20，自动剥离 rowData）
     * @param maxWriteRows     流式差错写盘上限（默认 1000）
     * @param progressInterval 进度快照间隔行数（可选，未传则跟随 batchSize）
     * @param cancelAtRow      测试取消触发行号（大于 0 且达到该 1-based 物理行号后触发取消，0 表示不取消）
     * @return 流式读取摘要、物理行号、进度快照与轻量预览
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/import-streaming-rows", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "流式物理行号导入与轻量错误预览", printParams = true, printResult = false, printCostTime = true)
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

    /**
     * 端点 10：抗 OOM 流式校验与流式差错隔离 Excel 下载（含【原始行号】+【失败原因】+ ROSE 标红，默认关闭批注）
     *
     * @param file         上传的 Excel 文件
     * @param batchSize    分批消费大小（默认 100）
     * @param maxWriteRows 最大写盘失败行数上限（默认 10000）
     * @param fileName     下载纠错文件名
     * @return 流式纠错工作簿响应实体
     * @throws IOException IO 异常
     */
    @PostMapping(value = "/export-streaming-failed-rows", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "抗 OOM 流式差错隔离导出", printParams = false, printResult = false, printCostTime = true)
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
                             .includeRowIndexColumn(true)
                             .writeHeaderWhenEmpty(true)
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

    /**
     * 端点 10：高级组合校验导入（捕获单元格类型转换异常 + 自定义 RowValidator 邮箱去重与业务规则 + 可选合并单元格自动回填）
     */
    @PostMapping(value = "/import-advanced", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "入职数据高级组合校验导入", printParams = false, printResult = true, printCostTime = true)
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

    // ==================== 业务模拟数据生成 ====================

    private List<OnboardingImportVO> createValidSampleList() {
        return List.of(
                OnboardingImportVO.builder()
                        .name("张三")
                        .phone("13800138000")
                        .email("zhangsan@example.com")
                        .gender(SampleGenderEnum.MALE)
                        .department("研发部")
                        .status("1")
                        .expectedSalary(new BigDecimal("18000.00"))
                        .entryDate(LocalDate.of(2026, 11, 1))
                        .build(),
                OnboardingImportVO.builder()
                        .name("李四")
                        .phone("13900139000")
                        .email("lisi@example.com")
                        .gender(SampleGenderEnum.FEMALE)
                        .department("市场部")
                        .status("2")
                        .expectedSalary(new BigDecimal("15000.00"))
                        .entryDate(LocalDate.of(2026, 11, 5))
                        .build(),
                OnboardingImportVO.builder()
                        .name("王五")
                        .phone("13700137000")
                        .email("wangwu@example.com")
                        .gender(SampleGenderEnum.MALE)
                        .department("财务部")
                        .status("1")
                        .expectedSalary(new BigDecimal("16000.00"))
                        .entryDate(LocalDate.of(2026, 11, 10))
                        .build()
        );
    }

    private List<OnboardingImportVO> createDirtySampleList() {
        return List.of(
                OnboardingImportVO.builder()
                        .name("合规候选人")
                        .phone("13800000000")
                        .email("pass@example.com")
                        .gender(SampleGenderEnum.MALE)
                        .department("研发部")
                        .status("1")
                        .expectedSalary(new BigDecimal("20000.00"))
                        .entryDate(LocalDate.of(2026, 11, 1))
                        .build(),
                OnboardingImportVO.builder()
                        .name("") // 姓名为空
                        .phone("110") // 手机号格式不合法
                        .email("bad-email") // 邮箱格式错误
                        .gender(SampleGenderEnum.FEMALE)
                        .department("研发部")
                        .status("1")
                        .expectedSalary(new BigDecimal("-1000.00")) // 薪资必须大于 0
                        .entryDate(LocalDate.of(2026, 11, 1))
                        .build(),
                OnboardingImportVO.builder()
                        .name("李雷")
                        .phone("13800") // 手机号格式错误
                        .email("invalid@") // 邮箱格式错误
                        .gender(null) // 性别为空
                        .department("") // 部门为空
                        .status("1")
                        .expectedSalary(new BigDecimal("0.00")) // 薪资非正数
                        .entryDate(LocalDate.of(2026, 12, 1))
                        .build()
        );
    }
}
