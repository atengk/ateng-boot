package io.github.atengk.boot.openapi.autoconfigure;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.openapi.converter.OpenApiModelConverter;
import io.github.atengk.boot.openapi.customizer.GlobalHeaderCustomizer;
import io.github.atengk.boot.openapi.customizer.OperationGovernanceCustomizer;
import io.github.atengk.boot.openapi.customizer.ResultCodeDictionaryCustomizer;
import io.github.atengk.boot.openapi.customizer.SaTokenSecurityCustomizer;
import io.github.atengk.boot.openapi.customizer.SecuritySchemesCustomizer;
import io.github.atengk.boot.openapi.customizer.StandardApiResponseCustomizer;
import io.github.atengk.boot.openapi.export.OpenApiExportController;
import io.github.atengk.boot.openapi.export.OpenApiExportHelper;
import io.github.atengk.boot.openapi.guard.OpenApiGuardFilter;
import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import io.github.atengk.boot.openapi.satoken.OpenApiSaTokenWhitelistProvider;
import io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration;
import io.github.atengk.boot.satoken.interceptor.AtengSaTokenInterceptor;
import io.github.atengk.boot.satoken.openapi.SaTokenOpenApiCustomizer;
import io.github.atengk.boot.satoken.processor.AnonymousUrlProcessor;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * OpenAPI 自动装配脚手架与缺省行为测试
 *
 * @author Ateng
 * @since 2026-10-22
 */
