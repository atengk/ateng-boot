package io.github.atengk.boot.web;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.web.crypto.annotation.ApiEncrypt;
import io.github.atengk.boot.web.crypto.cipher.RsaAesGcmApiCipher;
import io.github.atengk.boot.web.crypto.enums.CryptoResponseKeyMode;
import io.github.atengk.boot.web.crypto.filter.ApiCryptoFilter;
import io.github.atengk.boot.web.filter.ContentCachingFilter;
import io.github.atengk.boot.web.filter.PayloadLoggingFilter;
import io.github.atengk.boot.web.filter.SecurityHeadersFilter;
import io.github.atengk.boot.web.filter.SlowRequestEvent;
import io.github.atengk.boot.web.filter.SlowRequestFilter;
import io.github.atengk.boot.web.ip.filter.IpAccessControlFilter;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.xss.XssFilter;
import jakarta.servlet.Filter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.CorsFilter;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 10 层 Web 过滤器完整链条端到端集成测试
 * <p>
 * 实测验证：
 * 1. 全量 10 个核心 Filter 注册顺序严格满足 {@code +0 < +5 < +10 < +20 < +30 < +40 < +50 < +70 < +80 < +90}；
 * 2. IP 拦截（403）、请求体超限（413）、CORS 拒绝与校验异常等所有早退路径均完整携带安全响应头与自定义 Trace 头；
 * 3. XSS JSON 反序列化严格隔离于 MVC 层，不污染 Core 全局 {@link JsonUtil}；
 * 4. {@link SlowRequestEvent} 慢请求领域事件发布；
 * 5. {@code @ApiEncrypt} 路由自动禁用 {@link ShallowEtagHeaderFilter} 避免密文与弱缓存冲突；
 * 6. {@code exception.include-validation-details=true} 结构化返回字段校验错误明细。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
@SpringBootTest(classes = WebFilterChainIntegrationTest.TestApp.class, properties = {
        "ateng.boot.web.trace.header=X-Custom-Trace",
        "ateng.boot.web.security-headers.enabled=true",
        "ateng.boot.web.ip-access-control.enabled=true",
        "ateng.boot.web.ip-access-control.filter.enabled=true",
        "ateng.boot.web.ip-access-control.filter.mode=WHITE_LIST",
        "ateng.boot.web.ip-access-control.filter.rules[0]=127.0.0.1",
        "ateng.boot.web.ip-access-control.filter.url-patterns[0]=/chain/ip-guarded",
        "ateng.boot.web.cors.enabled=true",
        "ateng.boot.web.cors.allowed-origins[0]=https://trusted.example.com",
        "ateng.boot.web.body-cache.max-body-size=512B",
        "ateng.boot.web.crypto.max-body-size=512B",
        "ateng.boot.web.payload-log.enabled=true",
        "ateng.boot.web.slow-request.enabled=true",
        "ateng.boot.web.slow-request.threshold=20ms",
        "ateng.boot.web.etag.enabled=true",
        "ateng.boot.web.xss.enabled=true",
        "ateng.boot.web.crypto.enabled=true",
        "ateng.boot.web.crypto.app-id=chain-app",
        "ateng.boot.web.exception.include-validation-details=true",
        "ateng.boot.web.ready-card.enabled=false",
        "ateng.boot.web.sanity-check.enabled=false"
})
@AutoConfigureMockMvc
@DisplayName("Web 10 层过滤器全链路集成与阶梯秩序测试")
class WebFilterChainIntegrationTest {

    private static final String SERVER_PUBLIC_KEY;
    private static final String SERVER_PRIVATE_KEY;
    private static final String CLIENT_PUBLIC_KEY;

