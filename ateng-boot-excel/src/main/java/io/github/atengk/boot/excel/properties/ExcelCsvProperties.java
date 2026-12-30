package io.github.atengk.boot.excel.properties;

import lombok.Data;

/**
 * CSV 流式安全读写配置属性
 * <p>
 * 统一规范默认字符集（避免跨 OS 默认编码差异引发乱码）、UTF-8 BOM 头、字段分隔符及 CWE-1236 公式注入防护开关。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
public class ExcelCsvProperties {

    /**
     * 默认 CSV 读写字符集名称（默认 UTF-8，支持 GBK / GB18030 / UTF-16LE 等标准 Charset）
     */
    private String charset = "UTF-8";

    /**
     * 导出 CSV 时是否写出 UTF-8 BOM 头（默认 true，确保 Windows Excel 直接双击打开中文不乱码）
     */
    private boolean withBom = true;

    /**
     * 默认字段分隔符（单字符，默认英文逗号 ","，如 "\t" 表示 TSV）
     */
    private String delimiter = ",";

    /**
     * CSV 导出是否启用 CWE-1236 公式注入防护（默认 true）
     */
    private boolean formulaProtectionEnabled = true;
}
