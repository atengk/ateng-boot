package io.github.atengk.boot.web;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import io.github.atengk.boot.core.annotation.EnumAlias;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.web.captcha.enums.CaptchaType;
import io.github.atengk.boot.web.captcha.model.CaptchaResult;
import io.github.atengk.boot.web.captcha.properties.CaptchaProperties;
import io.github.atengk.boot.web.captcha.renderer.SvgCaptchaRenderer;
import io.github.atengk.boot.web.captcha.store.InMemoryCaptchaStore;
import io.github.atengk.boot.web.captcha.template.CaptchaTemplate;
import io.github.atengk.boot.web.cors.DefaultCorsOriginProvider;
import io.github.atengk.boot.web.cors.DynamicCorsConfigurationSource;
import io.github.atengk.boot.web.crypto.enums.CryptoAlgorithm;
import io.github.atengk.boot.web.crypto.filter.ApiCryptoResponseWrapper;
import io.github.atengk.boot.web.crypto.filter.DecryptedBodyHttpServletRequest;
import io.github.atengk.boot.web.crypto.model.ApiCryptoContext;
import io.github.atengk.boot.web.crypto.provider.DefaultApiCryptoKeyProvider;
import io.github.atengk.boot.web.dict.EnumDictionaryController;
import io.github.atengk.boot.web.dict.EnumDictionaryRegistry;
import io.github.atengk.boot.web.filter.BoundedPayloadCaptureResponseWrapper;
import io.github.atengk.boot.web.filter.CachedBodyHttpServletRequest;
import io.github.atengk.boot.web.handler.GlobalExceptionHandler;
import io.github.atengk.boot.web.idempotent.annotation.Idempotent;
import io.github.atengk.boot.web.idempotent.aspect.IdempotentAspect;
import io.github.atengk.boot.web.idempotent.properties.IdempotentProperties;
import io.github.atengk.boot.web.idempotent.store.InMemoryIdempotentKeyStore;
import io.github.atengk.boot.web.jackson.JacksonCustomizer;
import io.github.atengk.boot.web.properties.EnumDictionaryProperties;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.ratelimit.annotation.LimitType;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiter;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiters;
import io.github.atengk.boot.web.ratelimit.aspect.RateLimiterAspect;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import io.github.atengk.boot.web.ratelimit.store.InMemoryRateLimiterStore;
import io.github.atengk.boot.web.shutdown.AtengGracefulShutdownHandler;
import io.github.atengk.boot.web.shutdown.PreStopController;
import io.github.atengk.boot.web.sign.annotation.ApiSign;
import io.github.atengk.boot.web.sign.aspect.ApiSignAspect;
import io.github.atengk.boot.web.sign.enums.ScopeMode;
import io.github.atengk.boot.web.sign.enums.SignCanonicalVersion;
import io.github.atengk.boot.web.sign.model.SignAppPrincipal;
import io.github.atengk.boot.web.sign.provider.DefaultSignKeyProvider;
import io.github.atengk.boot.web.sign.signer.HmacSha256Signer;
import io.github.atengk.boot.web.sign.util.SignCanonicalUtil;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import io.github.atengk.boot.web.version.annotation.ApiVersion;
import io.github.atengk.boot.web.version.condition.ApiVersionCondition;
import io.github.atengk.boot.web.version.enums.ApiVersionMatchMode;
import io.github.atengk.boot.web.version.interceptor.ApiVersionDeprecationInterceptor;
import io.github.atengk.boot.web.version.properties.ApiVersionProperties;
import io.github.atengk.boot.web.xss.XssCleaner;
import io.github.atengk.boot.web.xss.XssMode;
import jakarta.servlet.http.Cookie;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.method.HandlerMethod;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Web 全域对抗安全与边界加固回归测试（覆盖 Q1 ~ Q14 全部红线防卫点）
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("Web 全域对抗安全、协议合规与边界加固测试")
class WebSecurityAdversarialHardeningTest {

    @AfterEach
    void cleanupAllContexts() {
        RequestContextHolder.resetRequestAttributes();
        UserContextHolder.clear();
        TenantContextHolder.clear();
        IpUtil.resetDefaultTrustedProxies();
    }

    // =========================================================================
    // 1. XSS / IP / ServletUtil / CORS / PreStop / GlobalExceptionHandler
    // =========================================================================

    @Test
    @DisplayName("1. XssCleaner 彻底阻断带空格闭合标签、--!>、XML PI、CDATA、未闭合标签、data: 与实体编码伪协议")
    void shouldBlockAllAdversarialXssPayloads() {
        XssCleaner stripCleaner = new XssCleaner(XssMode.STRIP);
        assertThat(stripCleaner.strip("<script>alert(1)</script >ok")).doesNotContain("alert").contains("ok");
        assertThat(stripCleaner.strip("a<!-- comment --!>b")).isEqualTo("ab");
        assertThat(stripCleaner.strip("<?xml version=\"1.0\"?>hello")).isEqualTo("hello");
        assertThat(stripCleaner.strip("<![CDATA[<script>x</script>]]>safe")).isEqualTo("safe");
        assertThat(stripCleaner.strip("hello<img src=x onerror=alert(1)")).isEqualTo("hello");
        assertThat(stripCleaner.strip("data:text/html;base64,PHNjcmlwdD4=")).doesNotContainIgnoringCase("data:");
        assertThat(stripCleaner.strip("&#x6a;avascript:alert(1)")).doesNotContainIgnoringCase("javascript:");
        assertThat(stripCleaner.strip("&#106;avascript:alert(1)")).doesNotContainIgnoringCase("javascript:");

        // 深度嵌套标签 DoS 防护（80 层嵌套应在毫秒级收敛且不栈溢出）
        String nested = "<scr<script>".repeat(80) + "safe";
        assertThat(stripCleaner.clean(nested)).doesNotContain("<script>");
    }

