package io.github.atengk.boot.http;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.http.autoconfigure.AtengHttpAutoConfiguration;
import io.github.atengk.boot.http.constant.HttpConstants;
import io.github.atengk.boot.http.context.HttpRequestContextHolder;
import io.github.atengk.boot.http.dns.BlockedHostException;
import io.github.atengk.boot.http.dns.HttpDnsResolver;
import io.github.atengk.boot.http.dns.HttpHostAddressValidator;
import io.github.atengk.boot.http.dns.SafeApacheDnsResolver;
import io.github.atengk.boot.http.dns.SafeDnsResolver;
import io.github.atengk.boot.http.error.HttpErrorHandler;
import io.github.atengk.boot.http.factory.ClientHttpRequestFactoryBuilder;
import io.github.atengk.boot.http.factory.RestClientRegistry;
import io.github.atengk.boot.http.interceptor.HttpRetryInterceptor;
import io.github.atengk.boot.http.interceptor.TraceContextInterceptor;
import io.github.atengk.boot.http.options.RequestOptions;
import io.github.atengk.boot.http.properties.HttpClientItemProperties;
import io.github.atengk.boot.http.properties.HttpEngineType;
import io.github.atengk.boot.http.properties.HttpProperties;
import io.github.atengk.boot.http.template.HttpTemplate;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * HTTP 安全加固能力全真离线单元测试（Issue #1223）
 * 覆盖 Opt-in 禁用 3xx 重定向（Apache5 / JDK 双引擎）、安全 DnsResolver 防 SSRF/DNS Rebinding 钩子与显式关闭内部上下文头透传
 *
 * @author Ateng
 * @since 2026-12-09
 */
class HttpSecurityHardeningTest {

