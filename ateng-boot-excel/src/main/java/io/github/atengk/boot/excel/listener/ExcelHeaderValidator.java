package io.github.atengk.boot.excel.listener;

import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelHeaderValidationException;
import io.github.atengk.boot.excel.handler.I18nHeadWriteHandler;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.util.ExcelColumnMetadataResolver;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.event.AnalysisEventListener;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.util.Assert;

import java.util.*;

/**
 * Excel 导入表头契约前置校验监听拦截器
 * <p>
 * 在流式解析初始阶段比对表头列名与顺序，支持 {@link HeaderValidationStrategy#STRICT}（严格一致）
 * 与 {@link HeaderValidationStrategy#LOOSE}（必填列全包含 + 重复表头防卫）策略，
 * 并自动解析实体表头中的 {@code {i18n:code:default}} 多语言占位符，确保国际化导出模板再导入无缝通过校验。
 * 首行表头失配即刻抛出 {@link ExcelHeaderValidationException} 触发毫秒级 Fail-Fast 阻断。
 * </p>
 *
 * @param <T> 数据实体泛型
 * @author Ateng
 * @since 2026-10-20
 */
public class ExcelHeaderValidator<T> extends AnalysisEventListener<T> {

    private static final I18nHeadWriteHandler SHARED_I18N_TRANSLATOR = I18nHeadWriteHandler.unmodifiable();

    private static final ClassValue<ModelHeaderMeta> MODEL_HEADER_CACHE = new ClassValue<>() {
        @Override
        protected ModelHeaderMeta computeValue(Class<?> type) {
            ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(type);
            List<ModelHeaderColumn> columns = new ArrayList<>(entityMeta.columns().size());
            for (ExcelColumnMetadataResolver.ColumnMetadata col : entityMeta.columns()) {
                columns.add(new ModelHeaderColumn(
                        col.columnIndex(),
                        col.fieldName(),
                        col.headerPath().toArray(String[]::new),
                        col.leafHeaderName()
                ));
            }
            return new ModelHeaderMeta(entityMeta.maxHeadDepth(), Collections.unmodifiableList(columns));
        }
    };

    private final Class<T> targetClass;
    private final HeaderValidationStrategy strategy;
    private final int expectedHeadRowCount;
    private final boolean stopAfterHeadValidation;
    private final Locale locale;
    private final List<Map<Integer, String>> actualHeadRows = new ArrayList<>();
    private boolean validated = false;

    public ExcelHeaderValidator(Class<T> targetClass) {
        this(targetClass, HeaderValidationStrategy.LOOSE, true, null);
    }

    public ExcelHeaderValidator(Class<T> targetClass, HeaderValidationStrategy strategy) {
        this(targetClass, strategy, true, null);
    }

    public ExcelHeaderValidator(Class<T> targetClass, HeaderValidationStrategy strategy, boolean stopAfterHeadValidation) {
        this(targetClass, strategy, stopAfterHeadValidation, null);
    }

    public ExcelHeaderValidator(Class<T> targetClass,
                                HeaderValidationStrategy strategy,
                                boolean stopAfterHeadValidation,
                                Locale locale) {
        Assert.notNull(targetClass, "targetClass 数据模型类型不可为空");
        Assert.notNull(strategy, "HeaderValidationStrategy 表头校验策略不可为空");
        this.targetClass = targetClass;
        this.strategy = strategy;
        this.stopAfterHeadValidation = stopAfterHeadValidation;
        this.locale = locale;
        ModelHeaderMeta meta = getOrComputeModelHeader(targetClass);
        this.expectedHeadRowCount = meta.headRowCount();
    }

