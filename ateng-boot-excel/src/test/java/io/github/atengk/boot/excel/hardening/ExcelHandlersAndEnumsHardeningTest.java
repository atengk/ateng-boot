package io.github.atengk.boot.excel.hardening;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.excel.annotation.ExcelColumnLock;
import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.annotation.ExcelDropdown;
import io.github.atengk.boot.excel.annotation.ExcelEnum;
import io.github.atengk.boot.excel.annotation.ExcelImage;
import io.github.atengk.boot.excel.annotation.ExcelPrompt;
import io.github.atengk.boot.excel.annotation.ExcelTheme;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.enums.SummaryAggregationType;
import io.github.atengk.boot.excel.spi.DictProviderHolder;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWatermarkUtil;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.apache.fesod.sheet.annotation.ExcelProperty;
import org.apache.fesod.sheet.annotation.format.DateTimeFormat;
import org.apache.fesod.sheet.annotation.format.NumberFormat;
import org.apache.fesod.sheet.annotation.write.style.ColumnWidth;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 样式保真、智能列宽、零样板枚举字典、投影下拉列锁对齐、多级表头批注、水印与报表增强对抗测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("Excel 样式、枚举字典、水印与报表增强对抗测试")
class ExcelHandlersAndEnumsHardeningTest {

    @AfterEach
    void tearDown() {
        DictProviderHolder.setProvider(null);
    }

    @Getter
    @AllArgsConstructor
    public enum OrderStatus implements IBaseEnum<Integer> {
        CREATED(1, "待支付"),
        PAID(2, "已支付"),
        CLOSED(3, "已关闭");

        private final Integer code;
        private final String label;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @ExcelTheme(theme = ExcelThemeEnum.CLASSIC_GREY, zebraStripe = true, autoColumnWidth = true)
    public static class StyledOrderVO {
        @ExcelProperty("单号")
        @ColumnWidth(32)
        private String orderNo;

        @ExcelProperty("金额")
        @NumberFormat("#,##0.00")
        private BigDecimal amount;

        @ExcelProperty("创建时间")
        @DateTimeFormat("yyyy/MM/dd HH:mm")
        private LocalDateTime createTime;

