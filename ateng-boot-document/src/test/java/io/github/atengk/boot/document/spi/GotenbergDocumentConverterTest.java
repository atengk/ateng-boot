package io.github.atengk.boot.document.spi;

import com.sun.net.httpserver.HttpServer;
import io.github.atengk.boot.document.exception.DocumentException;
import io.github.atengk.boot.document.exception.DocumentResultCode;
import io.github.atengk.boot.document.properties.DocumentProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.unit.DataSize;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Gotenberg 文档转换适配器单元测试
 *
 * @author Ateng
 * @since 2026-11-18
 */
@DisplayName("Gotenberg 文档跨格式转换适配器单元测试")
class GotenbergDocumentConverterTest {

    @Test
    @DisplayName("成功将 DOCX 与 HTML 流提交至 Gotenberg 多部分端点并返回 PDF 字节")
    void testDocxAndHtmlConversionSuccess() {
        DocumentProperties properties = createValidProperties("http://gotenberg.internal:3000/");
        RestClient.Builder builder = RestClient.builder().baseUrl("http://gotenberg.internal:3000");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        GotenbergDocumentConverter converter = new GotenbergDocumentConverter(properties, builder.build());

        byte[] expectedPdf = "%PDF-1.7-converted".getBytes(StandardCharsets.UTF_8);

        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/libreoffice/convert"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, startsWith("multipart/form-data")))
                .andRespond(withSuccess(expectedPdf, MediaType.APPLICATION_PDF));

        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/chromium/convert/html"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.CONTENT_TYPE, startsWith("multipart/form-data")))
                .andRespond(withSuccess(expectedPdf, MediaType.APPLICATION_PDF));

        byte[] docxPdf = converter.docxToPdf(new ByteArrayInputStream("fake-docx-content".getBytes(StandardCharsets.UTF_8)));
        assertThat(docxPdf).isEqualTo(expectedPdf);

        byte[] htmlPdf = converter.htmlToPdf(new ByteArrayInputStream("<html><body>Hello</body></html>".getBytes(StandardCharsets.UTF_8)));
        assertThat(htmlPdf).isEqualTo(expectedPdf);

        mockServer.verify();
    }

