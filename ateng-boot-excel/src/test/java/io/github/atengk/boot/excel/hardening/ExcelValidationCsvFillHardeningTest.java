package io.github.atengk.boot.excel.hardening;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.excel.annotation.ExcelSensitive;
import io.github.atengk.boot.excel.csv.ExcelCsvEngine;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelHeaderValidationException;
import io.github.atengk.boot.excel.exception.ExcelValidationException;
import io.github.atengk.boot.excel.listener.BatchValidationListener;
import io.github.atengk.boot.excel.metrics.ExcelMetrics;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelMultiSheetResult;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import io.github.atengk.boot.excel.streaming.SheetNameFormatter;
import io.github.atengk.boot.excel.streaming.StreamingFailSplitWriter;
import io.github.atengk.boot.excel.streaming.StreamingPageExportTemplate;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 校验管线、类型转换异常捕获、合并单元格回填、加密反馈、多列表/横向填充、CSV 引擎与游标防死循环对抗测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("Excel 校验管线、CSV 引擎、多列表填充与流式护栏对抗测试")
class ExcelValidationCsvFillHardeningTest {

    @AfterEach
    void tearDown() {
        ExcelUtil.initProperties(new ExcelProperties());
        ExcelMetricsRecorder.Holder.reset();
    }

    public interface StrictGroup {
    }

    @Getter
    @AllArgsConstructor
    public enum MemberLevel implements IBaseEnum<String> {
        GOLD("G", "黄金会员"),
        SILVER("S", "白银会员");

        private final String code;
        private final String label;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MemberImportVO {
        @ExcelProperty("姓名")
        @NotBlank(message = "姓名不能为空")
        private String name;

        @ExcelProperty("年龄")
        @Min(value = 18, message = "成年人年龄必须>=18", groups = StrictGroup.class)
        private Integer age;

        @ExcelProperty("手机号")
        @ExcelSensitive(SensitiveType.MOBILE_PHONE)
        private String phone;

        @ExcelProperty("等级")
        private MemberLevel level;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MergedDeptVO {
        @ExcelProperty("部门")
        private String dept;
        @ExcelProperty("姓名")
        private String employee;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FillItem {
        private String name;
        private BigDecimal amount;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FillLog {
        private String action;
    }

    @Test
    @DisplayName("类型转换异常捕获 + 分组 JSR-303 + RowValidator + StreamingFailSplitWriter 空行占位回写")
    void shouldCaptureConvertExceptionGroupsAndRowValidatorAndWriteNullRowErrors() throws Exception {
        // 构造包含 3 类错误 + 1 条合法数据的 Excel
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Sheet1");
            Row h = s.createRow(0);
            h.createCell(0).setCellValue("姓名");
            h.createCell(1).setCellValue("年龄");
            h.createCell(2).setCellValue("手机号");
            h.createCell(3).setCellValue("等级");

            // 行 2：合法
            Row r1 = s.createRow(1);
            r1.createCell(0).setCellValue("张三");
            r1.createCell(1).setCellValue(25);
            r1.createCell(2).setCellValue("13800001111");
            r1.createCell(3).setCellValue("黄金会员");

            // 行 3：类型转换异常（年龄列填非数字文本）
            Row r2 = s.createRow(2);
            r2.createCell(0).setCellValue("李四");
            r2.createCell(1).setCellValue("NOT_A_NUMBER");
            r2.createCell(2).setCellValue("13800002222");
            r2.createCell(3).setCellValue("白银会员");

            // 行 4：JSR-303 StrictGroup 校验失败（年龄 15 < 18）
            Row r3 = s.createRow(3);
            r3.createCell(0).setCellValue("王五");
            r3.createCell(1).setCellValue(15);
            r3.createCell(2).setCellValue("13800003333");
            r3.createCell(3).setCellValue("白银会员");

            // 行 5：自定义 RowValidator 跨列业务规则失败（黄金会员必须年满 21 岁）
            Row r4 = s.createRow(4);
            r4.createCell(0).setCellValue("赵六");
            r4.createCell(1).setCellValue(19);
            r4.createCell(2).setCellValue("13800004444");
            r4.createCell(3).setCellValue("黄金会员");

            wb.write(raw);
        }

        ExcelMultiSheetResult multiResult = ExcelUtil.reader(new ByteArrayInputStream(raw.toByteArray()))
                .validate()
                .headerStrategy(HeaderValidationStrategy.STRICT)
                .validationGroups(jakarta.validation.groups.Default.class, StrictGroup.class)
                .captureConvertException(true)
                .sheetWithRowValidator(0, MemberImportVO.class,
                        (rowData, errorCollector) -> {
                            MemberImportVO row = rowData.data();
                            if (row.getLevel() == MemberLevel.GOLD && row.getAge() != null && row.getAge() < 21) {
                                errorCollector.accept(ExcelErrorRow.builder()
                                        .rowIndex(rowData.rowIndex())
                                        .fieldName("level")
                                        .columnName("等级")
                                        .message("黄金会员必须年满 21 周岁")
                                        .rowData(row)
                                        .build());
                            }
                        })
                .read();

        assertThat(multiResult).isNotNull();
        List<MemberImportVO> validList = multiResult.getSheetData(0, MemberImportVO.class);
        List<ExcelErrorRow> allErrors = multiResult.getAllErrors();
        assertThat(validList).hasSize(1);
        assertThat(validList.get(0).getName()).isEqualTo("张三");
        assertThat(allErrors).hasSize(3);
        assertThat(allErrors).anySatisfy(e -> assertThat(e.getRowIndex()).isEqualTo(3)); // convert error
        assertThat(allErrors).anySatisfy(e -> assertThat(e.getMessage()).contains("成年人年龄必须>=18"));
        assertThat(allErrors).anySatisfy(e -> assertThat(e.getMessage()).contains("黄金会员必须年满 21 周岁"));

        // 验证 StreamingFailSplitWriter.includeNullRowData(true) 可包含 rowData == null 的类型转换错误行
        ByteArrayOutputStream splitOut = new ByteArrayOutputStream();
        try (StreamingFailSplitWriter<MemberImportVO> writer = ExcelUtil.streamingFailedRows(splitOut, MemberImportVO.class)
                .includeRowIndexColumn(true)
                .includeNullRowData(true)) {
            writer.writeErrors(allErrors);
        }
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(splitOut.toByteArray()))) {
            // 表头 1 行 + 3 条错误行（含 rowData==null 的第 3 行！）= 4 行
            assertThat(wb.getSheetAt(0).getPhysicalNumberOfRows()).isEqualTo(4);
        }
    }