    @Override
    public void invokeHeadMap(Map<Integer, String> headMap, AnalysisContext context) {
        if (strategy == HeaderValidationStrategy.DISABLED || validated) {
            return;
        }

        Map<Integer, String> cleanMap = new LinkedHashMap<>();
        if (headMap != null) {
            headMap.forEach((k, v) -> cleanMap.put(k, (v != null) ? v.trim() : ""));
        }
        actualHeadRows.add(cleanMap);

        int currentSheetHeadRowCount = (context != null && context.readSheetHolder() != null && context.readSheetHolder().getHeadRowNumber() != null)
                ? context.readSheetHolder().getHeadRowNumber()
                : expectedHeadRowCount;

        if (actualHeadRows.size() >= currentSheetHeadRowCount) {
            validate(targetClass, actualHeadRows, strategy, locale);
            validated = true;
        }
    }

    @Override
    public void invoke(T data, AnalysisContext context) {
        // 表头校验器不处理数据行
    }

    @Override
    public boolean hasNext(AnalysisContext context) {
        return !(stopAfterHeadValidation && validated);
    }

    @Override
    public void doAfterAllAnalysed(AnalysisContext context) {
        if (!validated && strategy != HeaderValidationStrategy.DISABLED) {
            validate(targetClass, actualHeadRows, strategy, locale);
            validated = true;
        }
    }

    public int getExpectedHeadRowCount() {
        return expectedHeadRowCount;
    }

    public boolean isValidated() {
        return validated;
    }

    public HeaderValidationStrategy getStrategy() {
        return strategy;
    }

    /**
     * 静态执行表头契约比对（自动感知当前上下文 Locale 并解析 {@code {i18n:...}} 占位符）
     */
    public static void validate(Class<?> targetClass, List<Map<Integer, String>> actualHeadRows, HeaderValidationStrategy strategy) {
        validate(targetClass, actualHeadRows, strategy, null);
    }

    /**
     * 静态执行表头契约比对（支持显式指定多语言 {@link Locale}）
     */
    public static void validate(Class<?> targetClass,
                                List<Map<Integer, String>> actualHeadRows,
                                HeaderValidationStrategy strategy,
                                Locale explicitLocale) {
        if (strategy == null || strategy == HeaderValidationStrategy.DISABLED || targetClass == null) {
            return;
        }

        ModelHeaderMeta meta = getOrComputeModelHeader(targetClass);
        List<ModelHeaderColumn> expectedColumns = resolveLocalizedColumns(meta.columns(), explicitLocale);

        if (actualHeadRows == null || actualHeadRows.isEmpty()) {
            List<String> expectedNames = expectedColumns.stream().map(ModelHeaderColumn::leafName).toList();
            ExcelMetricsRecorder.Holder.get().recordValidationEvent("header_error");
            throw new ExcelHeaderValidationException(
                    "Excel 表头契约校验失败: 上传文件未包含有效表头行",
                    strategy,
                    expectedNames,
                    Collections.emptyList(),
                    expectedNames
            );
        }

        if (strategy == HeaderValidationStrategy.STRICT) {
            validateStrict(expectedColumns, actualHeadRows);
        } else if (strategy == HeaderValidationStrategy.LOOSE) {
            validateLoose(expectedColumns, actualHeadRows);
        }
    }

    private static List<ModelHeaderColumn> resolveLocalizedColumns(List<ModelHeaderColumn> rawColumns, Locale explicitLocale) {
        if (rawColumns.isEmpty() || !ExcelUtil.getI18nProperties().isEnabled()) {
            return rawColumns;
        }
        boolean hasAnyPlaceholder = false;
        for (ModelHeaderColumn col : rawColumns) {
            for (String segment : col.path()) {
                if (segment != null && segment.contains("{i18n:")) {
                    hasAnyPlaceholder = true;
                    break;
                }
            }
            if (hasAnyPlaceholder) {
                break;
            }
        }
        if (!hasAnyPlaceholder) {
            return rawColumns;
        }
        Locale targetLocale = resolveEffectiveLocale(explicitLocale);
        List<ModelHeaderColumn> translated = new ArrayList<>(rawColumns.size());
        for (ModelHeaderColumn col : rawColumns) {
            String[] rawPath = col.path();
            String[] localizedPath = new String[rawPath.length];
            for (int i = 0; i < rawPath.length; i++) {
                localizedPath[i] = SHARED_I18N_TRANSLATOR.translate(rawPath[i], targetLocale);
            }
            String localizedLeaf = localizedPath[localizedPath.length - 1];
            translated.add(new ModelHeaderColumn(col.columnIndex(), col.fieldName(), localizedPath, localizedLeaf));
        }
        return translated;
    }