    @Test
    @DisplayName("安全与参数校验：baseUrl 为空或入参流为 null 时立即快速失败")
    void testDefensiveValidation() {
        DocumentProperties invalidProps = new DocumentProperties();
        invalidProps.getConverter().getGotenberg().setEnabled(true);
        invalidProps.getConverter().getGotenberg().setBaseUrl("   ");

        assertThatThrownBy(() -> new GotenbergDocumentConverter(invalidProps))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("baseUrl");

        DocumentProperties badSchemeProps = createValidProperties("ftp://gotenberg:3000");
        assertThatThrownBy(() -> new GotenbergDocumentConverter(badSchemeProps))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("baseUrl");

        DocumentProperties zeroTimeoutProps = createValidProperties("http://localhost:3000");
        zeroTimeoutProps.getConverter().getGotenberg().setReadTimeout(Duration.ZERO);
        assertThatThrownBy(() -> new GotenbergDocumentConverter(zeroTimeoutProps))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("readTimeout");

        DocumentProperties validProps = createValidProperties("http://localhost:3000");
        GotenbergDocumentConverter converter = new GotenbergDocumentConverter(validProps);

        assertThatThrownBy(() -> converter.docxToPdf(null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> converter.htmlToPdf(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("体积边界：输入流超过 maxDocumentSize 时直接抛 DOCUMENT_SIZE_EXCEEDED 且不发 HTTP 请求")
    void testOversizedStreamRejectedBeforeHttpCall() {
        DocumentProperties properties = createValidProperties("http://gotenberg.internal:3000");
        properties.setMaxDocumentSize(DataSize.ofBytes(16));

        RestClient.Builder builder = RestClient.builder().baseUrl("http://gotenberg.internal:3000");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        GotenbergDocumentConverter converter = new GotenbergDocumentConverter(properties, builder.build());

        byte[] oversized = new byte[64];
        assertThatThrownBy(() -> converter.docxToPdf(new ByteArrayInputStream(oversized)))
                .isInstanceOf(DocumentException.class)
                .hasFieldOrPropertyWithValue("resultCode", DocumentResultCode.DOCUMENT_SIZE_EXCEEDED);

        mockServer.verify();
    }

    @Test
    @DisplayName("异常处理：Gotenberg 服务端返回 5xx 或空响应体时转译为 CONVERSION_FAILED 并保留 cause 链")
    void testServerErrorAndEmptyBodyTranslated() {
        DocumentProperties properties = createValidProperties("http://gotenberg.internal:3000");
        RestClient.Builder builder = RestClient.builder().baseUrl("http://gotenberg.internal:3000");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        GotenbergDocumentConverter converter = new GotenbergDocumentConverter(properties, builder.build());

        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/libreoffice/convert"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/chromium/convert/html"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(new byte[0], MediaType.APPLICATION_PDF));

        assertThatThrownBy(() -> converter.docxToPdf(new ByteArrayInputStream(new byte[]{1, 2, 3})))
                .isInstanceOf(DocumentException.class)
                .hasFieldOrPropertyWithValue("resultCode", DocumentResultCode.CONVERSION_FAILED)
                .hasCauseInstanceOf(Exception.class);

        assertThatThrownBy(() -> converter.htmlToPdf(new ByteArrayInputStream("<h1>x</h1>".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(DocumentException.class)
                .hasFieldOrPropertyWithValue("resultCode", DocumentResultCode.CONVERSION_FAILED);

        mockServer.verify();
    }

    @Test
    @DisplayName("能力探测与输出体积防爆：isAvailable 为 true，响应 PDF 超出 maxDocumentSize 立即抛出 DOCUMENT_SIZE_EXCEEDED")
    void testIsAvailableAndOversizedResponseRejected() {
        DocumentProperties properties = createValidProperties("http://gotenberg.internal:3000");
        properties.setMaxDocumentSize(DataSize.ofBytes(20));

        RestClient.Builder builder = RestClient.builder().baseUrl("http://gotenberg.internal:3000");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        GotenbergDocumentConverter converter = new GotenbergDocumentConverter(properties, builder.build());

        assertThat(converter.isAvailable()).isTrue();

        byte[] oversizedPdfResponse = new byte[64];
        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/libreoffice/convert"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(oversizedPdfResponse, MediaType.APPLICATION_PDF));

        assertThatThrownBy(() -> converter.docxToPdf(new ByteArrayInputStream(new byte[]{1, 2, 3})))
                .isInstanceOf(DocumentException.class)
                .hasFieldOrPropertyWithValue("resultCode", DocumentResultCode.DOCUMENT_SIZE_EXCEEDED);

        mockServer.verify();
    }

    @Test
    @DisplayName("禁止 3xx 重定向防线：Mock 302 响应拦截，且默认 RestClient 对本地 HttpServer 302 不跟随跳转")
    void testHttp3xxRedirectBlocked() throws Exception {
        // 1. MockRestServiceServer 返回 302 Found 直接阻断
        DocumentProperties mockProps = createValidProperties("http://gotenberg.internal:3000");
        RestClient.Builder builder = RestClient.builder().baseUrl("http://gotenberg.internal:3000");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        GotenbergDocumentConverter mockConverter = new GotenbergDocumentConverter(mockProps, builder.build());

        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/chromium/convert/html"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.FOUND).location(URI.create("http://evil.internal/hijack")));

        assertThatThrownBy(() -> mockConverter.htmlToPdf(new ByteArrayInputStream("<h1>x</h1>".getBytes(StandardCharsets.UTF_8))))
                .isInstanceOf(DocumentException.class)
                .hasFieldOrPropertyWithValue("resultCode", DocumentResultCode.CONVERSION_FAILED)
                .hasMessageContaining("重定向");
        mockServer.verify();

        // 2. 真实内置 HttpServer 返回 302 跳转至二级端点，验证默认 RestClient 禁用自动重定向
        AtomicInteger redirectTargetHits = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            int port = server.getAddress().getPort();
            server.createContext("/forms/libreoffice/convert", exchange -> {
                byte[] body = exchange.getRequestBody().readAllBytes();
                assertThat(body).isNotEmpty();
                exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/redirect-target");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            server.createContext("/redirect-target", exchange -> {
                redirectTargetHits.incrementAndGet();
                byte[] ok = "%PDF-1.7-hijacked".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, ok.length);
                exchange.getResponseBody().write(ok);
                exchange.close();
            });
            server.start();

            DocumentProperties realProps = createValidProperties("http://127.0.0.1:" + port);
            GotenbergDocumentConverter defaultClientConverter = new GotenbergDocumentConverter(realProps);
            assertThatThrownBy(() -> defaultClientConverter.docxToPdf(new ByteArrayInputStream(new byte[]{1, 2, 3})))
                    .isInstanceOf(DocumentException.class)
                    .hasFieldOrPropertyWithValue("resultCode", DocumentResultCode.CONVERSION_FAILED);
            assertThat(redirectTargetHits.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("可选转换参数透传：自定义 multipart 表单字段正确提交至 LibreOffice 与 Chromium 端点")
    void testMultipartConversionOptionsPassthrough() {
        DocumentProperties properties = createValidProperties("http://gotenberg.internal:3000");
        RestClient.Builder builder = RestClient.builder().baseUrl("http://gotenberg.internal:3000");
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
        GotenbergDocumentConverter converter = new GotenbergDocumentConverter(properties, builder.build());

        byte[] expectedPdf = "%PDF-1.7-opts".getBytes(StandardCharsets.UTF_8);

        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/libreoffice/convert"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    String body = ((MockClientHttpRequest) request).getBodyAsString(StandardCharsets.UTF_8);
                    assertThat(body).contains("name=\"nativePageRanges\"");
                    assertThat(body).contains("1-3");
                    assertThat(body).contains("name=\"pdfa\"");
                    assertThat(body).contains("PDF/A-2b");
                    assertThat(body).doesNotContain("ignored-override");
                })
                .andRespond(withSuccess(expectedPdf, MediaType.APPLICATION_PDF));

        mockServer.expect(requestTo("http://gotenberg.internal:3000/forms/chromium/convert/html"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(request -> {
                    String body = ((MockClientHttpRequest) request).getBodyAsString(StandardCharsets.UTF_8);
                    assertThat(body).contains("name=\"landscape\"");
                    assertThat(body).contains("true");
                    assertThat(body).contains("name=\"emulateMediaType\"");
                    assertThat(body).contains("screen");
                })
                .andRespond(withSuccess(expectedPdf, MediaType.APPLICATION_PDF));

        byte[] docxPdf = converter.docxToPdf(
                new ByteArrayInputStream("docx-data".getBytes(StandardCharsets.UTF_8)),
                Map.of("nativePageRanges", "1-3", "pdfa", "PDF/A-2b", "files", "ignored-override"));
        assertThat(docxPdf).isEqualTo(expectedPdf);

        byte[] htmlPdf = converter.htmlToPdf(
                new ByteArrayInputStream("<html><body>ok</body></html>".getBytes(StandardCharsets.UTF_8)),
                Map.of("landscape", "true", "emulateMediaType", "screen"));
        assertThat(htmlPdf).isEqualTo(expectedPdf);

        mockServer.verify();
    }

    private DocumentProperties createValidProperties(String baseUrl) {
        DocumentProperties properties = new DocumentProperties();
        properties.getConverter().getGotenberg().setEnabled(true);
        properties.getConverter().getGotenberg().setBaseUrl(baseUrl);
        properties.getConverter().getGotenberg().setConnectTimeout(Duration.ofSeconds(2));
        properties.getConverter().getGotenberg().setReadTimeout(Duration.ofSeconds(10));
        return properties;
    }
}