    @Test
    @DisplayName("表头校验升级：继承 ExcelValidationException，LOOSE 模式检测重复表头立即 Fail-Fast")
    void shouldRejectDuplicateHeadersInLooseModeAndPreserveExceptionHierarchy() throws Exception {
        ByteArrayOutputStream dupHeader = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Sheet1");
            Row h = s.createRow(0);
            h.createCell(0).setCellValue("姓名");
            h.createCell(1).setCellValue("姓名"); // 重复表头
            h.createCell(2).setCellValue("年龄");
            h.createCell(3).setCellValue("手机号");
            h.createCell(4).setCellValue("等级");
            wb.write(dupHeader);
        }

        assertThatThrownBy(() -> ExcelUtil.validateHeader(
                new ByteArrayInputStream(dupHeader.toByteArray()), MemberImportVO.class, HeaderValidationStrategy.LOOSE))
                .isInstanceOf(ExcelHeaderValidationException.class)
                .isInstanceOf(ExcelValidationException.class)
                .hasMessageContaining("重复");
    }

    @Test
    @DisplayName("ExcelUtil.read 应在流式读取阶段实时触发 maxSyncRows 上限中断")
    void shouldFailFastDuringStreamingWhenMaxSyncRowsExceeded() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExcelMetricsRecorder.Holder.set(new ExcelMetrics(registry));

        List<MergedDeptVO> rows = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            rows.add(new MergedDeptVO("研发部", "员工" + i));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExcelUtil.export(out, rows, MergedDeptVO.class);

