package io.github.atengk.boot.excel.streaming;

/**
 * 跨 Sheet 自动换页时的工作表名称格式化器
 * <p>
 * 内置 Excel 物理规范清洗能力：自动剔除非法字符（{@code : \ / ? * [ ]}）与首尾单引号，
 * 并严格控制在 Excel 31 字符硬上限以内，防止多 Sheet 切分中途因表名超长或含非法字符崩溃。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@FunctionalInterface
public interface SheetNameFormatter {

    /**
     * Excel 工作表名称物理最大字符长度上限
     */
    int MAX_EXCEL_SHEET_NAME_LENGTH = 31;

    /**
     * 默认格式化策略：首个工作表使用清洗后的原名，后续工作表追加下划线序号并确保总长不超过 31 字符
     */
    SheetNameFormatter DEFAULT = (baseSheetName, sheetIndex) -> {
        String cleanBase = sanitize(baseSheetName);
        if (sheetIndex <= 0) {
            return cleanBase;
        }
        String suffix = "_" + (sheetIndex + 1);
        int maxBaseLen = Math.max(1, MAX_EXCEL_SHEET_NAME_LENGTH - suffix.length());
        String prefix = cleanBase.length() > maxBaseLen ? cleanBase.substring(0, maxBaseLen) : cleanBase;
        return sanitize(prefix + suffix);
    };

    /**
     * 根据基础名称与工作表序号计算目标工作表名称
     *
     * @param baseSheetName 基础工作表名称（例如 {@code "Sheet1"}）
     * @param sheetIndex    工作表物理序号（0-based，首个工作表为 0）
     * @return 格式化后的目标工作表名称
     */
    String format(String baseSheetName, int sheetIndex);

    /**
     * 按 Excel 物理规范清洗工作表名称：替换非法字符 {@code : \ / ? * [ ]}，剥离首尾单引号，截断至 31 字符
     *
     * @param rawName 原始名称
     * @return 合法的 Excel 工作表名称（空白或全非法时回退 {@code "Sheet"}）
     */
    static String sanitize(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "Sheet";
        }
        StringBuilder sb = new StringBuilder(Math.min(rawName.length(), MAX_EXCEL_SHEET_NAME_LENGTH));
        for (int i = 0; i < rawName.length(); i++) {
            char c = rawName.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            if (c == ':' || c == '\\' || c == '/' || c == '?' || c == '*' || c == '[' || c == ']') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        while (cleaned.startsWith("'")) {
            cleaned = cleaned.substring(1).trim();
        }
        while (cleaned.endsWith("'")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        if (cleaned.isEmpty()) {
            return "Sheet";
        }
        if (cleaned.length() > MAX_EXCEL_SHEET_NAME_LENGTH) {
            cleaned = cleaned.substring(0, MAX_EXCEL_SHEET_NAME_LENGTH);
            while (cleaned.endsWith("'")) {
                cleaned = cleaned.substring(0, cleaned.length() - 1);
            }
            if (cleaned.isEmpty()) {
                return "Sheet";
            }
        }
        return cleaned;
    }
}
