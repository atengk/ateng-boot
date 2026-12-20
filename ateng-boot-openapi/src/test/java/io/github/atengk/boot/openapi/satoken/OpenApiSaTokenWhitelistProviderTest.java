package io.github.atengk.boot.openapi.satoken;

import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link OpenApiSaTokenWhitelistProvider} 最小权限动态白名单单元测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@DisplayName("OpenApiSaTokenWhitelistProvider 最小权限动态白名单单元测试")
class OpenApiSaTokenWhitelistProviderTest {

    @Test
    @DisplayName("默认启用配置按最小权限返回基础入口与 /docs、/doc，不放行未开启的导出路径")
    void shouldReturnDefaultMinimalWhitelist() {
        OpenApiProperties properties = new OpenApiProperties();
        OpenApiSaTokenWhitelistProvider provider = new OpenApiSaTokenWhitelistProvider(properties, new MockEnvironment());

        Set<String> whitelist = provider.getWhitelist();

        assertThat(whitelist).containsExactlyInAnyOrder(
                "/swagger-ui.html",
                "/swagger-ui",
                "/swagger-ui/**",
                "/v3/api-docs",
                "/v3/api-docs/**",
                "/webjars/**",
                "/swagger-resources/**",
                "/docs",
                "/doc"
        );
        assertThat(whitelist).doesNotContain("/docs/export/**");
    }

    @Test
    @DisplayName("按 redirect-docs 与 export.enabled 动态裁剪条件入口")
    void shouldRespectRedirectDocsAndExportFlags() {
        OpenApiProperties properties = new OpenApiProperties();
        properties.setRedirectDocs(false);
        properties.getExport().setEnabled(true);

        OpenApiSaTokenWhitelistProvider provider = new OpenApiSaTokenWhitelistProvider(properties, new MockEnvironment());
        Set<String> whitelist = provider.getWhitelist();

        assertThat(whitelist).contains("/docs/export/**", "/swagger-ui/**", "/v3/api-docs/**");
        assertThat(whitelist).doesNotContain("/docs", "/doc");
    }

    @Test
    @DisplayName("openapi.enabled=false 或 auto-whitelist=false 时返回空集合")
    void shouldReturnEmptyWhenDisabledOrAutoWhitelistOff() {
        OpenApiProperties disabledProps = new OpenApiProperties();
        disabledProps.setEnabled(false);
        assertThat(new OpenApiSaTokenWhitelistProvider(disabledProps, new MockEnvironment()).getWhitelist()).isEmpty();

        OpenApiProperties autoWhitelistOffProps = new OpenApiProperties();
        autoWhitelistOffProps.getSatoken().setAutoWhitelist(false);
        assertThat(new OpenApiSaTokenWhitelistProvider(autoWhitelistOffProps, new MockEnvironment()).getWhitelist()).isEmpty();
    }

    @Test
    @DisplayName("自动规范化并纳入自定义 springdoc.swagger-ui.path 与 springdoc.api-docs.path")
    void shouldIncludeCustomSpringDocPaths() {
        OpenApiProperties properties = new OpenApiProperties();
        MockEnvironment dirUiEnv = new MockEnvironment()
                .withProperty("springdoc.swagger-ui.path", "custom-swagger/")
                .withProperty("springdoc.api-docs.path", "/internal/openapi-spec/");

        Set<String> dirWhitelist = new OpenApiSaTokenWhitelistProvider(properties, dirUiEnv).getWhitelist();
        assertThat(dirWhitelist).contains(
                "/custom-swagger",
                "/custom-swagger/**",
                "/internal/openapi-spec",
                "/internal/openapi-spec/**"
        );

        MockEnvironment htmlUiEnv = new MockEnvironment()
                .withProperty("springdoc.swagger-ui.path", "/api-doc.html");
        Set<String> htmlWhitelist = new OpenApiSaTokenWhitelistProvider(properties, htmlUiEnv).getWhitelist();
        assertThat(htmlWhitelist).contains("/api-doc.html");
        assertThat(htmlWhitelist).doesNotContain("/api-doc.html/**");
    }

    @Test
    @DisplayName("安全守卫：拦截根路径、通配符、空白/查询/矩阵参数及路径穿越，绝不误放行全站或任意接口")
    void shouldRejectDangerousCustomPaths() {
        OpenApiProperties properties = new OpenApiProperties();
        String[] dangerousUiPaths = {
                "/",
                " / ",
                "/*",
                "/**",
                "/**/**",
                "/api/**",
                "*.html",
                "/swagger/../secret",
                "/swagger ui",
                "/docs?debug=true",
                "/docs;jsessionid=1"
        };
        for (String dangerous : dangerousUiPaths) {
            MockEnvironment env = new MockEnvironment()
                    .withProperty("springdoc.swagger-ui.path", dangerous)
                    .withProperty("springdoc.api-docs.path", "/**");
            Set<String> whitelist = new OpenApiSaTokenWhitelistProvider(properties, env).getWhitelist();
            assertThat(whitelist)
                    .as("Dangerous path [%s] must never be added to whitelist", dangerous)
                    .containsExactlyInAnyOrder(
                            "/swagger-ui.html",
                            "/swagger-ui",
                            "/swagger-ui/**",
                            "/v3/api-docs",
                            "/v3/api-docs/**",
                            "/webjars/**",
                            "/swagger-resources/**",
                            "/docs",
                            "/doc"
                    );
        }
    }
}
