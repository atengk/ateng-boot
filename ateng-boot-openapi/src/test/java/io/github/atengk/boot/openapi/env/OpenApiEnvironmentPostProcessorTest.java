package io.github.atengk.boot.openapi.env;

import io.github.atengk.boot.openapi.autoconfigure.OpenApiAutoConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultBootstrapContext;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.env.EnvironmentPostProcessorsFactory;
import org.springframework.boot.logging.DeferredLogs;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * {@link OpenApiEnvironmentPostProcessor} 双关防呆环境后处理器单元测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@DisplayName("OpenApiEnvironmentPostProcessor 双关防呆单元测试")
class OpenApiEnvironmentPostProcessorTest {

    private final OpenApiEnvironmentPostProcessor processor = new OpenApiEnvironmentPostProcessor();

    @Test
    @DisplayName("默认及显式 enabled=true 时不注入禁用覆盖属性源")
    void shouldNotInjectWhenEnabled() {
        StandardEnvironment defaultEnv = new StandardEnvironment();
        processor.postProcessEnvironment(defaultEnv, new SpringApplication());
        assertThat(defaultEnv.getPropertySources().contains(OpenApiEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();

        StandardEnvironment explicitTrueEnv = new StandardEnvironment();
        explicitTrueEnv.getPropertySources().addFirst(new MapPropertySource("custom", Map.of(
                "ateng.boot.openapi.enabled", "true"
        )));
        processor.postProcessEnvironment(explicitTrueEnv, new SpringApplication());
        assertThat(explicitTrueEnv.getPropertySources().contains(OpenApiEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
    }

    @Test
    @DisplayName("enabled=false 时以最高优先级 addFirst 强制双关原生 springdoc 并覆盖显式开启配置")
    void shouldForceDisableSpringDocViaAddFirstWhenDisabled() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("appConfig", Map.of(
                "ateng.boot.openapi.enabled", "false",
                "springdoc.api-docs.enabled", "true",
                "springdoc.swagger-ui.enabled", "true"
        )));

        processor.postProcessEnvironment(env, new SpringApplication());

        assertThat(env.getPropertySources().contains(OpenApiEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isTrue();
        assertThat(env.getPropertySources().iterator().next().getName())
                .isEqualTo(OpenApiEnvironmentPostProcessor.PROPERTY_SOURCE_NAME);
        assertThat(env.getProperty("springdoc.api-docs.enabled", Boolean.class)).isFalse();
        assertThat(env.getProperty("springdoc.swagger-ui.enabled", Boolean.class)).isFalse();
    }

    @Test
    @DisplayName("重复调用保持幂等，启用恢复时移除残留覆盖属性源，null 环境防御不抛异常")
    void shouldBeIdempotentAndCleanUpWhenReEnabled() {
        assertThatCode(() -> processor.postProcessEnvironment(null, null)).doesNotThrowAnyException();

        StandardEnvironment env = new StandardEnvironment();
        Map<String, Object> appProps = new java.util.HashMap<>();
        appProps.put("ateng.boot.openapi.enabled", "false");
        env.getPropertySources().addLast(new MapPropertySource("mutableApp", appProps));

        processor.postProcessEnvironment(env, null);
        processor.postProcessEnvironment(env, null);

        assertThat(env.getPropertySources().contains(OpenApiEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isTrue();
        assertThat(env.getProperty("springdoc.api-docs.enabled", Boolean.class)).isFalse();

        appProps.put("ateng.boot.openapi.enabled", "true");
        processor.postProcessEnvironment(env, null);
        assertThat(env.getPropertySources().contains(OpenApiEnvironmentPostProcessor.PROPERTY_SOURCE_NAME)).isFalse();
        assertThat(env.getProperty("springdoc.api-docs.enabled")).isNull();
    }

    @Test
    @DisplayName("验证 Spring Boot 3.3 spring.factories 注册规范与 Order 优先级")
    void shouldRegisterInSpringFactoriesAndRespectOrder() throws Exception {
        assertThat(processor.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE - 10);

        Path classesRoot = Path.of(OpenApiAutoConfiguration.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path springFactoriesPath = classesRoot.resolve("META-INF/spring.factories");
        assertThat(Files.exists(springFactoriesPath)).isTrue();

        String content = Files.readString(springFactoriesPath, StandardCharsets.UTF_8);
        assertThat(content).doesNotContain("EnableAutoConfiguration");
        assertThat(content).contains("org.springframework.boot.env.EnvironmentPostProcessor");
        assertThat(content).contains(OpenApiEnvironmentPostProcessor.class.getName());

        EnvironmentPostProcessorsFactory factory = EnvironmentPostProcessorsFactory.fromSpringFactories(getClass().getClassLoader());
        assertThat(factory.getEnvironmentPostProcessors(new DeferredLogs(), new DefaultBootstrapContext()))
                .anyMatch(OpenApiEnvironmentPostProcessor.class::isInstance);

        ImportCandidates candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader());
        assertThat(candidates.getCandidates()).contains(OpenApiAutoConfiguration.class.getName());
    }
}
