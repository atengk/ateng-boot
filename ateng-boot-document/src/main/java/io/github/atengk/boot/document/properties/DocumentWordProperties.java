package io.github.atengk.boot.document.properties;

import lombok.Data;
import org.springframework.util.unit.DataSize;

/**
 * Word 文档处理专属配置属性
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Data
public class DocumentWordProperties {

    /**
     * Word 模板文件默认基准路径前缀
     */
    private String templateBaseDir = "classpath:/templates/word/";

    /**
     * 是否在 Word 模板渲染阶段开启 SpringEL 表达式解析，默认关闭以防止高危任意代码注入
     */
    private boolean springElEnabled = false;

    /**
     * SpringEL 解析失败或变量缺失时是否严格抛异常中断，默认关闭
     */
    private boolean springElStrict = false;

    /**
     * OOXML (.docx) ZIP 压缩包最小允许膨胀比下限（压缩体积 / 解压体积，默认 0.01 即最大允许 100 倍膨胀；<= 0 表示关闭膨胀比校验）
     */
    private double minInflateRatio = 0.01d;

    /**
     * OOXML (.docx) 单个 ZIP 条目解压后最大允许体积上限（默认 50MB；null 或 <= 0 表示不限制）
     */
    private DataSize maxEntrySize = DataSize.ofMegabytes(50);

    /**
     * OOXML (.docx) 压缩包允许的最大条目总数上限（默认 10000；<= 0 表示不限制）
     */
    private int maxEntryCount = 10000;
}