@DisplayName("OpenAPI 自动装配与配置测试")
class OpenApiAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(OpenApiAutoConfiguration.class));

    @AfterEach
    void cleanUpStaticContext() {
        UserContextHolder.clear();
        UserContextHolder.setUserProvider(null);
        TenantContextHolder.clear();
        TenantContextHolder.setTenantProvider(null);
        SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
    }

    @Test
    @DisplayName("测试默认配置下 OpenAPI Bean 与重定向配置正常注入")
    void testDefaultConfiguration() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(OpenAPI.class);
            assertThat(context).hasBean("openApiWebMvcConfigurer");
            assertThat(context).hasSingleBean(OpenApiProperties.class);
            assertThat(context).hasSingleBean(GlobalHeaderCustomizer.class);
            assertThat(context).hasSingleBean(OperationGovernanceCustomizer.class);
            assertThat(context).hasSingleBean(SaTokenSecurityCustomizer.class);
            assertThat(context).hasSingleBean(ResultCodeDictionaryCustomizer.class);
            assertThat(context).hasSingleBean(StandardApiResponseCustomizer.class);
            assertThat(context).hasSingleBean(SecuritySchemesCustomizer.class);
            assertThat(context).hasSingleBean(OpenApiModelConverter.class);
            assertThat(context).hasSingleBean(OpenApiExportHelper.class);
            assertThat(context).doesNotHaveBean(OpenApiExportController.class);

            OpenAPI openAPI = context.getBean(OpenAPI.class);
            Info info = openAPI.getInfo();
            assertThat(info).isNotNull();
            assertThat(info.getTitle()).isEqualTo("ateng-boot API Documentation");
            assertThat(info.getVersion()).isEqualTo("1.0.0");
            assertThat(openAPI.getServers()).hasSize(1);
            assertThat(openAPI.getServers().get(0).getUrl()).isEqualTo("/");
        });
    }

    @Test
    @DisplayName("测试当 enabled=false 时完全不装配 OpenAPI Bean")
    void testDisabledConfiguration() {
        contextRunner
                .withPropertyValues("ateng.boot.openapi.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(OpenAPI.class);
                    assertThat(context).doesNotHaveBean("openApiWebMvcConfigurer");
                    assertThat(context).doesNotHaveBean(GlobalHeaderCustomizer.class);
                    assertThat(context).doesNotHaveBean(OperationGovernanceCustomizer.class);
                    assertThat(context).doesNotHaveBean(SaTokenSecurityCustomizer.class);
                    assertThat(context).doesNotHaveBean(ResultCodeDictionaryCustomizer.class);
                    assertThat(context).doesNotHaveBean(StandardApiResponseCustomizer.class);
                    assertThat(context).doesNotHaveBean(SecuritySchemesCustomizer.class);
                    assertThat(context).doesNotHaveBean(OpenApiModelConverter.class);
                    assertThat(context).doesNotHaveBean(OpenApiExportHelper.class);
                    assertThat(context).doesNotHaveBean(OpenApiExportController.class);
                });
    }

    @Test
    @DisplayName("测试开启 export.enabled=true 时装配 OpenApiExportController")
    void testExportEnabledConfiguration() {
        contextRunner
                .withPropertyValues("ateng.boot.openapi.export.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenApiExportHelper.class);
                    assertThat(context).hasSingleBean(OpenApiExportController.class);
                });
    }

    @Test
    @DisplayName("测试自定义元数据与 Servers 列表绑定")
    void testCustomProperties() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.openapi.title=Custom Microservice API",
                        "ateng.boot.openapi.version=3.0.0",
                        "ateng.boot.openapi.description=Custom Description",
                        "ateng.boot.openapi.contact.name=Ateng",
                        "ateng.boot.openapi.contact.email=admin@example.com",
                        "ateng.boot.openapi.license.name=Apache 2.0",
                        "ateng.boot.openapi.license.url=https://www.apache.org/licenses/LICENSE-2.0",
                        "ateng.boot.openapi.servers[0].url=https://api.mygateway.com",
                        "ateng.boot.openapi.servers[0].description=Gateway Entry"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenAPI.class);
                    OpenAPI openAPI = context.getBean(OpenAPI.class);
                    Info info = openAPI.getInfo();
                    assertThat(info.getTitle()).isEqualTo("Custom Microservice API");
                    assertThat(info.getVersion()).isEqualTo("3.0.0");
                    assertThat(info.getDescription()).isEqualTo("Custom Description");
                    assertThat(info.getContact()).isNotNull();
                    assertThat(info.getContact().getName()).isEqualTo("Ateng");
                    assertThat(info.getContact().getEmail()).isEqualTo("admin@example.com");
                    assertThat(info.getLicense()).isNotNull();
                    assertThat(info.getLicense().getName()).isEqualTo("Apache 2.0");

                    assertThat(openAPI.getServers()).hasSize(1);
                    assertThat(openAPI.getServers().get(0).getUrl()).isEqualTo("https://api.mygateway.com");
                    assertThat(openAPI.getServers().get(0).getDescription()).isEqualTo("Gateway Entry");
                });
    }

    @Test
    @DisplayName("测试当 redirect-docs=false 时不注册重定向配置")
    void testRedirectDocsDisabled() {
        contextRunner
                .withPropertyValues("ateng.boot.openapi.redirect-docs=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenAPI.class);
                    assertThat(context).doesNotHaveBean("openApiWebMvcConfigurer");
                });
    }

    @Test
    @DisplayName("测试用户显式声明 OpenAPI Bean 时支持平滑覆盖 (@ConditionalOnMissingBean)")
    void testCustomOpenApiBeanOverride() {
        contextRunner
                .withUserConfiguration(CustomOpenApiConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenAPI.class);
                    OpenAPI openAPI = context.getBean(OpenAPI.class);
                    assertThat(openAPI.getInfo().getTitle()).isEqualTo("User Overridden API");
                });
    }

    @Test
    @DisplayName("测试用户自定义 GlobalHeaderCustomizer 支持平滑覆盖 (@ConditionalOnMissingBean)")
    void testCustomHeaderCustomizerOverride() {
        contextRunner
                .withUserConfiguration(CustomHeaderCustomizerConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(GlobalHeaderCustomizer.class);
                    GlobalHeaderCustomizer customizer = context.getBean(GlobalHeaderCustomizer.class);
                    assertThat(customizer).isInstanceOf(SubHeaderCustomizer.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomHeaderCustomizerConfig {
        @Bean
        public GlobalHeaderCustomizer globalHeaderCustomizer(OpenApiProperties properties) {
            return new SubHeaderCustomizer(properties);
        }
    }

    static class SubHeaderCustomizer extends GlobalHeaderCustomizer {
        public SubHeaderCustomizer(OpenApiProperties properties) {
            super(properties);
        }
    }

    @Test
    @DisplayName("测试用户自定义 OperationGovernanceCustomizer 支持平滑覆盖与开关绑定")
    void testCustomGovernanceCustomizerOverrideAndPropertyBinding() {
        contextRunner
                .withPropertyValues("ateng.boot.openapi.operation-governance-notes=false")
                .withUserConfiguration(CustomGovernanceCustomizerConfig.class)
                .run(context -> {
                    assertThat(context.getBean(OpenApiProperties.class).isOperationGovernanceNotes()).isFalse();
                    assertThat(context).hasSingleBean(OperationGovernanceCustomizer.class);
                    assertThat(context.getBean(OperationGovernanceCustomizer.class))
                            .isInstanceOf(SubGovernanceCustomizer.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomGovernanceCustomizerConfig {
        @Bean
        public OperationGovernanceCustomizer operationGovernanceCustomizer(OpenApiProperties properties) {
            return new SubGovernanceCustomizer(properties);
        }
    }

    static class SubGovernanceCustomizer extends OperationGovernanceCustomizer {
        public SubGovernanceCustomizer(OpenApiProperties properties) {
            super(properties);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomOpenApiConfig {
        @Bean
        public OpenAPI customOpenAPI() {
            return new OpenAPI().info(new Info().title("User Overridden API"));
        }
    }

    @Test
    @DisplayName("测试缺省 Sa-Token 依赖时平滑装配与 enabled=false/SATOKEN 物理切断不触发类加载失败")
    void testWithoutSaTokenClasspathIsolation() {
        FilteredClassLoader withoutSaToken = new FilteredClassLoader(
                candidate -> candidate.startsWith("cn.dev33.satoken."));

        // 1. 默认模式缺 Sa-Token：不装配 SaTokenSecurityCustomizer，GuardFilter 正常放行且零反射异常
        contextRunner
                .withClassLoader(withoutSaToken)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(SaTokenSecurityCustomizer.class);
                    assertThat(context).hasBean("openApiGuardFilterRegistration");

                    @SuppressWarnings("unchecked")
                    FilterRegistrationBean<OpenApiGuardFilter> reg =
                            (FilterRegistrationBean<OpenApiGuardFilter>) context.getBean("openApiGuardFilterRegistration");
                    OpenApiGuardFilter filter = reg.getFilter();
                    filter.afterPropertiesSet();

                    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/docs");
                    MockHttpServletResponse resp = new MockHttpServletResponse();
                    FilterChain chain = mock(FilterChain.class);
                    filter.doFilter(req, resp, chain);
                    verify(chain, times(1)).doFilter(req, resp);
                    // 确认类体反射内省不触发 NoClassDefFoundError
                    assertThat(OpenApiGuardFilter.class.getDeclaredMethods()).isNotEmpty();
                });

        // 2. enabled=false + mode=SATOKEN 且缺 Sa-Token：平滑待命并执行 404 物理切断
        contextRunner
                .withClassLoader(withoutSaToken)
                .withPropertyValues(
                        "ateng.boot.openapi.enabled=false",
                        "ateng.boot.openapi.guard.mode=SATOKEN"
                )
                .run(context -> {
                    @SuppressWarnings("unchecked")
                    FilterRegistrationBean<OpenApiGuardFilter> reg =
                            (FilterRegistrationBean<OpenApiGuardFilter>) context.getBean("openApiGuardFilterRegistration");
                    OpenApiGuardFilter filter = reg.getFilter();
                    filter.afterPropertiesSet();

                    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/docs");
                    MockHttpServletResponse resp = new MockHttpServletResponse();
                    filter.doFilter(req, resp, mock(FilterChain.class));
                    assertThat(resp.getStatus()).isEqualTo(404);
                });

        // 3. enabled=true + mode=SATOKEN 且缺 Sa-Token：使用隔离类加载器加载 OpenApiGuardFilter 并验证 Fail-Fast
        ClassLoader originalCl = Thread.currentThread().getContextClassLoader();
        try {
            Thread.currentThread().setContextClassLoader(withoutSaToken);
            OpenApiProperties props = new OpenApiProperties();
            props.setEnabled(true);
            props.getGuard().setMode(io.github.atengk.boot.openapi.properties.GuardMode.SATOKEN);
            OpenApiGuardFilter filter = new OpenApiGuardFilter(props);
            assertThatThrownBy(filter::afterPropertiesSet)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Sa-Token");
        } finally {
            Thread.currentThread().setContextClassLoader(originalCl);
        }
    }

    @Test
    @DisplayName("测试与 AtengSaTokenAutoConfiguration.OpenApiConfiguration 共存：唯一装配 SaTokenSecurityCustomizer、消除双锁头并自动汇聚文档白名单")
    void testCoexistenceWithAtengSaTokenEliminatesDuplicateLockAndAlignsWhitelist() {
        WebApplicationContextRunner coexistRunner = new WebApplicationContextRunner()
                .withUserConfiguration(CoexistenceSaTokenConfig.class)
                .withConfiguration(AutoConfigurations.of(
                        OpenApiAutoConfiguration.class,
                        AtengSaTokenAutoConfiguration.OpenApiConfiguration.class
                ));

        // 1. 启用状态：唯一 SaTokenSecurityCustomizer，无 SaTokenOpenApiCustomizer，且动态白名单已汇聚入拦截器
        coexistRunner.withPropertyValues("ateng.boot.satoken.interceptor.check-login=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(SaTokenSecurityCustomizer.class);
                    assertThat(context).doesNotHaveBean(SaTokenOpenApiCustomizer.class);
                    assertThat(context).hasSingleBean(OpenApiSaTokenWhitelistProvider.class);

                    AtengSaTokenInterceptor interceptor = context.getBean(AtengSaTokenInterceptor.class);
                    assertThat(interceptor.isWhitelisted("/docs")).isTrue();
                    assertThat(interceptor.isWhitelisted("/doc")).isTrue();
                    assertThat(interceptor.isWhitelisted("/swagger-ui.html")).isTrue();
                    assertThat(interceptor.isWhitelisted("/swagger-ui/index.html")).isTrue();
                    assertThat(interceptor.isWhitelisted("/v3/api-docs/admin")).isTrue();
                    assertThat(interceptor.isWhitelisted("/docs/export/json")).isFalse();
                });

        // 2. enabled=false 共存时：双模块 OpenAPI 锁头与白名单均不装配，拦截器不放行 /docs 与 /swagger-ui/**
        coexistRunner.withPropertyValues(
                        "ateng.boot.openapi.enabled=false",
                        "ateng.boot.satoken.interceptor.check-login=true"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(SaTokenSecurityCustomizer.class);
                    assertThat(context).doesNotHaveBean(SaTokenOpenApiCustomizer.class);
                    assertThat(context).doesNotHaveBean(OpenApiSaTokenWhitelistProvider.class);

                    AtengSaTokenInterceptor interceptor = context.getBean(AtengSaTokenInterceptor.class);
                    assertThat(interceptor.isWhitelisted("/docs")).isFalse();
                    assertThat(interceptor.isWhitelisted("/swagger-ui/index.html")).isFalse();
                });

        // 3. auto-whitelist=false 关闭动态白名单
        coexistRunner.withPropertyValues("ateng.boot.openapi.satoken.auto-whitelist=false")
                .run(context -> assertThat(context).doesNotHaveBean(OpenApiSaTokenWhitelistProvider.class));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SaTokenProperties.class)
    static class CoexistenceSaTokenConfig {

        @Bean
        public AtengSaTokenInterceptor atengSaTokenInterceptor(SaTokenProperties properties) {
            return new AtengSaTokenInterceptor(properties);
        }

        @Bean
        public AnonymousUrlProcessor anonymousUrlProcessor(
                ApplicationContext applicationContext,
                SaTokenProperties properties,
                AtengSaTokenInterceptor interceptor,
                ObjectProvider<SaTokenWhitelistProvider> whitelistProviders) {
            return new AnonymousUrlProcessor(applicationContext, properties, interceptor, whitelistProviders);
        }
    }

    @Test
    @DisplayName("测试 satoken.enabled 与旧配置 ateng.boot.satoken.openapi.enabled 开关条件及覆盖优先级")
    void testSaTokenSecurityCustomizerEnableConditions() {
        contextRunner.withPropertyValues("ateng.boot.openapi.satoken.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SaTokenSecurityCustomizer.class));

        contextRunner.withPropertyValues("ateng.boot.satoken.openapi.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SaTokenSecurityCustomizer.class));

        contextRunner.withPropertyValues(
                        "ateng.boot.satoken.openapi.enabled=false",
                        "ateng.boot.openapi.satoken.enabled=true"
                )
                .run(context -> assertThat(context).hasSingleBean(SaTokenSecurityCustomizer.class));
    }

    @Test
    @DisplayName("测试仅有纯 sa-token 而无 ateng-boot-satoken 类路径时平滑隔离装配")
    void testWithoutAtengSaTokenClasspathIsolation() {
        FilteredClassLoader withoutAtengSaToken = new FilteredClassLoader(
                candidate -> candidate.startsWith("io.github.atengk.boot.satoken."));

        contextRunner.withClassLoader(withoutAtengSaToken)
                .run(context -> {
                    assertThat(context).hasSingleBean(SaTokenSecurityCustomizer.class);
                    assertThat(context).hasBean("openApiGuardFilterRegistration");
                    assertThat(context).doesNotHaveBean("openApiSaTokenWhitelistProvider");
                });
    }
}
