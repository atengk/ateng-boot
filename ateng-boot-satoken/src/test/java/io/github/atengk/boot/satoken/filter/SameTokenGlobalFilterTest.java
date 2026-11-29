package io.github.atengk.boot.satoken.filter;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.same.SaSameUtil;
import io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * SameTokenGlobalFilter 全局 HTTP Same-Token 零信任过滤器单元测试
 *
 * @author Ateng
 * @since 2026-11-28
 */
@DisplayName("SameTokenGlobalFilter 全局 Same-Token 过滤器单元测试")
class SameTokenGlobalFilterTest {

    private final WebApplicationContextRunner webContextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengSaTokenAutoConfiguration.class));

    private final ApplicationContextRunner nonWebContextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengSaTokenAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        SaManager.setConfig(new SaTokenConfig());
        io.github.atengk.boot.core.context.UserContextHolder.setUserProvider(null);
        io.github.atengk.boot.core.context.TenantContextHolder.setTenantProvider(null);
        io.github.atengk.boot.core.context.UserContextHolder.clear();
        io.github.atengk.boot.core.context.TenantContextHolder.clear();
        io.github.atengk.boot.satoken.util.LoginHelper.resetSuperAdminConfig();
        io.github.atengk.boot.satoken.util.LoginHelper.resetOnlineSessionConfig();
        io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder.clear();
        io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
    }

    @Test
    @DisplayName("默认配置下（global-check=false）不装配 SameTokenGlobalFilter，保持 100% 向后兼容")
    void testDisabledByDefaultInAutoConfiguration() {
        webContextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(SameTokenGlobalFilter.class);
            assertThat(context).doesNotHaveBean("sameTokenGlobalFilterRegistration");
        });
    }

    @Test
    @DisplayName("仅配置 global-check=true 时在 Servlet 环境下自动装配 Filter 与 FilterRegistrationBean")
    void testEnabledWithOnlyGlobalCheckProperty() {
        webContextRunner
                .withPropertyValues("ateng.boot.satoken.same-token.global-check=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SameTokenGlobalFilter.class);
                    assertThat(context).hasBean("sameTokenGlobalFilterRegistration");
                    FilterRegistrationBean<?> registration = context.getBean(
                            "sameTokenGlobalFilterRegistration", FilterRegistrationBean.class);
                    assertThat(registration.getOrder()).isEqualTo(SameTokenGlobalFilter.ORDER);
                });
    }

    @Test
    @DisplayName("same-token.enabled=false 时即使配置 global-check=true 也不装配")
    void testSameTokenEnabledFalseOverridesGlobalCheck() {
        webContextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.same-token.enabled=false",
                        "ateng.boot.satoken.same-token.global-check=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(SameTokenGlobalFilter.class);
                    assertThat(context).doesNotHaveBean("sameTokenGlobalFilterRegistration");
                });
    }

    @Test
    @DisplayName("非 Web 环境下即便开启 global-check=true 也不会错误装配 Servlet 过滤器")
    void testNonWebSkippedGracefully() {
        nonWebContextRunner
                .withPropertyValues("ateng.boot.satoken.same-token.global-check=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(SameTokenGlobalFilter.class);
                });
    }

    @Test
    @DisplayName("静态 token-value 模式：缺失/非法头返回 HTTP 200 + code 403，合法凭据及网关别名头放行")
    void testStaticTokenValidationAndAliasHeaders() throws Exception {
        SaTokenProperties properties = new SaTokenProperties();
        properties.getSameToken().setGlobalCheck(true);
        properties.getSameToken().setTokenValue("STATIC_GATEWAY_SECRET_123");
        SameTokenGlobalFilter filter = new SameTokenGlobalFilter(properties);

        // 1. 无头拦截
        MockHttpServletRequest reqMissing = new MockHttpServletRequest("GET", "/api/users/page");
        MockHttpServletResponse resMissing = new MockHttpServletResponse();
        FilterChain chainMissing = mock(FilterChain.class);
        filter.doFilter(reqMissing, resMissing, chainMissing);
        verify(chainMissing, never()).doFilter(reqMissing, resMissing);
        assertThat(resMissing.getStatus()).isEqualTo(200);
        assertThat(resMissing.getContentAsString())
                .contains("\"code\":403")
                .contains("微服务内部鉴权凭据无效或已失效");

        // 2. 错误头拦截
        MockHttpServletRequest reqWrong = new MockHttpServletRequest("GET", "/api/users/page");
        reqWrong.addHeader("SA-SAME-TOKEN", "WRONG_TOKEN");
        MockHttpServletResponse resWrong = new MockHttpServletResponse();
        FilterChain chainWrong = mock(FilterChain.class);
        filter.doFilter(reqWrong, resWrong, chainWrong);
        verify(chainWrong, never()).doFilter(reqWrong, resWrong);
        assertThat(resWrong.getStatus()).isEqualTo(200);
        assertThat(resWrong.getContentAsString()).contains("\"code\":403");

        // 3. 标准 SA-SAME-TOKEN 头放行
        MockHttpServletRequest reqValid = new MockHttpServletRequest("GET", "/api/users/page");
        reqValid.addHeader("SA-SAME-TOKEN", "STATIC_GATEWAY_SECRET_123");
        MockHttpServletResponse resValid = new MockHttpServletResponse();
        FilterChain chainValid = mock(FilterChain.class);
        filter.doFilter(reqValid, resValid, chainValid);
        verify(chainValid).doFilter(reqValid, resValid);

        // 4. 兼容网关注入的 Same-Token / SAME_TOKEN 别名头放行
        for (String alias : List.of("Same-Token", "SAME_TOKEN")) {
            MockHttpServletRequest reqAlias = new MockHttpServletRequest("GET", "/api/users/page");
            reqAlias.addHeader(alias, "STATIC_GATEWAY_SECRET_123");
            MockHttpServletResponse resAlias = new MockHttpServletResponse();
            FilterChain chainAlias = mock(FilterChain.class);
            filter.doFilter(reqAlias, resAlias, chainAlias);
            verify(chainAlias).doFilter(reqAlias, resAlias);
        }
    }

    @Test
    @DisplayName("动态 SaSameUtil 模式：缺失拦截，有效 SaSameUtil.getToken() 放行")
    void testDynamicSaSameUtilValidation() throws Exception {
        SaTokenProperties properties = new SaTokenProperties();
        properties.getSameToken().setGlobalCheck(true);
        SameTokenGlobalFilter filter = new SameTokenGlobalFilter(properties);

        MockHttpServletRequest reqInvalid = new MockHttpServletRequest("POST", "/api/orders");
        reqInvalid.addHeader("SA-SAME-TOKEN", "forged-token");
        MockHttpServletResponse resInvalid = new MockHttpServletResponse();
        FilterChain chainInvalid = mock(FilterChain.class);
        filter.doFilter(reqInvalid, resInvalid, chainInvalid);
        verify(chainInvalid, never()).doFilter(reqInvalid, resInvalid);
        assertThat(resInvalid.getStatus()).isEqualTo(200);
        assertThat(resInvalid.getContentAsString()).contains("\"code\":403");

        MockHttpServletRequest reqValid = new MockHttpServletRequest("POST", "/api/orders");
        reqValid.addHeader("SA-SAME-TOKEN", SaSameUtil.getToken());
        MockHttpServletResponse resValid = new MockHttpServletResponse();
        FilterChain chainValid = mock(FilterChain.class);
        filter.doFilter(reqValid, resValid, chainValid);
        verify(chainValid).doFilter(reqValid, resValid);
    }

    @Test
    @DisplayName("自定义 headerName 生效且白名单与路径穿越防卫准确")
    void testCustomHeaderExcludesAndTraversalDefense() throws Exception {
        SaTokenProperties properties = new SaTokenProperties();
        properties.getSameToken().setGlobalCheck(true);
        properties.getSameToken().setHeaderName("X-Internal-Trust");
        properties.getSameToken().setTokenValue("TRUST_TOKEN_999");
        SameTokenGlobalFilter filter = new SameTokenGlobalFilter(properties);

        // 1. 默认白名单与 contextPath 剥离放行
        for (String uri : List.of("/app/actuator/health", "/app/actuator/prometheus", "/app/error", "/app/favicon.ico")) {
            MockHttpServletRequest reqExclude = new MockHttpServletRequest("GET", uri);
            reqExclude.setContextPath("/app");
            MockHttpServletResponse resExclude = new MockHttpServletResponse();
            FilterChain chainExclude = mock(FilterChain.class);
            filter.doFilter(reqExclude, resExclude, chainExclude);
            verify(chainExclude).doFilter(reqExclude, resExclude);
        }

        // 2. 路径穿越与矩阵/编码/反斜杠变体绝不被白名单放行
        for (String traversalUri : List.of(
                "/actuator/../api/secret",
                "/actuator/..;/api/secret",
                "/actuator/%2e%2e/api/secret",
                "/actuator/%2E%2E%2fapi/secret",
                "/actuator\\..\\api/secret"
        )) {
            MockHttpServletRequest reqTraversal = new MockHttpServletRequest("GET", traversalUri);
            MockHttpServletResponse resTraversal = new MockHttpServletResponse();
            FilterChain chainTraversal = mock(FilterChain.class);
            filter.doFilter(reqTraversal, resTraversal, chainTraversal);
            verify(chainTraversal, never()).doFilter(reqTraversal, resTraversal);
            assertThat(resTraversal.getContentAsString()).contains("\"code\":403");
        }

        // 3. 多斜杠混淆仍可触发拦截
        MockHttpServletRequest reqSlash = new MockHttpServletRequest("GET", "/api//internal//ping");
        MockHttpServletResponse resSlash = new MockHttpServletResponse();
        FilterChain chainSlash = mock(FilterChain.class);
        filter.doFilter(reqSlash, resSlash, chainSlash);
        verify(chainSlash, never()).doFilter(reqSlash, resSlash);
        assertThat(resSlash.getContentAsString()).contains("\"code\":403");

        // 4. 自定义 headerName 放行
        MockHttpServletRequest reqCustom = new MockHttpServletRequest("GET", "/api/internal/ping");
        reqCustom.addHeader("X-Internal-Trust", "TRUST_TOKEN_999");
        MockHttpServletResponse resCustom = new MockHttpServletResponse();
        FilterChain chainCustom = mock(FilterChain.class);
        filter.doFilter(reqCustom, resCustom, chainCustom);
        verify(chainCustom).doFilter(reqCustom, resCustom);

        // 5. 自定义 excludes
        properties.getSameToken().setExcludes(List.of("/open/**"));
        MockHttpServletRequest reqOpen = new MockHttpServletRequest("GET", "/open/webhook");
        MockHttpServletResponse resOpen = new MockHttpServletResponse();
        FilterChain chainOpen = mock(FilterChain.class);
        filter.doFilter(reqOpen, resOpen, chainOpen);
        verify(chainOpen).doFilter(reqOpen, resOpen);
    }
}
