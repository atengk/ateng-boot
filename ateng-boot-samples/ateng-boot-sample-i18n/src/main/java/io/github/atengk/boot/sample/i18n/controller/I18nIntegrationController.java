package io.github.atengk.boot.sample.i18n.controller;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.AsyncUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.i18n.template.I18nTemplate;
import io.github.atengk.boot.sample.i18n.vo.AsyncLocaleResultVO;
import io.github.atengk.boot.sample.i18n.vo.OrderExportRowVO;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 跨模块协同（Locale 协商探针、异步线程池快照透传与 Excel 多语种表头导出）演示控制器。
 *
 * @author Ateng
 * @since 2026-12-16
 */
@RestController
@RequestMapping("/sample/i18n/integration")
public class I18nIntegrationController {

    private final I18nTemplate i18nTemplate;

    public I18nIntegrationController(I18nTemplate i18nTemplate) {
        this.i18nTemplate = i18nTemplate;
    }

    /**
     * 探测当前 Web 请求最终协商生效的语言环境标签（验证 Query > Header > Accept-Language > 默认语种优先级）。
     *
     * @return 当前生效的 BCP 47 语种标签
     */
    @GetMapping("/locale-probe")
    public Result<String> localeProbe() {
        return Result.success(LocaleContextHolder.getLocale().toLanguageTag());
    }

    /**
     * 演示通过 Core 受管线程池异步执行时，Locale 与租户上下文由 {@code AsyncContext} 自动透传并在工作线程还原。
     *
     * @param code     词条编码
     * @param tenantId 可选租户标识
     * @return 工作线程解析结果
     */
    @GetMapping("/async-lookup")
    public Result<AsyncLocaleResultVO> asyncLookup(@RequestParam(defaultValue = "console.brand") String code,
                                                   @RequestParam(required = false) String tenantId) {
        if (StringUtils.hasText(tenantId)) {
            AsyncLocaleResultVO vo = TenantContextHolder.runWithTenant(tenantId.trim(),
                    () -> executeAsyncLookup(code));
            return Result.success(vo);
        }
        return Result.success(executeAsyncLookup(code));
    }

    /**
     * 演示 {@code ateng-boot-excel} 导出表头中的 {@code {i18n:...}} 占位符由动态词库实时转译。
     *
     * @return 导出后的首行表头标题列表
     */
    @GetMapping("/excel-headers")
    public Result<List<String>> exportExcelHeaders() {
        List<OrderExportRowVO> rows = List.of(
                new OrderExportRowVO("ORD-20261216-01", "Alice", new BigDecimal("199.00"))
        );
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ExcelUtil.export(out, OrderExportRowVO.class, rows);

        List<String> headers = new ArrayList<>();
        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet sheet = workbook.getSheetAt(0);
            Row headRow = sheet.getRow(0);
            for (int i = 0; i < headRow.getLastCellNum(); i++) {
                headers.add(headRow.getCell(i).getStringCellValue());
            }
        } catch (Exception ex) {
            throw new IllegalStateException("读取导出 Excel 表头失败", ex);
        }
        return Result.success(headers);
    }

    private AsyncLocaleResultVO executeAsyncLookup(String code) {
        return AsyncUtil.supply(() -> {
            Locale workerLocale = LocaleContextHolder.getLocale();
            String translated = i18nTemplate.getMessage(code, null, workerLocale);
            return new AsyncLocaleResultVO(
                    Thread.currentThread().getName(),
                    workerLocale.toLanguageTag(),
                    code,
                    translated
            );
        }).join();
    }
}
