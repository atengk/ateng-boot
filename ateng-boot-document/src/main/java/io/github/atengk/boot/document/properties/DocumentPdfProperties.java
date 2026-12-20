package io.github.atengk.boot.document.properties;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * PDF 文档治理专属配置属性
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Data
public class DocumentPdfProperties {

    /**
     * 自定义中文字体物理文件路径（支持绝对路径或 classpath: 前缀）
     */
    private String fontPath = "";

    /**
     * 是否开启中文字体子集嵌入（默认 true；仅嵌入文档实际使用的字符字形以显著收敛 PDF 体积；
     * 若需兼容极老旧 PDF 阅读器可显式关闭以全量嵌入）
     */
    private boolean fontSubsetEnabled = true;

    /**
     * 系统中文字体探测候选偏好名称列表（有序扫描）
     */
    private List<String> preferredFontNames = new ArrayList<>(List.of(
            "SimSun",
            "Microsoft YaHei",
            "Source Han Sans CN",
            "WenQuanYi Micro Hei",
            "PingFang SC"
    ));

    /**
     * PDF 默认页面渲染分辨率 DPI
     */
    private float defaultRenderDpi = 150.0f;

    /**
     * PDF 页面渲染允许的最大 DPI 安全上限，防止超高分辨率渲染导致 OOM
     */
    private float maxRenderDpi = 600.0f;

    /**
     * PDF 默认单次最多允许渲染页数安全上限
     */
    private int defaultMaxRenderPages = 50;

    /**
     * PDF 常规批量治理操作（水印、骑缝章、合并、拆分等）单次允许处理的最大页数安全上限（<= 0 表示不限制）
     */
    private int maxOperationPages = 500;

    /**
     * PDF 黑涂脱敏栅格化默认输出 DPI
     */
    private float redactionDpi = 200.0f;
}