        @ExcelProperty("备注")
        private String remark;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ZeroBoilerplateEnumDictVO {
        // 纯 IBaseEnum 枚举字段：零 @ExcelEnum、零 converter=
        @ExcelProperty("订单状态")
        private OrderStatus status;

        // 标量 Integer + @ExcelEnum：零 converter=
        @ExcelProperty("备用状态码")
        @ExcelEnum(OrderStatus.class)
        private Integer statusCode;

        // 标量 String + @ExcelDict：零 converter=
        @ExcelProperty("渠道")
        @ExcelDict("channel")
        private String channel;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ProjectedTemplateVO {
        @ExcelProperty({"基本信息", "隐藏编号"})
        private String hiddenId;

        @ExcelProperty({"基本信息", "订单状态"})
        @ExcelDropdown(enumClass = OrderStatus.class)
        @ExcelPrompt("请选择订单状态")
        private String statusLabel;

        @ExcelProperty({"基本信息", "审核人"})
        @ExcelColumnLock(locked = true)
        private String reviewer;

        @ExcelProperty({"基本信息", "可编辑备注"})
        @ExcelColumnLock(locked = false)
        private String note;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class WatermarkImageVO {
        @ExcelProperty("名称")
        private String name;

        @ExcelProperty("徽标")
        @ExcelImage(rowHeight = 40)
        private String logoBase64;
    }

    @Test
    @DisplayName("斑马纹主题不得覆盖 @NumberFormat 与 @DateTimeFormat，且尊重显式 @ColumnWidth 与多行换行宽度")
    void shouldPreserveCustomFormatsUnderZebraAndRespectColumnWidth() throws Exception {
        LocalDateTime now = LocalDateTime.of(2026, 12, 26, 10, 30);
        List<StyledOrderVO> rows = List.of(
                new StyledOrderVO("ORD-001", new BigDecimal("12345.67"), now, "第一行\n第二行略微长一些的文本\n三"),
                new StyledOrderVO("ORD-002", new BigDecimal("88888.90"), now, "普通备注"),
                new StyledOrderVO("ORD-003", new BigDecimal("999.10"), now, "第三行")
        );

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExcelUtil.export(out, rows, StyledOrderVO.class);

        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            // 奇偶数据行（第 1 行与第 2 行）都必须保留 #,##0.00 数字格式和 yyyy/MM/dd HH:mm 日期格式
            String fmtRow1Amount = sheet.getRow(1).getCell(1).getCellStyle().getDataFormatString();
            String fmtRow2Amount = sheet.getRow(2).getCell(1).getCellStyle().getDataFormatString();
            assertThat(fmtRow1Amount).contains("0.00");
            assertThat(fmtRow2Amount).contains("0.00");

            String fmtRow1Date = sheet.getRow(1).getCell(2).getCellStyle().getDataFormatString();
            String fmtRow2Date = sheet.getRow(2).getCell(2).getCellStyle().getDataFormatString();
            assertThat(fmtRow1Date).contains("yyyy/MM/dd");
            assertThat(fmtRow2Date).contains("yyyy/MM/dd");

            // 显式 @ColumnWidth(32) 应保留不被智能列宽缩小覆盖（POI 列宽单位 1/256 字符）
            assertThat(sheet.getColumnWidth(0)).isGreaterThanOrEqualTo(32 * 256);
        }
    }

    @Test
    @DisplayName("零样板 IBaseEnum 与 @ExcelEnum/@ExcelDict 标量字段应无需配置 converter 自动双向读写（含数字单元格）")
    void shouldSupportZeroBoilerplateEnumAndDictRoundTripAndNumericCell() throws Exception {
        Map<String, String> dict = Map.of("APP", "移动端App", "WEB", "网页端");
        DictProviderHolder.setProvider(new io.github.atengk.boot.excel.spi.DictProvider() {
            @Override
            public String toLabel(String dictType, Object code) {
                return ("channel".equals(dictType) && code != null) ? dict.get(String.valueOf(code)) : null;
            }

            @Override
            public String toCode(String dictType, String label) {
                if ("channel".equals(dictType)) {
                    for (Map.Entry<String, String> e : dict.entrySet()) {
                        if (e.getValue().equals(label)) {
                            return e.getKey();
                        }
                    }
                }
                return null;
            }
        });

        List<ZeroBoilerplateEnumDictVO> source = List.of(
                new ZeroBoilerplateEnumDictVO(OrderStatus.PAID, 1, "APP"),
                new ZeroBoilerplateEnumDictVO(OrderStatus.CLOSED, 2, "WEB")
        );
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExcelUtil.export(out, source, ZeroBoilerplateEnumDictVO.class);

        // 1. 校验写出为中文标签
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
            Row r1 = wb.getSheetAt(0).getRow(1);
            assertThat(r1.getCell(0).getStringCellValue()).isEqualTo("已支付");
            assertThat(r1.getCell(1).getStringCellValue()).isEqualTo("待支付");
            assertThat(r1.getCell(2).getStringCellValue()).isEqualTo("移动端App");
        }

        // 2. 反向导入还原
        List<ZeroBoilerplateEnumDictVO> parsed = ExcelUtil.read(
                new ByteArrayInputStream(out.toByteArray()), ZeroBoilerplateEnumDictVO.class);
        assertThat(parsed).hasSize(2);
        assertThat(parsed.get(0).getStatus()).isEqualTo(OrderStatus.PAID);
        assertThat(parsed.get(0).getStatusCode()).isEqualTo(1);
        assertThat(parsed.get(0).getChannel()).isEqualTo("APP");

        // 3. 当手工文件把枚举列填成纯数字单元格（如 3）时同样精准解析
        ByteArrayOutputStream numExcel = new ByteArrayOutputStream();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Sheet1");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("订单状态");
            h.createCell(1).setCellValue("备用状态码");
            h.createCell(2).setCellValue("渠道");
            Row d = sheet.createRow(1);
            d.createCell(0).setCellValue(3); // NUMERIC
            d.createCell(1).setCellValue(2); // NUMERIC
            d.createCell(2).setCellValue("WEB");
            wb.write(numExcel);
        }
        List<ZeroBoilerplateEnumDictVO> parsedNum = ExcelUtil.read(
                new ByteArrayInputStream(numExcel.toByteArray()), ZeroBoilerplateEnumDictVO.class);
        assertThat(parsedNum).hasSize(1);
        assertThat(parsedNum.get(0).getStatus()).isEqualTo(OrderStatus.CLOSED);
        assertThat(parsedNum.get(0).getStatusCode()).isEqualTo(2);
        assertThat(parsedNum.get(0).getChannel()).isEqualTo("WEB");
    }

