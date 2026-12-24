package io.github.atengk.boot.wechat.mp;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.wechat.mp.enums.WechatMpEnvVersion;
import io.github.atengk.boot.wechat.mp.enums.WechatMpMiniprogramState;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.model.WechatMpPhoneInfo;
import io.github.atengk.boot.wechat.mp.model.WechatMpQrCodeRequest;
import io.github.atengk.boot.wechat.mp.model.WechatMpQrCodeResult;
import io.github.atengk.boot.wechat.mp.model.WechatMpSubscribeMessageRequest;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import io.github.atengk.boot.wechat.mp.token.DefaultWechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.InMemoryWechatMpAccessTokenStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 手机号换取、无限制小程序码、订阅消息与受管通用逃生舱离线契约单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp 手机号/小程序码/订阅消息与逃生舱测试")
class WechatMpBusinessApisAndEscapeHatchTest {

    private HttpServer mockServer;

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
    }

    @Test
    @DisplayName("getPhoneNumber 正常解析、watermark Fail-Closed、脱敏 toString 与 40001 单次 CAS 重试")
    void getPhoneNumberWatermarkAndRetry() throws Exception {
        AtomicInteger tokenCalls = new AtomicInteger();
        AtomicInteger phoneCalls = new AtomicInteger();
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/cgi-bin/stable_token", exchange -> {
            int n = tokenCalls.incrementAndGet();
            writeResponse(exchange, 200, "application/json", "{\"access_token\":\"tok-" + n + "\",\"expires_in\":7200}");
        });
        mockServer.createContext("/wxa/business/getuserphonenumber", exchange -> {
            String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            int n = phoneCalls.incrementAndGet();
            if (req.contains("retry-once") && n == 1) {
                writeResponse(exchange, 200, "application/json", "{\"errcode\":40001,\"errmsg\":\"invalid token\"}");
                return;
            }
            if (req.contains("always-40001")) {
                writeResponse(exchange, 200, "application/json", "{\"errcode\":40001,\"errmsg\":\"still invalid\"}");
                return;
            }
            if (req.contains("missing-wm")) {
                writeResponse(exchange, 200, "application/json",
                        "{\"errcode\":0,\"phone_info\":{\"phoneNumber\":\"13812345678\",\"purePhoneNumber\":\"13812345678\",\"countryCode\":\"86\"}}");
                return;
            }
            if (req.contains("wrong-wm")) {
                writeResponse(exchange, 200, "application/json",
                        "{\"errcode\":0,\"phone_info\":{\"phoneNumber\":\"13812345678\",\"purePhoneNumber\":\"13812345678\",\"countryCode\":\"86\",\"watermark\":{\"appid\":\"other-app\",\"timestamp\":1700000000}}}");
                return;
            }
            writeResponse(exchange, 200, "application/json",
                    "{\"errcode\":0,\"phone_info\":{\"phoneNumber\":\"13812345678\",\"purePhoneNumber\":\"13812345678\",\"countryCode\":\"86\",\"watermark\":{\"appid\":\"mp-app-01\",\"timestamp\":1700000000}}}");
        });
        mockServer.start();

        WechatMpTemplate template = buildTemplate(baseUrl(mockServer), DataSize.ofMegabytes(2));

        // 首次 40001 -> 自动强刷重试 1 次成功
        WechatMpPhoneInfo info = template.getPhoneNumber("retry-once");
        assertThat(info.getPhoneNumber()).isEqualTo("13812345678");
        assertThat(info.toString()).contains("138****5678").doesNotContain("13812345678");
        assertThat(tokenCalls.get()).isEqualTo(2);

        // 缺失或不匹配 watermark 一律 Fail-Closed
        assertThatThrownBy(() -> template.getPhoneNumber("missing-wm"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.PHONE_NUMBER_FETCH_FAILED.getCode());
        assertThatThrownBy(() -> template.getPhoneNumber("wrong-wm"))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.PHONE_NUMBER_FETCH_FAILED.getCode());

        // 连续 40001 严格最多重试 1 次
        int beforePhoneCalls = phoneCalls.get();
        assertThatThrownBy(() -> template.getPhoneNumber("always-40001"))
                .isInstanceOf(WechatMpException.class)
                .extracting("wechatErrCode").isEqualTo(40001);
        assertThat(phoneCalls.get() - beforePhoneCalls).isEqualTo(2);
    }

    @Test
    @DisplayName("getUnlimitedQrCode 参数校验、PNG 编码、双嗅探错误转译与流式超限中止")
    void qrCodeValidationSniffAndBoundedRead() throws Exception {
        byte[] fakePng = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/cgi-bin/stable_token", exchange ->
                writeResponse(exchange, 200, "application/json", "{\"access_token\":\"tok-qr\",\"expires_in\":7200}"));
        mockServer.createContext("/wxa/getwxacodeunlimit", exchange -> {
            String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (req.contains("json-err")) {
                writeResponse(exchange, 200, "application/json; charset=UTF-8",
                        "{\"errcode\":41030,\"errmsg\":\"invalid page\"}");
            } else if (req.contains("octet-err")) {
                // octet-stream 但首非空白字节为 '{'，仍必须嗅探并转译为错误
                writeResponse(exchange, 200, "application/octet-stream",
                        "  {\"errcode\":45009,\"errmsg\":\"daily quota limit\"}");
            } else if (req.contains("oversize")) {
                byte[] big = new byte[4096];
                writeBinary(exchange, 200, "image/png", big);
            } else {
                writeBinary(exchange, 200, "image/png", fakePng);
            }
        });
        mockServer.start();

        WechatMpTemplate template = buildTemplate(baseUrl(mockServer), DataSize.ofBytes(1024));

        // 前置参数校验
        assertThatThrownBy(() -> template.getUnlimitedQrCode(WechatMpQrCodeRequest.of("a".repeat(33))))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.INVALID_PARAMETER.getCode());
        assertThatThrownBy(() -> template.getUnlimitedQrCode(WechatMpQrCodeRequest.of("ok").setWidth(100)))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.INVALID_PARAMETER.getCode());
        assertThatThrownBy(() -> template.getUnlimitedQrCode(WechatMpQrCodeRequest.of("ok").setPage("/pages/index")))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.INVALID_PARAMETER.getCode());
        assertThatThrownBy(() -> WechatMpQrCodeRequest.RgbColor.of(256, 0, 0))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.INVALID_PARAMETER.getCode());

        WechatMpQrCodeResult ok = template.getUnlimitedQrCode(
                WechatMpQrCodeRequest.of("order=1").setEnvVersion(WechatMpEnvVersion.RELEASE).setWidth(430)
                        .setLineColor(WechatMpQrCodeRequest.RgbColor.of(0, 128, 255)));
        assertThat(ok.getContentLength()).isEqualTo(fakePng.length);
        assertThat(ok.toDataUri()).startsWith("data:image/png;base64,").endsWith(ok.toBase64());
        assertThat(ok.toString()).contains("image/png").contains(String.valueOf(fakePng.length));

        assertThatThrownBy(() -> template.getUnlimitedQrCode(WechatMpQrCodeRequest.of("json-err")))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.QRCODE_GENERATE_FAILED.getCode());
        assertThatThrownBy(() -> template.getUnlimitedQrCode(WechatMpQrCodeRequest.of("octet-err")))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.RATE_LIMITED.getCode());
        assertThatThrownBy(() -> template.getUnlimitedQrCode(WechatMpQrCodeRequest.of("oversize")))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.QRCODE_GENERATE_FAILED.getCode());
    }

    @Test
    @DisplayName("sendSubscribeMessage 自动封装 value 结构与受管逃生舱 SSRF/access_token 防卫")
    void subscribeMessageAndEscapeHatch() throws Exception {
        AtomicReference<String> capturedSubscribeBody = new AtomicReference<>();
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/cgi-bin/stable_token", exchange ->
                writeResponse(exchange, 200, "application/json", "{\"access_token\":\"tok-sub\",\"expires_in\":7200}"));
        mockServer.createContext("/cgi-bin/message/subscribe/send", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedSubscribeBody.set(body);
            if (body.contains("deny-user")) {
                writeResponse(exchange, 200, "application/json", "{\"errcode\":43101,\"errmsg\":\"user refuse\"}");
            } else {
                writeResponse(exchange, 200, "application/json", "{\"errcode\":0,\"errmsg\":\"ok\"}");
            }
        });
        mockServer.createContext("/wxa/generatescheme", exchange ->
                writeResponse(exchange, 200, "application/json", "{\"errcode\":0,\"openlink\":\"weixin://dl/test\"}"));
        mockServer.createContext("/custom/bizerror", exchange ->
                writeResponse(exchange, 200, "application/json", "{\"errcode\":85001,\"errmsg\":\"biz err\"}"));
        mockServer.start();

        WechatMpTemplate template = buildTemplate(baseUrl(mockServer), DataSize.ofMegabytes(2));

        WechatMpSubscribeMessageRequest subReq = WechatMpSubscribeMessageRequest.of("oid-ok", "tpl-1")
                .setMiniprogramState(WechatMpMiniprogramState.TRIAL)
                .addData("thing1", "订单已发货");
        template.sendSubscribeMessage(subReq);

        JsonNode sent = JsonUtil.readTree(capturedSubscribeBody.get());
        assertThat(sent.path("miniprogram_state").asText()).isEqualTo("trial");
        assertThat(sent.path("data").path("thing1").path("value").asText()).isEqualTo("订单已发货");

        assertThatThrownBy(() -> template.sendSubscribeMessage(
                WechatMpSubscribeMessageRequest.of("deny-user", "tpl-1").addData("thing1", "通知")))
                .isInstanceOf(WechatMpException.class)
                .satisfies(ex -> {
                    WechatMpException wex = (WechatMpException) ex;
                    assertThat(wex.getCode()).isEqualTo(WechatMpResultCode.SUBSCRIBE_MESSAGE_SEND_FAILED.getCode());
                    assertThat(wex.getWechatErrCode()).isEqualTo(43101);
                });

        // 受管逃生舱正常调用与 70010 错误映射
        String raw = template.postJsonWithAccessToken("/wxa/generatescheme", Collections.singletonMap("is_expire", true));
        assertThat(raw).contains("openlink");
        assertThatThrownBy(() -> template.getWithAccessToken("/custom/bizerror", null))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.WECHAT_API_ERROR.getCode());

        // 受管逃生舱路径与 access_token 参数安全防卫
        for (String badPath : new String[]{
                "https://evil.example.com/a",
                "//evil.example.com/a",
                "/wxa/../etc/passwd",
                "wxa/missing-slash",
                "/wxa/api?access_token=manual"
        }) {
            assertThatThrownBy(() -> template.postJsonWithAccessToken(badPath, null))
                    .isInstanceOf(WechatMpException.class)
                    .extracting("code").isEqualTo(WechatMpResultCode.INVALID_PARAMETER.getCode());
        }
        assertThatThrownBy(() -> template.getWithAccessToken("/wxa/api", Collections.singletonMap("ACCESS_TOKEN", "x")))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.INVALID_PARAMETER.getCode());
    }

    private static WechatMpTemplate buildTemplate(String apiBaseUrl, DataSize maxQrBytes) {
        WechatMpProperties props = new WechatMpProperties();
        props.setDefaultAppKey("main");
        props.setApiBaseUrl(apiBaseUrl);
        props.setConnectTimeout(Duration.ofSeconds(2));
        props.setReadTimeout(Duration.ofSeconds(2));
        props.getQrcode().setMaxResponseSize(maxQrBytes);
        props.getToken().setForceRefreshCooldown(Duration.ZERO);
        WechatMpProperties.AppProperties app = new WechatMpProperties.AppProperties();
        app.setAppId("mp-app-01");
        app.setAppSecret("mp-secret-01");
        props.getApps().put("main", app);

        WechatMpConfigRegistry registry = new WechatMpConfigRegistry(props);
        WechatMpHttpClient httpClient = new WechatMpHttpClient(props, false);
        InMemoryWechatMpAccessTokenStore store = new InMemoryWechatMpAccessTokenStore(100);
        DefaultWechatMpAccessTokenProvider provider = new DefaultWechatMpAccessTokenProvider(httpClient, store, props);
        return new WechatMpTemplate(registry, httpClient, provider, props);
    }

    private static String baseUrl(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void writeResponse(com.sun.net.httpserver.HttpExchange exchange,
                                      int status,
                                      String contentType,
                                      String text) throws IOException {
        writeBinary(exchange, status, contentType, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBinary(com.sun.net.httpserver.HttpExchange exchange,
                                    int status,
                                    String contentType,
                                    byte[] bytes) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