    private static Locale resolveEffectiveLocale(Locale explicitLocale) {
        if (explicitLocale != null) {
            return explicitLocale;
        }
        try {
            Locale ctxLocale = LocaleContextHolder.getLocale();
            if (ctxLocale != null) {
                return ctxLocale;
            }
        } catch (Throwable ignored) {
        }
        return Locale.getDefault();
    }

    private static void validateStrict(List<ModelHeaderColumn> expectedColumns, List<Map<Integer, String>> actualHeadRows) {
        List<String> expectedSummary = expectedColumns.stream().map(ModelHeaderColumn::leafName).toList();
        Map<Integer, String> lastActualRow = actualHeadRows.get(actualHeadRows.size() - 1);

        List<String> actualSummary = new ArrayList<>();
        int maxActualCol = lastActualRow.keySet().stream().max(Integer::compareTo).orElse(-1);
        for (int i = 0; i <= maxActualCol; i++) {
            actualSummary.add(lastActualRow.getOrDefault(i, ""));
        }

        Set<Integer> expectedColIndices = new HashSet<>(expectedColumns.size() * 2);
        for (ModelHeaderColumn expectedCol : expectedColumns) {
            int colIdx = expectedCol.columnIndex();
            expectedColIndices.add(colIdx);
            String[] expectedPath = expectedCol.path();

            for (int r = 0; r < expectedPath.length; r++) {
                Map<Integer, String> rowMap = (r < actualHeadRows.size()) ? actualHeadRows.get(r) : Collections.emptyMap();
                String actualVal = rowMap.getOrDefault(colIdx, "").trim();
                String expectedVal = expectedPath[r].trim();

                if (!expectedVal.equals(actualVal)) {
                    ExcelMetricsRecorder.Holder.get().recordValidationEvent("header_error");
                    throw new ExcelHeaderValidationException(
                            String.format("Excel 表头契约校验失败 (STRICT 模式)：第 %d 列表头不匹配。期望: [%s]，实际为: [%s]（预期表头: %s，实际表头: %s）",
                                    colIdx + 1, expectedVal, actualVal, expectedSummary, actualSummary),
                            HeaderValidationStrategy.STRICT,
                            expectedSummary,
                            actualSummary,
                            Collections.singletonList(expectedVal)
                    );
                }
            }
        }

        List<String> redundantColumns = new ArrayList<>();
        for (int colIndex = 0; colIndex <= maxActualCol; colIndex++) {
            if (expectedColIndices.contains(colIndex)) {
                continue;
            }
            for (Map<Integer, String> rowMap : actualHeadRows) {
                String val = rowMap.getOrDefault(colIndex, "").trim();
                if (!val.isEmpty()) {
                    redundantColumns.add(val);
                    break;
                }
            }
        }
        if (!redundantColumns.isEmpty()) {
            ExcelMetricsRecorder.Holder.get().recordValidationEvent("header_error");
            throw new ExcelHeaderValidationException(
                    String.format("Excel 表头契约校验失败 (STRICT 模式)：检测到多余的未知表头列 %s（预期总列数: %d，实际多出: %d 列。预期表头: %s，实际表头: %s）",
                            redundantColumns, expectedColumns.size(), redundantColumns.size(), expectedSummary, actualSummary),
                    HeaderValidationStrategy.STRICT,
                    expectedSummary,
                    actualSummary,
                    Collections.emptyList()
            );
        }
    }