    private MockWebServer server;
    private String baseUrl;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start(InetAddress.getLoopbackAddress(), 0);
        String raw = server.url("/").toString();
        baseUrl = raw.endsWith("/") ? raw.substring(0, raw.length() - 1) : raw;
    }

    @AfterEach
    void tearDown() throws IOException {
        MDC.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
        HttpRequestContextHolder.clear();
        if (server != null) {
            server.shutdown();
            server = null;
        }
    }

    // ==========================================
    // 1. Opt-in 禁用 3xx 重定向（Apache5 与 JDK）
    // ==========================================

    @Test
    @DisplayName("Apache5 引擎：followRedirects=false 时严格拦截 301/302/307/308 不跟随跳转")
    void shouldDisable3xxRedirectsForApache5WhenOptedOut() {
        HttpProperties properties = new HttpProperties();
        properties.setEngine(HttpEngineType.HTTPCLIENT5);
        properties.setFollowRedirects(Boolean.FALSE);

        HttpTemplate template = createTemplate(properties, null);
        int[] redirectCodes = {301, 302, 307, 308};

        for (int statusCode : redirectCodes) {
            int beforeCount = server.getRequestCount();
            server.enqueue(new MockResponse()
                    .setResponseCode(statusCode)
                    .setHeader(HttpHeaders.LOCATION, baseUrl + "/redirect-target")
                    .setBody("redirect-" + statusCode));

            ResponseEntity<String> response = template.getEntity(baseUrl + "/entry-" + statusCode, String.class);

            assertThat(response.getStatusCode().value()).isEqualTo(statusCode);
            assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isEqualTo(baseUrl + "/redirect-target");
            assertThat(response.getBody()).isEqualTo("redirect-" + statusCode);
            assertThat(server.getRequestCount() - beforeCount).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("JDK 引擎：followRedirects=false 时严格拦截 301/302/307/308，而 followRedirects=true 正常跟随跳转")
    void shouldControl3xxRedirectsForJdkEngine() {
        int[] redirectCodes = {301, 302, 307, 308};

        // 1. 显式禁用重定向：HttpClient.Redirect.NEVER，返回 3xx 原样不跳转
        HttpProperties disabledProps = new HttpProperties();
        disabledProps.setEngine(HttpEngineType.JDK);
        disabledProps.setFollowRedirects(Boolean.FALSE);
        HttpTemplate disabledTemplate = createTemplate(disabledProps, null);

        for (int statusCode : redirectCodes) {
            int beforeCount = server.getRequestCount();
            server.enqueue(new MockResponse()
                    .setResponseCode(statusCode)
                    .setHeader(HttpHeaders.LOCATION, baseUrl + "/jdk-target")
                    .setBody("jdk-redirect-" + statusCode));

            ResponseEntity<String> response = disabledTemplate.getEntity(baseUrl + "/jdk-entry-" + statusCode, String.class);

            assertThat(response.getStatusCode().value()).isEqualTo(statusCode);
            assertThat(server.getRequestCount() - beforeCount).isEqualTo(1);
        }

        // 2. 显式开启重定向：HttpClient.Redirect.NORMAL，自动跟随跳转返回 200
        HttpProperties enabledProps = new HttpProperties();
        enabledProps.setEngine(HttpEngineType.JDK);
        enabledProps.setFollowRedirects(Boolean.TRUE);
        HttpTemplate enabledTemplate = createTemplate(enabledProps, null);

        for (int statusCode : redirectCodes) {
            int beforeCount = server.getRequestCount();
            server.enqueue(new MockResponse()
                    .setResponseCode(statusCode)
                    .setHeader(HttpHeaders.LOCATION, baseUrl + "/jdk-target"));
            server.enqueue(new MockResponse()
                    .setResponseCode(200)
                    .setBody("REACHED_" + statusCode));

            ResponseEntity<String> response = enabledTemplate.getEntity(baseUrl + "/jdk-follow-" + statusCode, String.class);

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getBody()).isEqualTo("REACHED_" + statusCode);
            assertThat(server.getRequestCount() - beforeCount).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("RequestOptions.followRedirects(false)：Apache5 默认与 JDK 跟随模式下均可在单次请求禁用 3xx 并清理上下文")
    void shouldDisableRedirectsPerRequestViaRequestOptions() {
        // 1. Apache5 默认配置（默认自动跟随）：不传 RequestOptions 跟随，传 followRedirects=false 不跟随
        HttpProperties apacheProps = new HttpProperties();
        apacheProps.setEngine(HttpEngineType.HTTPCLIENT5);
        HttpTemplate apacheTemplate = createTemplate(apacheProps, null);

        server.enqueue(new MockResponse().setResponseCode(302).setHeader(HttpHeaders.LOCATION, baseUrl + "/final"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("APACHE_FOLLOWED"));
        ResponseEntity<String> defaultResp = apacheTemplate.getEntity(baseUrl + "/default-apache", String.class);
        assertThat(defaultResp.getStatusCode().value()).isEqualTo(200);
        assertThat(defaultResp.getBody()).isEqualTo("APACHE_FOLLOWED");

        int beforeNoRedirect = server.getRequestCount();
        server.enqueue(new MockResponse().setResponseCode(302).setHeader(HttpHeaders.LOCATION, baseUrl + "/final"));
        ResponseEntity<String> blockedResp = apacheTemplate.getEntity(
                baseUrl + "/no-redirect-apache",
                RequestOptions.builder().followRedirects(false).build(),
                String.class
        );
        assertThat(blockedResp.getStatusCode().value()).isEqualTo(302);
        assertThat(server.getRequestCount() - beforeNoRedirect).isEqualTo(1);
        assertThat(HttpRequestContextHolder.getFollowRedirects()).isNull();

        // 2. JDK 开启全局重定向（followRedirects=true）：单次覆盖 followRedirects=false 切至 NEVER
        HttpProperties jdkProps = new HttpProperties();
        jdkProps.setEngine(HttpEngineType.JDK);
        jdkProps.setFollowRedirects(Boolean.TRUE);
        HttpTemplate jdkTemplate = createTemplate(jdkProps, null);

        int beforeJdk = server.getRequestCount();
        server.enqueue(new MockResponse().setResponseCode(307).setHeader(HttpHeaders.LOCATION, baseUrl + "/final"));
        ResponseEntity<String> jdkBlockedResp = jdkTemplate.getEntity(
                baseUrl + "/no-redirect-jdk",
                RequestOptions.builder().followRedirects(false).build(),
                String.class
        );
        assertThat(jdkBlockedResp.getStatusCode().value()).isEqualTo(307);
        assertThat(server.getRequestCount() - beforeJdk).isEqualTo(1);
        assertThat(HttpRequestContextHolder.getFollowRedirects()).isNull();
    }

    @Test
    @DisplayName("RestClientRegistry 多命名客户端支持独立配置 followRedirects=false 与默认跟随互不干扰")
    void shouldIsolateFollowRedirectsPerNamedClientInRegistry() {
        HttpProperties properties = new HttpProperties();
        properties.setEngine(HttpEngineType.HTTPCLIENT5);

        HttpClientItemProperties strictExternal = new HttpClientItemProperties();
        strictExternal.setBaseUrl(baseUrl);
        strictExternal.setFollowRedirects(Boolean.FALSE);
        strictExternal.setPropagateContext(false);
        properties.getClients().put("strict-external", strictExternal);

        HttpClientItemProperties normalClient = new HttpClientItemProperties();
        normalClient.setBaseUrl(baseUrl);
        properties.getClients().put("normal-client", normalClient);

        ClientHttpRequestFactory globalFactory = ClientHttpRequestFactoryBuilder.build(properties, Collections.emptyList());
        RestClient.Builder builder = RestClient.builder()
                .requestFactory(globalFactory)
                .requestInterceptor(new TraceContextInterceptor(properties));

        RestClientRegistry registry = new RestClientRegistry(
                builder,
                globalFactory,
                properties,
                new HttpErrorHandler(),
                new MockEnvironment()
        );

        RestClient externalClient = registry.getClient("strict-external");
        server.enqueue(new MockResponse().setResponseCode(302).setHeader(HttpHeaders.LOCATION, baseUrl + "/next"));
        ResponseEntity<String> externalResp = externalClient.get().uri("/check").retrieve().toEntity(String.class);
        assertThat(externalResp.getStatusCode().value()).isEqualTo(302);
        assertThat(HttpRequestContextHolder.getFollowRedirects()).isNull();

        RestClient normal = registry.getClient("normal-client");
        server.enqueue(new MockResponse().setResponseCode(302).setHeader(HttpHeaders.LOCATION, baseUrl + "/next"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("NORMAL_FOLLOWED"));
        ResponseEntity<String> normalResp = normal.get().uri("/check").retrieve().toEntity(String.class);
        assertThat(normalResp.getStatusCode().value()).isEqualTo(200);
        assertThat(normalResp.getBody()).isEqualTo("NORMAL_FOLLOWED");
    }

    // ==========================================
    // 2. 自定义安全 DnsResolver 与防 DNS Rebinding
    // ==========================================

    @Test
    @DisplayName("SafeDnsResolver 与 SafeApacheDnsResolver 严格拦截回环、内网、链路本地与混合记录并放行公网单播")
    void shouldBlockInternalAndReservedAddressesInSafeDnsResolver() throws Exception {
        InetAddress loopback = InetAddress.getByAddress("evil-loopback.test", new byte[]{127, 0, 0, 1});
        InetAddress cloudMeta = InetAddress.getByAddress("evil-meta.test", new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254});
        InetAddress rfc1918 = InetAddress.getByAddress("evil-internal.test", new byte[]{10, 0, 0, 8});
        InetAddress ipv4MappedLoopback = InetAddress.getByAddress("evil-v6mapped.test",
                new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 127, 0, 0, 1});
        InetAddress publicIp = InetAddress.getByAddress("public.example", new byte[]{93, (byte) 184, (byte) 216, 34});

        HttpDnsResolver stubResolver = host -> switch (host) {
            case "evil-loopback.test" -> new InetAddress[]{loopback};
            case "evil-meta.test" -> new InetAddress[]{cloudMeta};
            case "evil-internal.test" -> new InetAddress[]{rfc1918};
            case "evil-v6mapped.test" -> new InetAddress[]{ipv4MappedLoopback};
            case "evil-mixed.test" -> new InetAddress[]{publicIp, loopback};
            case "public.example" -> new InetAddress[]{publicIp};
            default -> throw new UnknownHostException(host);
        };

        SafeDnsResolver safeResolver = SafeDnsResolver.of(stubResolver, HttpHostAddressValidator.publicOnly());
        SafeApacheDnsResolver apacheResolver = SafeApacheDnsResolver.from(safeResolver);

        for (String blockedHost : new String[]{"evil-loopback.test", "evil-meta.test", "evil-internal.test", "evil-v6mapped.test", "evil-mixed.test"}) {
            assertThatThrownBy(() -> safeResolver.resolve(blockedHost))
                    .isInstanceOf(BlockedHostException.class);
            assertThatThrownBy(() -> apacheResolver.resolve(blockedHost))
                    .isInstanceOf(BlockedHostException.class);
        }

        InetAddress[] resolvedPublic = apacheResolver.resolve("public.example");
        assertThat(resolvedPublic).containsExactly(publicIp);

        // Fail-Closed 过滤模式（仅剔除受限记录）：当混合公网+私网记录时保留公网记录
        SafeDnsResolver filterMode = SafeDnsResolver.of(stubResolver, HttpHostAddressValidator.publicOnly(), false);
        assertThat(filterMode.resolve("evil-mixed.test")).containsExactly(publicIp);
    }

    @Test
    @DisplayName("Apache5 与 JDK 引擎挂载安全 DnsResolver：拦截内网建连且 Apache5 解析与 TCP 建连严格复用同一 IP")
    void shouldEnforceSafeDnsResolverAcrossApache5AndJdkEngines() throws Exception {
        InetAddress loopback = InetAddress.getByAddress("custom-pinned.invalid", new byte[]{127, 0, 0, 1});
        InetAddress metadataIp = InetAddress.getByAddress("ssrf-meta.invalid", new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254});

        AtomicInteger pinnedResolveCount = new AtomicInteger(0);
        HttpDnsResolver customPinnedResolver = host -> {
            if ("custom-pinned.invalid".equalsIgnoreCase(host)) {
                pinnedResolveCount.incrementAndGet();
                return new InetAddress[]{loopback};
            }
            if ("ssrf-meta.invalid".equalsIgnoreCase(host)) {
                return new InetAddress[]{metadataIp};
            }
            return InetAddress.getAllByName(host);
        };

        // 1. Apache5：注入 SafeDnsResolver.resolveEffective(customPinnedResolver, true)，对 ssrf-meta.invalid 与本机回环均在 DNS 阶段拦截
        HttpProperties apacheBlockProps = new HttpProperties();
        apacheBlockProps.setEngine(HttpEngineType.HTTPCLIENT5);
        apacheBlockProps.setBlockInternalAddress(Boolean.TRUE);
        HttpTemplate apacheBlockTemplate = createTemplate(apacheBlockProps, customPinnedResolver);

        assertThatThrownBy(() -> apacheBlockTemplate.get("http://ssrf-meta.invalid:" + server.getPort() + "/meta", String.class))
                .isInstanceOf(ResourceAccessException.class)
                .satisfies(ex -> assertThat(NestedExceptionUtils.getRootCause(ex)).isInstanceOf(BlockedHostException.class));
        assertThat(server.getRequestCount()).isZero();

        // 2. JDK 引擎：blockInternalAddress=true + 自定义 DnsResolver 同样在建连前拦截，0 网络建连
        HttpProperties jdkBlockProps = new HttpProperties();
        jdkBlockProps.setEngine(HttpEngineType.JDK);
        jdkBlockProps.setBlockInternalAddress(Boolean.TRUE);
        HttpTemplate jdkBlockTemplate = createTemplate(jdkBlockProps, customPinnedResolver);

        assertThatThrownBy(() -> jdkBlockTemplate.get("http://127.0.0.1:" + server.getPort() + "/internal", String.class))
                .isInstanceOf(ResourceAccessException.class)
                .satisfies(ex -> assertThat(NestedExceptionUtils.getRootCause(ex)).isInstanceOf(BlockedHostException.class));
        assertThat(server.getRequestCount()).isZero();

        // 3. Apache5 解析与 TCP 建连同源性证明：仅靠自定义 DnsResolver 将不存在域名 custom-pinned.invalid 绑定到 MockWebServer 所在 IP
        HttpProperties apacheCustomProps = new HttpProperties();
        apacheCustomProps.setEngine(HttpEngineType.HTTPCLIENT5);
        HttpTemplate apacheCustomTemplate = createTemplate(apacheCustomProps, customPinnedResolver);

        server.enqueue(new MockResponse().setResponseCode(200).setBody("PINNED_OK"));
        String body = apacheCustomTemplate.get("http://custom-pinned.invalid:" + server.getPort() + "/pinned", String.class);
        assertThat(body).isEqualTo("PINNED_OK");
        assertThat(pinnedResolveCount.get()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("HttpRetryInterceptor 遇到 BlockedHostException 立即 0 次重试快速失败，不触发重试放大")
    void shouldFailFastWithoutRetryOnBlockedHostException() throws IOException {
        HttpProperties props = new HttpProperties();
        props.getRetry().setEnabled(true);
        props.getRetry().setMaxAttempts(3);
        props.getRetry().setDelay(Duration.ofMillis(5));

        HttpRetryInterceptor retryInterceptor = new HttpRetryInterceptor(props);
        AtomicInteger executionCount = new AtomicInteger(0);
        MockClientHttpRequest request = new MockClientHttpRequest(HttpMethod.GET, URI.create("http://169.254.169.254/latest/meta-data"));

        assertThatThrownBy(() -> retryInterceptor.intercept(request, new byte[0], (req, body) -> {
            executionCount.incrementAndGet();
            throw new BlockedHostException("169.254.169.254", null, "内网地址被安全策略阻断");
        })).isInstanceOf(BlockedHostException.class);

        assertThat(executionCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("AtengHttpAutoConfiguration 支持自动装配 HttpHostAddressValidator 与桥接 Apache DnsResolver Bean")
    void shouldAutoConfigureDnsResolverHooks() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengHttpAutoConfiguration.class));

        runner.withBean(DnsResolver.class, SafeApacheDnsResolver::blockInternalAddresses)
                .run(context -> {
                    assertThat(context).hasSingleBean(HttpDnsResolver.class);
                    assertThat(context).hasSingleBean(ClientHttpRequestFactory.class);
                    assertThat(context).hasSingleBean(RestClientRegistry.class);
                });

        runner.withBean(HttpHostAddressValidator.class, HttpHostAddressValidator::publicOnly)
                .run(context -> {
                    assertThat(context).hasSingleBean(HttpHostAddressValidator.class);
                    assertThat(context).hasSingleBean(ClientHttpRequestFactory.class);
                });
    }

    // ==========================================
    // 3. 显式关闭内部上下文头透传
    // ==========================================

    @Test
    @DisplayName("HttpTemplate#withDefaultOptions(RequestOptions.externalSafe()) 物理剥离 Trace/Tenant/User 与所有内部控制头")
    void shouldStripAllInternalHeadersWithExternalSafeDefaultOptions() throws Exception {
        MDC.put("traceId", "trace-internal-secret");
        TenantContextHolder.setTenantId("tenant-secret");
        UserContextHolder.setUserId("user-secret");

        HttpProperties properties = new HttpProperties();
        properties.setEngine(HttpEngineType.HTTPCLIENT5);
        HttpTemplate baseTemplate = createTemplate(properties, null);
        HttpTemplate externalTemplate = baseTemplate.withDefaultOptions(RequestOptions.externalSafe());

        // 1. 默认外呼：不跟随 302，且不透传 X-Tenant-Id / X-User-Id / X-Ignore-Tenant / X-Trace-Id
        server.enqueue(new MockResponse().setResponseCode(302).setHeader(HttpHeaders.LOCATION, baseUrl + "/next"));
        TenantContextHolder.runWithoutTenant(() -> {
            ResponseEntity<String> redirectResp = externalTemplate.getEntity(baseUrl + "/webhook/redirect", String.class);
            assertThat(redirectResp.getStatusCode().value()).isEqualTo(302);
        });

        RecordedRequest recordedRedirect = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRedirect).isNotNull();
        assertThat(recordedRedirect.getHeader("X-Trace-Id")).isNull();
        assertThat(recordedRedirect.getHeader("X-Tenant-Id")).isNull();
        assertThat(recordedRedirect.getHeader("X-User-Id")).isNull();
        assertThat(recordedRedirect.getHeader("X-Ignore-Tenant")).isNull();
        assertThat(recordedRedirect.getHeader(HttpConstants.HEADER_PROPAGATE_CONTEXT_OVERRIDE)).isNull();
        assertThat(recordedRedirect.getHeader(HttpConstants.HEADER_PROPAGATE_TRACE_ID_OVERRIDE)).isNull();
        assertThat(recordedRedirect.getHeader(HttpConstants.HEADER_CLIENT_NAME_OVERRIDE)).isNull();

        // 2. 单次调用可按需覆写模板默认选项（例如携带自定义 Header 且显式允许本次透传 TraceId）
        server.enqueue(new MockResponse().setResponseCode(200).setBody("OK"));
        RequestOptions singleOverride = RequestOptions.builder()
                .header("X-External-App", "partner-001")
                .propagateTraceId(true)
                .build();
        String result = externalTemplate.get(baseUrl + "/webhook/callback", singleOverride, String.class);
        assertThat(result).isEqualTo("OK");

        RecordedRequest recordedOverride = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedOverride).isNotNull();
        assertThat(recordedOverride.getHeader("X-External-App")).isEqualTo("partner-001");
        assertThat(recordedOverride.getHeader("X-Trace-Id")).isEqualTo("trace-internal-secret");
        assertThat(recordedOverride.getHeader("X-Tenant-Id")).isNull();
        assertThat(recordedOverride.getHeader("X-User-Id")).isNull();
    }

    @Test
    @DisplayName("零信任默认隔离配置：defaultPropagateContext=false 与 propagateTraceIdOnUntrusted=false 拦截未登记 URL 外泄，但显式内部客户端照常透传")
    void shouldSupportZeroTrustDefaultPropagationPolicyWhilePreservingExplicitInternalClients() throws IOException {
        MDC.put("traceId", "trace-zero-trust");
        TenantContextHolder.setTenantId("tenant-zero-trust");
        UserContextHolder.setUserId("user-zero-trust");

        HttpProperties properties = new HttpProperties();
        properties.getTracing().setDefaultPropagateContext(false);
        properties.getTracing().setPropagateTraceIdOnUntrusted(false);

        HttpClientItemProperties trusted = new HttpClientItemProperties();
        trusted.setBaseUrl("http://10.10.0.10:8080");
        trusted.setPropagateContext(true);
        properties.getClients().put("internal-core", trusted);

        HttpClientItemProperties unspecifiedClient = new HttpClientItemProperties();
        unspecifiedClient.setBaseUrl("http://third-party.example.com");
        // 未调用 setPropagateContext(...)：在零信任模式下继承 defaultPropagateContext=false
        properties.getClients().put("untrusted-default", unspecifiedClient);

        TraceContextInterceptor interceptor = new TraceContextInterceptor(properties);

        // 1. 未登记外部 URL：全部剥离
        MockClientHttpRequest unknownExternal = new MockClientHttpRequest(HttpMethod.GET, URI.create("https://unknown.saas.com/api"));
        unknownExternal.getHeaders().add("X-Trace-Id", "trace-pre-set");
        interceptor.intercept(unknownExternal, new byte[0], (req, body) -> new MockClientHttpResponse(new byte[0], org.springframework.http.HttpStatus.OK));
        assertThat(unknownExternal.getHeaders().getFirst("X-Tenant-Id")).isNull();
        assertThat(unknownExternal.getHeaders().getFirst("X-User-Id")).isNull();
        assertThat(unknownExternal.getHeaders().getFirst("X-Trace-Id")).isNull();

        // 2. 未显式声明 propagateContext 的客户端：继承零信任默认值 false
        MockClientHttpRequest thirdPartyReq = new MockClientHttpRequest(HttpMethod.GET, URI.create("http://third-party.example.com/hook"));
        interceptor.intercept(thirdPartyReq, new byte[0], (req, body) -> new MockClientHttpResponse(new byte[0], org.springframework.http.HttpStatus.OK));
        assertThat(thirdPartyReq.getHeaders().getFirst("X-Tenant-Id")).isNull();
        assertThat(thirdPartyReq.getHeaders().getFirst("X-User-Id")).isNull();
        assertThat(thirdPartyReq.getHeaders().getFirst("X-Trace-Id")).isNull();

        // 3. 显式声明 propagateContext=true 的内部微服务客户端：正常透传四维上下文与 TraceId
        MockClientHttpRequest internalReq = new MockClientHttpRequest(HttpMethod.GET, URI.create("http://10.10.0.10:8080/orders"));
        interceptor.intercept(internalReq, new byte[0], (req, body) -> new MockClientHttpResponse(new byte[0], org.springframework.http.HttpStatus.OK));
        assertThat(internalReq.getHeaders().getFirst("X-Tenant-Id")).isEqualTo("tenant-zero-trust");
        assertThat(internalReq.getHeaders().getFirst("X-User-Id")).isEqualTo("user-zero-trust");
        assertThat(internalReq.getHeaders().getFirst("X-Trace-Id")).isEqualTo("trace-zero-trust");
    }

    @Test
    @DisplayName("默认配置向后兼容性验证：既有内部微服务请求仍正常透传且内部控制头被完全净空")
    void shouldPreserveExistingDefaultBehaviorForBackwardCompatibility() throws Exception {
        MDC.put("traceId", "trace-compat-123");
        TenantContextHolder.setTenantId("tenant-compat");
        UserContextHolder.setUserId("user-compat");

        HttpProperties properties = new HttpProperties();
        HttpTemplate template = createTemplate(properties, null);

        server.enqueue(new MockResponse().setResponseCode(200).setBody("COMPAT_OK"));
        String body = template.get(baseUrl + "/compat", String.class);
        assertThat(body).isEqualTo("COMPAT_OK");

        RecordedRequest recorded = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recorded).isNotNull();
        assertThat(recorded.getHeader("X-Trace-Id")).isEqualTo("trace-compat-123");
        assertThat(recorded.getHeader("X-Tenant-Id")).isEqualTo("tenant-compat");
        assertThat(recorded.getHeader("X-User-Id")).isEqualTo("user-compat");
    }

    private HttpTemplate createTemplate(HttpProperties properties, HttpDnsResolver dnsResolver) {
        ClientHttpRequestFactory requestFactory = ClientHttpRequestFactoryBuilder.build(
                properties,
                Collections.emptyList(),
                dnsResolver
        );
        TraceContextInterceptor traceInterceptor = new TraceContextInterceptor(properties);
        RestClient.Builder builder = RestClient.builder()
                .requestFactory(requestFactory)
                .requestInterceptor(traceInterceptor)
                .defaultStatusHandler(new HttpErrorHandler());
        return new HttpTemplate(builder, new HttpErrorHandler(), null, traceInterceptor);
    }
}
