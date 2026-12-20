package io.github.atengk.boot.document.spi;

import java.io.InputStream;
import java.util.Map;

/**
 * 文档跨格式转换统一 SPI 扩展点与逃生舱契约
 *
 * @author Ateng
 * @since 2026-10-23
 */
public interface DocumentConverter {

    /**
     * 探测当前文档转换驱动是否已就绪可用（零异常探测）
     *
     * @return 若具备实际文档转换能力返回 true，否则返回 false
     */
    default boolean isAvailable() {
        return true;
    }

    /**
     * 将 Word (.docx) 文档输入流转换为 PDF 字节数组
     *
     * @param docxInputStream Word 输入流（非空）
     * @return 转换后的 PDF 二进制字节数组
     * @throws io.github.atengk.boot.document.exception.UnsupportedConversionException 当未接入外部转换驱动时快速失败
     */
    byte[] docxToPdf(InputStream docxInputStream);

    /**
     * 将 Word (.docx) 文档输入流转换为 PDF 字节数组（支持可选转换参数透传）
     *
     * @param docxInputStream Word 输入流（非空）
     * @param options         可选转换参数字典（如 LibreOffice 的 {@code nativePageRanges}、{@code pdfa} 等），可为 null
     * @return 转换后的 PDF 二进制字节数组
     */
    default byte[] docxToPdf(InputStream docxInputStream, Map<String, String> options) {
        return docxToPdf(docxInputStream);
    }

    /**
     * 将 HTML 内容输入流转换为 PDF 字节数组
     *
     * @param htmlInputStream HTML 输入流（非空）
     * @return 转换后的 PDF 二进制字节数组
     * @throws io.github.atengk.boot.document.exception.UnsupportedConversionException 当未接入外部转换驱动时快速失败
     */
    byte[] htmlToPdf(InputStream htmlInputStream);

    /**
     * 将 HTML 内容输入流转换为 PDF 字节数组（支持可选转换参数透传）
     *
     * @param htmlInputStream HTML 输入流（非空）
     * @param options         可选转换参数字典（如 Chromium 的 {@code landscape}、{@code emulateMediaType} 等），可为 null
     * @return 转换后的 PDF 二进制字节数组
     */
    default byte[] htmlToPdf(InputStream htmlInputStream, Map<String, String> options) {
        return htmlToPdf(htmlInputStream);
    }
}
