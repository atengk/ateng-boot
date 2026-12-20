package io.github.atengk.boot.excel.streaming;

import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.excel.annotation.ExcelSensitive;
import io.github.atengk.boot.excel.handler.FailSplitRowWriteHandler;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.util.ExcelFeedbackUtil;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 抗 OOM 流式差错隔离写入器、批感知拦截器与指定 Sheet 批注回写测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
@DisplayName("抗 OOM 流式差错导出与多表反馈回写测试 (#1237)")
class StreamingFailSplitWriterTest {

    @TempDir
    Path tempDir;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FailRowDTO {
        @ExcelProperty("工号")
        private String code;

        @ExcelProperty("姓名")
        private String name;

        @ExcelProperty("手机号")
        @ExcelSensitive(SensitiveType.MOBILE_PHONE)
        private String phone;
    }

    private static OutputStream openStream(Path path) {
        try {
            return Files.newOutputStream(path);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Test
    @DisplayName("1. 大批量分批写入与跨 Sheet 轮转：标红 + 失败原因列 + 默认无批注抗 OOM")
    void shouldWriteBatchesAcrossSheetsWithRoseHighlightAndWithoutCommentsByDefault() throws Exception {
        Path outFile = tempDir.resolve("bulk-failed.xlsx");

        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(
                () -> openStream(outFile), FailRowDTO.class)) {
            writer.maxRowsPerSheet(1000);

            for (int batchIdx = 0; batchIdx < 25; batchIdx++) {
                List<ExcelErrorRow> batchErrors = new ArrayList<>(100);
                for (int i = 0; i < 100; i++) {
                    int rowNum = batchIdx * 100 + i + 2;
                    FailRowDTO dto = new FailRowDTO("E" + rowNum, "员工" + rowNum, "13800000000");
                    batchErrors.add(ExcelErrorRow.of(FailRowDTO.class, rowNum, FailRowDTO::getPhone, dto.getPhone(), "手机号重复", dto));
                }
                writer.writeErrors(batchErrors);
            }

            assertThat(writer.getTotalFailedRowCount()).isEqualTo(2500L);
            assertThat(writer.getWrittenRowCount()).isEqualTo(2500L);
            assertThat(writer.hasWrittenRows()).isTrue();
            assertThat(writer.isTruncated()).isFalse();
        }

        assertThat(Files.exists(outFile)).isTrue();
        try (InputStream in = Files.newInputStream(outFile);
             Workbook wb = WorkbookFactory.create(in)) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(3);
            assertThat(wb.getSheetName(0)).isEqualTo("纠错清单");
            assertThat(wb.getSheetName(1)).isEqualTo("纠错清单_2");
            assertThat(wb.getSheetName(2)).isEqualTo("纠错清单_3");

            Sheet sheet0 = wb.getSheetAt(0);
            assertThat(sheet0.getPhysicalNumberOfRows()).isEqualTo(1001);
            assertThat(sheet0.getRow(0).getCell(3).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ERROR_COLUMN_TITLE);

            Row r1 = sheet0.getRow(1);
            Cell phoneCell = r1.getCell(2);
            assertThat(phoneCell.getCellStyle().getFillForegroundColor()).isEqualTo(IndexedColors.ROSE.getIndex());
            assertThat(phoneCell.getCellComment()).isNull();
            Cell reasonCell = r1.getCell(3);
            assertThat(reasonCell.getStringCellValue()).contains("手机号: 手机号重复");
            // 验证“失败原因”列未因前序实体末列标红而误染粉红背景
            assertThat(reasonCell.getCellStyle().getFillForegroundColor()).isNotEqualTo(IndexedColors.ROSE.getIndex());

            Sheet sheet2 = wb.getSheetAt(2);
            assertThat(sheet2.getPhysicalNumberOfRows()).isEqualTo(501);
            assertThat(sheet2.getRow(0).getCell(3).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ERROR_COLUMN_TITLE);
            assertThat(sheet2.getRow(500).getCell(2).getCellStyle().getFillForegroundColor())
                    .isEqualTo(IndexedColors.ROSE.getIndex());
        }
    }

