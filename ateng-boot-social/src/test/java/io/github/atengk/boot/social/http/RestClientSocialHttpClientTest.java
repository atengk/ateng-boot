package io.github.atengk.boot.social.http;

import io.github.atengk.boot.social.exception.SocialHttpException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * RestClientSocialHttpClient 原生 HTTP 客户端单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class RestClientSocialHttpClientTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();
        httpClient = new RestClientSocialHttpClient(Duration.ofSeconds(2), Duration.ofSeconds(2), null);
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
        MDC.clear();
    }

    @Test
    @DisplayName("GET 请求编码、自定义头与 MDC X-Trace-Id 透传验证")
    void testGetWithParamsAndTraceId() throws InterruptedException {
        MDC.put("traceId", "trace-social-001");
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"ok\":true}"));

        String baseUrl = mockWebServer.url("/oauth/user").toString();
        SocialHttpResponse response = httpClient.get("github_app", baseUrl,
                Map.of("q", "hello world"), Map.of("Accept", "application/json"));

        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getStatusCode()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo("{\"ok\":true}");

        RecordedRequest req = mockWebServer.takeRequest();
        assertThat(req.getMethod()).isEqualTo("GET");
        assertThat(req.getPath()).contains("q=hello+world");
        assertThat(req.getHeader("X-Trace-Id")).isEqualTo("trace-social-001");
        assertThat(req.getHeader("Accept")).isEqualTo("application/json");
    }

    @Test
    @DisplayName("POST 表单与 JSON 请求体及头信息验证")
    void testPostFormAndJson() throws InterruptedException {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"access_token\":\"t1\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("{\"errcode\":0}"));

        Map<String, String> form = new LinkedHashMap<>();
        form.put("code", "c_123");
        form.put("grant_type", "authorization_code");

        SocialHttpResponse formResp = httpClient.postForm("gitee_app", mockWebServer.url("/oauth/token").toString(), form, null);
        assertThat(formResp.isSuccess()).isTrue();
        RecordedRequest r1 = mockWebServer.takeRequest();
        assertThat(r1.getHeader(HttpHeaders.CONTENT_TYPE)).contains(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        assertThat(r1.getBody().readUtf8()).contains("code=c_123").contains("grant_type=authorization_code");

        SocialHttpResponse jsonResp = httpClient.postJson("wecom_app", mockWebServer.url("/cgi-bin/send").toString(),
                "{\"ticket\":\"t\"}", null);
        assertThat(jsonResp.isSuccess()).isTrue();
        RecordedRequest r2 = mockWebServer.takeRequest();
        assertThat(r2.getHeader(HttpHeaders.CONTENT_TYPE)).contains(MediaType.APPLICATION_JSON_VALUE);
        assertThat(r2.getBody().readUtf8()).isEqualTo("{\"ticket\":\"t\"}");
    }

    @Test
    @DisplayName("应用级专有客户端路由、对称注销与网络异常 7013 脱敏转译")
    void testDedicatedClientRoutingAndExceptionMasking() throws IOException {
        httpClient.registerAppRestClient("custom_app", Duration.ofMillis(200), Duration.ofMillis(200),
                new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 18080)));
        assertThat(httpClient.obtainClient("custom_app")).isNotSameAs(httpClient.obtainClient("other_app"));

        httpClient.unregisterAppRestClient("custom_app");
        assertThat(httpClient.obtainClient("custom_app")).isSameAs(httpClient.obtainClient("other_app"));

        // 触发连接失败异常并验证 7013 因果链保留及 URL 敏感参数脱敏
        MockWebServer closedServer = new MockWebServer();
        closedServer.start();
        String closedUrl = closedServer.url("/token?client_secret=super_secret_123&code=abc").toString();
        closedServer.shutdown();

        assertThatThrownBy(() -> httpClient.get("github_app", closedUrl, null, null))
                .isInstanceOf(SocialHttpException.class)
                .hasCauseInstanceOf(Exception.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage()).doesNotContain("super_secret_123");
                    assertThat(ex.getMessage()).contains("client_secret=***");
                });
    }
}
