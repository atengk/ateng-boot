package io.github.atengk.boot.wechat.mp;

import com.sun.net.httpserver.HttpServer;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.model.WechatMpSessionResult;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.support.WechatMpBaseUrlValidator;
import io.github.atengk.boot.wechat.mp.support.WechatMpSanitizer;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 基于本地回环 {@link HttpServer} 的 {@code code2Session}、禁 {@code 3xx}、正向代理鉴权与脱敏因果链单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp JDK 安全传输与 code2Session 闭环测试")
class WechatMpCode2SessionAndHttpTest {

    private HttpServer mockServer;
    private HttpServer proxyServer;

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
        if (proxyServer != null) {
            proxyServer.stop(0);
            proxyServer = null;
        }
    }

    @Test
    @DisplayName("code2Session 正常解析含/不含 unionid，且校验空 jsCode 与脱敏 toString")
    void code2SessionSuccessAndValidation() throws Exception {
        AtomicInteger hit = new AtomicInteger();
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/sns/jscode2session", exchange -> {
            String resp = hit.incrementAndGet() == 1
                    ? "{\"openid\":\"oid-1\",\"session_key\":\"sk-top-secret-1\",\"unionid\":\"uid-1\"}"
                    : "{\"openid\":\"oid-2\",\"session_key\":\"sk-top-secret-2\"}";
            writeJson(exchange, 200, resp);
        });
        mockServer.start();

        WechatMpTemplate template = buildTemplate(baseUrl(mockServer), null);

        WechatMpSessionResult r1 = template.code2Session("js-code-1");
        assertThat(r1.getOpenId()).isEqualTo("oid-1");
        assertThat(r1.getUnionId()).isEqualTo("uid-1");
        assertThat(r1.getSessionKey()).isEqualTo("sk-top-secret-1");
        assertThat(r1.toString()).contains("***").doesNotContain("sk-top-secret-1");

        WechatMpSessionResult r2 = template.code2Session("main", "js-code-2");
        assertThat(r2.getOpenId()).isEqualTo("oid-2");
        assertThat(r2.getUnionId()).isNull();
        assertThat(r2.getSessionKey()).isEqualTo("sk-top-secret-2");

        assertThatThrownBy(() -> template.code2Session(" "))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.INVALID_PARAMETER.getCode());
    }

    @Test
    @DisplayName("微信 40029 映射 CODE2SESSION_FAILED，限流 45009/45011/40243 映射 RATE_LIMITED")
    void wechatBusinessAndRateLimitErrorMapping() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/sns/jscode2session", exchange -> {
            String q = exchange.getRequestURI().getQuery();
            String body;
            if (q.contains("c40029")) {
                body = "{\"errcode\":40029,\"errmsg\":\"invalid code secret=should-mask\"}";
            } else if (q.contains("c45009")) {
                body = "{\"errcode\":45009,\"errmsg\":\"reach max api daily quota limit\"}";
            } else if (q.contains("c45011")) {
                body = "{\"errcode\":45011,\"errmsg\":\"api minute-quota reach limit\"}";
            } else {
                body = "{\"errcode\":40243,\"errmsg\":\"quota exhausted\"}";
            }
            writeJson(exchange, 200, body);
        });
        mockServer.start();

        WechatMpTemplate template = buildTemplate(baseUrl(mockServer), null);

        assertThatThrownBy(() -> template.code2Session("c40029"))
                .isInstanceOf(WechatMpException.class)
                .satisfies(ex -> {
                    WechatMpException wex = (WechatMpException) ex;
                    assertThat(wex.getCode()).isEqualTo(WechatMpResultCode.CODE2SESSION_FAILED.getCode());
                    assertThat(wex.getWechatErrCode()).isEqualTo(40029);
                    assertThat(wex.getWechatErrMsg()).doesNotContain("should-mask");
                });

        for (String code : new String[]{"c45009", "c45011", "c40243"}) {
            assertThatThrownBy(() -> template.code2Session(code))
                    .isInstanceOf(WechatMpException.class)
                    .extracting("code").isEqualTo(WechatMpResultCode.RATE_LIMITED.getCode());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 307, 308})
    @DisplayName("物理阻断 3xx 重定向且严禁在异常消息中泄露 Location 响应头")
    void redirectIsBlockedWithoutLeakingLocation(int status) throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/sns/jscode2session", exchange -> {
            exchange.getResponseHeaders().add("Location", "https://evil.example.com/steal?token=leak");
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        mockServer.start();

        WechatMpTemplate template = buildTemplate(baseUrl(mockServer), null);

        assertThatThrownBy(() -> template.code2Session("js-code-redirect"))
                .isInstanceOf(WechatMpException.class)
                .satisfies(ex -> {
                    WechatMpException wex = (WechatMpException) ex;
                    assertThat(wex.getCode()).isEqualTo(WechatMpResultCode.HTTP_INVOCATION_FAILED.getCode());
                    assertThat(wex.getMessage())
                            .doesNotContain("evil.example.com")
                            .doesNotContain("Location")
                            .doesNotContain("leak");
                });
    }

    @Test
    @DisplayName("HTTP 正向代理触发 407 时自动回应 Basic 鉴权并完成转发")
    void httpProxyWithBasicAuth() throws Exception {
        AtomicReference<String> receivedAuth = new AtomicReference<>();
        String expectedToken = Base64.getEncoder().encodeToString("puser:ppass".getBytes(StandardCharsets.UTF_8));

        proxyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxyServer.createContext("/", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Proxy-Authorization");
            if (auth == null) {
                exchange.getResponseHeaders().add("Proxy-Authenticate", "Basic realm=\"corp-proxy\"");
                exchange.sendResponseHeaders(407, -1);
                exchange.close();
                return;
            }
            receivedAuth.set(auth);
            writeJson(exchange, 200, "{\"openid\":\"oid-proxy\",\"session_key\":\"sk-proxy\"}");
        });
        proxyServer.start();

        WechatMpProperties.ProxyProperties proxyProps = new WechatMpProperties.ProxyProperties();
        proxyProps.setEnabled(true);
        proxyProps.setHost("127.0.0.1");
        proxyProps.setPort(proxyServer.getAddress().getPort());
        proxyProps.setUsername("puser");
        proxyProps.setPassword("ppass");

        // 通过本地虚拟域名指向代理（HTTP 请求经 ProxySelector 路由至 proxyServer）
        WechatMpTemplate template = buildTemplate("http://wechat-mock.local:80", proxyProps);
        WechatMpSessionResult result = template.code2Session("js-via-proxy");

        assertThat(result.getOpenId()).isEqualTo("oid-proxy");
        assertThat(receivedAuth.get()).isEqualTo("Basic " + expectedToken);
    }

    @Test
    @DisplayName("apiBaseUrl 全环境协议/userinfo/查询串校验与 prod 非 HTTPS 阻断")
    void apiBaseUrlValidation() {
        assertThat(WechatMpBaseUrlValidator.normalizeAndValidate("https://api.weixin.qq.com///", true, false))
                .isEqualTo("https://api.weixin.qq.com");
        assertThat(WechatMpBaseUrlValidator.normalizeAndValidate("http://127.0.0.1:8080/", false, false))
                .isEqualTo("http://127.0.0.1:8080");
        assertThat(WechatMpBaseUrlValidator.normalizeAndValidate("http://internal-proxy:8080", true, true))
                .isEqualTo("http://internal-proxy:8080");

        for (String bad : new String[]{
                "",
                "ftp://api.weixin.qq.com",
                "https://user:pass@api.weixin.qq.com",
                "https://api.weixin.qq.com?foo=bar",
                "https://api.weixin.qq.com#frag"
        }) {
            assertThatThrownBy(() -> WechatMpBaseUrlValidator.normalizeAndValidate(bad, false, false))
                    .isInstanceOf(WechatMpException.class)
                    .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
        }

        assertThatThrownBy(() -> WechatMpBaseUrlValidator.normalizeAndValidate("http://api.weixin.qq.com", true, false))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.CONFIG_INVALID.getCode());
    }

    @Test
    @DisplayName("网络连接拒绝时外层消息脱敏且 cause 保留不含敏感 URL 的真实底层网络异常")
    void networkFailureSanitizedWithSafeCause() throws Exception {
        int unusedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            unusedPort = socket.getLocalPort();
        }
        WechatMpTemplate template = buildTemplate("http://127.0.0.1:" + unusedPort, null);

        assertThatThrownBy(() -> template.code2Session("js-net-fail"))
                .isInstanceOf(WechatMpException.class)
                .satisfies(ex -> {
                    WechatMpException wex = (WechatMpException) ex;
                    assertThat(wex.getCode()).isEqualTo(WechatMpResultCode.HTTP_INVOCATION_FAILED.getCode());
                    assertThat(wex.getMessage()).doesNotContain("top-secret-app-secret");
                    assertThat(WechatMpSanitizer.containsSensitiveContent(wex.getCause(), "top-secret-app-secret")).isFalse();
                });
    }

    private static WechatMpTemplate buildTemplate(String apiBaseUrl, WechatMpProperties.ProxyProperties proxy) {
        WechatMpProperties props = new WechatMpProperties();
        props.setDefaultAppKey("main");
        props.setApiBaseUrl(apiBaseUrl);
        props.setConnectTimeout(Duration.ofSeconds(2));
        props.setReadTimeout(Duration.ofSeconds(2));
        if (proxy != null) {
            props.setProxy(proxy);
        }
        WechatMpProperties.AppProperties app = new WechatMpProperties.AppProperties();
        app.setAppId("test-appid");
        app.setAppSecret("top-secret-app-secret");
        props.getApps().put("main", app);

        WechatMpConfigRegistry registry = new WechatMpConfigRegistry(props);
        WechatMpHttpClient httpClient = new WechatMpHttpClient(props, false);
        return new WechatMpTemplate(registry, httpClient);
    }

    private static String baseUrl(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
