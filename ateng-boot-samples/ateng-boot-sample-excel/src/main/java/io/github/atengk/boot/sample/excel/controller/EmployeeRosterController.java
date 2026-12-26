package io.github.atengk.boot.sample.excel.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.excel.builder.ExcelBuilder;
import io.github.atengk.boot.excel.csv.ExcelCsvEngine;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.enums.SummaryAggregationType;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.ExcelWebUtil;
import io.github.atengk.boot.sample.excel.enums.EmployeeStatusEnum;
import io.github.atengk.boot.sample.excel.enums.SampleGenderEnum;
import io.github.atengk.boot.sample.excel.vo.DepartmentAttendanceMergeVO;
import io.github.atengk.boot.sample.excel.vo.EmployeeRosterVO;
import io.github.atengk.boot.sample.excel.vo.I18nUserExcelVO;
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

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 员工花名册导出控制器（HR 域示例）
 * <p>
 * 提供 ResponseEntity 异步流式写出、HttpServletResponse 同步写出、动态列投影、
 * 企业主题渲染、多语言国际化及纵向单元格合并能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-08
 */
@RestController
@RequestMapping("/sample/excel/roster")
public class EmployeeRosterController {

    /**
     * 端点 1：基于 ResponseEntity&lt;StreamingResponseBody&gt; 异步流式导出花名册（支持动态列裁剪）
     *
     * @param includeColumns 动态包含列白名单（可选）
     * @param excludeColumns 动态排除列黑名单（可选）
     * @param fileName       自定义导出文件名
     * @return 包含异步流的响应实体
     */
    @GetMapping("/export-response-entity")
    @WebLog(value = "花名册 ResponseEntity 异步流式导出", printParams = true, printResult = false, printCostTime = true)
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
     * 端点 1B：基于 ExcelWebUtil.toResponseEntity 快捷重载一步导出花名册（内置动态列投影与客户端中断防卫）
     *
     * @param includeColumns 动态包含列白名单（可选）
     * @param excludeColumns 动态排除列黑名单（可选）
     * @param password       整工作簿加密密码（可选）
     * @param fileName       自定义导出文件名
     * @return 包含异步流的响应实体
     */
    @GetMapping("/export-entity-shortcut")
    @WebLog(value = "花名册快捷 ResponseEntity 流式导出", printParams = false, printResult = false, printCostTime = true)
    public ResponseEntity<StreamingResponseBody> exportEntityShortcut(
            @RequestParam(value = "includeColumns", required = false) List<String> includeColumns,
            @RequestParam(value = "excludeColumns", required = false) List<String> excludeColumns,
            @RequestParam(value = "password", required = false) String password,
            @RequestParam(value = "fileName", defaultValue = "员工花名册_快捷流式.xlsx") String fileName) {
        List<EmployeeRosterVO> data = createSampleRoster();
        return ExcelWebUtil.toResponseEntity(fileName, "员工花名册", data, EmployeeRosterVO.class, includeColumns, excludeColumns, password);
    }

    /**
     * 端点 2：直接写入 HttpServletResponse 同步流式导出员工花名册（内置敏感数据脱敏与枚举转义）
     *
     * @param response HTTP Servlet 响应对象
     * @param fileName 导出文件名
     * @throws IOException IO 异常
     */
    @GetMapping("/export-servlet-response")
    @WebLog(value = "花名册 HttpServletResponse 同步流式导出", printParams = false, printResult = false, printCostTime = true)
    public void exportByServletResponse(
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工花名册_同步流式.xlsx") String fileName) throws IOException {
        List<EmployeeRosterVO> data = createSampleRoster();
        ExcelWebUtil.export(response, fileName, data, EmployeeRosterVO.class);
    }

    /**
     * 端点 3：应用企业级预设主题渲染导出员工花名册
     *
     * @param response HTTP Servlet 响应对象
     * @param theme    企业主题枚举（默认 BUSINESS_BLUE 商务蓝）
     * @param fileName 导出文件名
     * @throws IOException IO 异常
     */
    @GetMapping("/export-theme")
    @WebLog(value = "花名册主题渲染导出", printParams = true, printResult = false, printCostTime = true)
    public void exportByTheme(
            HttpServletResponse response,
            @RequestParam(value = "theme", required = false, defaultValue = "BUSINESS_BLUE") ExcelThemeEnum theme,
            @RequestParam(value = "fileName", defaultValue = "员工花名册_主题渲染.xlsx") String fileName) {
        List<EmployeeRosterVO> data = createSampleRoster();
        try (ExcelBuilder builder = ExcelWebUtil.builder(response, fileName)) {
            builder.theme(theme)
                    .zebraStripe(true)
                    .autoColumnWidth(12, 60)
                    .sheet("员工花名册", EmployeeRosterVO.class, data);
        }
    }