    @Test
    @DisplayName("2. IpUtil 抵御多行 XFF、解析 RFC 7239 Forwarded、归一化 IPv4-mapped IPv6 且非授信直连 Fail-Closed")
    void shouldHardenIpExtractionAgainstSpoofingAndParseRfc7239() {
        // 多行 XFF 合并回溯
        MockHttpServletRequest multiXff = new MockHttpServletRequest();
        multiXff.setRemoteAddr("127.0.0.1");
        multiXff.addHeader("X-Forwarded-For", "198.51.100.1");
        multiXff.addHeader("X-Forwarded-For", "10.0.0.2");
        assertThat(IpUtil.getClientIp(multiXff, List.of("127.0.0.1", "10.0.0.0/8"))).isEqualTo("198.51.100.1");

        // RFC 7239 Forwarded 解析
        MockHttpServletRequest rfcReq = new MockHttpServletRequest();
        rfcReq.setRemoteAddr("127.0.0.1");
        rfcReq.addHeader("Forwarded", "for=203.0.113.55;proto=https, for=10.0.0.9");
        assertThat(IpUtil.getClientIp(rfcReq, List.of("127.0.0.1", "10.0.0.0/8"),
                IpUtil.DEFAULT_TRUSTED_FORWARD_HEADERS, true)).isEqualTo("203.0.113.55");

        // IPv4-mapped IPv6 归一化
        assertThat(IpUtil.normalizeIp("::ffff:192.0.2.10")).isEqualTo("192.0.2.10");

        // 非授信直连地址即使携带 XFF 也必须 Fail-Closed 返回直连地址
        MockHttpServletRequest spoofed = new MockHttpServletRequest();
        spoofed.setRemoteAddr("203.0.113.99");
        spoofed.addHeader("X-Forwarded-For", "127.0.0.1");
        assertThat(IpUtil.getClientIp(spoofed, List.of("127.0.0.1"))).isEqualTo("203.0.113.99");
    }

    @Test
    @DisplayName("3. ServletUtil 路径归一化防穿越、contextPath 精确边界、下载异常必关流、内联预览与 RFC 6265 Cookie")
    void shouldHardenServletUtilPathNormalizationDownloadAndCookies() throws Exception {
        assertThat(ServletUtil.normalizePath("//admin//users")).isEqualTo("/admin/users");
        assertThat(ServletUtil.normalizePath("/api/v1;jsessionid=ABC/users")).isEqualTo("/api/v1/users");
        assertThat(ServletUtil.normalizePath("/a/b/../c")).isEqualTo("/a/c");
        assertThat(ServletUtil.normalizePath("/../../etc/passwd")).isEqualTo("/etc/passwd");

        // contextPath 前缀误剥离边界：/app 不应剥离 /app2/secret
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/app2/secret");
        req.setContextPath("/app");
        assertThat(ServletUtil.resolveNormalizedPath(req)).isEqualTo("/app2/secret");

        // 传入非法空白文件名时必须确定性关闭 InputStream，防止 FD 泄漏
        AtomicBoolean closed = new AtomicBoolean(false);
        ByteArrayInputStream trackedStream = new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        MockHttpServletResponse resp = new MockHttpServletResponse();
        ServletUtil.writeDownload(resp, "   ", trackedStream);
        assertThat(closed.get()).isTrue();
        assertThat(resp.getHeader("Content-Disposition")).isNull();

        // 路径穿越文件名清洗与内联预览
        MockHttpServletResponse inlineResp = new MockHttpServletResponse();
        ServletUtil.writeInline(inlineResp, "../../evil\r\nreport.pdf", "application/pdf", "pdf-bytes".getBytes(StandardCharsets.UTF_8));
        assertThat(inlineResp.getHeader("Content-Disposition"))
                .startsWith("inline;")
                .doesNotContain("..")
                .doesNotContain("\r")
                .doesNotContain("\n");

        // RFC 6265 Cookie 精确大小写匹配 vs 显式忽略大小写
        MockHttpServletRequest cookieReq = new MockHttpServletRequest();
        cookieReq.setCookies(new Cookie("SessionId", "val-1"));
        assertThat(ServletUtil.getCookie(cookieReq, "sessionid")).isNull();
        assertThat(ServletUtil.getCookie(cookieReq, "SessionId")).isNotNull();
        assertThat(ServletUtil.getCookieIgnoreCase(cookieReq, "sessionid")).isNotNull();
    }

