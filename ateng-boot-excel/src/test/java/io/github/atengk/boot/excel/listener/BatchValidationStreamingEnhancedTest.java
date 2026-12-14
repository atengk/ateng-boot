package io.github.atengk.boot.excel.listener;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadProgress;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.util.ExcelUtil;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 流式校验监听器物理行号回调、进度快照、O(batchSize) 流式错误消费与实时取消测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
@DisplayName("流式导入物理行号、进度与取消探针测试 (#1237)")
class BatchValidationStreamingEnhancedTest {

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MultiHeaderImportDTO {
        @ExcelProperty({"员工信息", "工号"})
        @NotBlank(message = "工号不可为空")
        private String code;

        @ExcelProperty({"员工信息", "年龄"})
        @Min(value = 18, message = "年龄不能小于 18 岁")
        private Integer age;
    }

    @AfterEach
    void tearDown() {
        Thread.interrupted();
    }

    private byte[] buildMultiHeaderMixedWorkbook() throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("入职清单");
            Row h0 = sheet.createRow(0);
            h0.createCell(0).setCellValue("员工信息");
            h0.createCell(1).setCellValue("员工信息");
            Row h1 = sheet.createRow(1);
            h1.createCell(0).setCellValue("工号");
            h1.createCell(1).setCellValue("年龄");

            // 物理第 3 行：合法 E001
            Row r3 = sheet.createRow(2);
            r3.createCell(0).setCellValue("E001");
            r3.createCell(1).setCellValue(24);

            // 物理第 4 行：空行
            sheet.createRow(3);

            // 物理第 5 行：非法 age=15
            Row r5 = sheet.createRow(4);
            r5.createCell(0).setCellValue("E002");
            r5.createCell(1).setCellValue(15);

            // 物理第 6 行：合法 E003
            Row r6 = sheet.createRow(5);
            r6.createCell(0).setCellValue("E003");
            r6.createCell(1).setCellValue(28);

            // 物理第 7 行：非法 空工号 + age=12
            Row r7 = sheet.createRow(6);
            r7.createCell(0).setCellValue("");
            r7.createCell(1).setCellValue(12);

            // 物理第 8 行：合法 E005
            Row r8 = sheet.createRow(7);
            r8.createCell(0).setCellValue("E005");
            r8.createCell(1).setCellValue(31);