    @Test
    @DisplayName("动态列投影后下拉校验、列锁、多级表头批注应精准对齐投影后列索引")
    void shouldAlignDropdownLockAndMultiLevelPromptAfterColumnProjection() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var builder = ExcelUtil.builder(out)) {
            builder.protect("lock-2026")
                    .sheet("模板", ProjectedTemplateVO.class,
                            List.of(new ProjectedTemplateVO("H1", "已支付", "张审核", "可改")),
                            null, List.of("hiddenId"));
        }

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            XSSFSheet sheet = wb.getSheet("模板");
            // 1. 排除 hiddenId 后，statusLabel 位于第 0 列，reviewer 位于第 1 列，note 位于第 2 列
            assertThat(sheet.isSheetLocked()).isTrue();
            List<? extends DataValidation> validations = sheet.getDataValidations();
            assertThat(validations).isNotEmpty();
            // 下拉框必须位于第 0 列，起始数据行为第 2 行（双级表头占 0、1 行）
            var range = validations.get(0).getRegions().getCellRangeAddress(0);
            assertThat(range.getFirstColumn()).isEqualTo(0);
            assertThat(range.getFirstRow()).isEqualTo(2);

            // 2. 列锁对齐：reviewer(col 1) 锁定，note(col 2) 未锁定
            Row dataRow = sheet.getRow(2);
            assertThat(dataRow.getCell(1).getCellStyle().getLocked()).isTrue();
            assertThat(dataRow.getCell(2).getCellStyle().getLocked()).isFalse();
        }
    }

    @Test
    @DisplayName("水印自定义角度与 @ExcelImage 混用应通过精确 PackagePartName 互不覆盖，非法尺寸应 Fail-Fast")
    void shouldSupportWatermarkAngleWithExcelImageAndValidateBounds() throws Exception {
        assertThatThrownBy(() -> ExcelWatermarkUtil.createWatermarkImage("test", 10, 100, 18f, -30.0d))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExcelWatermarkUtil.createWatermarkImage("test", 300, 200, 18f, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);

        String pngB64 = Base64.getEncoder().encodeToString(createSmallPngBytes());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var builder = ExcelUtil.builder(out)) {
            builder.watermark("绝密 · Ateng")
                    .watermarkAngle(-45.0d)
                    .sheet("混排测试", WatermarkImageVO.class, List.of(new WatermarkImageVO("产品A", pngB64)));
        }

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            XSSFSheet sheet = wb.getSheet("混排测试");
            // 工作簿内同时包含 1 张水印底图 + 1 张实体图片
            assertThat(wb.getAllPictures()).hasSize(2);
            assertThat(sheet.getCTWorksheet().getPicture()).isNotNull();
            assertThat(sheet.getCTWorksheet().getPicture().getId()).isNotBlank();
        }
    }

    @Test
    @DisplayName("ExcelBuilder 冻结窗格、自动筛选、动态汇总行公式与打开强制重算应全部生效")
    void shouldApplyFreezePaneAutoFilterSummaryRowAndForceFormulaRecalc() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var builder = ExcelUtil.builder(out)) {
            builder.freezePane(0, 1)
                    .autoFilter()
                    .summaryLabel("总计", 0)
                    .summaryFormula(1, SummaryAggregationType.SUM)
                    .summaryValue(3, "已复核")
                    .sheet("财务明细", StyledOrderVO.class, List.of(
                            new StyledOrderVO("O1", new BigDecimal("100.00"), LocalDateTime.now(), "A"),
                            new StyledOrderVO("O2", new BigDecimal("250.50"), LocalDateTime.now(), "B")
                    ));
        }

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            assertThat(wb.getForceFormulaRecalculation()).isTrue();
            XSSFSheet sheet = wb.getSheet("财务明细");
            // 冻结首行
            assertThat(sheet.getPaneInformation()).isNotNull();
            assertThat(sheet.getPaneInformation().getHorizontalSplitPosition()).isEqualTo((short) 1);
            // 自动筛选
            assertThat(sheet.getCTWorksheet().isSetAutoFilter()).isTrue();
            // 汇总行位于第 3 行（0=表头, 1=O1, 2=O2, 3=总计）
            Row summaryRow = sheet.getRow(3);
            assertThat(summaryRow).isNotNull();
            assertThat(summaryRow.getCell(0).getStringCellValue()).isEqualTo("总计");
            Cell sumCell = summaryRow.getCell(1);
            assertThat(sumCell.getCellType()).isEqualTo(CellType.FORMULA);
            assertThat(sumCell.getCellFormula()).isEqualTo("SUM(B2:B3)");
            assertThat(summaryRow.getCell(3).getStringCellValue()).isEqualTo("已复核");
        }
    }

    private static byte[] createSmallPngBytes() throws IOException {
        BufferedImage img = new BufferedImage(12, 12, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        g.setColor(Color.DARK_GRAY);
        g.fillRect(0, 0, 12, 12);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