        ExcelUtil.setMaxSyncRows(5);
        assertThatThrownBy(() -> ExcelUtil.read(new ByteArrayInputStream(out.toByteArray()), MergedDeptVO.class))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("安全上限");
        assertThat(registry.get("ateng.excel.security.blocked.total").tag("reason", "max_sync_rows").counter().count())
                .isEqualTo(1.0d);
    }

    @Test
    @DisplayName("合并单元格自动向下填充：同步模式准确回填，流式模式显式 Fail-Fast")
    void shouldAutoFillMergedRegionsInSyncModeAndRejectInStreamingMode() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Sheet1");
            Row h = s.createRow(0);
            h.createCell(0).setCellValue("部门");
            h.createCell(1).setCellValue("姓名");

            Row r1 = s.createRow(1);
            r1.createCell(0).setCellValue("平台架构部");
            r1.createCell(1).setCellValue("张三");

            Row r2 = s.createRow(2);
            r2.createCell(1).setCellValue("李四");

            Row r3 = s.createRow(3);
            r3.createCell(1).setCellValue("王五");

            // 纵向合并 A2:A4（0-based row 1..3, col 0）
            s.addMergedRegion(new CellRangeAddress(1, 3, 0, 0));
            wb.write(out);
        }

        // 1. 同步模式开启 autoFillMergedRegion 应回填全部 3 行部门
        ExcelMultiSheetResult result = ExcelUtil.reader(new ByteArrayInputStream(out.toByteArray()))
                .autoFillMergedRegion(true)
                .sheet(0, MergedDeptVO.class)
                .read();
        List<MergedDeptVO> list = result.getSheetData(0, MergedDeptVO.class);
        assertThat(list).hasSize(3);
        assertThat(list).extracting(MergedDeptVO::getDept)
                .containsExactly("平台架构部", "平台架构部", "平台架构部");

        // 2. 流式模式开启 autoFillMergedRegion 必须立即 Fail-Fast
        assertThatThrownBy(() -> BatchValidationListener.builder(MergedDeptVO.class)
                .dataConsumer(batch -> {})
                .autoFillMergedRegion(true)
                .build())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("加密工作簿原表标红反馈：解密 -> 标红加批注 -> 重新同密码 AES-256 加密输出")
    void shouldRenderEncryptedErrorFeedbackAndKeepEncrypted() throws Exception {
        ByteArrayOutputStream encIn = new ByteArrayOutputStream();
        ExcelUtil.export(encIn, List.of(new MergedDeptVO("研发部", "张三")), MergedDeptVO.class, "fb-pwd-1");

        List<ExcelErrorRow> errors = List.of(ExcelErrorRow.builder()
                .rowIndex(2).columnIndex(1).columnName("姓名").message("姓名重复").build());
        ByteArrayOutputStream encFeedbackOut = new ByteArrayOutputStream();
        ExcelUtil.exportErrorFeedback(new ByteArrayInputStream(encIn.toByteArray()), encFeedbackOut, errors, "fb-pwd-1");

        byte[] fbBytes = encFeedbackOut.toByteArray();
        assertThat(ExcelSecurityUtil.isEncryptedWorkbook(new ByteArrayInputStream(fbBytes))).isTrue();

        ByteArrayOutputStream plainFb = new ByteArrayOutputStream();
        ExcelSecurityUtil.decryptWorkbook(new ByteArrayInputStream(fbBytes), plainFb, "fb-pwd-1");
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(plainFb.toByteArray()))) {
            var cell = wb.getSheetAt(0).getRow(1).getCell(1);
            assertThat(cell.getCellComment()).isNotNull();
            assertThat(cell.getCellComment().getString().getString()).contains("姓名重复");
        }
    }

    @Test
    @DisplayName("多列表 FillWrapper (fillMulti) 与横向填充 (fillHorizontal) 应正确渲染并开启打开强制公式重算")
    void shouldFillMultiListsAndHorizontalTemplateWithForceRecalc() throws Exception {
        // 1. 多列表模板 {title} + {items.name}/{items.amount} + {logs.action}
        ByteArrayOutputStream tplMulti = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Sheet1");
            s.createRow(0).createCell(0).setCellValue("{title}");
            Row r1 = s.createRow(1);
            r1.createCell(0).setCellValue("{items.name}");
            r1.createCell(1).setCellValue("{items.amount}");
            s.createRow(3).createCell(0).setCellValue("{logs.action}");
            wb.write(tplMulti);
        }

        ByteArrayOutputStream outMulti = new ByteArrayOutputStream();
        ExcelUtil.fillMulti(outMulti, new ByteArrayInputStream(tplMulti.toByteArray()),
                Map.of("title", "季度采购单"),
                Map.of(
                        "items", List.of(new FillItem("服务器", new BigDecimal("5000")), new FillItem("交换机", new BigDecimal("1200"))),
                        "logs", List.of(new FillLog("创建申请"), new FillLog("财务审批"))
                ));

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(outMulti.toByteArray()))) {
            assertThat(wb.getForceFormulaRecalculation()).isTrue();
            Sheet s = wb.getSheetAt(0);
            assertThat(s.getRow(0).getCell(0).getStringCellValue()).isEqualTo("季度采购单");
            assertThat(s.getRow(1).getCell(0).getStringCellValue()).isEqualTo("服务器");
            assertThat(s.getRow(2).getCell(0).getStringCellValue()).isEqualTo("交换机");
        }

        // 2. 横向模板填充
        ByteArrayOutputStream tplHoriz = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Sheet1");
            s.createRow(0).createCell(0).setCellValue("{.name}");
            wb.write(tplHoriz);
        }
        ByteArrayOutputStream outHoriz = new ByteArrayOutputStream();
        ExcelUtil.fillHorizontal(outHoriz, new ByteArrayInputStream(tplHoriz.toByteArray()),
                "Sheet1", null, List.of(new FillItem("1月", BigDecimal.ONE), new FillItem("2月", BigDecimal.TEN)), null);
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(outHoriz.toByteArray()))) {
            Row r0 = wb.getSheetAt(0).getRow(0);
            assertThat(r0.getCell(0).getStringCellValue()).isEqualTo("1月");
            assertThat(r0.getCell(1).getStringCellValue()).isEqualTo("2月");
        }
    }

    @Test
    @DisplayName("一等公民 CSV 引擎：UTF-8 BOM、GBK+分号、脱敏、枚举、公式对称防注入与校验批读全链路")
    void shouldSupportEnterpriseCsvStreamingWriteReadSecurityAndValidation() throws Exception {
        List<MemberImportVO> data = List.of(
                new MemberImportVO("=CMD|' /C calc'!A0", 28, "13912345678", MemberLevel.GOLD),
                new MemberImportVO("李四", 30, "13987654321", MemberLevel.SILVER)
        );

        // 1. UTF-8 + BOM 分批流式写出，验证 BOM、脱敏与公式转译
        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        try (ExcelCsvEngine.CsvStreamWriter<MemberImportVO> writer = ExcelUtil.openCsvWriter(csvOut, MemberImportVO.class)) {
            writer.writeBatch(data.subList(0, 1));
            writer.writeBatch(data.subList(1, 2));
            assertThat(writer.getExportedRows()).isEqualTo(2L);
        }
        byte[] csvBytes = csvOut.toByteArray();
        assertThat(csvBytes[0]).isEqualTo((byte) 0xEF);
        assertThat(csvBytes[1]).isEqualTo((byte) 0xBB);
        assertThat(csvBytes[2]).isEqualTo((byte) 0xBF);
        String rawCsv = new String(csvBytes, 3, csvBytes.length - 3, StandardCharsets.UTF_8);
        assertThat(rawCsv).contains("'=CMD");
        assertThat(rawCsv).contains("139****5678");
        assertThat(rawCsv).contains("黄金会员");

        // 2. 自动剥离 BOM + 公式对称反转译还原真明文 + 枚举还原
        List<MemberImportVO> parsed = ExcelUtil.readCsv(new ByteArrayInputStream(csvBytes), MemberImportVO.class);
        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(0).getName()).isEqualTo("=CMD|' /C calc'!A0");
        assertThat(parsed.get(0).getLevel()).isEqualTo(MemberLevel.GOLD);

        // 3. GBK + 分号分隔符自定义读写
        Charset gbk = Charset.forName("GBK");
        ByteArrayOutputStream gbkOut = new ByteArrayOutputStream();
        ExcelUtil.exportCsv(gbkOut, List.of(new MemberImportVO("王五", 22, "13600001111", MemberLevel.SILVER)),
                MemberImportVO.class,
                ExcelCsvEngine.CsvExportOptions.defaults().charset(gbk).withBom(false).delimiter(';'));
        assertThat(new String(gbkOut.toByteArray(), gbk)).contains("王五;22;136****1111;白银会员");

        List<MemberImportVO> gbkParsed = ExcelUtil.readCsv(new ByteArrayInputStream(gbkOut.toByteArray()),
                MemberImportVO.class,
                ExcelCsvEngine.CsvReadOptions.<MemberImportVO>defaults().charset(gbk).delimiter(';'));
        assertThat(gbkParsed).hasSize(1);
        assertThat(gbkParsed.get(0).getName()).isEqualTo("王五");

        // 4. CSV 校验 + 类型转换异常捕获（不中断）+ 批量读取
        String dirtyCsv = "姓名,年龄,手机号,等级\n合法用户,26,13800000000,黄金会员\n坏数字用户,NOT_INT,13800000001,白银会员\n,20,13800000002,白银会员\n";
        ExcelReadResult<MemberImportVO> res = ExcelUtil.readCsvWithResult(
                new ByteArrayInputStream(dirtyCsv.getBytes(StandardCharsets.UTF_8)), MemberImportVO.class);
        assertThat(res.getData()).hasSize(1);
        assertThat(res.getErrors()).hasSize(2);
    }

    @Test
    @DisplayName("StreamingPageExportTemplate 应阻断停滞游标死循环并清洗 31 字符/非法字符 Sheet 名")
    void shouldGuardStagnantCursorAndSanitizeSheetNames() {
        String dirty = "2026/12/26:[销售*报表?明细]\\超长名称需要被精准安全截断到三十一个字符以内";
        String sanitized = SheetNameFormatter.sanitize(dirty);
        assertThat(sanitized.length()).isLessThanOrEqualTo(31);
        assertThat(sanitized).doesNotContain("/", "\\", ":", "*", "?", "[", "]");

        // 停滞游标保护：cursorExtractor 持续返回相同游标必须立即 Fail-Fast 防止无限死循环
        AtomicInteger calls = new AtomicInteger(0);
        assertThatThrownBy(() -> {
            try (StreamingPageExportTemplate<MergedDeptVO> tpl = ExcelUtil.streaming(new ByteArrayOutputStream(), MergedDeptVO.class)) {
                tpl.exportByCursor(1L, 1,
                        (cursor, size) -> {
                            calls.incrementAndGet();
                            return List.of(new MergedDeptVO("部门", "A"));
                        },
                        item -> 1L); // 游标停滞
            }
        }).isInstanceOf(IllegalStateException.class).hasMessageContaining("停滞游标");
        assertThat(calls.get()).isLessThanOrEqualTo(2);
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NotBlankMergedDeptVO {
        @jakarta.validation.constraints.NotBlank(message = "部门不能为空")
        @ExcelProperty("部门")
        private String dept;

        @jakarta.validation.constraints.NotBlank(message = "员工不能为空")
        @ExcelProperty("员工")
        private String staff;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class MixedImageAndDictVO {
        @io.github.atengk.boot.excel.annotation.ExcelImage(rowHeight = 50)
        @ExcelProperty("头像")
        private String avatar;

        @io.github.atengk.boot.excel.annotation.ExcelDict("mixed_status")
        @ExcelProperty("状态")
        private String status;
    }

    @Test
    @DisplayName("CSV 读端应严格受 max-upload-size 体量上限保护")
    void shouldEnforceUploadSizeGuardInCsvRead() {
        var props = new io.github.atengk.boot.excel.properties.ExcelProperties();
        props.getSecurity().setMaxUploadSize(org.springframework.util.unit.DataSize.ofBytes(32));
        ExcelUtil.initProperties(props);

        String oversizedCsv = "姓名,年龄,手机号,等级\n张三,28,13800138000,黄金会员\n李四,30,13900139000,白银会员\n";
        assertThatThrownBy(() -> ExcelUtil.readCsv(
                new ByteArrayInputStream(oversizedCsv.getBytes(StandardCharsets.UTF_8)), MemberImportVO.class))
                .isInstanceOf(io.github.atengk.boot.excel.exception.ExcelValidationException.class)
                .hasMessageContaining("安全限制");
    }

    @Test
    @DisplayName("autoFillMergedRegion + validate 应先完成合并单元格回填再执行 JSR-303 @NotBlank 校验")
    void shouldFillMergedRegionBeforeJsr303Validation() throws Exception {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet s = wb.createSheet("Sheet1");
            Row h = s.createRow(0);
            h.createCell(0).setCellValue("部门");
            h.createCell(1).setCellValue("员工");

            Row r1 = s.createRow(1);
            r1.createCell(0).setCellValue("架构部");
            r1.createCell(1).setCellValue("张三");

            Row r2 = s.createRow(2);
            r2.createCell(1).setCellValue("李四"); // 合并区次行原始值为空

            s.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(1, 2, 0, 0));
            wb.write(raw);
        }

        ExcelMultiSheetResult res = ExcelUtil.reader(new ByteArrayInputStream(raw.toByteArray()))
                .validate()
                .autoFillMergedRegion(true)
                .sheet(0, NotBlankMergedDeptVO.class)
                .read();

        assertThat(res.hasErrors()).isFalse();
        List<NotBlankMergedDeptVO> rows = res.getSheetData(0, NotBlankMergedDeptVO.class);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).getDept()).isEqualTo("架构部");
        assertThat(rows.get(1).getDept()).isEqualTo("架构部");
    }

    @Test
    @DisplayName("StreamingPageExportTemplate 回调抛业务异常时应中止封包、不加密且不上报 100% 进度")
    void shouldNotCommitOrReport100OnCallbackFailure() {
        List<Integer> reportedProgress = new java.util.ArrayList<>();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThatThrownBy(() -> {
            try (StreamingPageExportTemplate<MergedDeptVO> tpl = ExcelUtil.streaming(out, MergedDeptVO.class)) {
                tpl.encrypt("stream-secret")
                        .onProgress(reportedProgress::add)
                        .exportByPage(2, page -> {
                            if (page == 1) {
                                return List.of(new MergedDeptVO("研发", "张三"), new MergedDeptVO("研发", "李四"));
                            }
                            throw new IllegalStateException("模拟数据库查页中断");
                        });
            }
        }).isInstanceOf(IllegalStateException.class).hasMessageContaining("数据库查页中断");

        assertThat(reportedProgress).doesNotContain(100);
        assertThat(out.size()).isZero();
    }

    @Test
    @DisplayName("ExcelBuilder 同实体混用 @ExcelImage 与 String 标量 @ExcelDict 时两者互不覆盖均生效")
    void shouldCoexistExcelImageAndScalarDictInExcelBuilder() throws Exception {
        io.github.atengk.boot.excel.spi.DictProviderHolder.setProvider(new io.github.atengk.boot.excel.spi.DictProvider() {
            @Override
            public String toLabel(String dictType, Object code) {
                return "mixed_status".equals(dictType) && "1".equals(String.valueOf(code)) ? "已启用" : String.valueOf(code);
            }

            @Override
            public String toCode(String dictType, String label) {
                return "已启用".equals(label) ? "1" : label;
            }
        });
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", png);
            String base64Img = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png.toByteArray());

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (var builder = ExcelUtil.builder(out)) {
                builder.sheet("混排", MixedImageAndDictVO.class, List.of(new MixedImageAndDictVO(base64Img, "1")));
            }
            try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
                assertThat(wb.getAllPictures()).hasSize(1);
                assertThat(wb.getSheetAt(0).getRow(1).getCell(1).getStringCellValue()).isEqualTo("已启用");
            }
        } finally {
            io.github.atengk.boot.excel.spi.DictProviderHolder.setProvider(null);
        }
    }
}