            wb.write(out);
            return out.toByteArray();
        }
    }

    private byte[] buildBulkWorkbook(int validCount, int invalidCount) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("批量数据");
            Row h0 = sheet.createRow(0);
            h0.createCell(0).setCellValue("员工信息");
            h0.createCell(1).setCellValue("员工信息");
            Row h1 = sheet.createRow(1);
            h1.createCell(0).setCellValue("工号");
            h1.createCell(1).setCellValue("年龄");

            int rowIdx = 2;
            for (int i = 1; i <= validCount; i++) {
                Row row = sheet.createRow(rowIdx++);
                row.createCell(0).setCellValue("U" + i);
                row.createCell(1).setCellValue(22);
            }
            for (int i = 1; i <= invalidCount; i++) {
                Row row = sheet.createRow(rowIdx++);
                row.createCell(0).setCellValue("BAD" + i);
                row.createCell(1).setCellValue(10);
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    @Test
    @DisplayName("1. rowDataConsumer 与 readBatchRowsWithValidation：无侵入精确保留跳过空行/错误行后的 1-based 物理行号")
    void shouldCallbackExactOneBasedPhysicalRowIndexWithoutImplementingExcelRowAware() throws Exception {
        byte[] bytes = buildMultiHeaderMixedWorkbook();
        List<ExcelRowData<MultiHeaderImportDTO>> validRows = new ArrayList<>();
        List<Integer> batchSizes = new ArrayList<>();
        List<ExcelErrorRow> errors = new ArrayList<>();
        List<ExcelReadProgress> progressList = new ArrayList<>();

        ExcelUtil.readBatchRowsWithValidation(
                new ByteArrayInputStream(bytes),
                MultiHeaderImportDTO.class,
                2,
                HeaderValidationStrategy.STRICT,
                0,
                null,
                batch -> {
                    batchSizes.add(batch.size());
                    validRows.addAll(batch);
                },
                errors::addAll,
                progressList::add,
                null
        );

        assertThat(batchSizes).containsExactly(2, 1);
        assertThat(validRows).hasSize(3);
        assertThat(validRows.get(0).rowIndex()).isEqualTo(3);
        assertThat(validRows.get(0).data().getCode()).isEqualTo("E001");
        assertThat(validRows.get(1).rowIndex()).isEqualTo(6);
        assertThat(validRows.get(1).data().getCode()).isEqualTo("E003");
        assertThat(validRows.get(2).rowIndex()).isEqualTo(8);
        assertThat(validRows.get(2).data().getCode()).isEqualTo("E005");

        assertThat(errors).hasSize(3);
        assertThat(errors.stream().map(ExcelErrorRow::getRowIndex)).containsExactly(5, 7, 7);

        assertThat(progressList).isNotEmpty();
        ExcelReadProgress finalProgress = progressList.get(progressList.size() - 1);
        assertThat(finalProgress.totalReadRows()).isEqualTo(5L);
        assertThat(finalProgress.validRowCount()).isEqualTo(3L);
        assertThat(finalProgress.errorRowCount()).isEqualTo(2L);
    }

    @Test
    @DisplayName("2. ExcelReadProgress 按 progressInterval 节流回调（含合法与失败混排路径），完结时兜底上报")
    void shouldThrottleProgressAcrossBothValidAndInvalidRowsAndEmitFinalSnapshot() throws Exception {
        byte[] bytes = buildBulkWorkbook(5, 4); // 共 9 行数据
        List<ExcelReadProgress> snapshots = new ArrayList<>();

        BatchValidationListener<MultiHeaderImportDTO> listener = BatchValidationListener.builder(MultiHeaderImportDTO.class)
                .batchSize(10)
                .rowDataConsumer(batch -> {})
                .streamingErrorConsumer(err -> {})
                .progressInterval(4)
                .progressConsumer(snapshots::add)
                .build();

        ExcelUtil.read(new ByteArrayInputStream(bytes), MultiHeaderImportDTO.class, listener);

        assertThat(snapshots)
                .extracting(ExcelReadProgress::totalReadRows)
                .containsExactly(4L, 8L, 9L);
        ExcelReadProgress last = snapshots.get(snapshots.size() - 1);
        assertThat(last.validRowCount()).isEqualTo(5L);
        assertThat(last.errorRowCount()).isEqualTo(4L);
    }

    @Test
    @DisplayName("3. cancelledChecker 与线程中断：即时中断读取、抛出 ExcelCancelledException(IMPORT)、丢弃半批且不触发终态回调")
    void shouldCancelImmediatelyDiscardPendingBatchAndSkipTerminalCallbacks() throws Exception {
        byte[] bytes = buildBulkWorkbook(20, 5);
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        List<ExcelRowData<MultiHeaderImportDTO>> consumed = new ArrayList<>();
        List<ExcelErrorRow> terminalErrors = new ArrayList<>();
        List<ExcelReadProgress> progressEvents = new ArrayList<>();

        BatchValidationListener<MultiHeaderImportDTO> listener = BatchValidationListener.builder(MultiHeaderImportDTO.class)
                .batchSize(5)
                .rowDataConsumer(batch -> {
                    consumed.addAll(batch);
                    if (consumed.size() >= 10) {
                        cancelFlag.set(true);
                    }
                })
                .errorConsumer(terminalErrors::addAll)
                .progressInterval(5)
                .progressConsumer(progressEvents::add)
                .cancelledChecker(cancelFlag::get)
                .build();

        assertThatThrownBy(() -> ExcelUtil.read(new ByteArrayInputStream(bytes), MultiHeaderImportDTO.class, listener))
                .isInstanceOf(ExcelCancelledException.class)
                .satisfies(ex -> {
                    ExcelCancelledException ce = (ExcelCancelledException) ex;
                    assertThat(ce.getCode()).isEqualTo(CommonResultCode.CONFLICT.getCode());
                    assertThat(ce.getOperation()).isEqualTo(ExcelCancelledException.Operation.IMPORT);
                    assertThat(ce.getProcessedRows()).isEqualTo(10L);
                });

        assertThat(listener.isCancelled()).isTrue();
        assertThat(consumed).hasSize(10);
        // 丢弃未满批数据与未触发收尾错误回调，进度也不会补报第 11+ 行
        assertThat(listener.getValidRowRecords()).isEmpty();
        assertThat(terminalErrors).isEmpty();
        assertThat(progressEvents).hasSize(2);

        // 验证线程中断信号同样生效
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> ExcelUtil.readBatchRowsWithValidation(
                    new ByteArrayInputStream(bytes),
                    MultiHeaderImportDTO.class,
                    5,
                    HeaderValidationStrategy.LOOSE,
                    0,
                    null,
                    batch -> {},
                    null,
                    null,
                    null
            ))
                    .isInstanceOf(ExcelCancelledException.class)
                    .satisfies(ex -> assertThat(((ExcelCancelledException) ex).getOperation()).isEqualTo(ExcelCancelledException.Operation.IMPORT));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("4. streamingErrorConsumer 默认不限错误行数（突破 500 行）且保持 O(batchSize) 恒定内存；显式 maxErrorRows 仍按上限熔断并刷出末批")
    void shouldStreamErrorsWithoutDefault500CapAndFlushTailWhenExplicitMaxErrorRowsHit() throws Exception {
        byte[] bytes600 = buildBulkWorkbook(5, 600);
        List<Integer> errBatchCounts = new ArrayList<>();
        AtomicInteger totalErrCount = new AtomicInteger(0);
        List<ExcelRowData<MultiHeaderImportDTO>> validRows = new ArrayList<>();

        BatchValidationListener<MultiHeaderImportDTO> unlimitedListener = BatchValidationListener.builder(MultiHeaderImportDTO.class)
                .batchSize(100)
                .errorBatchSize(120)
                .rowDataConsumer(validRows::addAll)
                .streamingErrorConsumer(errBatch -> {
                    errBatchCounts.add(errBatch.size());
                    totalErrCount.addAndGet(errBatch.size());
                })
                .build();

        ExcelUtil.read(new ByteArrayInputStream(bytes600), MultiHeaderImportDTO.class, unlimitedListener);

        assertThat(unlimitedListener.isCircuitBroken()).isFalse();
        assertThat(validRows).hasSize(5);
        assertThat(totalErrCount.get()).isEqualTo(600);
        assertThat(errBatchCounts).containsExactly(120, 120, 120, 120, 120);
        assertThat(unlimitedListener.getErrorList()).isEmpty();
        assertThat(unlimitedListener.hasErrors()).isTrue();

        // 显式设 maxErrorRows = 10 时按 10 行熔断，且 errorBatchSize = 4 时末批 2 条和前面的 5 条合法行不丢失
        List<ExcelRowData<MultiHeaderImportDTO>> limitedValid = new ArrayList<>();
        List<ExcelErrorRow> limitedErrors = new ArrayList<>();
        ExcelUtil.readBatchRowsWithValidation(
                new ByteArrayInputStream(bytes600),
                MultiHeaderImportDTO.class,
                100,
                HeaderValidationStrategy.LOOSE,
                10,
                null,
                limitedValid::addAll,
                limitedErrors::addAll
        );
        assertThat(limitedValid).hasSize(5);
        assertThat(limitedErrors).hasSize(10);
    }

    @Test
    @DisplayName("5. Builder 互斥规则与非法参数 Fail-Fast 校验")
    void shouldFailFastOnMutuallyExclusiveConsumersOrInvalidBuilderOptions() {
        assertThatThrownBy(() -> BatchValidationListener.builder(MultiHeaderImportDTO.class)
                .dataConsumer(list -> {})
                .rowDataConsumer(list -> {})
                .build())
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> BatchValidationListener.builder(MultiHeaderImportDTO.class)
                .errorConsumer(list -> {})
                .streamingErrorConsumer(list -> {})
                .build())
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> BatchValidationListener.builder(MultiHeaderImportDTO.class)
                .maxErrorRows(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("6. 修复 readBatchWithValidation 熔断早停时末批合法数据与聚合错误完整回调")
    void shouldFlushPendingValidAndErrorsWhenLegacyReadBatchWithValidationHitsCircuitBreaker() throws Exception {
        byte[] bytes = buildBulkWorkbook(3, 15);
        List<MultiHeaderImportDTO> validOut = new ArrayList<>();
        List<ExcelErrorRow> errorOut = new ArrayList<>();

        ExcelUtil.readBatchWithValidation(
                new ByteArrayInputStream(bytes),
                MultiHeaderImportDTO.class,
                100, // 大于 3，触发熔断时末批尚未满 100
                HeaderValidationStrategy.LOOSE,
                5,   // 读到第 5 个错误行触发熔断
                null,
                validOut::addAll,
                errorOut::addAll
        );

        assertThat(validOut).hasSize(3);
        assertThat(errorOut).hasSize(5);
    }

    @Test
    @DisplayName("7. readBatchRowsWithValidation 在 errorConsumer=null 且 maxErrorRows<=0 时不触发 500 行默认熔断")
    void shouldNotTrip500CapWhenReadBatchRowsWithValidationHasNullErrorConsumerAndZeroMaxErrorRows() throws Exception {
        byte[] bytes600 = buildBulkWorkbook(5, 600);
        List<ExcelRowData<MultiHeaderImportDTO>> validOut = new ArrayList<>();
        List<ExcelReadProgress> progressEvents = new ArrayList<>();

        ExcelUtil.readBatchRowsWithValidation(
                new ByteArrayInputStream(bytes600),
                MultiHeaderImportDTO.class,
                100,
                HeaderValidationStrategy.LOOSE,
                0,
                null,
                validOut::addAll,
                null,
                progressEvents::add,
                null
        );

        assertThat(validOut).hasSize(5);
        assertThat(progressEvents).isNotEmpty();
        ExcelReadProgress lastProgress = progressEvents.get(progressEvents.size() - 1);
        assertThat(lastProgress.totalReadRows()).isEqualTo(605L);
        assertThat(lastProgress.validRowCount()).isEqualTo(5L);
        assertThat(lastProgress.errorRowCount()).isEqualTo(600L);
    }
}