    static {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            KeyPair serverPair = gen.generateKeyPair();
            KeyPair clientPair = gen.generateKeyPair();
            SERVER_PUBLIC_KEY = Base64.getEncoder().encodeToString(serverPair.getPublic().getEncoded());
            SERVER_PRIVATE_KEY = Base64.getEncoder().encodeToString(serverPair.getPrivate().getEncoded());
            CLIENT_PUBLIC_KEY = Base64.getEncoder().encodeToString(clientPair.getPublic().getEncoded());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void registerCryptoKeys(DynamicPropertyRegistry registry) {
        registry.add("ateng.boot.web.crypto.rsa-server-public-key", () -> SERVER_PUBLIC_KEY);
        registry.add("ateng.boot.web.crypto.rsa-server-private-key", () -> SERVER_PRIVATE_KEY);
        registry.add("ateng.boot.web.crypto.rsa-client-public-key", () -> CLIENT_PUBLIC_KEY);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private List<FilterRegistrationBean<?>> filterRegistrations;

    @Autowired
    private SlowEventRecorder slowEventRecorder;

    @BeforeEach
    void clearRecordedEvents() {
        slowEventRecorder.events.clear();
    }

    @Test
    @DisplayName("1. 全量 10 个核心 Filter 注册阶梯顺序严格满足 +0 < +5 < +10 < +20 < +30 < +40 < +50 < +70 < +80 < +90")
    void shouldMaintainExactTenLayerFilterLadderOrder() {
        int traceOrder = findFilterOrder(TraceFilter.class);
        int securityOrder = findFilterOrder(SecurityHeadersFilter.class);
        int ipOrder = findFilterOrder(IpAccessControlFilter.class);
        int corsOrder = findFilterOrder(CorsFilter.class);
        int cacheOrder = findFilterOrder(ContentCachingFilter.class);
        int payloadOrder = findFilterOrder(PayloadLoggingFilter.class);
        int slowOrder = findFilterOrder(SlowRequestFilter.class);
        int etagOrder = findFilterOrder(ShallowEtagHeaderFilter.class);
        int xssOrder = findFilterOrder(XssFilter.class);
        int cryptoOrder = findFilterOrder(ApiCryptoFilter.class);

        assertThat(traceOrder).isLessThan(securityOrder);
        assertThat(securityOrder).isLessThan(ipOrder);
        assertThat(ipOrder).isLessThan(corsOrder);
        assertThat(corsOrder).isLessThan(cacheOrder);
        assertThat(cacheOrder).isLessThan(payloadOrder);
        assertThat(payloadOrder).isLessThan(slowOrder);
        assertThat(slowOrder).isLessThan(etagOrder);
        assertThat(etagOrder).isLessThan(xssOrder);
        assertThat(xssOrder).isLessThan(cryptoOrder);
    }

    @Test
    @DisplayName("2. IP 拦截 403、请求体超限 413 与 CORS 拒绝等早退路径均携带安全响应头与自定义 Trace 头")
    void shouldPreserveSecurityHeadersAndCustomTraceHeaderOnAllShortCircuitPaths() throws Exception {
        // 2.1 IP 防火墙早退路径
        mockMvc.perform(get("/chain/ip-guarded").with(req -> {
                    req.setRemoteAddr("198.51.100.77");
                    return req;
                }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(header().exists("X-Custom-Trace"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "SAMEORIGIN"))
                .andExpect(header().string("X-XSS-Protection", "0"));

        // 2.2 ContentCachingFilter 请求体超限 413 早退路径
        String oversized = "{\"title\":\"" + "a".repeat(800) + "\"}";
        mockMvc.perform(post("/chain/echo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversized))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(413))
                .andExpect(header().exists("X-Custom-Trace"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-XSS-Protection", "0"));

        // 2.3 CORS 非法 Origin 拒绝路径
        mockMvc.perform(get("/chain/plain")
                        .header("Origin", "https://evil.attacker.com"))
                .andExpect(status().isForbidden())
                .andExpect(header().exists("X-Custom-Trace"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    @Test
    @DisplayName("3. XSS 清洗仅作用于 MVC 入口，绝不污染 Core 全局 JsonUtil")
    void shouldIsolateXssDeserializerFromCoreJsonUtil() throws Exception {
        String rawPayload = "{\"title\":\"<script>alert(1)</script>\"}";
        mockMvc.perform(post("/chain/echo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rawPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.title").value("&lt;script&gt;alert(1)&lt;/script&gt;"));

        // 验证 Core 全局 JsonUtil 仍保持原始未转义反序列化语义
        EchoDTO coreParsed = JsonUtil.parseObject(rawPayload, EchoDTO.class);
        assertThat(coreParsed.getTitle()).isEqualTo("<script>alert(1)</script>");
    }

    @Test
    @DisplayName("4. 慢请求触发 SlowRequestEvent 领域事件发布并携带完整上下文")
    void shouldPublishSlowRequestEventWhenThresholdExceeded() throws Exception {
        mockMvc.perform(get("/chain/slow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        assertThat(slowEventRecorder.events).hasSize(1);
        SlowRequestEvent event = slowEventRecorder.events.get(0);
        assertThat(event.getMethod()).isEqualTo("GET");
        assertThat(event.getUri()).isEqualTo("/chain/slow");
        assertThat(event.getCostMillis()).isGreaterThanOrEqualTo(20L);
        assertThat(event.getThresholdMillis()).isEqualTo(20L);
        assertThat(event.getTraceId()).isNotBlank();
    }

    @Test
    @DisplayName("5. @ApiEncrypt 端点自动抑制 ShallowEtagHeaderFilter，常规明文端点正常输出 ETag")
    void shouldDisableEtagOnEncryptedEndpointWhileKeepingEtagOnPlainEndpoint() throws Exception {
        mockMvc.perform(get("/chain/plain"))
                .andExpect(status().isOk())
                .andExpect(header().exists("ETag"));

        mockMvc.perform(get("/chain/encrypted")
                        .header("X-App-Id", "chain-app"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("ETag"))
                .andExpect(header().exists("X-Encrypt-Key"))
                .andExpect(jsonPath("$.cipherText").isNotEmpty());
    }

    @Test
    @DisplayName("6. 开启 include-validation-details 时校验失败返回结构化 FieldValidationError 列表")
    void shouldReturnStructuredFieldValidationErrorsWhenEnabled() throws Exception {
        mockMvc.perform(post("/chain/echo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.data[0].field").value("title"))
                .andExpect(jsonPath("$.data[0].message").value("标题不能为空"));
    }

    private int findFilterOrder(Class<? extends Filter> filterClass) {
        return filterRegistrations.stream()
                .filter(reg -> reg.getFilter() != null && filterClass.isInstance(reg.getFilter()))
                .map(FilterRegistrationBean::getOrder)
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到已注册的 Filter: " + filterClass.getName()));
    }

    static class SlowEventRecorder {
        final List<SlowRequestEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        public void onSlowRequest(SlowRequestEvent event) {
            events.add(event);
        }
    }

    public static class EchoDTO {
        @NotBlank(message = "标题不能为空")
        private String title;

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }
    }

    @RestController
    @RequestMapping("/chain")
    static class ChainTestController {

        @GetMapping("/ip-guarded")
        public Result<String> ipGuarded() {
            return Result.success("allowed");
        }

        @GetMapping("/plain")
        public Result<String> plain() {
            return Result.success("plain-ok");
        }

        @PostMapping("/echo")
        public Result<Map<String, String>> echo(@Valid @RequestBody EchoDTO dto) {
            return Result.success(Map.of("title", dto.getTitle()));
        }

        @GetMapping("/slow")
        public Result<String> slow() throws InterruptedException {
            Thread.sleep(35L);
            return Result.success("slow-ok");
        }

        @ApiEncrypt(keyMode = CryptoResponseKeyMode.CLIENT_PUBLIC_KEY)
        @GetMapping("/encrypted")
        public Result<String> encrypted() {
            return Result.success("secret-data");
        }
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApp {

        @Bean
        ChainTestController chainTestController() {
            return new ChainTestController();
        }

        @Bean
        SlowEventRecorder slowEventRecorder() {
            return new SlowEventRecorder();
        }
    }
}