    private static void validateLoose(List<ModelHeaderColumn> expectedColumns, List<Map<Integer, String>> actualHeadRows) {
        List<String> expectedLeafNames = expectedColumns.stream().map(ModelHeaderColumn::leafName).toList();

        // 统计预期各叶子表头出现次数（兼容多级表头下不同父组含同名子列场景）
        Map<String, Integer> expectedCounts = new LinkedHashMap<>();
        for (String leaf : expectedLeafNames) {
            expectedCounts.merge(leaf.trim(), 1, Integer::sum);
        }

        // 统计实际叶子表头行（末行优先）及全部表头行出现次数
        Map<Integer, String> leafRow = actualHeadRows.get(actualHeadRows.size() - 1);
        Map<String, Integer> actualLeafCounts = new LinkedHashMap<>();
        List<String> actualSummary = new ArrayList<>();
        for (String val : leafRow.values()) {
            if (val != null && !val.isBlank()) {
                String trimmed = val.trim();
                actualLeafCounts.merge(trimmed, 1, Integer::sum);
                actualSummary.add(trimmed);
            }
        }

        // 兼容部分自定义合并单层表头文本落在上层行的情况：补齐仅存在于非末行的表头名
        Set<String> allRowHeaderNames = new HashSet<>(actualLeafCounts.keySet());
        for (int i = 0; i < actualHeadRows.size() - 1; i++) {
            for (String val : actualHeadRows.get(i).values()) {
                if (val != null && !val.isBlank()) {
                    allRowHeaderNames.add(val.trim());
                }
            }
        }

        List<String> missingHeaders = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : expectedCounts.entrySet()) {
            String expectedLeaf = entry.getKey();
            int needed = entry.getValue();
            int presentInLeaf = actualLeafCounts.getOrDefault(expectedLeaf, 0);
            if (presentInLeaf >= needed) {
                continue;
            }
            if (needed == 1 && allRowHeaderNames.contains(expectedLeaf)) {
                continue;
            }
            missingHeaders.add(expectedLeaf);
        }

        if (!missingHeaders.isEmpty()) {
            ExcelMetricsRecorder.Holder.get().recordValidationEvent("header_error");
            throw new ExcelHeaderValidationException(
                    String.format("Excel 表头契约校验失败 (LOOSE 模式)：缺少必要列 %s。预期必填列: %s，实际表头包含: %s",
                            missingHeaders, expectedLeafNames, actualSummary),
                    HeaderValidationStrategy.LOOSE,
                    expectedLeafNames,
                    actualSummary,
                    missingHeaders
            );
        }

        // 检测上传文件中是否存在超过模型预期的重复同名必填列（防止列映射静默歧义覆盖）
        List<String> duplicateHeaders = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : expectedCounts.entrySet()) {
            String expectedLeaf = entry.getKey();
            int actualCount = actualLeafCounts.getOrDefault(expectedLeaf, 0);
            if (actualCount > entry.getValue()) {
                duplicateHeaders.add(expectedLeaf + "(出现 " + actualCount + " 次)");
            }
        }
        if (!duplicateHeaders.isEmpty()) {
            ExcelMetricsRecorder.Holder.get().recordValidationEvent("header_error");
            throw new ExcelHeaderValidationException(
                    String.format("Excel 表头契约校验失败 (LOOSE 模式)：检测到重复表头列 %s，存在字段映射歧义（实际表头: %s）",
                            duplicateHeaders, actualSummary),
                    HeaderValidationStrategy.LOOSE,
                    expectedLeafNames,
                    actualSummary,
                    Collections.emptyList()
            );
        }
    }

    public static ModelHeaderMeta getOrComputeModelHeader(Class<?> clazz) {
        if (clazz == null) {
            return new ModelHeaderMeta(1, Collections.emptyList());
        }
        return MODEL_HEADER_CACHE.get(clazz);
    }

    public record ModelHeaderColumn(int columnIndex, String fieldName, String[] path, String leafName) {}

    public record ModelHeaderMeta(int headRowCount, List<ModelHeaderColumn> columns) {}
}
