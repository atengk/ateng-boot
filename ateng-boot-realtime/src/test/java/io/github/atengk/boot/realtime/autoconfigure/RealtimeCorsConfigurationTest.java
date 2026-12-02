package io.github.atengk.boot.realtime.autoconfigure;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.lang.reflect.Method;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * WebSocket 与 SSE 统一 CORS 防呆校验及装配测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@DisplayName("Realtime CORS 统一装配与防呆校验测试")
class RealtimeCorsConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebMvcAutoConfiguration.class, AtengRealtimeAutoConfiguration.class));

    @Test
    @DisplayName("allow-credentials=true 与无边界通配符组合启动期 Fail-Fast")
    void testUnboundedWildcardWithAllowCredentialsFailsFast() {
        for (String wildcard : new String[]{"*", "http://*", "https://*", "*://*"}) {
            runner.withPropertyValues(
                    "ateng.boot.realtime.cors.allowed-origins[0]=" + wildcard,
                    "ateng.boot.realtime.cors.allow-credentials=true"
            ).run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                        .hasRootCauseInstanceOf(IllegalStateException.class);
            });
        }
    }

    @Test
    @DisplayName("受限子域模式搭配 allow-credentials=true 正常放行并映射至 SSE 端点")
    void testRestrictedSubdomainWithAllowCredentialsAndSseMapping() {
        runner.withPropertyValues(
                "ateng.boot.realtime.sse.path=/sse/custom",
                "ateng.boot.realtime.cors.allowed-origins[0]=https://*.example.com",
                "ateng.boot.realtime.cors.allowed-origins[1]=http://localhost:*",
                "ateng.boot.realtime.cors.allow-credentials=true"
        ).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasBean("realtimeSseCorsWebMvcConfigurer");
            WebMvcConfigurer configurer = context.getBean("realtimeSseCorsWebMvcConfigurer", WebMvcConfigurer.class);
            CorsRegistry registry = new CorsRegistry();
            configurer.addCorsMappings(registry);

            Map<String, CorsConfiguration> configs = extractCorsConfigurations(registry);
            assertThat(configs).containsKey("/sse/custom");
            CorsConfiguration config = configs.get("/sse/custom");
            assertThat(config.getAllowedOriginPatterns()).containsExactly("https://*.example.com", "http://localhost:*");
            assertThat(config.getAllowCredentials()).isTrue();
            assertThat(config.getAllowedMethods()).containsExactly("GET", "OPTIONS");

            assertThat(config.checkOrigin("https://ops.example.com")).isEqualTo("https://ops.example.com");
            assertThat(config.checkOrigin("https://evil.com")).isNull();
        });
    }

    @Test
    @DisplayName("allowed-origins 配置为空列表时 SSE 不注册任何跨域放行映射（仅同源）")
    void testEmptyAllowedOriginsSseSameOriginOnly() {
        runner.withPropertyValues(
                "ateng.boot.realtime.cors.allowed-origins="
        ).run(context -> {
            assertThat(context).hasNotFailed();
            WebMvcConfigurer configurer = context.getBean("realtimeSseCorsWebMvcConfigurer", WebMvcConfigurer.class);
            CorsRegistry registry = new CorsRegistry();
            configurer.addCorsMappings(registry);

            Map<String, CorsConfiguration> configs = extractCorsConfigurations(registry);
            assertThat(configs).isEmpty();
        });
    }

    @SuppressWarnings("unchecked")
    private Map<String, CorsConfiguration> extractCorsConfigurations(CorsRegistry registry) throws Exception {
        Method method = CorsRegistry.class.getDeclaredMethod("getCorsConfigurations");
        method.setAccessible(true);
        return (Map<String, CorsConfiguration>) method.invoke(registry);
    }
}
