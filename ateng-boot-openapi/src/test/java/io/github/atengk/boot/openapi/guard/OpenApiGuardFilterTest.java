package io.github.atengk.boot.openapi.guard;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.openapi.properties.GuardMode;
import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * OpenAPI 生产安全守卫过滤器单元测试
 *
 * @author Ateng
 * @since 2026-10-22
 */
@DisplayName("OpenApiGuardFilter 生产安全守卫过滤器单元测试")
class OpenApiGuardFilterTest {

    private OpenApiProperties properties;
    private OpenApiGuardFilter filter;
    private FilterChain filterChain;

    @BeforeEach
    void setUp() {
        properties = new OpenApiProperties();
        filter = new OpenApiGuardFilter(properties);
        filterChain = mock(FilterChain.class);
    }

    @AfterEach
    void tearDownSaTokenState() {
        if (SaManager.stpLogicMap != null) {
            SaManager.stpLogicMap.remove("admin");
            SaManager.stpLogicMap.remove("member");
            SaManager.stpLogicMap.remove("lazyAdmin");
            SaManager.stpLogicMap.remove("unregistered");
        }
        SaManager.setConfig(new SaTokenConfig());
        SaManager.setStpInterface(new cn.dev33.satoken.stp.StpInterfaceDefaultImpl());
    }

