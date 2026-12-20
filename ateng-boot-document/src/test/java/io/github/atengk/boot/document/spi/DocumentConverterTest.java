package io.github.atengk.boot.document.spi;

import io.github.atengk.boot.document.exception.DocumentResultCode;
import io.github.atengk.boot.document.exception.UnsupportedConversionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 文档转换器 SPI 单元测试
 *
 * @author Ateng
 * @since 2026-10-23
 */
@DisplayName("文档转换器 SPI 单元测试")
class DocumentConverterTest {

    private final DocumentConverter converter = new DefaultDocumentConverter();

    @Test
    @DisplayName("测试缺省转换器调用 docxToPdf 抛出受控异常与清晰指引")
    void testDefaultDocxToPdfThrows() {
        ByteArrayInputStream in = new ByteArrayInputStream(new byte[0]);
        assertThatThrownBy(() -> converter.docxToPdf(in))
                .isInstanceOf(UnsupportedConversionException.class)
                .satisfies(ex -> {
                    UnsupportedConversionException uce = (UnsupportedConversionException) ex;
                    assertThat(uce.getCode()).isEqualTo(DocumentResultCode.UNSUPPORTED_CONVERSION.getCode());
                    assertThat(uce.getMsg()).contains("当前未配置外部 Word 转 PDF 渲染器驱动");
                    assertThat(uce.getMsg()).contains("Gotenberg");
                });
    }

    @Test
    @DisplayName("测试缺省转换器调用 htmlToPdf 抛出受控异常与清晰指引")
    void testDefaultHtmlToPdfThrows() {
        ByteArrayInputStream in = new ByteArrayInputStream(new byte[0]);
        assertThatThrownBy(() -> converter.htmlToPdf(in))
                .isInstanceOf(UnsupportedConversionException.class)
                .satisfies(ex -> {
                    UnsupportedConversionException uce = (UnsupportedConversionException) ex;
                    assertThat(uce.getCode()).isEqualTo(DocumentResultCode.UNSUPPORTED_CONVERSION.getCode());
                    assertThat(uce.getMsg()).contains("当前未配置外部 HTML 转 PDF 渲染器驱动");
                    assertThat(uce.getMsg()).contains("OpenHTMLtoPDF");
                });
    }

    @Test
    @DisplayName("零异常探测与默认参数透传：DefaultDocumentConverter.isAvailable 为 false，自定义实现默认 true")
    void testIsAvailableAndDefaultOptionsOverloads() {
        assertThat(converter.isAvailable()).isFalse();
        assertThatThrownBy(() -> converter.docxToPdf(new ByteArrayInputStream(new byte[0]), Map.of("pdfa", "PDF/A-2b")))
                .isInstanceOf(UnsupportedConversionException.class);
        assertThatThrownBy(() -> converter.htmlToPdf(new ByteArrayInputStream(new byte[0]), Map.of("landscape", "true")))
                .isInstanceOf(UnsupportedConversionException.class);

        DocumentConverter customConverter = new DocumentConverter() {
            @Override
            public byte[] docxToPdf(InputStream docxInputStream) {
                return new byte[]{1, 2};
            }

            @Override
            public byte[] htmlToPdf(InputStream htmlInputStream) {
                return new byte[]{3, 4};
            }
        };
        assertThat(customConverter.isAvailable()).isTrue();
        assertThat(customConverter.docxToPdf(new ByteArrayInputStream(new byte[0]), Map.of("k", "v"))).containsExactly(1, 2);
        assertThat(customConverter.htmlToPdf(new ByteArrayInputStream(new byte[0]), Map.of("k", "v"))).containsExactly(3, 4);
    }
}
