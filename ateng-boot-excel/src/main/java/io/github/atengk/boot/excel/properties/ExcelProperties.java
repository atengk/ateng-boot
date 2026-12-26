package io.github.atengk.boot.excel.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.nio.charset.Charset;
import java.time.Duration;

/**
 * Excel 基础设施配置属性
 * <p>
 * 实现纯 Spring 原生 {@link Validator} 契约在属性绑定期执行启动期 Fail-Fast 校验，
 * 零 Hibernate Validator 依赖即可拦截非法线程池、负超时、越界列宽、异常压缩比、非法字符集与 CRLF 键前缀配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.excel")
public class ExcelProperties implements Validator {

    /**
     * Excel 单工作表物理极限有效数据行数（1,048,576 预留表头安全余量）
     */
    public static final int MAX_EXCEL_DATA_ROWS_PER_SHEET = 1_048_570;

    /**
     * 是否启用 Excel 基础设施自动装配
     */
    private boolean enabled = true;

    /**
     * 流式读取默认批次大小（防止长列表占满堆内存）
     */
    private int defaultBatchSize = 1000;

    /**
     * 同步全量读取最大允许行数上限（默认 100,000 行，超过时快速失败以防御内存 OOM；大数据量请使用 readBatch 分批流式读取）
     */
    private int maxSyncRows = 100_000;

    /**
     * 大文件磁盘缓存临时目录（留空时使用系统临时目录）
     */
    private String tempDir;

    /**
     * Excel 企业级样式与模版主题配置
     */
    @NestedConfigurationProperty
    private ExcelStyleProperties style = new ExcelStyleProperties();

    /**
     * Excel 异步导出任务中心配置
     */
    @NestedConfigurationProperty
    private ExcelAsyncExportProperties asyncExport = new ExcelAsyncExportProperties();

    /**
     * Excel 海量数据流式分页导出配置
     */
    @NestedConfigurationProperty
    private ExcelStreamingExportProperties streamingExport = new ExcelStreamingExportProperties();

    /**
     * Excel 导入校验与错误熔断配置
     */
    @NestedConfigurationProperty
    private ExcelValidationProperties validation = new ExcelValidationProperties();

    /**
     * Excel 安全防护与公式注入防御配置
     */
    @NestedConfigurationProperty
    private ExcelSecurityProperties security = new ExcelSecurityProperties();

    /**
     * Excel 多语言国际化表头转译配置
     */
    @NestedConfigurationProperty
    private ExcelI18nProperties i18n = new ExcelI18nProperties();

    /**
     * CSV 流式安全读写配置
     */
    @NestedConfigurationProperty
    private ExcelCsvProperties csv = new ExcelCsvProperties();

    /**
     * Excel 低基数可观测性指标配置
     */
    @NestedConfigurationProperty
    private ExcelMetricsProperties metrics = new ExcelMetricsProperties();

    @Override
    public boolean supports(Class<?> clazz) {
        return ExcelProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        ExcelProperties props = (ExcelProperties) target;
        if (props.defaultBatchSize <= 0) {
            errors.rejectValue("defaultBatchSize", "excel.defaultBatchSize.invalid",
                    "ateng.boot.excel.default-batch-size 必须大于 0");
        }
        if (props.maxSyncRows < 0) {
            errors.rejectValue("maxSyncRows", "excel.maxSyncRows.invalid",
                    "ateng.boot.excel.max-sync-rows 不能为负数");
        }
        if (containsLineBreakOrNul(props.tempDir)) {
            errors.rejectValue("tempDir", "excel.tempDir.invalid",
                    "ateng.boot.excel.temp-dir 不能包含空字符或换行符");
        }

        validateStyle(props.style, errors);
        validateAsyncExport(props.asyncExport, errors);
        validateStreamingExport(props.streamingExport, errors);
        validateValidation(props.validation, errors);
        validateSecurity(props.security, errors);
        validateCsv(props.csv, errors);
    }

    private static void validateStyle(ExcelStyleProperties style, Errors errors) {
        if (style == null) {
            return;
        }
        if (style.getMinColumnWidth() <= 0 || style.getMinColumnWidth() > 255) {
            errors.rejectValue("style.minColumnWidth", "excel.style.minColumnWidth.invalid",
                    "ateng.boot.excel.style.min-column-width 必须位于 [1, 255] 区间");
        }
        if (style.getMaxColumnWidth() <= 0 || style.getMaxColumnWidth() > 255) {
            errors.rejectValue("style.maxColumnWidth", "excel.style.maxColumnWidth.invalid",
                    "ateng.boot.excel.style.max-column-width 必须位于 [1, 255] 区间");
        }
        if (style.getMinColumnWidth() > style.getMaxColumnWidth()) {
            errors.rejectValue("style.minColumnWidth", "excel.style.columnWidth.range",
                    "ateng.boot.excel.style.min-column-width 不能大于 max-column-width");
        }
        if (style.getPaddingColumnWidth() < 0 || style.getPaddingColumnWidth() > 50) {
            errors.rejectValue("style.paddingColumnWidth", "excel.style.paddingColumnWidth.invalid",
                    "ateng.boot.excel.style.padding-column-width 必须位于 [0, 50] 区间");
        }
    }

    private static void validateAsyncExport(ExcelAsyncExportProperties async, Errors errors) {
        if (async == null) {
            return;
        }
        if (containsLineBreakOrNul(async.getTempDir())) {
            errors.rejectValue("asyncExport.tempDir", "excel.asyncExport.tempDir.invalid",
                    "ateng.boot.excel.async-export.temp-dir 不能包含空字符或换行符");
        }
        if (containsLineBreakOrNul(async.getDownloadUrlPrefix())) {
            errors.rejectValue("asyncExport.downloadUrlPrefix", "excel.asyncExport.downloadUrlPrefix.invalid",
                    "ateng.boot.excel.async-export.download-url-prefix 不能包含空字符或换行符");
        }
        validatePositiveDuration(async.getRetentionPeriod(), "asyncExport.retentionPeriod",
                "ateng.boot.excel.async-export.retention-period", errors);
        validatePositiveDuration(async.getLeaseTimeout(), "asyncExport.leaseTimeout",
                "ateng.boot.excel.async-export.lease-timeout", errors);
        if (async.getCorePoolSize() < 1) {
            errors.rejectValue("asyncExport.corePoolSize", "excel.asyncExport.corePoolSize.invalid",
                    "ateng.boot.excel.async-export.core-pool-size 必须大于等于 1");
        }
        if (async.getMaxPoolSize() < async.getCorePoolSize()) {
            errors.rejectValue("asyncExport.maxPoolSize", "excel.asyncExport.maxPoolSize.invalid",
                    "ateng.boot.excel.async-export.max-pool-size 不能小于 core-pool-size");
        }
        if (async.getQueueCapacity() < 0) {
            errors.rejectValue("asyncExport.queueCapacity", "excel.asyncExport.queueCapacity.invalid",
                    "ateng.boot.excel.async-export.queue-capacity 不能为负数");
        }
        if (async.getMaxMemoryTasks() < 1) {
            errors.rejectValue("asyncExport.maxMemoryTasks", "excel.asyncExport.maxMemoryTasks.invalid",
                    "ateng.boot.excel.async-export.max-memory-tasks 必须大于等于 1");
        }
        ExcelAsyncExportRedisProperties redis = async.getRedis();
        if (redis != null) {
            if (redis.getKeyPrefix() == null || redis.getKeyPrefix().isBlank() || containsLineBreakOrNul(redis.getKeyPrefix())) {
                errors.rejectValue("asyncExport.redis.keyPrefix", "excel.asyncExport.redis.keyPrefix.invalid",
                        "ateng.boot.excel.async-export.redis.key-prefix 不能为空且不能包含换行或空字符");
            }
            validatePositiveDuration(redis.getTtl(), "asyncExport.redis.ttl",
                    "ateng.boot.excel.async-export.redis.ttl", errors);
            if (redis.getCleanupBatchSize() < 1 || redis.getCleanupBatchSize() > 10_000) {
                errors.rejectValue("asyncExport.redis.cleanupBatchSize", "excel.asyncExport.redis.cleanupBatchSize.invalid",
                        "ateng.boot.excel.async-export.redis.cleanup-batch-size 必须位于 [1, 10000] 区间");
            }
        }
    }

    private static void validateStreamingExport(ExcelStreamingExportProperties streaming, Errors errors) {
        if (streaming == null) {
            return;
        }
        if (streaming.getMaxRowsPerSheet() < 1 || streaming.getMaxRowsPerSheet() > MAX_EXCEL_DATA_ROWS_PER_SHEET) {
            errors.rejectValue("streamingExport.maxRowsPerSheet", "excel.streamingExport.maxRowsPerSheet.invalid",
                    "ateng.boot.excel.streaming-export.max-rows-per-sheet 必须位于 [1, " + MAX_EXCEL_DATA_ROWS_PER_SHEET + "] 区间");
        }
        if (streaming.getDefaultPageSize() < 1) {
            errors.rejectValue("streamingExport.defaultPageSize", "excel.streamingExport.defaultPageSize.invalid",
                    "ateng.boot.excel.streaming-export.default-page-size 必须大于等于 1");
        }
    }

    private static void validateValidation(ExcelValidationProperties validation, Errors errors) {
        if (validation == null) {
            return;
        }
        if (validation.getMaxErrorRows() < 1) {
            errors.rejectValue("validation.maxErrorRows", "excel.validation.maxErrorRows.invalid",
                    "ateng.boot.excel.validation.max-error-rows 必须大于等于 1");
        }
    }

    private static void validateSecurity(ExcelSecurityProperties security, Errors errors) {
        if (security == null) {
            return;
        }
        if (Double.isNaN(security.getMinInflateRatio())
                || Double.isInfinite(security.getMinInflateRatio())
                || security.getMinInflateRatio() < 0.0d
                || security.getMinInflateRatio() > 1.0d) {
            errors.rejectValue("security.minInflateRatio", "excel.security.minInflateRatio.invalid",
                    "ateng.boot.excel.security.min-inflate-ratio 必须位于 [0.0, 1.0] 区间");
        }
        validatePositiveDataSize(security.getMaxEntrySize(), "security.maxEntrySize",
                "ateng.boot.excel.security.max-entry-size", errors);
        if (security.getMaxTextSize() <= 0) {
            errors.rejectValue("security.maxTextSize", "excel.security.maxTextSize.invalid",
                    "ateng.boot.excel.security.max-text-size 必须大于 0");
        }
        if (security.getMaxUploadSize() != null && security.getMaxUploadSize().toBytes() < 0) {
            errors.rejectValue("security.maxUploadSize", "excel.security.maxUploadSize.invalid",
                    "ateng.boot.excel.security.max-upload-size 不能为负数");
        }
        if (security.getMaxSheetCount() < 0) {
            errors.rejectValue("security.maxSheetCount", "excel.security.maxSheetCount.invalid",
                    "ateng.boot.excel.security.max-sheet-count 不能为负数");
        }
        validatePositiveDataSize(security.getCryptoTempThreshold(), "security.cryptoTempThreshold",
                "ateng.boot.excel.security.crypto-temp-threshold", errors);
        validatePositiveDataSize(security.getMaxImageSize(), "security.maxImageSize",
                "ateng.boot.excel.security.max-image-size", errors);
        validatePositiveDuration(security.getImageConnectTimeout(), "security.imageConnectTimeout",
                "ateng.boot.excel.security.image-connect-timeout", errors);
        validatePositiveDuration(security.getImageReadTimeout(), "security.imageReadTimeout",
                "ateng.boot.excel.security.image-read-timeout", errors);
        if (containsLineBreakOrNul(security.getAllowedImageBaseDir())) {
            errors.rejectValue("security.allowedImageBaseDir", "excel.security.allowedImageBaseDir.invalid",
                    "ateng.boot.excel.security.allowed-image-base-dir 不能包含空字符或换行符");
        }
        if (security.getAllowedImageDomains() != null) {
            for (String domain : security.getAllowedImageDomains()) {
                if (domain == null || domain.isBlank() || containsLineBreakOrNul(domain)
                        || domain.contains("/") || domain.contains("\\")) {
                    errors.rejectValue("security.allowedImageDomains", "excel.security.allowedImageDomains.invalid",
                            "ateng.boot.excel.security.allowed-image-domains 存在非法域名配置: " + domain);
                    break;
                }
            }
        }
    }

    private static void validateCsv(ExcelCsvProperties csv, Errors errors) {
        if (csv == null) {
            return;
        }
        if (csv.getCharset() == null || csv.getCharset().isBlank()) {
            errors.rejectValue("csv.charset", "excel.csv.charset.invalid",
                    "ateng.boot.excel.csv.charset 不能为空");
        } else {
            try {
                Charset.forName(csv.getCharset().trim());
            } catch (Exception ex) {
                errors.rejectValue("csv.charset", "excel.csv.charset.unsupported",
                        "ateng.boot.excel.csv.charset 不支持的字符集: " + csv.getCharset());
            }
        }
        if (csv.getDelimiter() == null || csv.getDelimiter().length() != 1
                || csv.getDelimiter().charAt(0) == '\r' || csv.getDelimiter().charAt(0) == '\n') {
            errors.rejectValue("csv.delimiter", "excel.csv.delimiter.invalid",
                    "ateng.boot.excel.csv.delimiter 必须为单个非换行字符");
        }
    }

    private static void validatePositiveDuration(Duration duration, String field, String propName, Errors errors) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            errors.rejectValue(field, "excel.duration.invalid", propName + " 必须为正数时长");
        }
    }

    private static void validatePositiveDataSize(DataSize size, String field, String propName, Errors errors) {
        if (size == null || size.toBytes() <= 0) {
            errors.rejectValue(field, "excel.datasize.invalid", propName + " 必须大于 0");
        }
    }

    private static boolean containsLineBreakOrNul(String value) {
        if (value == null) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\0' || c == '\r' || c == '\n') {
                return true;
            }
        }
        return false;
    }
}
