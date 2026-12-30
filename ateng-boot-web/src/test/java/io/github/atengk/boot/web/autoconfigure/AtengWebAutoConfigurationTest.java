package io.github.atengk.boot.web.autoconfigure;

import io.github.atengk.boot.web.handler.GlobalExceptionHandler;
import io.github.atengk.boot.web.jackson.JacksonCustomizer;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.IpUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.filter.CorsFilter;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Web 模块自动化装配测试
 *
 * @author Ateng
 * @since 2026-10-15
 */
@DisplayName("Web 自动化装配测试")
class AtengWebAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengWebAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        IpUtil.resetDefaultTrustedProxies();
    }

    @Test
    @DisplayName("默认配置下成功装配 TraceFilter 注册器、GlobalExceptionHandler 与 JacksonCustomizer，不装配 CorsFilter")
    void shouldAutoConfigureDefaultComponents() {
        contextRunner.run(context -> {
            assertThat(context).hasBean("traceFilterRegistration");
            org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                    context.getBean("traceFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
            assertThat(registration.getOrder()).isEqualTo(org.springframework.core.Ordered.HIGHEST_PRECEDENCE);
            assertThat(context).hasSingleBean(GlobalExceptionHandler.class);
            assertThat(context).hasSingleBean(JacksonCustomizer.class);
            assertThat(context).hasSingleBean(io.github.atengk.boot.web.ready.ProductionSanityChecker.class);
            assertThat(context).hasSingleBean(io.github.atengk.boot.web.ready.ApplicationReadyCardListener.class);
            assertThat(context).doesNotHaveBean(CorsFilter.class);
            assertThat(context).doesNotHaveBean(io.github.atengk.boot.web.aspect.WebLogAspect.class);
        });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.trace.enabled=false 时禁用 TraceFilter 注册器")
    void shouldDisableTraceFilterWhenConfigured() {
        contextRunner.withPropertyValues("ateng.boot.web.trace.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean("traceFilterRegistration");
                    assertThat(context).hasSingleBean(GlobalExceptionHandler.class);
                });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.cors.enabled=true 时自动装配 CorsOriginProvider、CorsConfigurationSource 与单一受管 corsFilterRegistration（杜绝裸 CorsFilter 二次注册）")
    void shouldEnableCorsFilterWhenConfigured() {
        contextRunner.withPropertyValues("ateng.boot.web.cors.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(io.github.atengk.boot.web.cors.CorsOriginProvider.class);
                    assertThat(context).hasSingleBean(org.springframework.web.cors.CorsConfigurationSource.class);
                    assertThat(context).hasBean("corsFilterRegistration");
                    assertThat(context).doesNotHaveBean(CorsFilter.class);
                });
    }

    @Test
    @DisplayName("当容器提供自定义 CorsOriginProvider 时，默认提供者自动退让")
    void shouldAllowCustomCorsOriginProviderOverride() {
        io.github.atengk.boot.web.cors.CorsOriginProvider customProvider = origin -> "https://custom.com".equals(origin);
        contextRunner.withPropertyValues("ateng.boot.web.cors.enabled=true")
                .withBean(io.github.atengk.boot.web.cors.CorsOriginProvider.class, () -> customProvider)
                .run(context -> {
                    assertThat(context).hasSingleBean(io.github.atengk.boot.web.cors.CorsOriginProvider.class);
                    assertThat(context.getBean(io.github.atengk.boot.web.cors.CorsOriginProvider.class)).isSameAs(customProvider);
                    assertThat(context).hasBean("corsFilterRegistration");
                    assertThat(context).doesNotHaveBean(CorsFilter.class);
                });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.log.enabled=true 时自动装配 WebLogAspect 切面")
    void shouldEnableWebLogAspectWhenConfigured() {
        contextRunner.withPropertyValues("ateng.boot.web.log.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(io.github.atengk.boot.web.aspect.WebLogAspect.class);
                });
    }

    @Test
    @DisplayName("默认配置下成功装配 SlowRequestFilter 注册器且优先级正确")
    void shouldAutoConfigureSlowRequestFilterByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasBean("slowRequestFilterRegistration");
            org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                    context.getBean("slowRequestFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
            assertThat(registration.getOrder()).isEqualTo(io.github.atengk.boot.web.filter.SlowRequestFilter.ORDER);
        });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.slow-request.enabled=false 时禁用 SlowRequestFilter 注册器")
    void shouldDisableSlowRequestFilterWhenConfigured() {
        contextRunner.withPropertyValues("ateng.boot.web.slow-request.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean("slowRequestFilterRegistration");
                });
    }

    @Test
    @DisplayName("当容器声明自定义 SlowRequestFilter Bean 时自动绑定至 FilterRegistrationBean")
    void shouldRespectCustomSlowRequestFilter() {
        io.github.atengk.boot.web.filter.SlowRequestFilter customFilter =
                new io.github.atengk.boot.web.filter.SlowRequestFilter(java.time.Duration.ofSeconds(10));
        contextRunner.withBean(io.github.atengk.boot.web.filter.SlowRequestFilter.class, () -> customFilter)
                .run(context -> {
                    assertThat(context).hasBean("slowRequestFilterRegistration");
                    org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                            context.getBean("slowRequestFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
                    assertThat(registration.getFilter()).isSameAs(customFilter);
                });
    }

    @Test
    @DisplayName("支持绑定 ateng.boot.web.slow-request.skip-download-responses 与 skip-content-types 属性至 SlowRequestFilter")
    void shouldBindSlowRequestDownloadProperties() {
        contextRunner.withPropertyValues(
                        "ateng.boot.web.slow-request.skip-download-responses=false",
                        "ateng.boot.web.slow-request.skip-content-types[0]=application/vnd.custom-export"
                )
                .run(context -> {
                    org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                            context.getBean("slowRequestFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
                    io.github.atengk.boot.web.filter.SlowRequestFilter filter =
                            (io.github.atengk.boot.web.filter.SlowRequestFilter) registration.getFilter();
                    assertThat(filter.isSkipDownloadResponses()).isFalse();
                    assertThat(filter.getSkipContentTypes()).containsExactly("application/vnd.custom-export");
                });
    }

    @Test
    @DisplayName("默认配置下不装配 PayloadLoggingFilter 注册器")
    void shouldNotAutoConfigurePayloadLoggingFilterByDefault() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean("payloadLoggingFilterRegistration");
        });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.payload-log.enabled=true 时自动装配 PayloadLoggingFilter 与 ContentCachingFilter")
    void shouldEnablePayloadLoggingFilterWhenConfigured() {
        contextRunner.withPropertyValues("ateng.boot.web.payload-log.enabled=true")
                .run(context -> {
                    assertThat(context).hasBean("payloadLoggingFilterRegistration");
                    assertThat(context).hasBean("contentCachingFilterRegistration");
                    org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                            context.getBean("payloadLoggingFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
                    assertThat(registration.getOrder()).isEqualTo(io.github.atengk.boot.web.filter.PayloadLoggingFilter.ORDER);
                });
    }

    @Test
    @DisplayName("当容器声明自定义 PayloadLoggingFilter Bean 时自动绑定至 FilterRegistrationBean")
    void shouldRespectCustomPayloadLoggingFilter() {
        io.github.atengk.boot.web.filter.PayloadLoggingFilter customFilter =
                new io.github.atengk.boot.web.filter.PayloadLoggingFilter(org.springframework.util.unit.DataSize.ofKilobytes(16));
        contextRunner.withPropertyValues("ateng.boot.web.payload-log.enabled=true")
                .withBean(io.github.atengk.boot.web.filter.PayloadLoggingFilter.class, () -> customFilter)
                .run(context -> {
                    assertThat(context).hasBean("payloadLoggingFilterRegistration");
                    org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                            context.getBean("payloadLoggingFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
                    assertThat(registration.getFilter()).isSameAs(customFilter);
                });
    }

    @Test
    @DisplayName("默认配置下自动装配 SecurityHeadersFilter 注册器")
    void shouldAutoConfigureSecurityHeadersFilterByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasBean("securityHeadersFilterRegistration");
            org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                    context.getBean("securityHeadersFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
            assertThat(registration.getOrder()).isEqualTo(io.github.atengk.boot.web.filter.SecurityHeadersFilter.ORDER);
        });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.security-headers.enabled=false 时不装配 SecurityHeadersFilter")
    void shouldDisableSecurityHeadersFilterWhenConfigured() {
        contextRunner.withPropertyValues("ateng.boot.web.security-headers.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean("securityHeadersFilterRegistration");
                });
    }

    @Test
    @DisplayName("默认配置下不装配 ShallowEtagHeaderFilter")
    void shouldNotAutoConfigureEtagFilterByDefault() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean("shallowEtagHeaderFilterRegistration");
        });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.etag.enabled=true 时自动装配 ShallowEtagHeaderFilter")
    void shouldEnableEtagFilterWhenConfigured() {
        contextRunner.withPropertyValues("ateng.boot.web.etag.enabled=true")
                .run(context -> {
                    assertThat(context).hasBean("shallowEtagHeaderFilterRegistration");
                });
    }

    @Test
    @DisplayName("默认配置下不装配 XSS 清洗器与过滤器")
    void shouldNotAutoConfigureXssByDefault() {
        contextRunner.run(context -> {
            assertThat(context).doesNotHaveBean("xssFilterRegistration");
            assertThat(context).doesNotHaveBean("xssCleaner");
            assertThat(context).doesNotHaveBean("xssWebMvcConfigurer");
        });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.xss.enabled=true 时自动装配 XssFilter、XssCleaner 与 MVC 隔离的 xssWebMvcConfigurer（绝不污染全局 ObjectMapper）")
    void shouldAutoConfigureXssWhenEnabled() {
        contextRunner.withPropertyValues("ateng.boot.web.xss.enabled=true")
                .run(context -> {
                    assertThat(context).hasBean("xssFilterRegistration");
                    assertThat(context).hasBean("xssCleaner");
                    assertThat(context).hasBean("xssWebMvcConfigurer");
                    assertThat(context).doesNotHaveBean("xssJacksonCustomizer");
                    org.springframework.boot.web.servlet.FilterRegistrationBean<?> registration =
                            context.getBean("xssFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
                    assertThat(registration.getOrder()).isEqualTo(io.github.atengk.boot.web.xss.XssFilter.ORDER);
                });
    }

    @Test
    @DisplayName("当配置 ateng.boot.web.ready-card.enabled=false 与 sanity-check.enabled=false 时禁用就绪卡片与防呆检查")
    void shouldDisableReadyCardAndSanityCheckerWhenConfigured() {
        contextRunner.withPropertyValues(
                "ateng.boot.web.ready-card.enabled=false",
                "ateng.boot.web.sanity-check.enabled=false"
        ).run(context -> {
            assertThat(context).doesNotHaveBean(io.github.atengk.boot.web.ready.ProductionSanityChecker.class);
            assertThat(context).doesNotHaveBean(io.github.atengk.boot.web.ready.ApplicationReadyCardListener.class);
        });
    }

    @Test
    @DisplayName("容器启动后合并注入全局 trusted-proxies 与 ip-access-control.trusted-proxies 到 IpUtil 防伪造基线")
    void shouldMergeGlobalAndIpAccessControlTrustedProxies() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AtengWebAutoConfiguration.class,
                        io.github.atengk.boot.web.ip.autoconfigure.AtengIpAccessControlAutoConfiguration.class
                ))
                .withPropertyValues(
                        "ateng.boot.web.trusted-proxies=10.10.0.0/16",
                        "ateng.boot.web.ip-access-control.trusted-proxies=192.168.10.0/24",
                        "ateng.boot.web.ready-card.enabled=false",
                        "ateng.boot.web.sanity-check.enabled=false"
                )
                .run(context -> {
                    assertThat(IpUtil.getDefaultTrustedProxies())
                            .containsExactly("10.10.0.0/16", "192.168.10.0/24");

                    org.springframework.mock.web.MockHttpServletRequest trustedReq =
                            new org.springframework.mock.web.MockHttpServletRequest();
                    trustedReq.setRemoteAddr("192.168.10.25");
                    trustedReq.addHeader("X-Forwarded-For", "198.51.100.88");
                    assertThat(IpUtil.getClientIp(trustedReq)).isEqualTo("198.51.100.88");

                    org.springframework.mock.web.MockHttpServletRequest untrustedReq =
                            new org.springframework.mock.web.MockHttpServletRequest();
                    untrustedReq.setRemoteAddr("203.0.113.50");
                    untrustedReq.addHeader("X-Forwarded-For", "1.2.3.4");
                    assertThat(IpUtil.getClientIp(untrustedReq)).isEqualTo("203.0.113.50");
                });
    }

    @Test
    @DisplayName("验证 etag.write-weak-etag 与 jackson.write-big-decimal-as-plain 属性契约绑定")
    void shouldBindWriteWeakEtagAliasAndBigDecimalProperty() {
        contextRunner.withPropertyValues(
                "ateng.boot.web.etag.enabled=true",
                "ateng.boot.web.etag.write-weak-etag=true",
                "ateng.boot.web.jackson.write-big-decimal-as-plain=false",
                "ateng.boot.web.ready-card.enabled=false",
                "ateng.boot.web.sanity-check.enabled=false"
        ).run(context -> {
            io.github.atengk.boot.web.properties.WebProperties props =
                    context.getBean(io.github.atengk.boot.web.properties.WebProperties.class);
            assertThat(props.getEtag().isWriteWeakEtag()).isTrue();
            assertThat(props.getEtag().isWriteWeakETag()).isTrue();
            assertThat(props.getJackson().isWriteBigDecimalAsPlain()).isFalse();

            org.springframework.boot.web.servlet.FilterRegistrationBean<?> reg =
                    context.getBean("shallowEtagHeaderFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
            org.springframework.web.filter.ShallowEtagHeaderFilter etagFilter =
                    (org.springframework.web.filter.ShallowEtagHeaderFilter) reg.getFilter();
            assertThat(etagFilter).isNotNull();
            assertThat(etagFilter.isWriteWeakETag()).isTrue();
        });
    }

    @Test
    @DisplayName("验证 ateng.boot.web.api-version.header 经由 Spring Boot 属性绑定生效")
    void shouldBindApiVersionHeaderViaContextRunner() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        io.github.atengk.boot.web.version.autoconfigure.AtengApiVersionAutoConfiguration.class
                ))
                .withPropertyValues("ateng.boot.web.api-version.header=X-Spec-Ver")
                .run(context -> {
                    io.github.atengk.boot.web.version.properties.ApiVersionProperties props =
                            context.getBean(io.github.atengk.boot.web.version.properties.ApiVersionProperties.class);
                    assertThat(props.getHeader()).isEqualTo("X-Spec-Ver");
                });
    }

    @Test
    @DisplayName("XSS 与 ApiSign 同时开启时自动将生效签名请求头并入 XssFilter 豁免列表且不篡改 XssProperties")
    void shouldMergeEffectiveSignHeadersIntoXssFilterWithoutMutatingProperties() {
        contextRunner
                .withUserConfiguration(
                        io.github.atengk.boot.web.sign.autoconfigure.AtengApiSignAutoConfiguration.class
                )
                .withPropertyValues(
                        "ateng.boot.web.xss.enabled=true",
                        "ateng.boot.web.xss.clean-headers=true",
                        "ateng.boot.web.xss.exclude-headers=X-Biz-Keep",
                        "ateng.boot.web.sign.enabled=true",
                        "ateng.boot.web.sign.app-id-header=X-Open-App",
                        "ateng.boot.web.sign.timestamp-header=X-Open-Ts",
                        "ateng.boot.web.sign.nonce-header=X-Open-Nonce",
                        "ateng.boot.web.sign.signature-header=X-Open-Sig",
                        "ateng.boot.web.sign.secret-key=sec-123456"
                )
                .run(context -> {
                    io.github.atengk.boot.web.properties.WebProperties webProperties =
                            context.getBean(io.github.atengk.boot.web.properties.WebProperties.class);
                    assertThat(webProperties.getXss().getExcludeHeaders()).containsExactly("X-Biz-Keep");

                    @SuppressWarnings("unchecked")
                    org.springframework.boot.web.servlet.FilterRegistrationBean<io.github.atengk.boot.web.xss.XssFilter> reg =
                            context.getBean("xssFilterRegistration", org.springframework.boot.web.servlet.FilterRegistrationBean.class);
                    io.github.atengk.boot.web.xss.XssFilter filter = reg.getFilter();

                    org.springframework.mock.web.MockHttpServletRequest req =
                            new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/open");
                    req.addHeader("X-Open-App", "<app>");
                    req.addHeader("X-Open-Ts", "17000<00");
                    req.addHeader("X-Open-Nonce", "n<a>");
                    req.addHeader("X-Open-Sig", "sig<raw>");
                    req.addHeader("X-Biz-Keep", "<keep>");
                    req.addHeader("X-Untrusted", "<script>bad</script>");

                    java.util.concurrent.atomic.AtomicReference<jakarta.servlet.http.HttpServletRequest> wrappedRef =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    filter.doFilter(req, new org.springframework.mock.web.MockHttpServletResponse(),
                            (r, s) -> wrappedRef.set((jakarta.servlet.http.HttpServletRequest) r));

                    jakarta.servlet.http.HttpServletRequest wrapped = wrappedRef.get();
                    assertThat(wrapped.getHeader("X-Open-App")).isEqualTo("<app>");
                    assertThat(wrapped.getHeader("X-Open-Ts")).isEqualTo("17000<00");
                    assertThat(wrapped.getHeader("X-Open-Nonce")).isEqualTo("n<a>");
                    assertThat(wrapped.getHeader("X-Open-Sig")).isEqualTo("sig<raw>");
                    assertThat(wrapped.getHeader("X-Biz-Keep")).isEqualTo("<keep>");
                    assertThat(wrapped.getHeader("X-Untrusted")).isEqualTo("&lt;script&gt;bad&lt;/script&gt;");
                });
    }

    @Test
    @DisplayName("自动感知容器中可选 ErrorMessageResolver Bean 并挂载至 GlobalExceptionHandler")
    void shouldAutoWireOptionalErrorMessageResolverIntoGlobalExceptionHandler() {
        io.github.atengk.boot.web.handler.ErrorMessageResolver resolver =
                (key, args, defaultMsg, locale) -> "error.400".equals(key) ? "Translated Bad Request" : defaultMsg;

        contextRunner
                .withBean(io.github.atengk.boot.web.handler.ErrorMessageResolver.class, () -> resolver)
                .run(context -> {
                    assertThat(context).hasSingleBean(GlobalExceptionHandler.class);
                    GlobalExceptionHandler handler = context.getBean(GlobalExceptionHandler.class);
                    io.github.atengk.boot.core.model.Result<?> result = handler.handleBusinessException(
                            new io.github.atengk.boot.core.exception.BusinessException(
                                    io.github.atengk.boot.core.code.CommonResultCode.BAD_REQUEST)
                    );
                    assertThat(result.getMsg()).isEqualTo("Translated Bad Request");
                });
    }
}

