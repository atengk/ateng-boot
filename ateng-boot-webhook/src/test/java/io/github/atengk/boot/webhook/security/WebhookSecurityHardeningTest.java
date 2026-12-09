package io.github.atengk.boot.webhook.security;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.github.atengk.boot.webhook.model.WebhookEndpoint;
import io.github.atengk.boot.webhook.model.WebhookEventEnvelope;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import io.github.atengk.boot.webhook.spi.WebhookHttpClientCustomizer;
import io.github.atengk.boot.webhook.template.WebhookTemplate;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Webhook 全链路 SSRF 硬防线、原子 IP Pinning、流式响应截断与代理治理对抗单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class WebhookSecurityHardeningTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-09T11:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC);

    private MockWebServer server;
    private final List<WebhookHttpTransport> transportsToClose = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start(InetAddress.getLoopbackAddress(), 0);
    }

    @AfterEach
    void tearDown() throws IOException {
        for (WebhookHttpTransport transport : transportsToClose) {
            try {
                transport.close();
            } catch (IOException ignored) {
            }
        }
        transportsToClose.clear();
        if (server != null) {
            server.shutdown();
            server = null;
        }
    }

    @Test
    @DisplayName("默认策略阻断明文 HTTP、URL userinfo 与非白名单端口且服务端零请求")
    void shouldBlockHttpUserinfoAndDisallowedPortsByDefault() {
        WebhookProperties props = defaultTestProperties();
        WebhookTemplate template = createTemplate(props, WebhookDnsResolver.systemDefault(), List.of());
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("order.created", "ok");

        // 1. 默认阻断明文 http://
        WebhookEndpoint plainHttp = WebhookEndpoint.of(
                "http://hooks.partner.example:" + server.getPort() + "/hook", "whsec_sec_1");
        WebhookDeliveryResult httpResult = template.deliver(plainHttp, envelope);
        assertThat(httpResult.isDeadLetter()).isTrue();
        assertThat(httpResult.isRetryable()).isFalse();
        assertThat(httpResult.getFailureCategory()).isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);
        assertThatThrownBy(() -> template.deliverOrThrow(plainHttp, envelope))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.SSRF_BLOCKED.getCode()));

        // 2. 默认阻断携带 userinfo 凭据的 URL
        WebhookEndpoint userinfoEndpoint = WebhookEndpoint.of(
                "https://user:pass@hooks.partner.example/hook", "whsec_sec_2");
        WebhookDeliveryResult userinfoResult = template.deliver(userinfoEndpoint, envelope);
        assertThat(userinfoResult.getFailureCategory()).isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);

        // 3. 限制允许端口时阻断非白名单端口
        WebhookProperties portProps = defaultTestProperties();
        portProps.getSecurity().setAllowedPorts(List.of(443));
        WebhookTemplate portTemplate = createTemplate(portProps, WebhookDnsResolver.systemDefault(), List.of());
        WebhookEndpoint customPortEndpoint = WebhookEndpoint.of("https://hooks.partner.example:8443/hook", "whsec_sec_3");
        WebhookDeliveryResult portResult = portTemplate.deliver(customPortEndpoint, envelope);
        assertThat(portResult.getFailureCategory()).isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);

        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    @DisplayName("三类正交主机列表隔离：httpAllowedHosts 不豁免私网，allowedHosts 防后缀撞名")
    void shouldEnforceOrthogonalHostListsWithoutBypassingPrivateIpBlocking() {
        WebhookProperties props = defaultTestProperties();
        props.getSecurity().setAllowedHosts(List.of(".partner.example", "exact.partner.io"));
        props.getSecurity().setHttpAllowedHosts(List.of("hooks.partner.example", "127.0.0.1"));
        props.getSecurity().setPrivateAddressAllowedHosts(List.of("exact.partner.io"));

        WebhookDnsResolver loopbackDns = host -> new InetAddress[]{InetAddress.getLoopbackAddress()};
        WebhookTemplate template = createTemplate(props, loopbackDns, List.of());
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("ping", "ok");

        // 1. evilexample / evilpartner.example 不得误匹配 .partner.example
        WebhookEndpoint lookalike = WebhookEndpoint.of("https://evilpartner.example/hook", "whsec_lookalike");
        assertThat(template.deliver(lookalike, envelope).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);

        // 2. 127.0.0.1 虽在 httpAllowedHosts 中但不在 allowedHosts 与 privateAddressAllowedHosts 中，仍被拦截
        WebhookEndpoint loopback = WebhookEndpoint.of("http://127.0.0.1:" + server.getPort() + "/hook", "whsec_lb");
        assertThat(template.deliver(loopback, envelope).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);

        // 3. hooks.partner.example 命中 allowedHosts 与 httpAllowedHosts，但仍受私网 DNS 阻断
        WebhookEndpoint httpOnly = WebhookEndpoint.of(
                "http://hooks.partner.example:" + server.getPort() + "/hook", "whsec_http_only");
        assertThat(template.deliver(httpOnly, envelope).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);

        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    @DisplayName("离线 DNS 阻断矩阵：拦截全部内网/云元数据/CGNAT/ULA/IPv4-mapped 与混合记录")
    void shouldBlockAllReservedIpVariantsAndMixedDnsRecords() throws Exception {
        byte[][] dangerousRecords = {
                new byte[]{127, 0, 0, 1},
                new byte[]{10, 0, 0, 1},
                new byte[]{(byte) 172, 16, 0, 1},
                new byte[]{(byte) 192, (byte) 168, 1, 1},
                new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254},
                new byte[]{100, 64, 0, 1},
                new byte[]{100, 100, 100, (byte) 200},
                InetAddress.getByName("::1").getAddress(),
                InetAddress.getByName("fc00::1").getAddress(),
                InetAddress.getByName("::ffff:127.0.0.1").getAddress(),
                InetAddress.getByName("::ffff:169.254.169.254").getAddress()
        };

        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("dns.matrix", "ok");
        for (byte[] rawIp : dangerousRecords) {
            WebhookProperties props = defaultTestProperties();
            WebhookDnsResolver singleDangerDns = host -> new InetAddress[]{InetAddress.getByAddress(host, rawIp)};
            WebhookTemplate template = createTemplate(props, singleDangerDns, List.of());

            WebhookEndpoint ep = WebhookEndpoint.of("https://tenant-hook.example.com/cb", "whsec_dns");
            WebhookDeliveryResult result = template.deliver(ep, envelope);
            assertThat(result.getStatus()).isEqualTo(WebhookDeliveryStatus.DEAD_LETTERED);
            assertThat(result.getFailureCategory()).isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);
        }

        // 公网 IP 与私网 IP 混排的多记录响应必须整批拦截（Fail-Closed）
        WebhookProperties props = defaultTestProperties();
        WebhookDnsResolver mixedDns = host -> new InetAddress[]{
                InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34}),
                InetAddress.getByAddress(host, new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254})
        };
        WebhookTemplate mixedTemplate = createTemplate(props, mixedDns, List.of());
        WebhookEndpoint mixedEp = WebhookEndpoint.of("https://dual-a.example.com/cb", "whsec_mixed");
        assertThat(mixedTemplate.deliver(mixedEp, envelope).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);

        // 字面量十进制/十六进制/八进制与 IPv4-mapped IPv6 零 DNS 预检拦截
        WebhookEndpoint decimalIp = WebhookEndpoint.of("https://2130706433/cb", "whsec_lit");
        WebhookEndpoint mappedV6 = WebhookEndpoint.of("https://[::ffff:169.254.169.254]/cb", "whsec_lit");
        assertThat(mixedTemplate.deliver(decimalIp, envelope).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);
        assertThat(mixedTemplate.deliver(mappedV6, envelope).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);
    }

    @Test
    @DisplayName("DNS Rebinding 防御与原子 IP Pinning：建连切内网拦截且单次投递仅解析一次")
    void shouldPreventDnsRebindingAndPinResolvedIpOnDelivery() {
        AtomicInteger dnsCalls = new AtomicInteger(0);
        // 首次 validateEndpoint 解析返回公网 IP，第二次投递期模拟 DNS Rebinding 切换为 127.0.0.1
        WebhookDnsResolver rebindingDns = host -> {
            if (dnsCalls.incrementAndGet() == 1) {
                return new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
            }
            return new InetAddress[]{InetAddress.getLoopbackAddress()};
        };

        WebhookProperties props = defaultTestProperties();
        props.getSecurity().setHttpAllowedHosts(List.of("rebind-hook.example.com"));
        WebhookTemplate template = createTemplate(props, rebindingDns, List.of());

        WebhookEndpoint ep = WebhookEndpoint.of(
                "http://rebind-hook.example.com:" + server.getPort() + "/hook", "whsec_rebind");

        // 1. 端点保存期首次预检通过
        template.validateEndpoint(ep);
        assertThat(dnsCalls.get()).isEqualTo(1);

        // 2. 投递期 DNS 切换为内网地址，被底层连接器原子拦截，服务端收到 0 次请求
        WebhookDeliveryResult rebindResult = template.deliver(ep, WebhookEventEnvelope.of("rebind.test", "ok"));
        assertThat(dnsCalls.get()).isEqualTo(2);
        assertThat(rebindResult.isDeadLetter()).isTrue();
        assertThat(rebindResult.getFailureCategory()).isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);
        assertThat(server.getRequestCount()).isZero();

        // 3. 当明确允许受控本地测试主机时，单次投递仅解析 1 次 DNS 并回填 resolvedIp
        AtomicInteger singleResolveCount = new AtomicInteger(0);
        WebhookDnsResolver pinningDns = host -> {
            singleResolveCount.incrementAndGet();
            return new InetAddress[]{InetAddress.getLoopbackAddress()};
        };
        WebhookProperties pinningProps = defaultTestProperties();
        pinningProps.getSecurity().setHttpAllowedHosts(List.of("hooks.pinning.local"));
        pinningProps.getSecurity().setPrivateAddressAllowedHosts(List.of("hooks.pinning.local"));
        WebhookTemplate pinningTemplate = createTemplate(pinningProps, pinningDns, List.of());

        server.enqueue(new MockResponse().setResponseCode(200).setBody("pinned-ok"));
        WebhookEndpoint pinEndpoint = WebhookEndpoint.of(
                "http://hooks.pinning.local:" + server.getPort() + "/hook", "whsec_pin");
        WebhookDeliveryResult pinned = pinningTemplate.deliver(pinEndpoint, WebhookEventEnvelope.of("pin.ok", "1"));
        assertThat(pinned.isSuccess()).isTrue();
        assertThat(pinned.getResolvedIp()).isEqualTo("127.0.0.1");
        assertThat(singleResolveCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("validateEndpoint 前置校验：拦截非法配置与私有解析并在合法公网端点放行")
    void shouldValidateEndpointBeforeSavingSubscription() {
        WebhookDnsResolver publicDns = host ->
                new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
        WebhookTemplate template = createTemplate(defaultTestProperties(), publicDns, List.of());

        template.validateEndpoint(WebhookEndpoint.of("https://hooks.valid.example/cb", "whsec_valid"));

        assertThatThrownBy(() -> template.validateEndpoint(WebhookEndpoint.of("http://hooks.valid.example/cb", "whsec_1")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.SSRF_BLOCKED.getCode()));

        assertThatThrownBy(() -> template.validateEndpoint(WebhookEndpoint.unsigned("https://hooks.valid.example/cb")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.SECRET_INVALID.getCode()));

        WebhookDnsResolver privateDns = host -> new InetAddress[]{InetAddress.getLoopbackAddress()};
        WebhookTemplate privateCheckTemplate = createTemplate(defaultTestProperties(), privateDns, List.of());
        assertThatThrownBy(() -> privateCheckTemplate.validateEndpoint(
                WebhookEndpoint.of("https://internal-alias.example.com/cb", "whsec_2")))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode())
                        .isEqualTo(WebhookResultCode.SSRF_BLOCKED.getCode()));
    }

    @Test
    @DisplayName("响应体流式上限截断中止与二进制响应安全省略")
    void shouldTruncateAndAbortOversizedResponseAndOmitBinaryResponse() {
        WebhookProperties props = defaultTestProperties();
        props.getSecurity().setHttpAllowedHosts(List.of("127.0.0.1"));
        props.getSecurity().setPrivateAddressAllowedHosts(List.of("127.0.0.1"));
        props.getSecurity().setMaxResponseBytes(DataSize.ofKilobytes(16));

        WebhookTemplate template = createTemplate(props, WebhookDnsResolver.systemDefault(), List.of());
        WebhookEndpoint endpoint = WebhookEndpoint.of(
                "http://127.0.0.1:" + server.getPort() + "/large", "whsec_stream");
        WebhookEventEnvelope<String> envelope = WebhookEventEnvelope.of("stream.test", "ok");

        // 1. 远端返回 256KB 大响应体，触达 16KB 即截断中止
        String bigBody = "A".repeat(256 * 1024);
        server.enqueue(new MockResponse().setResponseCode(200).setBody(bigBody));
        WebhookDeliveryResult truncatedResult = template.deliver(endpoint, envelope);
        assertThat(truncatedResult.isSuccess()).isTrue();
        assertThat(truncatedResult.isResponseTruncated()).isTrue();
        assertThat(truncatedResult.getResponseBodySnippet()).endsWith("... [truncated]");
        assertThat(truncatedResult.getResponseBodySnippet().getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(16 * 1024 + 32);

        // 2. 远端返回二进制流，省略原文输出
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/octet-stream")
                .setBody("binary-bytes-content"));
        WebhookDeliveryResult binaryResult = template.deliver(endpoint, envelope);
        assertThat(binaryResult.isSuccess()).isTrue();
        assertThat(binaryResult.isResponseTruncated()).isFalse();
        assertThat(binaryResult.getResponseBodySnippet()).isEqualTo("[binary content omitted]");
    }

    @Test
    @DisplayName("出口正向代理与 HttpClientCustomizer SPI：代理主机会话放行而非法目标仍拦截")
    void shouldSupportOutboundProxyAndCustomizerWhileStillBlockingUnsafeTargets() throws Exception {
        WebhookProperties props = defaultTestProperties();
        props.getSecurity().setHttpAllowedHosts(List.of("hooks.public-partner.example"));
        props.getProxy().setEnabled(true);
        props.getProxy().setHost("127.0.0.1");
        props.getProxy().setPort(server.getPort());
        props.getProxy().setUsername("proxy-user");
        props.getProxy().setPassword("proxy-secret");

        AtomicBoolean customizerInvoked = new AtomicBoolean(false);
        WebhookHttpClientCustomizer customizer = (clientBuilder, cmBuilder) -> customizerInvoked.set(true);
        WebhookTemplate template = createTemplate(props, WebhookDnsResolver.systemDefault(), List.of(customizer));
        assertThat(customizerInvoked.get()).isTrue();

        // 验证 ProxyProperties.toString 不泄漏代理密码
        assertThat(props.getProxy().toString()).doesNotContain("proxy-secret");

        // 1. 合规目标经由本地测试代理发送，按 RFC 7235 响应 407 Proxy-Authenticate 质询后附带 Proxy-Authorization 重发通过
        server.enqueue(new MockResponse()
                .setResponseCode(407)
                .addHeader("Proxy-Authenticate", "Basic realm=\"ateng-proxy\""));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("proxied-ok"));
        WebhookEndpoint allowedTarget = WebhookEndpoint.of("http://hooks.public-partner.example/callback", "whsec_proxy");
        WebhookDeliveryResult result = template.deliver(allowedTarget, WebhookEventEnvelope.of("proxy.ok", "1"));
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getResponseBodySnippet()).isEqualTo("proxied-ok");

        RecordedRequest challengeRequest = server.takeRequest(2, TimeUnit.SECONDS);
        RecordedRequest authenticatedRequest = server.takeRequest(2, TimeUnit.SECONDS);
        assertThat(challengeRequest).isNotNull();
        assertThat(authenticatedRequest).isNotNull();
        assertThat(authenticatedRequest.getHeader("Proxy-Authorization")).startsWith("Basic ");

        // 2. 即使开启正向代理，字面量私网云元数据与 userinfo 目标依然被前置阻断
        int countBefore = server.getRequestCount();
        assertThat(template.deliver(
                WebhookEndpoint.of("https://169.254.169.254/latest/meta-data/", "whsec_1"),
                WebhookEventEnvelope.of("proxy.ssrf", "1")).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);
        assertThat(template.deliver(
                WebhookEndpoint.of("https://u:p@hooks.public-partner.example/callback", "whsec_2"),
                WebhookEventEnvelope.of("proxy.userinfo", "1")).getFailureCategory())
                .isEqualTo(WebhookFailureCategory.SECURITY_BLOCKED);
        assertThat(server.getRequestCount()).isEqualTo(countBefore);
    }

    private WebhookProperties defaultTestProperties() {
        WebhookProperties props = new WebhookProperties();
        props.getPool().setConnectTimeout(Duration.ofSeconds(1));
        props.getPool().setReadTimeout(Duration.ofSeconds(2));
        props.getPool().setMaxReadTimeout(Duration.ofSeconds(5));
        return props;
    }

    private WebhookTemplate createTemplate(WebhookProperties props,
                                           WebhookDnsResolver dnsResolver,
                                           List<WebhookHttpClientCustomizer> customizers) {
        WebhookSecurityPolicy policy = new WebhookSecurityPolicy(props);
        WebhookSafeApacheDnsResolver safeDnsResolver =
                new WebhookSafeApacheDnsResolver(dnsResolver, WebhookHostAddressValidator.publicOnly(), policy);
        WebhookHttpTransport transport = new WebhookHttpTransport(props, safeDnsResolver, customizers);
        transportsToClose.add(transport);
        return new WebhookTemplate(
                props,
                new WebhookJsonSerializer(),
                new WebhookSigner(FIXED_CLOCK),
                transport,
                policy,
                safeDnsResolver,
                FIXED_CLOCK
        );
    }
}