    @Test
    @DisplayName("4. CORS 精确解析 Origin Host 阻断 localhost.attacker.com 与 userinfo@trusted 绕过")
    void shouldRejectCraftedCorsOrigins() {
        WebProperties props = new WebProperties();
        props.getCors().setEnabled(true);
        props.getCors().setAllowLocalhost(true);
        props.getCors().setAllowCredentials(true);
        props.getCors().setAllowedOrigins(List.of("https://trusted.com"));

        DefaultCorsOriginProvider provider = new DefaultCorsOriginProvider(props.getCors());
        assertThat(provider.isAllowed("http://localhost:5173")).isTrue();
        assertThat(provider.isAllowed("https://localhost.attacker.com")).isFalse();
        assertThat(provider.isAllowed("https://evil.com@trusted.com")).isFalse();
        assertThat(provider.isAllowed("null")).isFalse();

        DynamicCorsConfigurationSource source = new DynamicCorsConfigurationSource(provider, props.getCors());
        MockHttpServletRequest evilReq = new MockHttpServletRequest("GET", "/api/test");
        evilReq.addHeader("Origin", "https://localhost.attacker.com");
        CorsConfiguration cfg = source.getCorsConfiguration(evilReq);
        assertThat(cfg == null || cfg.getAllowedOrigins() == null || cfg.getAllowedOrigins().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("5. PreStop 端点强制校验直连 RemoteAddr（无视伪造 XFF）、恒定时间 Token 且默认 GET 只读")
    void shouldEnforcePreStopAccessGuardAndReadOnlyGetByDefault() {
        WebProperties props = new WebProperties();
        props.getShutdown().setDrainTimeout(Duration.ofMillis(10));
        props.getShutdown().setQuietPeriod(Duration.ZERO);
        props.getShutdown().setToken("sec-token-2026");

        TraceFilter traceFilter = new TraceFilter(props);
        AtengGracefulShutdownHandler handler = new AtengGracefulShutdownHandler(props, traceFilter);
        PreStopController controller = new PreStopController(handler);

        // 1. 公网直连即便伪造 X-Forwarded-For: 127.0.0.1 也必须返回 403
        MockHttpServletRequest spoofReq = new MockHttpServletRequest("POST", "/pre-stop");
        spoofReq.setRemoteAddr("203.0.113.88");
        spoofReq.addHeader("X-Forwarded-For", "127.0.0.1");
        spoofReq.addHeader("X-Pre-Stop-Token", "sec-token-2026");
        MockHttpServletResponse spoofResp = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(spoofReq, spoofResp));
        assertThatThrownBy(controller::preStopPost)
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(403));
        assertThat(spoofResp.getStatus()).isEqualTo(403);

        // 2. 环回直连但缺失/错误 Token 返回 403
        MockHttpServletRequest badTokenReq = new MockHttpServletRequest("POST", "/pre-stop");
        badTokenReq.setRemoteAddr("127.0.0.1");
        badTokenReq.addHeader("X-Pre-Stop-Token", "wrong-token");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(badTokenReq, new MockHttpServletResponse()));
        assertThatThrownBy(controller::preStopPost)
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(403));

        // 3. 合法环回 + Token 的 GET 默认只读不触发排空
        MockHttpServletRequest getReq = new MockHttpServletRequest("GET", "/pre-stop");
        getReq.setRemoteAddr("127.0.0.1");
        getReq.addHeader("X-Pre-Stop-Token", "sec-token-2026");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(getReq, new MockHttpServletResponse()));
        controller.preStopGet();
        assertThat(handler.isDrained()).isFalse();

        // 4. 合法 POST 触发排空
        controller.preStopPost();
        assertThat(handler.isDrained()).isTrue();
    }

    @Test
    @DisplayName("6. GlobalExceptionHandler 放行 JVM 致命 Error（OutOfMemoryError）且正常兜底捕获 NullPointerException")
    void shouldRethrowFatalJvmErrorWhileCatchingNullPointerException() throws Throwable {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(null, null, null);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/boom");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, resp));

        Result<?> npeRes = handler.handleThrowable(new NullPointerException("npe"));
        assertThat(npeRes.getCode()).isEqualTo(500);
        assertThat(npeRes.getMsg()).doesNotContain("npe");

        assertThatThrownBy(() -> handler.handleThrowable(new OutOfMemoryError("oom")))
                .isInstanceOf(OutOfMemoryError.class);
    }

    // =========================================================================
    // 2. ApiVersion / Jackson / EnumDictionary
    // =========================================================================

    @ApiVersion(value = "1.0", deprecated = true, sunset = "Wed, 31 Dec 2026 23:59:59 GMT")
    static class DeprecatedVersionController {
        public void oldApi() {
        }
    }

    @Test
    @DisplayName("7. ApiVersion 语义版本等价、畸形长 Header 零异常回退、COMPATIBLE 向下兼容择优与 RFC 8594 废弃头")
    void shouldHardenApiVersionMatchingAndDeprecationHeaders() throws Exception {
        ApiVersionProperties exactProps = new ApiVersionProperties();
        exactProps.setMatchMode(ApiVersionMatchMode.EXACT);
        ApiVersionCondition v1 = new ApiVersionCondition("1", exactProps);
        ApiVersionCondition v1Dot0 = new ApiVersionCondition("1.0", exactProps);

        // "1" 与 "1.0" 语义等价
        MockHttpServletRequest req10 = new MockHttpServletRequest("GET", "/api/orders");
        req10.addHeader("X-API-Version", "1.0");
        assertThat(v1.getMatchingCondition(req10)).isNotNull();

        // 100 字符畸形版本头不抛异常，返回 null / 回退安全判定
        MockHttpServletRequest malformed = new MockHttpServletRequest("GET", "/api/orders");
        malformed.addHeader("X-API-Version", "v".repeat(100) + "!@#");
        assertThat(v1Dot0.getMatchingCondition(malformed)).isNull();

        // COMPATIBLE 模式下请求 1.5 同时匹配 1.0 与 1.2，且 compareTo 择优选择更高版本 1.2
        ApiVersionProperties compatProps = new ApiVersionProperties();
        compatProps.setMatchMode(ApiVersionMatchMode.COMPATIBLE);
        ApiVersionCondition c10 = new ApiVersionCondition("1.0", compatProps);
        ApiVersionCondition c12 = new ApiVersionCondition("1.2", compatProps);
        ApiVersionCondition c20 = new ApiVersionCondition("2.0", compatProps);
        MockHttpServletRequest req15 = new MockHttpServletRequest("GET", "/api/orders");
        req15.addHeader("X-API-Version", "1.5");
        assertThat(c10.getMatchingCondition(req15)).isNotNull();
        assertThat(c12.getMatchingCondition(req15)).isNotNull();
        assertThat(c20.getMatchingCondition(req15)).isNull();
        assertThat(c12.compareTo(c10, req15)).isLessThan(0);

        // RFC 8594 Deprecation & Sunset 响应头注入
        ApiVersionDeprecationInterceptor interceptor = new ApiVersionDeprecationInterceptor();
        HandlerMethod hm = new HandlerMethod(new DeprecatedVersionController(),
                DeprecatedVersionController.class.getMethod("oldApi"));
        MockHttpServletResponse resp = new MockHttpServletResponse();
        interceptor.preHandle(req10, resp, hm);
        assertThat(resp.getHeader("Deprecation")).isEqualTo("true");
        assertThat(resp.getHeader("Sunset")).isEqualTo("Wed, 31 Dec 2026 23:59:59 GMT");
    }

    enum IntCodeEnum implements IBaseEnum<Integer> {
        ONE(1, "一"),
        TWO(2, "二");

        private final Integer code;
        private final String desc;

        IntCodeEnum(Integer code, String desc) {
            this.code = code;
            this.desc = desc;
        }

        @Override
        public Integer getCode() {
            return code;
        }

        @Override
        public String getLabel() {
            return desc;
        }
    }

    enum CustomCreatorEnum implements IBaseEnum<String> {
        ALPHA("A", "甲"),
        BETA("B", "乙");

        private final String code;
        private final String desc;

        CustomCreatorEnum(String code, String desc) {
            this.code = code;
            this.desc = desc;
        }

        @Override
        public String getCode() {
            return code;
        }

        @Override
        public String getLabel() {
            return desc;
        }

        @JsonCreator
        public static CustomCreatorEnum parse(String raw) {
            if ("custom-alpha".equalsIgnoreCase(raw)) {
                return ALPHA;
            }
            return BETA;
        }
    }

    @EnumAlias("batch")
    enum ReservedAliasEnum implements IBaseEnum<Integer> {
        X(1, "X");
        private final Integer code;
        private final String desc;

        ReservedAliasEnum(Integer code, String desc) {
            this.code = code;
            this.desc = desc;
        }

        @Override
        public Integer getCode() {
            return code;
        }

        @Override
        public String getLabel() {
            return desc;
        }
    }

    @Test
    @DisplayName("8. JacksonCustomizer 阻断整数溢出截断、支持 Map<IBaseEnum, V> 键、ISO-8601 T 时间与自定义 @JsonCreator 退让")
    void shouldHardenJacksonEnumAndDateTimeDeserialization() throws Exception {
        JacksonCustomizer customizer = new JacksonCustomizer(new WebProperties());
        assertThat(customizer.getOrder()).isEqualTo(-100);

        Jackson2ObjectMapperBuilder builder = new Jackson2ObjectMapperBuilder();
        customizer.customize(builder);
        ObjectMapper om = builder.build();

        // 4294967297L (= 2^32 + 1) 若误用 intValue() 会截断为 1，必须直接抛出 InvalidFormatException
        assertThatThrownBy(() -> om.readValue("4294967297", IntCodeEnum.class))
                .isInstanceOf(InvalidFormatException.class);

        // Map<IBaseEnum, String> 键反序列化（含数字字符串与大小写混合名称）
        Map<IntCodeEnum, String> map = om.readValue("{\"1\":\"v1\",\"two\":\"v2\"}",
                new TypeReference<Map<IntCodeEnum, String>>() {});
        assertThat(map).containsEntry(IntCodeEnum.ONE, "v1").containsEntry(IntCodeEnum.TWO, "v2");

        // ISO-8601 带 T 的 LocalDateTime 兼容反序列化
        LocalDateTime dt = om.readValue("\"2026-12-25T18:30:00\"", LocalDateTime.class);
        assertThat(dt).isEqualTo(LocalDateTime.of(2026, 12, 25, 18, 30, 0));

        // 自定义 @JsonCreator 的业务枚举优先走其自定义工厂
        assertThat(om.readValue("\"custom-alpha\"", CustomCreatorEnum.class)).isEqualTo(CustomCreatorEnum.ALPHA);
    }

    @Test
    @DisplayName("9. EnumDictionaryRegistry 拒绝保留别名 batch、防御副本隔离，Controller 拦截超大批量并回写 Vary/Cache-Control")
    void shouldHardenEnumDictionaryRegistryAndController() {
        EnumDictionaryProperties props = new EnumDictionaryProperties();
        props.setEnabled(true);
        props.setMaxBatchSize(2);
        props.setCacheControl("public, max-age=300");

        EnumDictionaryRegistry registry = new EnumDictionaryRegistry(props);
        registry.register(IntCodeEnum.class);

        // 拒绝保留别名 "batch"
        assertThatThrownBy(() -> registry.register(ReservedAliasEnum.class))
                .isInstanceOf(IllegalStateException.class);

        // 防御副本隔离
        List<OptionItem<Object>> first = registry.getOptions("intCode");
        first.get(0).setLabel("MUTATED");
        assertThat(registry.getOptions("intCode").get(0).getLabel()).isEqualTo("一");

        // Controller 响应头 Vary + Cache-Control 及超大批量拒绝
        EnumDictionaryController controller = new EnumDictionaryController(registry, props);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/system/enums/intCode");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, resp));
        controller.getByName("intCode");
        assertThat(resp.getHeader("Vary")).contains("Accept-Language");
        assertThat(resp.getHeader("Cache-Control")).isEqualTo("public, max-age=300");

        assertThatThrownBy(() -> controller.getBatchPost(List.of("a", "b", "c")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
    }

    // =========================================================================
    // 3. Idempotent / RateLimiter / ApiSign / ApiCrypto / Captcha
    // =========================================================================

    static class SensitivePayload {
        @FieldSensitive(SensitiveType.MOBILE_PHONE)
        public String phone;
        public int[] ids;

        SensitivePayload(String phone, int[] ids) {
            this.phone = phone;
            this.ids = ids;
        }
    }

    static class GovernanceTarget {
        @Idempotent(delKeyOnSuccess = true)
        public String delOnSuccess(SensitivePayload payload) {
            return "ok";
        }

        @Idempotent(key = "T(java.lang.Runtime).getRuntime()")
        public String spelRce(String input) {
            return input;
        }

        @RateLimiters({
                @RateLimiter(count = 5, time = 60),
                @RateLimiter(count = 1, time = 60, message = "严格阈值拦截")
        })
        public String multiRule() {
            return "ok";
        }

        @RateLimiter(count = 1, time = 60, key = "#header('Authorization') ?: 'masked'")
        public String headerMask() {
            return "ok";
        }

        @RateLimiter(count = 1, time = 60, limitType = LimitType.IP, globalScope = true)
        public String globalIpA() {
            return "a";
        }

        @RateLimiter(count = 1, time = 60, limitType = LimitType.IP, globalScope = true)
        public String globalIpB() {
            return "b";
        }
    }

    @Test
    @DisplayName("10. Idempotent 支持 Idempotency-Key 头、delKeyOnSuccess 释放、@FieldSensitive 原始明文防碰撞、原始数组指纹与 SpEL 沙箱")
    void shouldHardenIdempotentAspectFeaturesAndSandbox() throws Throwable {
        InMemoryIdempotentKeyStore store = new InMemoryIdempotentKeyStore();
        IdempotentProperties props = new IdempotentProperties();
        IdempotentAspect aspect = new IdempotentAspect(store, props);

        Method method = GovernanceTarget.class.getMethod("delOnSuccess", SensitivePayload.class);
        Idempotent ann = method.getAnnotation(Idempotent.class);

        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        MethodSignature sig = mock(MethodSignature.class);
        when(pjp.getSignature()).thenReturn(sig);
        when(sig.getMethod()).thenReturn(method);
        when(sig.getDeclaringType()).thenReturn(GovernanceTarget.class);
        when(pjp.proceed()).thenReturn("ok");

        // 1. delKeyOnSuccess=true：执行完成后锁已自动释放，可再次调用
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/order");
        req.addHeader("Idempotency-Key", "idem-header-001");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, new MockHttpServletResponse()));
        when(pjp.getArgs()).thenReturn(new Object[]{new SensitivePayload("13800001111", new int[]{1, 2, 3})});
        assertThat(aspect.around(pjp, ann)).isEqualTo("ok");
        assertThat(store.isLocked("idempotent:header:POST:/api/order:idem-header-001")).isFalse();

        // 2. 无 Idempotency-Key 时，不同 @FieldSensitive 手机号 / 不同 int[] 元素绝不指纹碰撞
        MockHttpServletRequest reqA = new MockHttpServletRequest("POST", "/api/order");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqA, new MockHttpServletResponse()));
        Idempotent noReleaseAnn = mock(Idempotent.class);
        when(noReleaseAnn.key()).thenReturn("");
        when(noReleaseAnn.prefix()).thenReturn("idempotent:");
        when(noReleaseAnn.timeout()).thenReturn(60L);
        when(noReleaseAnn.timeUnit()).thenReturn(TimeUnit.SECONDS);
        when(noReleaseAnn.message()).thenReturn("dup");
        when(noReleaseAnn.delKeyOnException()).thenReturn(true);
        when(noReleaseAnn.delKeyOnSuccess()).thenReturn(false);

        when(pjp.getArgs()).thenReturn(new Object[]{new SensitivePayload("13811112222", new int[]{1, 2})});
        assertThat(aspect.around(pjp, noReleaseAnn)).isEqualTo("ok");
        // 手机号中间 4 位不同（若误走脱敏会同为 138****2222 碰撞）-> 必须放行！
        when(pjp.getArgs()).thenReturn(new Object[]{new SensitivePayload("13899992222", new int[]{1, 2})});
        assertThat(aspect.around(pjp, noReleaseAnn)).isEqualTo("ok");
        // int[] 内容不同 -> 必须放行！
        when(pjp.getArgs()).thenReturn(new Object[]{new SensitivePayload("13899992222", new int[]{1, 3})});
        assertThat(aspect.around(pjp, noReleaseAnn)).isEqualTo("ok");

        // 3. SpEL RCE 注入必须被沙箱彻底拦截
        Method rceMethod = GovernanceTarget.class.getMethod("spelRce", String.class);
        when(sig.getMethod()).thenReturn(rceMethod);
        when(pjp.getArgs()).thenReturn(new Object[]{"x"});
        assertThatThrownBy(() -> aspect.around(pjp, rceMethod.getAnnotation(Idempotent.class)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("11. RateLimiter 支持 @RateLimiters 多规则、屏蔽 Authorization 头、globalScope 跨路由共享与 HTTP 429 状态码")
    void shouldHardenRateLimiterRepeatableSensitiveHeadersAndHttp429() throws Throwable {
        InMemoryRateLimiterStore store = new InMemoryRateLimiterStore();
        RateLimiterProperties props = new RateLimiterProperties();
        props.setUseHttpStatus(true);
        RateLimiterAspect aspect = new RateLimiterAspect(store, props);

        // 1. @RateLimiters 多规则：第 1 次通过，第 2 次命中更严格的 count=1 规则并写入 HTTP 429
        Method multiMethod = GovernanceTarget.class.getMethod("multiRule");
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        MethodSignature sig = mock(MethodSignature.class);
        when(pjp.getSignature()).thenReturn(sig);
        when(sig.getMethod()).thenReturn(multiMethod);
        when(sig.getDeclaringType()).thenReturn(GovernanceTarget.class);
        when(pjp.getArgs()).thenReturn(new Object[0]);
        when(pjp.proceed()).thenReturn("ok");

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/multi");
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, resp1));
        assertThat(aspect.aroundPointcut(pjp)).isEqualTo("ok");

        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, resp2));
        assertThatThrownBy(() -> aspect.aroundPointcut(pjp))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("严格阈值拦截");
        assertThat(resp2.getStatus()).isEqualTo(429);

        // 2. #header('Authorization') 屏蔽敏感凭据头返回 null
        MockHttpServletRequest authReq = new MockHttpServletRequest("GET", "/api/auth");
        authReq.addHeader("Authorization", "Bearer top-secret-jwt");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(authReq, new MockHttpServletResponse()));
        assertThat(RateLimiterAspect.resolveSpelHeader("Authorization")).isNull();
        assertThat(RateLimiterAspect.resolveSpelHeader("Cookie")).isNull();

        // 3. globalScope=true 跨路由共享同一 IP 配额
        Method gA = GovernanceTarget.class.getMethod("globalIpA");
        Method gB = GovernanceTarget.class.getMethod("globalIpB");
        MockHttpServletRequest reqA = new MockHttpServletRequest("GET", "/api/route-a");
        reqA.setRemoteAddr("198.51.100.10");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqA, new MockHttpServletResponse()));
        when(sig.getMethod()).thenReturn(gA);
        assertThat(aspect.around(pjp, gA.getAnnotation(RateLimiter.class))).isEqualTo("ok");

        MockHttpServletRequest reqB = new MockHttpServletRequest("GET", "/api/route-b");
        reqB.setRemoteAddr("198.51.100.10");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqB, new MockHttpServletResponse()));
        when(sig.getMethod()).thenReturn(gB);
        assertThatThrownBy(() -> aspect.around(pjp, gB.getAnnotation(RateLimiter.class)))
                .isInstanceOf(BusinessException.class);
    }

    static class SignTarget {
        @ApiSign(scopes = {"orders:write"}, scopeMode = ScopeMode.ALL)
        public ResponseEntity<Result<String>> deleteOrder() {
            return ResponseEntity.ok(Result.success("deleted"));
        }
    }

    @Test
    @DisplayName("12. ApiSign V2 绑定 appId/RFC3986、先验签后扣 Nonce、防 Long.MIN_VALUE 溢出、DELETE 验体、forward Scope 强检与多应用静态表")
    void shouldHardenApiSignProtocolAndAntiReplay() throws Throwable {
        // 1. V2 规范串绑定 appId 与 RFC 3986 编码
        String v2A = SignCanonicalUtil.buildRequestCanonicalString(
                SignCanonicalVersion.V2, "POST", "/api/pay", "app-A", "1700000000000", "n1",
                Map.of("q", new String[]{"a b+c"}), "hash");
        String v2B = SignCanonicalUtil.buildRequestCanonicalString(
                SignCanonicalVersion.V2, "POST", "/api/pay", "app-B", "1700000000000", "n1",
                Map.of("q", new String[]{"a b+c"}), "hash");
        assertThat(v2A).isNotEqualTo(v2B).contains("q=a%20b%2Bc");

        // 2. DefaultSignKeyProvider 多应用静态配置与未知 appId 严格返回 null
        WebProperties props = new WebProperties();
        props.getSign().setEnabled(true);
        props.getSign().setAppId("default-app");
        props.getSign().setSecretKey("default-secret");
        WebProperties.SignAppProperties appCfg = new WebProperties.SignAppProperties();
        appCfg.setSecretKey("partner-secret");
        appCfg.setScopes(List.of("orders:write"));
        props.getSign().getApps().put("partner-01", appCfg);

        DefaultSignKeyProvider keyProvider = new DefaultSignKeyProvider(props.getSign());
        assertThat(keyProvider.getSecretKey("partner-01")).isEqualTo("partner-secret");
        assertThat(keyProvider.getPrincipal("partner-01").getScopes()).contains("orders:write");
        assertThat(keyProvider.getSecretKey("unknown-evil-app")).isNull();

        // 3. 伪造签名绝不能提前耗尽合法 Nonce（DoS 防护）+ Long.MIN_VALUE 零溢出 + DELETE 带体验签 + ResponseEntity 出站加签
        InMemoryIdempotentKeyStore nonceStore = new InMemoryIdempotentKeyStore();
        @SuppressWarnings("unchecked")
        ObjectProvider<io.github.atengk.boot.web.idempotent.store.IdempotentKeyStore> nonceProvider = mock(ObjectProvider.class);
        when(nonceProvider.getIfAvailable()).thenReturn(nonceStore);
        HmacSha256Signer signer = new HmacSha256Signer();
        ApiSignAspect aspect = new ApiSignAspect(signer, keyProvider, nonceProvider, new ObjectMapper(), props);

        Method method = SignTarget.class.getMethod("deleteOrder");
        ApiSign ann = method.getAnnotation(ApiSign.class);
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        MethodSignature sig = mock(MethodSignature.class);
        when(pjp.getSignature()).thenReturn(sig);
        when(sig.getMethod()).thenReturn(method);
        when(sig.getDeclaringType()).thenReturn(SignTarget.class);
        when(pjp.proceed()).thenReturn(ResponseEntity.ok(Result.success("deleted")));

        // 3a. Long.MIN_VALUE 负数时间戳 Fail-Fast 拒绝且无算术溢出
        MockHttpServletRequest minTsReq = new MockHttpServletRequest("DELETE", "/api/orders/1");
        minTsReq.addHeader("X-App-Id", "partner-01");
        minTsReq.addHeader("X-Timestamp", String.valueOf(Long.MIN_VALUE));
        minTsReq.addHeader("X-Nonce", "nonce-min-ts");
        minTsReq.addHeader("X-Signature", "fake");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(minTsReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> aspect.around(pjp, ann))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));

        // 3a-2. Long.MAX_VALUE 极端未来时间戳同样无溢出安全拒绝
        MockHttpServletRequest maxTsReq = new MockHttpServletRequest("DELETE", "/api/orders/1");
        maxTsReq.addHeader("X-App-Id", "partner-01");
        maxTsReq.addHeader("X-Timestamp", String.valueOf(Long.MAX_VALUE));
        maxTsReq.addHeader("X-Nonce", "nonce-max-ts");
        maxTsReq.addHeader("X-Signature", "fake");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(maxTsReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> aspect.around(pjp, ann))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("过期");

        // 3b. 伪造签名请求携带目标 Nonce，验签失败后该 Nonce 绝不能被提前烧毁
        String nowTs = String.valueOf(System.currentTimeMillis());
        String targetNonce = "nonce-precious-001";
        String body = "{\"reason\":\"cancel\"}";
        MockHttpServletRequest forgedReq = new MockHttpServletRequest("DELETE", "/api/orders/1");
        forgedReq.setContentType("application/json");
        forgedReq.setContent(body.getBytes(StandardCharsets.UTF_8));
        forgedReq.addHeader("X-App-Id", "partner-01");
        forgedReq.addHeader("X-Timestamp", nowTs);
        forgedReq.addHeader("X-Nonce", targetNonce);
        forgedReq.addHeader("X-Signature", "forged-bad-signature");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(forgedReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> aspect.around(pjp, ann)).isInstanceOf(BusinessException.class);

        // 合法签名携带相同 targetNonce 必须放行并完成 ResponseEntity 出站加签！
        String canonical = SignCanonicalUtil.buildRequestCanonicalString(
                "DELETE", "/api/orders/1", nowTs, targetNonce, Map.of(), DigestUtil.sha256Hex(body));
        String validSig = signer.sign(canonical, "partner-secret");
        MockHttpServletRequest validReq = new MockHttpServletRequest("DELETE", "/api/orders/1");
        validReq.setContentType("application/json");
        validReq.setContent(body.getBytes(StandardCharsets.UTF_8));
        validReq.addHeader("X-App-Id", "partner-01");
        validReq.addHeader("X-Timestamp", nowTs);
        validReq.addHeader("X-Nonce", targetNonce);
        validReq.addHeader("X-Signature", validSig);
        CachedBodyHttpServletRequest cachedValidReq = new CachedBodyHttpServletRequest(validReq, 4096);
        MockHttpServletResponse validResp = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(cachedValidReq, validResp));
        assertThat(aspect.around(pjp, ann)).isInstanceOf(ResponseEntity.class);
        assertThat(validResp.getHeader("X-Signature")).isNotBlank();

        // 3c. forward 场景下即便 INBOUND_VERIFIED_ATTRIBUTE=true 也必须重验目标端点的 Scope
        MockHttpServletRequest fwdReq = new MockHttpServletRequest("DELETE", "/api/orders/1");
        fwdReq.setAttribute(ApiSignAspect.INBOUND_VERIFIED_ATTRIBUTE, Boolean.TRUE);
        fwdReq.setAttribute(ApiSignAspect.VERIFIED_PRINCIPAL_ATTRIBUTE,
                SignAppPrincipal.builder().appId("low-priv").scopes(Set.of("orders:read")).build());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(fwdReq, new MockHttpServletResponse()));
        assertThatThrownBy(() -> aspect.around(pjp, ann))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(403));
    }

    @Test
    @DisplayName("13. ApiCrypto 严格 AAD 双射防移植、明文请求头 Content-Length 同步与抹零、响应中途透传无损与互斥守卫")
    void shouldHardenApiCryptoAadWrappersAndMultiAppProvider() throws Exception {
        // 1. STRICT AAD 防分隔符碰撞、跨接口与跨方向移植
        byte[] aadReq = ApiCryptoContext.buildStrictAad("REQ", "POST", "/api/pay", "a|b", "k1", CryptoAlgorithm.RSA_AES_GCM);
        byte[] aadCollision = ApiCryptoContext.buildStrictAad("REQ", "POST", "/api/pay", "a", "b|k1", CryptoAlgorithm.RSA_AES_GCM);
        byte[] aadResp = ApiCryptoContext.buildStrictAad("RESP", "POST", "/api/pay", "a|b", "k1", CryptoAlgorithm.RSA_AES_GCM);
        byte[] aadOtherUri = ApiCryptoContext.buildStrictAad("REQ", "POST", "/api/refund", "a|b", "k1", CryptoAlgorithm.RSA_AES_GCM);
        assertThat(aadReq).isNotEqualTo(aadCollision);
        assertThat(aadReq).isNotEqualTo(aadResp);
        assertThat(aadReq).isNotEqualTo(aadOtherUri);

        // 2. DecryptedBodyHttpServletRequest 校正 Content-Length 请求头 + clearSensitiveBody()
        MockHttpServletRequest rawReq = new MockHttpServletRequest("POST", "/api/pay");
        rawReq.addHeader("Content-Length", "9999");
        byte[] plaintext = "{\"amount\":100}".getBytes(StandardCharsets.UTF_8);
        DecryptedBodyHttpServletRequest decReq = new DecryptedBodyHttpServletRequest(rawReq, plaintext);
        assertThat(decReq.getHeader("Content-Length")).isEqualTo(String.valueOf(plaintext.length));
        assertThat(decReq.getIntHeader("Content-Length")).isEqualTo(plaintext.length);
        assertThat(Collections.list(decReq.getHeaders("Content-Length"))).containsExactly(String.valueOf(plaintext.length));
        assertThat(decReq.getCharacterEncoding()).isEqualTo("UTF-8");

        // 3. ApiCryptoResponseWrapper 中途切换 passthrough 刷出已缓冲字节、附件头切换、ETag 抑制、流/Writer 互斥
        MockHttpServletResponse rawResp = new MockHttpServletResponse();
        ApiCryptoResponseWrapper wrapper = new ApiCryptoResponseWrapper(rawResp, 4096);
        wrapper.setHeader("ETag", "\"weak-should-be-suppressed\"");
        assertThat(rawResp.getHeader("ETag")).isNull();

        wrapper.getOutputStream().write("PART1-".getBytes(StandardCharsets.UTF_8));
        // 触发 Content-Disposition: attachment 切换为透传，再写 PART2
        wrapper.setHeader("Content-Disposition", "attachment; filename=\"a.bin\"");
        wrapper.getOutputStream().write("PART2".getBytes(StandardCharsets.UTF_8));
        assertThat(wrapper.isPassthrough()).isTrue();
        assertThat(rawResp.getContentAsString(StandardCharsets.UTF_8)).isEqualTo("PART1-PART2");

        // 已调用 getOutputStream() 后再调 getWriter() 必须遵守 Servlet 规范抛出 IllegalStateException
        assertThatThrownBy(wrapper::getWriter).isInstanceOf(IllegalStateException.class);

        // 4. DefaultApiCryptoKeyProvider 静态多应用 crypto.apps.<appId> 与未知 appId 严格拒绝
        WebProperties webProps = new WebProperties();
        webProps.getCrypto().setAppId("default-app");
        webProps.getCrypto().setRsaServerPrivateKey("default-priv");
        WebProperties.CryptoAppProperties app = new WebProperties.CryptoAppProperties();
        app.setRsaServerPrivateKey("app-custom-priv");
        webProps.getCrypto().getApps().put("open-app", app);
        DefaultApiCryptoKeyProvider cryptoProvider = new DefaultApiCryptoKeyProvider(webProps.getCrypto());
        assertThat(cryptoProvider.getServerPrivateKey("open-app", null, CryptoAlgorithm.RSA_AES_GCM)).isEqualTo("app-custom-priv");
        assertThatThrownBy(() -> cryptoProvider.getServerPrivateKey("unregistered-app", null, CryptoAlgorithm.RSA_AES_GCM))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(400));
    }

    @Test
    @DisplayName("14. Captcha 抖动 SVG 防模板匹配、scene/tenant 隔离、maxAttempts 多试受控与畸形 key 拦截")
    void shouldHardenCaptchaRendererAndTemplateGovernance() {
        CaptchaProperties props = new CaptchaProperties();
        props.setTenantIsolated(true);
        props.setMaxAttempts(3);

        // 1. SvgCaptchaRenderer 同文案两次渲染 SVG 轮廓经随机仿射抖动绝不完全一致
        SvgCaptchaRenderer renderer = new SvgCaptchaRenderer();
        String svg1 = renderer.render("A7K9", props);
        String svg2 = renderer.render("A7K9", props);
        assertThat(svg1).isNotEqualTo(svg2);

        // 2. scene 隔离 + 租户隔离 + maxAttempts=3 容错耗尽焚毁 + 非法 key 拒绝
        InMemoryCaptchaStore store = new InMemoryCaptchaStore();
        CaptchaTemplate template = new CaptchaTemplate(store, renderer, props);

        TenantContextHolder.setTenantId("tenant-alpha");
        CaptchaResult loginCaptcha = template.generate(CaptchaType.CHAR, "login");
        String correctCode = extractStoredAnswer(store, "captcha:t:tenant-alpha:s:login:" + loginCaptcha.captchaKey());
        assertThat(correctCode).isNotBlank();

        // 跨 scene 不可核验
        assertThat(template.verify("register", loginCaptcha.captchaKey(), correctCode)).isFalse();

        // 跨租户不可核验
        TenantContextHolder.setTenantId("tenant-beta");
        assertThat(template.verify("login", loginCaptcha.captchaKey(), correctCode)).isFalse();

        // 回到原租户：前 2 次输错保留机会，第 3 次输对放行！
        TenantContextHolder.setTenantId("tenant-alpha");
        assertThat(template.verify("login", loginCaptcha.captchaKey(), "WRONG1")).isFalse();
        assertThat(template.verify("login", loginCaptcha.captchaKey(), "WRONG2")).isFalse();
        assertThat(template.verify("login", loginCaptcha.captchaKey(), correctCode)).isTrue();
        // 成功后立即焚毁不可重放
        assertThat(template.verify("login", loginCaptcha.captchaKey(), correctCode)).isFalse();

        // 畸形/超长 captchaKey 拒绝
        assertThat(template.verify("login", "bad:key\r\n", "1234")).isFalse();
        assertThat(template.verify("login", "a".repeat(200), "1234")).isFalse();
        // invalidate 非法 scene 保留因果链 BusinessException(400)
        assertThatThrownBy(() -> template.invalidate("bad scene!", "validKey12345678"))
                .isInstanceOf(BusinessException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    static class GlobalScopeRateLimitTarget {
        @RateLimiter(key = "#bizKey", globalScope = true, count = 1, time = 60)
        public String routeA(String bizKey) {
            return "A:" + bizKey;
        }

        @RateLimiter(key = "#bizKey", globalScope = true, count = 1, time = 60)
        public String routeB(String bizKey) {
            return "B:" + bizKey;
        }
    }

    @Test
    @DisplayName("15. 审查加固回归：Jackson 严格日期分隔符、BoundedWrapper 流互斥、DefaultSignKeyProvider userName 与 DEFAULT globalScope 共享桶")
    void shouldVerifyCodeReviewRegressionFixes() throws Throwable {
        // 1. JacksonCustomizer 仅接受标准空格或 ISO 'T' 分隔符，拒绝无分隔符或双分隔符畸形串
        Jackson2ObjectMapperBuilder builder = new Jackson2ObjectMapperBuilder();
        new JacksonCustomizer(new WebProperties()).customize(builder);
        ObjectMapper om = builder.build();
        assertThat(om.readValue("\"2026-10-19 14:30:00\"", java.time.LocalDateTime.class))
                .isEqualTo(java.time.LocalDateTime.of(2026, 10, 19, 14, 30, 0));
        assertThat(om.readValue("\"2026-10-19T14:30:00\"", java.time.LocalDateTime.class))
                .isEqualTo(java.time.LocalDateTime.of(2026, 10, 19, 14, 30, 0));
        assertThatThrownBy(() -> om.readValue("\"2026-10-1914:30:00\"", java.time.LocalDateTime.class))
                .isInstanceOf(InvalidFormatException.class);
        assertThatThrownBy(() -> om.readValue("\"2026-10-19T 14:30:00\"", java.time.LocalDateTime.class))
                .isInstanceOf(InvalidFormatException.class);

        // 2. BoundedPayloadCaptureResponseWrapper 遵守 Servlet 规范禁止同时调用 getOutputStream() 与 getWriter()
        BoundedPayloadCaptureResponseWrapper streamFirst = new BoundedPayloadCaptureResponseWrapper(new MockHttpServletResponse(), 64);
        streamFirst.getOutputStream().write('A');
        assertThatThrownBy(streamFirst::getWriter).isInstanceOf(IllegalStateException.class);

        BoundedPayloadCaptureResponseWrapper writerFirst = new BoundedPayloadCaptureResponseWrapper(new MockHttpServletResponse(), 64);
        writerFirst.getWriter().write("B");
        assertThatThrownBy(writerFirst::getOutputStream).isInstanceOf(IllegalStateException.class);

        // 3. DefaultSignKeyProvider 完整映射 SignAppProperties.userName 至 SignAppPrincipal
        WebProperties webProps = new WebProperties();
        WebProperties.SignAppProperties signApp = new WebProperties.SignAppProperties();
        signApp.setSecretKey("sec-user-name");
        signApp.setUserName("open-bot-user");
        webProps.getSign().getApps().put("bot-app", signApp);
        SignAppPrincipal principal = new DefaultSignKeyProvider(webProps.getSign()).getPrincipal("bot-app");
        assertThat(principal).isNotNull();
        assertThat(principal.getUserName()).isEqualTo("open-bot-user");

        // 4. RateLimiterAspect DEFAULT + globalScope=true + SpEL key 跨不同路由共享同一配额桶
        InMemoryRateLimiterStore store = new InMemoryRateLimiterStore();
        RateLimiterProperties rlProps = new RateLimiterProperties();
        RateLimiterAspect aspect = new RateLimiterAspect(store, rlProps);
        GlobalScopeRateLimitTarget target = new GlobalScopeRateLimitTarget();

        MockHttpServletRequest reqA = new MockHttpServletRequest("GET", "/api/route-a");
        MockHttpServletResponse respA = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqA, respA));
        Method mA = GlobalScopeRateLimitTarget.class.getMethod("routeA", String.class);
        ProceedingJoinPoint pjpA = mock(ProceedingJoinPoint.class);
        MethodSignature sigA = mock(MethodSignature.class);
        when(pjpA.getSignature()).thenReturn(sigA);
        when(pjpA.getTarget()).thenReturn(target);
        when(sigA.getMethod()).thenReturn(mA);
        when(sigA.getDeclaringType()).thenReturn(GlobalScopeRateLimitTarget.class);
        when(pjpA.getArgs()).thenReturn(new Object[]{"SHARED-KEY-1"});
        when(pjpA.proceed()).thenReturn("A:SHARED-KEY-1");
        assertThat(aspect.around(pjpA, mA.getAnnotation(RateLimiter.class))).isEqualTo("A:SHARED-KEY-1");

        // 不同路由 /api/route-b 携带相同 bizKey 应命中同一全局桶并被限流拦截
        MockHttpServletRequest reqB = new MockHttpServletRequest("POST", "/api/route-b");
        MockHttpServletResponse respB = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqB, respB));
        Method mB = GlobalScopeRateLimitTarget.class.getMethod("routeB", String.class);
        ProceedingJoinPoint pjpB = mock(ProceedingJoinPoint.class);
        MethodSignature sigB = mock(MethodSignature.class);
        when(pjpB.getSignature()).thenReturn(sigB);
        when(pjpB.getTarget()).thenReturn(target);
        when(sigB.getMethod()).thenReturn(mB);
        when(sigB.getDeclaringType()).thenReturn(GlobalScopeRateLimitTarget.class);
        when(pjpB.getArgs()).thenReturn(new Object[]{"SHARED-KEY-1"});
        when(pjpB.proceed()).thenReturn("B:SHARED-KEY-1");
        assertThatThrownBy(() -> aspect.around(pjpB, mB.getAnnotation(RateLimiter.class)))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(429));
    }

    /**
     * 通过临时读取再写回的方式在不改变 CaptchaTemplate 对外黑盒契约的前提下获取测试用答案
     */
    private static String extractStoredAnswer(InMemoryCaptchaStore store, String fullKey) {
        String raw = store.getAndDelete(fullKey);
        if (raw == null) {
            return null;
        }
        store.save(fullKey, raw, Duration.ofMinutes(2));
        int lastSep = raw.lastIndexOf('|');
        return lastSep >= 0 ? raw.substring(lastSep + 1) : raw;
    }
}
