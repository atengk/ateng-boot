package io.github.atengk.boot.observability.autoconfigure;

import io.github.atengk.boot.observability.security.ActuatorEndpointSecurityFilter;
import io.github.atengk.boot.observability.security.ReactiveActuatorEndpointSecurityFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AtengReactiveSecurityAutoConfiguration 自动装配单元测试
 *
 * @author Ateng
 * @since 2026-11-28
 */
@DisplayName("AtengReactiveSecurityAutoConfiguration 自动装配单元测试")
class AtengReactiveSecurityAutoConfigurationTest {

    private final ReactiveWebApplicationContextRunner reactiveContextRunner = new ReactiveWebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AtengObservabilityAutoConfiguration.class,
                    AtengSecurityAutoConfiguration.class,
                    AtengReactiveSecurityAutoConfiguration.class
            ));

    private final WebApplicationContextRunner servletContextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AtengObservabilityAutoConfiguration.class,
                    AtengSecurityAutoConfiguration.class,
                    AtengReactiveSecurityAutoConfiguration.class
            ));

    private final ApplicationContextRunner nonWebContextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AtengObservabilityAutoConfiguration.class,
                    AtengSecurityAutoConfiguration.class,
                    AtengReactiveSecurityAutoConfiguration.class
            ));

    @Test
    @DisplayName("Reactive Web 环境下默认装配 ReactiveActuatorEndpointSecurityFilter 且不装配 Servlet 版过滤器")
    void testReactiveWebAutoConfiguration() {
        reactiveContextRunner
                .withPropertyValues(
                        "ateng.boot.observability.security.token=reactive-auto-secret",
                        "ateng.boot.observability.security.stealth-mode=true"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(AtengReactiveSecurityAutoConfiguration.class);
                    assertThat(context).hasSingleBean(ReactiveActuatorEndpointSecurityFilter.class);
                    assertThat(context).doesNotHaveBean(ActuatorEndpointSecurityFilter.class);

                    ReactiveActuatorEndpointSecurityFilter filter =
                            context.getBean(ReactiveActuatorEndpointSecurityFilter.class);
                    MockServerWebExchange exchange = MockServerWebExchange.from(
                            MockServerHttpRequest.get("/actuator/env").build()
                    );
                    AtomicBoolean passed = new AtomicBoolean(false);
                    filter.filter(exchange, ex -> {
                        passed.set(true);
                        return Mono.empty();
                    }).block();
                    assertThat(passed.get()).isFalse();
                    assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                });
    }

    @Test
    @DisplayName("Servlet Web 与非 Web 环境下严禁激活 Reactive 安全自动配置")
    void testSkippedInServletAndNonWebEnvironments() {
        servletContextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(AtengReactiveSecurityAutoConfiguration.class);
            assertThat(context).doesNotHaveBean(ReactiveActuatorEndpointSecurityFilter.class);
            assertThat(context).hasSingleBean(ActuatorEndpointSecurityFilter.class);
        });

        nonWebContextRunner.run(context -> {
            assertThat(context).doesNotHaveBean(AtengReactiveSecurityAutoConfiguration.class);
            assertThat(context).doesNotHaveBean(ReactiveActuatorEndpointSecurityFilter.class);
        });
    }

    @Test
    @DisplayName("lockdown-enabled=false 或 enabled=false 时跳过 Reactive 安全过滤器装配")
    void testDisabledByProperties() {
        reactiveContextRunner
                .withPropertyValues("ateng.boot.observability.security.lockdown-enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(AtengReactiveSecurityAutoConfiguration.class);
                    assertThat(context).doesNotHaveBean(ReactiveActuatorEndpointSecurityFilter.class);
                });

        reactiveContextRunner
                .withPropertyValues("ateng.boot.observability.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(AtengReactiveSecurityAutoConfiguration.class);
                    assertThat(context).doesNotHaveBean(ReactiveActuatorEndpointSecurityFilter.class);
                });
    }
}
