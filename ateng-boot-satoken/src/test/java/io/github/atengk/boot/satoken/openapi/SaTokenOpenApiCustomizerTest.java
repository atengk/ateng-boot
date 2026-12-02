package io.github.atengk.boot.satoken.openapi;

import io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SaTokenOpenApiCustomizer OpenAPI / Knife4j 鉴权组件定制器单元测试
 *
 * @author Ateng
 * @since 2026-10-17
 */
@DisplayName("SaTokenOpenApiCustomizer 鉴权组件定制器单元测试")
class SaTokenOpenApiCustomizerTest {

    @Test
    @DisplayName("测试自动注入 SecurityScheme 与 SecurityRequirement")
    void testCustomiseOpenAPI() {
        SaTokenProperties properties = new SaTokenProperties();
        properties.getOpenapi().setTokenName("custom-token");

        SaTokenOpenApiCustomizer customizer = new SaTokenOpenApiCustomizer(properties);

        OpenAPI openAPI = new OpenAPI();
        customizer.customise(openAPI);

        assertThat(openAPI.getComponents()).isNotNull();
        assertThat(openAPI.getComponents().getSecuritySchemes()).containsKey("custom-token");

        SecurityScheme scheme = openAPI.getComponents().getSecuritySchemes().get("custom-token");
        assertThat(scheme.getType()).isEqualTo(SecurityScheme.Type.APIKEY);
        assertThat(scheme.getName()).isEqualTo("custom-token");
        assertThat(scheme.getIn()).isEqualTo(SecurityScheme.In.HEADER);

        assertThat(openAPI.getSecurity()).isNotEmpty();
        SecurityRequirement requirement = openAPI.getSecurity().get(0);
        assertThat(requirement).containsKey("custom-token");
    }

    @Test
    @DisplayName("测试 null 保护防御")
    void testNullProtection() {
        SaTokenProperties properties = new SaTokenProperties();
        SaTokenOpenApiCustomizer customizer = new SaTokenOpenApiCustomizer(properties);

        // 验证传入 null 时不抛异常
        customizer.customise(null);
    }

    @Test
    @DisplayName("测试重复调用与预先存在同名 SecurityScheme 时保持幂等防重")
    void testIdempotentCustomise() {
        SaTokenProperties properties = new SaTokenProperties();
        properties.getOpenapi().setTokenName("custom-token");

        SaTokenOpenApiCustomizer customizer = new SaTokenOpenApiCustomizer(properties);
        OpenAPI openAPI = new OpenAPI();

        customizer.customise(openAPI);
        customizer.customise(openAPI);

        assertThat(openAPI.getComponents().getSecuritySchemes()).hasSize(1);
        assertThat(openAPI.getComponents().getSecuritySchemes()).containsKey("custom-token");
        assertThat(openAPI.getSecurity()).hasSize(1);
        assertThat(openAPI.getSecurity().get(0)).containsKey("custom-token");
    }

    @Test
    @DisplayName("测试独立模式装配与存在 OpenApiAutoConfiguration 类时的共存退让条件")
    void testStandaloneAssemblyAndCoexistenceYieldCondition() {
        ConditionalOnMissingClass missingClass = AtengSaTokenAutoConfiguration.OpenApiConfiguration.class
                .getAnnotation(ConditionalOnMissingClass.class);
        assertThat(missingClass).isNotNull();
        assertThat(missingClass.value())
                .containsExactly("io.github.atengk.boot.openapi.autoconfigure.OpenApiAutoConfiguration");

        WebApplicationContextRunner runner = new WebApplicationContextRunner()
                .withUserConfiguration(SaTokenPropsConfig.class)
                .withConfiguration(AutoConfigurations.of(AtengSaTokenAutoConfiguration.OpenApiConfiguration.class));

        runner.run(context -> assertThat(context).hasSingleBean(SaTokenOpenApiCustomizer.class));
        runner.withPropertyValues("ateng.boot.satoken.openapi.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SaTokenOpenApiCustomizer.class));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SaTokenProperties.class)
    static class SaTokenPropsConfig {
    }
}