    /**
     * 端点 4：多语言国际化表头动态转译导出（依据客户端 Accept-Language 标头切换）
     *
     * @param response HTTP Servlet 响应对象
     * @param fileName 导出文件名
     * @throws IOException IO 异常
     */
    @GetMapping("/export-i18n")
    @WebLog(value = "花名册国际化表头导出", printParams = false, printResult = false, printCostTime = true)
    public void exportByI18n(
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "员工花名册_多语言国际化.xlsx") String fileName) throws IOException {
        List<I18nUserExcelVO> data = createSampleI18nUsers();
        ExcelWebUtil.export(response, fileName, data, I18nUserExcelVO.class);
    }

    /**
     * 端点 5：部门考勤纵向单元格合并统计表导出（@ExcelMerge）
     *
     * @param response HTTP Servlet 响应对象
     * @param fileName 导出文件名
     * @throws IOException IO 异常
     */
    @GetMapping("/export-merge")
    @WebLog(value = "部门考勤纵向合并导出", printParams = false, printResult = false, printCostTime = true)
    public void exportMerge(
            HttpServletResponse response,
            @RequestParam(value = "fileName", defaultValue = "部门考勤纵向合并统计表.xlsx") String fileName) throws IOException {
        List<DepartmentAttendanceMergeVO> data = createSampleAttendanceMerge();
        ExcelWebUtil.export(response, fileName, data, DepartmentAttendanceMergeVO.class);
    }

    /**
     * 端点 6：一等公民 CSV 流式导出（默认 UTF-8 + BOM + 公式防注入 + 脱敏 + 枚举转义，支持自定义分隔符与动态列裁剪）
     */
    @GetMapping("/export-csv")
    @WebLog(value = "花名册 CSV 安全流式导出", printParams = true, printResult = false, printCostTime = true)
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

    /**
     * 端点 7：一等公民 CSV 校验导入（自动剥离 UTF-8 BOM、公式对称反转译与枚举还原）
     */
    @PostMapping(value = "/import-csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @WebLog(value = "花名册 CSV 安全导入校验", printParams = false, printResult = true, printCostTime = true)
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

    /**
     * 端点 8：企业级高级财务花名册导出（首行冻结 + 自动筛选 + 动态薪资汇总公式 + 自定义倾斜暗水印）
     */
    @GetMapping("/export-summary-report")
    @WebLog(value = "花名册冻结筛选汇总报表导出", printParams = false, printResult = false, printCostTime = true)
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

    // ==================== 业务模拟数据生成 ====================

    private List<EmployeeRosterVO> createSampleRoster() {
        return List.of(
                EmployeeRosterVO.builder()
                        .id(1001L)
                        .name("张三")
                        .gender(SampleGenderEnum.MALE)
                        .phone("13800138000")
                        .email("zhangsan@example.com")
                        .department("研发部")
                        .status(EmployeeStatusEnum.REGULAR)
                        .salary(new BigDecimal("18500.00"))
                        .entryDate(LocalDate.of(2023, 6, 1))
                        .build(),
                EmployeeRosterVO.builder()
                        .id(1002L)
                        .name("李四")
                        .gender(SampleGenderEnum.FEMALE)
                        .phone("13900139000")
                        .email("lisi@example.com")
                        .department("研发部")
                        .status(EmployeeStatusEnum.PROBATION)
                        .salary(new BigDecimal("12000.00"))
                        .entryDate(LocalDate.of(2026, 9, 15))
                        .build(),
                EmployeeRosterVO.builder()
                        .id(1003L)
                        .name("王五")
                        .gender(SampleGenderEnum.MALE)
                        .phone("13700137000")
                        .email("wangwu@example.com")
                        .department("市场部")
                        .status(EmployeeStatusEnum.REGULAR)
                        .salary(new BigDecimal("16000.00"))
                        .entryDate(LocalDate.of(2024, 3, 10))
                        .build(),
                EmployeeRosterVO.builder()
                        .id(1004L)
                        .name("赵六")
                        .gender(SampleGenderEnum.FEMALE)
                        .phone("13600136000")
                        .email("zhaoliu@example.com")
                        .department("财务部")
                        .status(EmployeeStatusEnum.RESIGNED)
                        .salary(new BigDecimal("15000.00"))
                        .entryDate(LocalDate.of(2022, 1, 1))
                        .build()
        );
    }

    private List<I18nUserExcelVO> createSampleI18nUsers() {
        return List.of(
                new I18nUserExcelVO(101L, "Alice", "alice@example.com", "研发部"),
                new I18nUserExcelVO(102L, "Bob", "bob@example.com", "市场部")
        );
    }

    private List<DepartmentAttendanceMergeVO> createSampleAttendanceMerge() {
        return List.of(
                DepartmentAttendanceMergeVO.builder()
                        .department("研发部")
                        .attendanceDate("2026-11-01")
                        .employeeName("张三")
                        .checkInTime("08:55")
                        .attendanceStatus("正常")
                        .build(),
                DepartmentAttendanceMergeVO.builder()
                        .department("研发部")
                        .attendanceDate("2026-11-01")
                        .employeeName("李雷")
                        .checkInTime("08:58")
                        .attendanceStatus("正常")
                        .build(),
                DepartmentAttendanceMergeVO.builder()
                        .department("市场部")
                        .attendanceDate("2026-11-01")
                        .employeeName("韩梅梅")
                        .checkInTime("09:05")
                        .attendanceStatus("迟到")
                        .build(),
                DepartmentAttendanceMergeVO.builder()
                        .department("市场部")
                        .attendanceDate("2026-11-01")
                        .employeeName("王五")
                        .checkInTime("08:50")
                        .attendanceStatus("正常")
                        .build(),
                DepartmentAttendanceMergeVO.builder()
                        .department("财务部")
                        .attendanceDate("2026-11-01")
                        .employeeName("赵六")
                        .checkInTime("08:45")
                        .attendanceStatus("正常")
                        .build()
        );
    }
}