    @Test
    @DisplayName("2. includeRowIndexColumn(true)：原始行号与失败原因置于实体列末尾，0-based 列索引零偏移")
    void shouldAppendRowIndexAndReasonAtTailWithoutShiftingEntityColumns() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(out, FailRowDTO.class)) {
            writer.includeRowIndexColumn(true);
            FailRowDTO rowBean = new FailRowDTO("", "张三", "13800138000");
            writer.writeErrors(List.of(
                    ExcelErrorRow.of(FailRowDTO.class, 12, FailRowDTO::getCode, "", "工号不可为空", rowBean)
            ));
        }

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            Row head = sheet.getRow(0);
            assertThat(head.getCell(0).getStringCellValue()).isEqualTo("工号");
            assertThat(head.getCell(1).getStringCellValue()).isEqualTo("姓名");
            assertThat(head.getCell(2).getStringCellValue()).isEqualTo("手机号");
            assertThat(head.getCell(3).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ROW_INDEX_COLUMN_TITLE);
            assertThat(head.getCell(4).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ERROR_COLUMN_TITLE);

            Row data = sheet.getRow(1);
            assertThat(data.getCell(0).getCellStyle().getFillForegroundColor()).isEqualTo(IndexedColors.ROSE.getIndex());
            assertThat(data.getCell(1).getCellStyle().getFillForegroundColor()).isNotEqualTo(IndexedColors.ROSE.getIndex());
            assertThat(data.getCell(3).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat((int) data.getCell(3).getNumericCellValue()).isEqualTo(12);
            assertThat(data.getCell(4).getStringCellValue()).contains("工号: 工号不可为空");
        }
    }

    @Test
    @DisplayName("3. 懒初始化与 0 错误空写语义：默认不触发 Supplier；开启 writeHeaderWhenEmpty 时输出空表头")
    void shouldBeLazyOnZeroErrorsAndWriteHeaderWhenExplicitlyEnabled() throws Exception {
        AtomicBoolean supplierCalled = new AtomicBoolean(false);
        Path neverCreated = tempDir.resolve("never-created.xlsx");

        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(() -> {
            supplierCalled.set(true);
            return openStream(neverCreated);
        }, FailRowDTO.class)) {
            assertThat(writer.hasWrittenRows()).isFalse();
            assertThat(writer.getTotalFailedRowCount()).isZero();
        }

        assertThat(supplierCalled.get()).isFalse();
        assertThat(Files.exists(neverCreated)).isFalse();

        // 开启 writeHeaderWhenEmpty(true) 时写出带表头的合法空工作簿
        Path emptyWithHeader = tempDir.resolve("empty-with-header.xlsx");
        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(
                () -> openStream(emptyWithHeader), FailRowDTO.class)) {
            writer.writeHeaderWhenEmpty(true)
                    .includeRowIndexColumn(true);
        }

        assertThat(Files.exists(emptyWithHeader)).isTrue();
        try (InputStream in = Files.newInputStream(emptyWithHeader);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = wb.getSheet("纠错清单");
            assertThat(sheet).isNotNull();
            assertThat(sheet.getPhysicalNumberOfRows()).isEqualTo(1);
            assertThat(sheet.getRow(0).getCell(3).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ROW_INDEX_COLUMN_TITLE);
            assertThat(sheet.getRow(0).getCell(4).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ERROR_COLUMN_TITLE);
        }
    }

    @Test
    @DisplayName("4. 双上限保护：maxPreviewErrors 自动剥离 rowData 且 maxWriteRows 截断写盘并标记 truncated")
    void shouldEnforcePreviewSampleLimitWithNullRowDataAndTruncateWriteRows() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(out, FailRowDTO.class)
                .maxPreviewErrors(5)
                .maxWriteRows(10);

        try (writer) {
            List<ExcelErrorRow> errors = new ArrayList<>();
            for (int i = 0; i < 25; i++) {
                FailRowDTO dto = new FailRowDTO("E" + i, "员工" + i, "1390000" + String.format("%04d", i));
                errors.add(ExcelErrorRow.of(FailRowDTO.class, i + 2, FailRowDTO::getName, dto.getName(), "姓名冲突", dto));
            }
            writer.writeErrors(errors);
        }

        assertThat(writer.getTotalFailedRowCount()).isEqualTo(25L);
        assertThat(writer.getWrittenRowCount()).isEqualTo(10L);
        assertThat(writer.isTruncated()).isTrue();

        List<ExcelErrorRow> previews = writer.getPreviewErrors();
        assertThat(previews).hasSize(5);
        assertThat(previews).allSatisfy(preview -> {
            assertThat(preview.getRowData()).isNull();
            assertThat(preview.getMessage()).isEqualTo("姓名冲突");
        });

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
            assertThat(wb.getSheetAt(0).getPhysicalNumberOfRows()).isEqualTo(11); // 1 表头 + 10 行
        }
    }

    @Test
    @DisplayName("5. maxCommentRows(3) 显式限行挂载批注：仅前 3 行带批注，后续行仅标红不挂批注")
    void shouldAttachCommentsUpToMaxCommentRowsOnly() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(out, FailRowDTO.class)) {
            writer.maxCommentRows(3);
            for (int i = 0; i < 6; i++) {
                FailRowDTO dto = new FailRowDTO("E" + i, "员工" + i, "110");
                writer.writeErrors(List.of(
                        ExcelErrorRow.of(FailRowDTO.class, i + 2, FailRowDTO::getPhone, "110", "手机号非法", dto)
                ));
            }
        }

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            for (int rowIdx = 1; rowIdx <= 3; rowIdx++) {
                Cell cell = sheet.getRow(rowIdx).getCell(2);
                assertThat(cell.getCellStyle().getFillForegroundColor()).isEqualTo(IndexedColors.ROSE.getIndex());
                assertThat(cell.getCellComment()).isNotNull();
            }
            for (int rowIdx = 4; rowIdx <= 6; rowIdx++) {
                Cell cell = sheet.getRow(rowIdx).getCell(2);
                assertThat(cell.getCellStyle().getFillForegroundColor()).isEqualTo(IndexedColors.ROSE.getIndex());
                assertThat(cell.getCellComment()).isNull();
            }
        }
    }

    @Test
    @DisplayName("6. 多形态写入（去重、null 防御、单行追加）、脱敏真明文、公式注入转义与 AES-256 加密")
    void shouldSupportMultipleWriteModesSensitiveMaskingFormulaProtectionAndEncryption() throws Exception {
        FailRowDTO sensitiveDto = new FailRowDTO("E001", "张三", "13812345678");
        FailRowDTO trailingNullDto = new FailRowDTO("E002", "李四", null);
        Path encryptedFile = tempDir.resolve("encrypted-fail.xlsx");

        try (OutputStream fileOut = Files.newOutputStream(encryptedFile);
             StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(fileOut, FailRowDTO.class)) {
            writer.encrypt("Fail#2026")
                    .includeRowIndexColumn(true);

            // A: writeErrors 同行多列去重 + rowData==null 跳过
            writer.writeErrors(List.of(
                    ExcelErrorRow.of(FailRowDTO.class, 2, FailRowDTO::getCode, "E001", "工号已存在", sensitiveDto),
                    ExcelErrorRow.of(FailRowDTO.class, 2, FailRowDTO::getName, "张三", "姓名疑似重复", sensitiveDto),
                    ExcelErrorRow.of(FailRowDTO.class, 3, FailRowDTO::getCode, "E999", "缺少实体会被跳过", null)
            ));

            // B: writeFailedRows 显式列表写入（含末尾 null 字段对齐测试）
            writer.writeFailedRows(
                    List.of(trailingNullDto),
                    List.of(ExcelErrorRow.of(FailRowDTO.class, 4, FailRowDTO::getPhone, null, "手机号不能为空"))
            );

            // C: writeFailedRow 单条写入（含公式注入防御测试）
            writer.writeFailedRow(5, new FailRowDTO("E003", "王五", "13987654321"), "=SUM(1,2) 跨表状态冲突");
        }

        // 内存真明文不变量：原始 DTO 手机号绝未被改写打星号
        assertThat(sensitiveDto.getPhone()).isEqualTo("13812345678");

        // 密文校验与透明解密核验
        try (InputStream rawIn = Files.newInputStream(encryptedFile)) {
            assertThat(ExcelSecurityUtil.isEncryptedWorkbook(new java.io.BufferedInputStream(rawIn))).isTrue();
        }
        ByteArrayOutputStream plainOut = new ByteArrayOutputStream();
        try (InputStream encIn = Files.newInputStream(encryptedFile)) {
            ExcelSecurityUtil.decryptWorkbook(encIn, plainOut, "Fail#2026");
        }

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(plainOut.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getPhysicalNumberOfRows()).isEqualTo(4); // 表头 + 3 条去重后失败行

            Row r1 = sheet.getRow(1);
            assertThat(r1.getCell(2).getStringCellValue()).isEqualTo("138****5678");
            assertThat(r1.getCell(3).getNumericCellValue()).isEqualTo(2d);
            assertThat(r1.getCell(4).getStringCellValue()).contains("工号: 工号已存在").contains("姓名: 姓名疑似重复");

            // 末尾 null 字段行：原始行号与失败原因仍在第 3/4 列不左移
            Row r2 = sheet.getRow(2);
            assertThat(r2.getCell(3).getNumericCellValue()).isEqualTo(4d);
            assertThat(r2.getCell(4).getStringCellValue()).contains("手机号: 手机号不能为空");

            Row r3 = sheet.getRow(3);
            assertThat(r3.getCell(3).getNumericCellValue()).isEqualTo(5d);
            assertThat(r3.getCell(4).getStringCellValue()).isEqualTo("'=SUM(1,2) 跨表状态冲突");
        }
    }

    @Test
    @DisplayName("7. ExcelFeedbackUtil.renderErrorFeedback 指定 sheetIndex 多工作表标红与越界 Fail-Fast")
    void shouldRenderErrorFeedbackOnSpecificSheetIndexAndFailFastWhenOutOfBounds() throws Exception {
        byte[] multiSheetBytes;
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s0 = wb.createSheet("部门汇总");
            s0.createRow(0).createCell(0).setCellValue("部门");
            s0.createRow(1).createCell(0).setCellValue("研发部");

            Sheet s1 = wb.createSheet("员工明细");
            Row head1 = s1.createRow(0);
            head1.createCell(0).setCellValue("工号");
            head1.createCell(1).setCellValue("姓名");
            head1.createCell(2).setCellValue("手机号");
            Row data1 = s1.createRow(1);
            data1.createCell(0).setCellValue("E001");
            data1.createCell(1).setCellValue("张三");
            data1.createCell(2).setCellValue("bad-phone");
            wb.write(out);
            multiSheetBytes = out.toByteArray();
        }

        List<ExcelErrorRow> errors = List.of(
                ExcelErrorRow.of(FailRowDTO.class, 2, FailRowDTO::getPhone, "bad-phone", "手机号格式错误")
        );

        ByteArrayOutputStream feedbackOut = new ByteArrayOutputStream();
        ExcelUtil.exportErrorFeedback(new ByteArrayInputStream(multiSheetBytes), feedbackOut, 1, errors);

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(feedbackOut.toByteArray()))) {
            // Sheet 0 未受影响
            assertThat(wb.getSheetAt(0).getRow(1).getCell(0).getCellComment()).isNull();
            // Sheet 1 第 2 行手机号列标红并带批注
            Cell targetCell = wb.getSheetAt(1).getRow(1).getCell(2);
            assertThat(targetCell.getCellStyle().getFillForegroundColor()).isEqualTo(IndexedColors.ROSE.getIndex());
            assertThat(targetCell.getCellComment()).isNotNull();
            assertThat(targetCell.getCellComment().getString().getString()).contains("手机号格式错误");
        }

        assertThatThrownBy(() -> ExcelFeedbackUtil.renderErrorFeedback(
                new ByteArrayInputStream(multiSheetBytes), new ByteArrayOutputStream(), 5, errors))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("8. includeColumns 列投影裁剪场景下按字段名精确标红【手机号】并对齐后缀列")
    void shouldHighlightCorrectCellWhenColumnsProjectedWithIncludeColumns() throws Exception {
        Path projectedFile = tempDir.resolve("projected-failed.xlsx");

        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(
                () -> openStream(projectedFile), FailRowDTO.class)) {
            writer.includeColumns(List.of("code", "phone"))
                    .includeRowIndexColumn(true);

            FailRowDTO dto = new FailRowDTO("E001", "张三", "bad-phone");
            writer.writeErrors(List.of(
                    ExcelErrorRow.of(FailRowDTO.class, 2, FailRowDTO::getPhone, "bad-phone", "手机号格式异常", dto)
            ));
        }

        try (InputStream in = Files.newInputStream(projectedFile);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.getRow(0);
            assertThat(header.getCell(0).getStringCellValue()).isEqualTo("工号");
            assertThat(header.getCell(1).getStringCellValue()).isEqualTo("手机号");
            assertThat(header.getCell(2).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ROW_INDEX_COLUMN_TITLE);
            assertThat(header.getCell(3).getStringCellValue()).isEqualTo(FailSplitRowWriteHandler.ERROR_COLUMN_TITLE);

            Row row1 = sheet.getRow(1);
            assertThat(row1.getCell(0).getCellStyle().getFillForegroundColor()).isNotEqualTo(IndexedColors.ROSE.getIndex());
            assertThat(row1.getCell(1).getCellStyle().getFillForegroundColor()).isEqualTo(IndexedColors.ROSE.getIndex());
            assertThat(row1.getCell(2).getNumericCellValue()).isEqualTo(2d);
            assertThat(row1.getCell(3).getStringCellValue()).contains("手机号格式异常");
        }
    }

    @Test
    @DisplayName("9. close 后拒绝继续写入，且多工作线程并发 writeFailedRow 线程安全无丢行")
    void shouldRejectWritesAfterCloseAndSupportConcurrentWrites() throws Exception {
        // 场景 A：关闭后继续写入应 Fail-Fast 抛出 IllegalStateException
        Path closedFile = tempDir.resolve("closed-failed.xlsx");
        StreamingFailSplitWriter<FailRowDTO> closedWriter = ExcelUtil.streamingFailedRows(
                () -> openStream(closedFile), FailRowDTO.class);
        FailRowDTO firstDto = new FailRowDTO("E001", "张三", "13800000000");
        closedWriter.writeFailedRow(2, firstDto, "初始校验失败");
        closedWriter.close();

        assertThatThrownBy(() -> closedWriter.writeFailedRow(3, new FailRowDTO("E002", "李四", "13800000001"), "已关闭后写入"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> closedWriter.writeErrors(List.of(
                ExcelErrorRow.of(FailRowDTO.class, 4, FailRowDTO::getPhone, "bad", "已关闭后批量写入", firstDto)
        )))
                .isInstanceOf(IllegalStateException.class);

        // 场景 B：受管线程池多线程并发 writeFailedRow 线程安全
        Path concurrentFile = tempDir.resolve("concurrent-failed.xlsx");
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setThreadNamePrefix("fail-writer-test-");
        executor.initialize();
        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(
                () -> openStream(concurrentFile), FailRowDTO.class)) {
            CountDownLatch startLatch = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>(4);
            for (int t = 0; t < 4; t++) {
                final int threadIdx = t;
                futures.add(executor.submit(() -> {
                    try {
                        startLatch.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                    for (int i = 0; i < 25; i++) {
                        int rowNum = threadIdx * 25 + i + 2;
                        FailRowDTO dto = new FailRowDTO("C" + rowNum, "并发员工" + rowNum, "1390000" + String.format("%04d", rowNum));
                        writer.writeFailedRow(rowNum, dto, "并发校验冲突-" + threadIdx);
                    }
                }));
            }
            startLatch.countDown();
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
            assertThat(writer.getTotalFailedRowCount()).isEqualTo(100L);
            assertThat(writer.getWrittenRowCount()).isEqualTo(100L);
        } finally {
            executor.shutdown();
        }

        try (InputStream in = Files.newInputStream(concurrentFile);
             Workbook wb = WorkbookFactory.create(in)) {
            assertThat(wb.getSheetAt(0).getPhysicalNumberOfRows()).isEqualTo(101);
        }
    }

    @Test
    @DisplayName("10. 万级（10,000 行）流式差错写盘：轻量预览受限于 20、全量零批注防 OOM 且前后标红正常")
    void shouldStream10000RowsWithBoundedPreviewAndZeroComments() throws Exception {
        Path bulkFile = tempDir.resolve("bulk-10000-failed.xlsx");

        try (StreamingFailSplitWriter<FailRowDTO> writer = ExcelUtil.streamingFailedRows(
                () -> openStream(bulkFile), FailRowDTO.class)) {
            writer.maxPreviewErrors(20);

            for (int batchIdx = 0; batchIdx < 20; batchIdx++) {
                List<ExcelErrorRow> batchErrors = new ArrayList<>(500);
                for (int i = 0; i < 500; i++) {
                    int rowNum = batchIdx * 500 + i + 2;
                    FailRowDTO dto = new FailRowDTO("B" + rowNum, "大批量员工" + rowNum, "13800000000");
                    batchErrors.add(ExcelErrorRow.of(FailRowDTO.class, rowNum, FailRowDTO::getPhone, dto.getPhone(), "万级批量手机号重复", dto));
                }
                writer.writeErrors(batchErrors);
            }

            assertThat(writer.getTotalFailedRowCount()).isEqualTo(10000L);
            assertThat(writer.getWrittenRowCount()).isEqualTo(10000L);
            assertThat(writer.isTruncated()).isFalse();
            assertThat(writer.getPreviewErrors()).hasSize(20);
            assertThat(writer.getPreviewErrors()).allSatisfy(preview -> assertThat(preview.getRowData()).isNull());
        }

        try (InputStream in = Files.newInputStream(bulkFile);
             Workbook wb = WorkbookFactory.create(in)) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getPhysicalNumberOfRows()).isEqualTo(10001);
            for (int rowIdx : new int[]{1, 5000, 10000}) {
                Row row = sheet.getRow(rowIdx);
                Cell phoneCell = row.getCell(2);
                assertThat(phoneCell.getCellStyle().getFillForegroundColor()).isEqualTo(IndexedColors.ROSE.getIndex());
                assertThat(phoneCell.getCellComment()).isNull();
                assertThat(row.getCell(3).getStringCellValue()).contains("万级批量手机号重复");
            }
        }
    }
}