    @Test
    @DisplayName("非 OpenAPI 业务端点（如 /api/users）直接放行")
    void testNonOpenApiPathPassThrough() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/users");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("生产环境 enabled=false 物理切断：拦截所有文档与元数据并响应 404")
    void testPhysicalCutOffWhenDisabled() throws ServletException, IOException {
        properties.setEnabled(false);

        String[] testPaths = {
                "/swagger-ui/index.html",
                "/swagger-ui.html",
                "/docs",
                "/doc",
                "/doc.html",
                "/v3/api-docs",
                "/v3/api-docs/swagger-config",
                "/v3/api-docs/admin"
        };

        for (String path : testPaths) {
            FilterChain chain = mock(FilterChain.class);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, chain);

            verify(chain, never()).doFilter(any(), any());
            assertThat(response.getStatus())
                    .as("Path [%s] should be blocked with 404 when disabled", path)
                    .isEqualTo(404);
        }
    }

    @Test
    @DisplayName("多重斜杠路径混淆防卫（如 //swagger-ui//index.html）依然被精确拦截")
    void testPathNormalizationDefense() throws ServletException, IOException {
        properties.setEnabled(false);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "//swagger-ui//index.html");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("静态资源白名单放行：CSS、JS、WebJars、图标在守卫模式下免密放行")
    void testStaticResourcePassThroughUnderGuardMode() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.BASIC);
        properties.getGuard().getBasic().setUsername("admin");
        properties.getGuard().getBasic().setPassword("secret");

        String[] staticPaths = {
                "/swagger-ui/swagger-ui.css",
                "/swagger-ui/swagger-ui-bundle.js",
                "/swagger-ui/favicon-32x32.png",
                "/webjars/swagger-ui/swagger-ui.css"
        };

        for (String path : staticPaths) {
            FilterChain chain = mock(FilterChain.class);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, chain);

            verify(chain, times(1)).doFilter(request, response);
            assertThat(response.getStatus()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("Basic Auth 守卫：未提供 Authorization 请求头时响应 401 并附带 WWW-Authenticate 响应头")
    void testBasicAuthChallengeWhenMissingCredentials() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.BASIC);
        properties.getGuard().getBasic().setUsername("admin");
        properties.getGuard().getBasic().setPassword("secret123");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo(OpenApiGuardFilter.BASIC_REALM_HEADER);
        assertThat(response.getContentAsString()).contains("401 Unauthorized");
    }

    @Test
    @DisplayName("Basic Auth 守卫：提供错误用户名或密码时响应 401 质询")
    void testBasicAuthFailedWithWrongCredentials() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.BASIC);
        properties.getGuard().getBasic().setUsername("admin");
        properties.getGuard().getBasic().setPassword("secret123");

        String wrongCreds = Base64.getEncoder().encodeToString("admin:wrongpass".getBytes(StandardCharsets.UTF_8));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.addHeader("Authorization", "Basic " + wrongCreds);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isEqualTo(OpenApiGuardFilter.BASIC_REALM_HEADER);
    }

    @Test
    @DisplayName("Basic Auth 守卫：提供正确凭据时成功放行")
    void testBasicAuthSuccessWithValidCredentials() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.BASIC);
        properties.getGuard().getBasic().setUsername("admin");
        properties.getGuard().getBasic().setPassword("secret123");

        String validCreds = Base64.getEncoder().encodeToString("admin:secret123".getBytes(StandardCharsets.UTF_8));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.addHeader("Authorization", "Basic " + validCreds);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Sa-Token 守卫：未登录时拦截并响应 401")
    void testSaTokenAuthUnauthenticatedRejected() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.SATOKEN);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("Sa-Token authentication");
    }

    @Test
    @DisplayName("Fail-Fast 防御：配置 guard.mode=BASIC 但未配置用户名或密码时启动抛出 IllegalStateException")
    void testBasicAuthFailFastWhenCredentialsNotConfigured() {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.BASIC);
        properties.getGuard().getBasic().setUsername(null);
        properties.getGuard().getBasic().setPassword(null);

        assertThatThrownBy(() -> filter.afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ateng.boot.openapi.guard.basic.username or password is not configured");
    }

    @Test
    @DisplayName("免密模式 GuardMode.NONE：文档和元数据端点直接放行")
    void testNoneModePassThrough() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.NONE);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("IP 白名单模式 GuardMode.IP_WHITELIST：白名单内 IP 放行")
    void testIpWhitelistModePassThrough() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("10.0.0.0/8");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.setRemoteAddr("10.2.3.4");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("IP 白名单模式 GuardMode.IP_WHITELIST：非白名单 IP 拦截并响应 403 Forbidden")
    void testIpWhitelistModeRejected() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("10.0.0.0/8");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.setRemoteAddr("192.168.1.100");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("rejected by IP whitelist");
    }

    @Test
    @DisplayName("正交 IP 白名单防火墙：启用白名单但处于 BASIC 模式时，非白名单请求直接阻断为 403，不进入 Basic 质询")
    void testOrthogonalIpWhitelistFirewallBlocksBeforeBasicAuth() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.BASIC);
        properties.getGuard().getBasic().setUsername("admin");
        properties.getGuard().getBasic().setPassword("secret123");
        properties.getGuard().getIpWhitelist().setEnabled(true);
        properties.getGuard().getIpWhitelist().getCidrs().add("192.168.1.0/24");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.setRemoteAddr("8.8.8.8");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("反向代理标头防伪造：未配置 trusted-header 时，客户端伪造的 X-Forwarded-For 被安全忽略")
    void testUntrustedHeaderIgnoredWhenTrustedHeaderNotConfigured() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("10.0.0.0/8");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.setRemoteAddr("203.0.113.1"); // 公网非白名单 IP
        request.addHeader("X-Forwarded-For", "10.0.0.1"); // 恶意伪造的内网白名单 IP
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("反向代理标头提取：显式配置 trusted-header 时，准确从代理链路中提取首个真实客户端 IP")
    void testTrustedHeaderExtractedWhenConfigured() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("10.0.0.0/8");
        properties.getGuard().getIpWhitelist().setTrustedHeader("X-Forwarded-For");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.setRemoteAddr("172.16.0.1"); // 反代节点 IP
        request.addHeader("X-Forwarded-For", "10.1.2.3, 172.16.0.1"); // 客户端真实 IP + 代理 IP
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("静态令牌模式 GuardMode.TOKEN：携带正确 X-Doc-Token 请求头放行")
    void testTokenModeSuccessWithValidHeader() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.TOKEN);
        properties.getGuard().getToken().setHeaderName("X-Doc-Token");
        properties.getGuard().getToken().setSecret("my-secret-token-123");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v3/api-docs");
        request.addHeader("X-Doc-Token", "my-secret-token-123");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("静态令牌模式 GuardMode.TOKEN：未携带令牌或令牌错误响应 401 Unauthorized")
    void testTokenModeRejectedWhenMissingOrWrongToken() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.TOKEN);
        properties.getGuard().getToken().setSecret("my-secret-token-123");

        // 1. 缺失 Token
        MockHttpServletRequest request1 = new MockHttpServletRequest("GET", "/v3/api-docs");
        MockHttpServletResponse response1 = new MockHttpServletResponse();
        filter.doFilter(request1, response1, filterChain);
        assertThat(response1.getStatus()).isEqualTo(401);

        // 2. 错误 Token
        MockHttpServletRequest request2 = new MockHttpServletRequest("GET", "/v3/api-docs");
        request2.addHeader("X-Doc-Token", "wrong-secret");
        MockHttpServletResponse response2 = new MockHttpServletResponse();
        filter.doFilter(request2, response2, filterChain);
        assertThat(response2.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("静态令牌模式 GuardMode.TOKEN：通过 Query 参数 ?doc-token=xxx 放行调试")
    void testTokenModeSuccessWithQueryParam() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.TOKEN);
        properties.getGuard().getToken().setSecret("debug-token-888");
        properties.getGuard().getToken().setAllowQueryParam(true);
        properties.getGuard().getToken().setQueryParamName("doc-token");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/docs");
        request.setParameter("doc-token", "debug-token-888");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("静态令牌模式 GuardMode.TOKEN：关闭 Query 参数时携带参数仍被拒绝")
    void testTokenModeRejectedWithQueryParamWhenDisabled() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.TOKEN);
        properties.getGuard().getToken().setSecret("debug-token-888");
        properties.getGuard().getToken().setAllowQueryParam(false);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/docs");
        request.setParameter("doc-token", "debug-token-888");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Fail-Fast 防御：配置 guard.mode=TOKEN 但未配置 secret 时启动抛出 IllegalStateException")
    void testTokenModeFailFastWhenSecretNotConfigured() {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.TOKEN);
        properties.getGuard().getToken().setSecret(null);

        assertThatThrownBy(() -> filter.afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ateng.boot.openapi.guard.token.secret is not configured");
    }

    @Test
    @DisplayName("Fail-Fast 防御：配置 guard.mode=IP_WHITELIST 但未配置 cidrs 时启动抛出 IllegalStateException")
    void testIpWhitelistFailFastWhenCidrsEmpty() {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().clear();

        assertThatThrownBy(() -> filter.afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ateng.boot.openapi.guard.ip-whitelist.cidrs is empty");
    }

    @Test
    @DisplayName("Fail-Fast 防御：正交 IP 白名单开启但处于 BASIC 模式且未配置 cidrs 时启动抛出 IllegalStateException")
    void testOrthogonalIpWhitelistFailFastWhenCidrsEmptyUnderOtherMode() {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.BASIC);
        properties.getGuard().getBasic().setUsername("admin");
        properties.getGuard().getBasic().setPassword("secret123");
        properties.getGuard().getIpWhitelist().setEnabled(true);
        properties.getGuard().getIpWhitelist().getCidrs().clear();

        assertThatThrownBy(() -> filter.afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ateng.boot.openapi.guard.ip-whitelist.cidrs is empty");
    }

    @Test
    @DisplayName("反向代理标头端口剥离：trusted-header 携带端口号时成功清洗并匹配放行")
    void testTrustedHeaderWithPortStrippedSuccessfully() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("10.0.0.0/8");
        properties.getGuard().getIpWhitelist().setTrustedHeader("X-Forwarded-For");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.setRemoteAddr("172.16.0.1"); // 反代内网 IP
        request.addHeader("X-Forwarded-For", "10.1.2.3:8080, 172.16.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("授信反向代理防伪造：配置 trusted-proxies 后，非授信物理来源伪造转发头被忽略并拦截 403")
    void testUntrustedProxyCannotSpoofTrustedHeaderWhenTrustedProxiesConfigured() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("192.168.10.0/24");
        properties.getGuard().getIpWhitelist().setTrustedHeader("X-Forwarded-For");
        properties.getGuard().getIpWhitelist().getTrustedProxies().add("10.0.0.0/8");

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/index.html");
        request.setRemoteAddr("203.0.113.9"); // 非授信公网来源
        request.addHeader("X-Forwarded-For", "192.168.10.88"); // 伪造内网白名单 IP
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("授信反向代理穿透：物理连接命中 trusted-proxies 时采信转发头并匹配白名单放行（支持 IPv4 与 IPv6）")
    void testTrustedProxyExtractsForwardedClientIpForIpv4AndIpv6() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("192.168.10.0/24");
        properties.getGuard().getIpWhitelist().getCidrs().add("2001:db8:1::/48");
        properties.getGuard().getIpWhitelist().setTrustedHeader("X-Forwarded-For");
        properties.getGuard().getIpWhitelist().getTrustedProxies().add("10.0.0.0/8");
        properties.getGuard().getIpWhitelist().getTrustedProxies().add("fe80::/10");

        // 1. IPv4 授信反代放行
        MockHttpServletRequest ipv4Req = new MockHttpServletRequest("GET", "/v3/api-docs");
        ipv4Req.setRemoteAddr("10.2.3.4");
        ipv4Req.addHeader("X-Forwarded-For", "192.168.10.25, 10.2.3.4");
        MockHttpServletResponse ipv4Resp = new MockHttpServletResponse();
        filter.doFilter(ipv4Req, ipv4Resp, filterChain);
        verify(filterChain, times(1)).doFilter(ipv4Req, ipv4Resp);
        assertThat(ipv4Resp.getStatus()).isEqualTo(200);

        // 2. IPv6 授信反代放行
        MockHttpServletRequest ipv6Req = new MockHttpServletRequest("GET", "/v3/api-docs");
        ipv6Req.setRemoteAddr("fe80::1");
        ipv6Req.addHeader("X-Forwarded-For", "2001:db8:1::42");
        MockHttpServletResponse ipv6Resp = new MockHttpServletResponse();
        filter.doFilter(ipv6Req, ipv6Resp, filterChain);
        verify(filterChain, times(1)).doFilter(ipv6Req, ipv6Resp);
        assertThat(ipv6Resp.getStatus()).isEqualTo(200);

        // 3. IPv6 非授信来源携带伪造头拦截 403
        FilterChain blockedChain = mock(FilterChain.class);
        MockHttpServletRequest spoofedIpv6 = new MockHttpServletRequest("GET", "/v3/api-docs");
        spoofedIpv6.setRemoteAddr("2001:db9::99");
        spoofedIpv6.addHeader("X-Forwarded-For", "2001:db8:1::42");
        MockHttpServletResponse spoofedResp = new MockHttpServletResponse();
        filter.doFilter(spoofedIpv6, spoofedResp, blockedChain);
        verify(blockedChain, never()).doFilter(any(), any());
        assertThat(spoofedResp.getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("Sa-Token 模式未配置角色与权限时已登录会话直接放行")
    void testSaTokenEmptyRolesAndPermissionsAllowsLoggedInUser() throws ServletException, IOException {
        properties.getGuard().setMode(GuardMode.SATOKEN);
        filter.afterPropertiesSet();

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            stpUtil.when(StpUtil::isLogin).thenReturn(true);

            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/docs");
            MockHttpServletResponse response = new MockHttpServletResponse();
            FilterChain chain = mock(FilterChain.class);

            filter.doFilter(request, response, chain);
            verify(chain, times(1)).doFilter(request, response);
            assertThat(response.getStatus()).isEqualTo(200);

            // 仅含空白元素时亦视作未配置细粒度限制
            properties.getGuard().getSatoken().setRoles(List.of(" ", ""));
            properties.getGuard().getSatoken().setPermissions(List.of("\t"));
            MockHttpServletRequest blankReq = new MockHttpServletRequest("GET", "/docs");
            MockHttpServletResponse blankResp = new MockHttpServletResponse();
            FilterChain blankChain = mock(FilterChain.class);
            filter.doFilter(blankReq, blankResp, blankChain);
            verify(blankChain, times(1)).doFilter(blankReq, blankResp);
            assertThat(blankResp.getStatus()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("Sa-Token 模式配置角色与权限时按 OR 语义判定并在无权限时返回 403")
    void testSaTokenRolesAndPermissionsOrSemanticsAndForbidden() throws ServletException, IOException {
        properties.getGuard().setMode(GuardMode.SATOKEN);
        properties.getGuard().getSatoken().setRoles(List.of("doc-admin"));
        properties.getGuard().getSatoken().setPermissions(List.of("openapi:view"));
        filter.afterPropertiesSet();

        try (MockedStatic<StpUtil> stpUtil = mockStatic(StpUtil.class)) {
            // 1. 未登录返回 401
            stpUtil.when(StpUtil::isLogin).thenReturn(false);
            MockHttpServletRequest unauthReq = new MockHttpServletRequest("GET", "/docs");
            MockHttpServletResponse unauthResp = new MockHttpServletResponse();
            FilterChain unauthChain = mock(FilterChain.class);
            filter.doFilter(unauthReq, unauthResp, unauthChain);
            verify(unauthChain, never()).doFilter(any(), any());
            assertThat(unauthResp.getStatus()).isEqualTo(401);

            // 2. 已登录但角色与权限均不匹配，访问 /docs 和 /docs/export/json 均返回 403
            stpUtil.when(StpUtil::isLogin).thenReturn(true);
            stpUtil.when(() -> StpUtil.hasRole("doc-admin")).thenReturn(false);
            stpUtil.when(() -> StpUtil.hasPermission("openapi:view")).thenReturn(false);

            MockHttpServletRequest forbiddenReq = new MockHttpServletRequest("GET", "/docs");
            MockHttpServletResponse forbiddenResp = new MockHttpServletResponse();
            FilterChain forbiddenChain = mock(FilterChain.class);
            filter.doFilter(forbiddenReq, forbiddenResp, forbiddenChain);
            verify(forbiddenChain, never()).doFilter(any(), any());
            assertThat(forbiddenResp.getStatus()).isEqualTo(403);

            MockHttpServletRequest exportReq = new MockHttpServletRequest("GET", "/docs/export/json");
            MockHttpServletResponse exportResp = new MockHttpServletResponse();
            FilterChain exportChain = mock(FilterChain.class);
            filter.doFilter(exportReq, exportResp, exportChain);
            verify(exportChain, never()).doFilter(any(), any());
            assertThat(exportResp.getStatus()).isEqualTo(403);

            // 3. 仅命中任一角色即放行 (OR 语义)
            stpUtil.when(() -> StpUtil.hasRole("doc-admin")).thenReturn(true);
            MockHttpServletRequest roleReq = new MockHttpServletRequest("GET", "/docs");
            MockHttpServletResponse roleResp = new MockHttpServletResponse();
            FilterChain roleChain = mock(FilterChain.class);
            filter.doFilter(roleReq, roleResp, roleChain);
            verify(roleChain, times(1)).doFilter(roleReq, roleResp);
            assertThat(roleResp.getStatus()).isEqualTo(200);

            // 4. 仅命中任一权限即放行 (OR 语义)
            stpUtil.when(() -> StpUtil.hasRole("doc-admin")).thenReturn(false);
            stpUtil.when(() -> StpUtil.hasPermission("openapi:view")).thenReturn(true);
            MockHttpServletRequest permReq = new MockHttpServletRequest("GET", "/docs/export/json");
            MockHttpServletResponse permResp = new MockHttpServletResponse();
            FilterChain permChain = mock(FilterChain.class);
            filter.doFilter(permReq, permResp, permChain);
            verify(permChain, times(1)).doFilter(permReq, permResp);
            assertThat(permResp.getStatus()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("授信反向代理空白项兼容：trusted-proxies 仅含空白元素时视同未配置，保持向后兼容")
    void testBlankTrustedProxiesTreatedAsUnconfiguredBackwardCompatibility() throws ServletException, IOException {
        properties.setEnabled(true);
        properties.getGuard().setMode(GuardMode.IP_WHITELIST);
        properties.getGuard().getIpWhitelist().getCidrs().add("10.0.0.0/8");
        properties.getGuard().getIpWhitelist().setTrustedHeader("X-Forwarded-For");
        properties.getGuard().getIpWhitelist().setTrustedProxies(List.of(" ", "\t"));

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v3/api-docs");
        request.setRemoteAddr("172.16.0.1");
        request.addHeader("X-Forwarded-For", "10.1.2.3");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Sa-Token 多账号体系：支持 satoken.login-type 继承与 guard.satoken.login-type 覆写并按单一 StpLogic 真源校验")
    void testCustomLoginTypeAndGuardOverrideSingleSourceOfTruth() throws ServletException, IOException {
        // 1. guard.satoken.login-type 优先覆盖 satoken.login-type
        properties.getGuard().setMode(GuardMode.SATOKEN);
        properties.getSatoken().setLoginType("member");
        properties.getGuard().getSatoken().setLoginType("admin");
        properties.getGuard().getSatoken().setRoles(List.of("doc-admin"));

        StpLogic adminBeanLogic = mock(StpLogic.class);
        when(adminBeanLogic.getLoginType()).thenReturn("admin");
        when(adminBeanLogic.isLogin()).thenReturn(true);
        when(adminBeanLogic.hasRole("doc-admin")).thenReturn(true);

        StpLogic memberLogic = mock(StpLogic.class);
        when(memberLogic.getLoginType()).thenReturn("member");
        when(memberLogic.isLogin()).thenReturn(true);

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("adminStpLogic", adminBeanLogic);
        beanFactory.addBean("memberStpLogic", memberLogic);

        OpenApiGuardFilter customFilter = new OpenApiGuardFilter(properties, beanFactory);
        customFilter.afterPropertiesSet();

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/docs");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        customFilter.doFilter(request, response, chain);

        verify(chain, times(1)).doFilter(request, response);
        verify(adminBeanLogic, times(1)).isLogin();
        verify(adminBeanLogic, times(1)).hasRole("doc-admin");
        verify(memberLogic, never()).isLogin();

        // 2. 未配置 guard.satoken.login-type 时，继承 satoken.login-type，并在无角色时返回 403
        properties.getGuard().getSatoken().setLoginType(null);
        when(memberLogic.isLogin()).thenReturn(true);
        when(memberLogic.hasRole("doc-admin")).thenReturn(false);

        MockHttpServletResponse forbiddenResp = new MockHttpServletResponse();
        FilterChain forbiddenChain = mock(FilterChain.class);
        customFilter.doFilter(new MockHttpServletRequest("GET", "/v3/api-docs"), forbiddenResp, forbiddenChain);

        verify(forbiddenChain, never()).doFilter(any(), any());
        assertThat(forbiddenResp.getStatus()).isEqualTo(403);
        verify(memberLogic, times(1)).isLogin();
    }

    @Test
    @DisplayName("Sa-Token 多账号体系：支持 LoginHelper 懒加载及纯 sa-token 未注册体系 Fail-Closed 返回 401")
    void testLazyLoginHelperAndPureSaTokenFailClosed() throws ServletException, IOException {
        properties.getGuard().setMode(GuardMode.SATOKEN);
        properties.getGuard().getSatoken().setLoginType("lazyAdmin");

        // 1. 存在 ateng-boot-satoken 时通过 LoginHelper 懒加载并执行真实 StpLogic.isLogin()（未登录返回 401）
        OpenApiGuardFilter lazyFilter = new OpenApiGuardFilter(properties);
        lazyFilter.afterPropertiesSet();
        MockHttpServletResponse unauthResp = new MockHttpServletResponse();
        lazyFilter.doFilter(new MockHttpServletRequest("GET", "/docs"), unauthResp, mock(FilterChain.class));
        assertThat(unauthResp.getStatus()).isEqualTo(401);
        assertThat(SaManager.stpLogicMap).containsKey("lazyAdmin");

        // 2. 纯 sa-token 下（无 ateng-boot-satoken）未注册的 loginType 应 Fail-Closed 返回 401 且不污染 SaManager
        ClassLoader withoutAtengSaToken = new FilteredClassLoader(
                candidate -> candidate.startsWith("io.github.atengk.boot.satoken."));
        ClassLoader originalCl = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(withoutAtengSaToken);
            properties.getGuard().getSatoken().setLoginType("unregistered");
            MockHttpServletResponse unregisteredResp = new MockHttpServletResponse();
            lazyFilter.doFilter(new MockHttpServletRequest("GET", "/docs"), unregisteredResp, mock(FilterChain.class));
            assertThat(unregisteredResp.getStatus()).isEqualTo(401);
            assertThat(SaManager.stpLogicMap).doesNotContainKey("unregistered");
        } finally {
            Thread.currentThread().setContextClassLoader(originalCl);
        }
    }
}
