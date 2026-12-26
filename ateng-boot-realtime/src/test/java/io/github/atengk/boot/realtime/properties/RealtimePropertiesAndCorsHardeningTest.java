package io.github.atengk.boot.realtime.properties;

import io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration;
import io.github.atengk.boot.realtime.autoconfigure.RealtimeCorsSupport;
import io.github.atengk.boot.realtime.cluster.RealtimeRedisKeyResolver;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketConfigurer;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;
import org.springframework.web.socket.server.support.OriginHandshakeInterceptor;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 配置强校验、CORS 结构化通配符拦截、Origin 前置顺序、白名单自动豁免与 Redis 键前缀解析对抗测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("配置边界校验、CORS/Origin 防御与白名单/前缀解析测试")
class RealtimePropertiesAndCorsHardeningTest {

    private static Errors validate(RealtimeProperties props) {
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(props, "realtimeProperties");
        props.validate(props, errors);
        return errors;
    }

    @Test
    @DisplayName("RealtimeProperties 校验器拦截倒挂超时、负容量、路径冲突、保留 sse 端点与控制字符")
    void testPropertiesValidatorCatchesAllInvalidBoundaries() {
        // 1. 默认配置应 100% 合法
        assertThat(validate(new RealtimeProperties()).hasErrors()).isFalse();

        // 2. heartbeat.idleTimeout <= interval 倒挂拦截
        RealtimeProperties invertedHb = new RealtimeProperties();
        invertedHb.getHeartbeat().setInterval(Duration.ofSeconds(30));
        invertedHb.getHeartbeat().setIdleTimeout(Duration.ofSeconds(30));
        assertThat(validate(invertedHb).hasErrors()).isTrue();

        // 3. DataSize 溢出 int 或 <= 0
        RealtimeProperties badSize = new RealtimeProperties();
        badSize.getWebsocket().setSendBufferLimit(DataSize.ofGigabytes(3));
        assertThat(validate(badSize).hasErrors()).isTrue();

        // 4. WebSocket 与 SSE 路径冲突
        RealtimeProperties pathConflict = new RealtimeProperties();
        pathConflict.getWebsocket().setPath("/realtime/stream");
        pathConflict.getSse().setPath("/realtime/stream");
        assertThat(validate(pathConflict).hasErrors()).isTrue();

        // 5. 保留端点名 sse 被占用的拦截
        RealtimeProperties reservedEndpoint = new RealtimeProperties();
        RealtimeProperties.WebSocketEndpointProperties ep = new RealtimeProperties.WebSocketEndpointProperties();
        ep.setPath("/ws/custom");
        reservedEndpoint.getWebsocket().getEndpoints().put("sse", ep);
        assertThat(validate(reservedEndpoint).hasErrors()).isTrue();

        // 6. 路径或 Topic 含 CRLF 控制字符
        RealtimeProperties controlChar = new RealtimeProperties();
        controlChar.getCluster().setTopic("ateng:realtime\r\n:bad");
        assertThat(validate(controlChar).hasErrors()).isTrue();

        // 7. maxTotalConnections < 0 与 ticket.defaultTtl > maxTtl
        RealtimeProperties badQuota = new RealtimeProperties();
        badQuota.getSession().setMaxTotalConnections(-1);
        badQuota.getAuth().getTicket().setDefaultTtl(Duration.ofMinutes(5));
        badQuota.getAuth().getTicket().setMaxTtl(Duration.ofMinutes(1));
        Errors quotaErrors = validate(badQuota);
        assertThat(quotaErrors.getErrorCount()).isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("CORS 结构化解析拦截 https://*:*、https://*.*、** 与 null 等全开放模式")
    void testCorsStructuralWildcardDetection() {
        for (String dangerous : List.of("*", "**", "https://*:*", "http://*.*", "https://*", "null", "NULL")) {
            RealtimeProperties.CorsProperties cors = new RealtimeProperties.CorsProperties();
            cors.setAllowCredentials(true);
            cors.setAllowedOrigins(List.of(dangerous));
            assertThatThrownBy(() -> RealtimeCorsSupport.validate(cors, false))
                    .as("Origin pattern [%s] must be rejected when allowCredentials=true", dangerous)
                    .isInstanceOf(IllegalStateException.class);
        }

        // 受限定子域白名单 + allowCredentials=true 合法放行
        RealtimeProperties.CorsProperties valid = new RealtimeProperties.CorsProperties();
        valid.setAllowCredentials(true);
        valid.setAllowedOrigins(List.of("https://*.example.com", "https://app.example.com:8443"));
        RealtimeCorsSupport.validate(valid, true);
    }

    @Test
    @DisplayName("OriginHandshakeInterceptor 必须置顶于所有业务鉴权拦截器之前，阻断恶意源提前核销一次性短票据")
    void testOriginHandshakeInterceptorPlacedFirstBeforeAuthInterceptors() {
        RealtimeProperties props = new RealtimeProperties();
        props.getCors().setAllowedOrigins(List.of("https://app.example.com"));

        HandshakeInterceptor mockAuthInterceptor = mock(HandshakeInterceptor.class);
        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("authInterceptor", mockAuthInterceptor);

        AtengWebSocketConfigurer configurer = new AtengWebSocketConfigurer(
                props, new AtengWebSocketHandler(), bf.getBeanProvider(HandshakeInterceptor.class));

        WebSocketHandlerRegistry registry = mock(WebSocketHandlerRegistry.class);
        WebSocketHandlerRegistration registration = mock(WebSocketHandlerRegistration.class);
        when(registry.addHandler(any(), anyString())).thenReturn(registration);
        when(registration.setAllowedOriginPatterns(any())).thenReturn(registration);
        when(registration.addInterceptors(any(HandshakeInterceptor[].class))).thenReturn(registration);

        configurer.registerWebSocketHandlers(registry);

        ArgumentCaptor<HandshakeInterceptor[]> captor = ArgumentCaptor.forClass(HandshakeInterceptor[].class);
        verify(registration).addInterceptors(captor.capture());
        HandshakeInterceptor[] chain = captor.getValue();
        assertThat(chain).hasSizeGreaterThanOrEqualTo(3);
        assertThat(chain[0]).isInstanceOf(OriginHandshakeInterceptor.class);
        assertThat(chain[chain.length - 1]).isSameAs(mockAuthInterceptor);
    }

    @Test
    @DisplayName("RealtimeSaTokenWhitelistConfiguration 自动向 Sa-Token 豁免 WS 多端点与 SSE 路径并支持开关关闭")
    void testSaTokenWhitelistAutoRegistration() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.realtime.websocket.path=/ws/main",
                        "ateng.boot.realtime.websocket.endpoints.screen.path=/ws/screen",
                        "ateng.boot.realtime.sse.path=/sse/events"
                )
                .run(context -> {
                    assertThat(context).hasBean("realtimeEndpointSaTokenWhitelistProvider");
                    SaTokenWhitelistProvider provider = context.getBean(
                            "realtimeEndpointSaTokenWhitelistProvider", SaTokenWhitelistProvider.class);
                    assertThat(provider.getWhitelist())
                            .contains("/ws/main", "/ws/screen", "/sse/events");
                });

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withPropertyValues("ateng.boot.realtime.auth.auto-register-satoken-whitelist=false")
                .run(context -> assertThat(context).doesNotHaveBean("realtimeEndpointSaTokenWhitelistProvider"));
    }

    @Test
    @DisplayName("RealtimeRedisKeyResolver 幂等拼接全局 ateng.boot.redis.key-prefix 并支持显式关闭")
    void testRedisKeyResolverPrefixAndOptOut() {
        MockEnvironment env = new MockEnvironment().withProperty("ateng.boot.redis.key-prefix", "prod:crm");
        RealtimeProperties enabledProps = new RealtimeProperties();
        RealtimeRedisKeyResolver resolver = new RealtimeRedisKeyResolver(enabledProps, env);
        assertThat(resolver.isPrefixActive()).isTrue();
        assertThat(resolver.resolveKey("ateng:realtime:broadcast")).isEqualTo("prod:crm:ateng:realtime:broadcast");
        // 已包含相同前缀时保持幂等
        assertThat(resolver.resolveKey("prod:crm:ateng:realtime:broadcast")).isEqualTo("prod:crm:ateng:realtime:broadcast");

        RealtimeProperties optOutProps = new RealtimeProperties();
        optOutProps.getCluster().setApplyRedisKeyPrefix(false);
        RealtimeRedisKeyResolver optOutResolver = new RealtimeRedisKeyResolver(optOutProps, env);
        assertThat(optOutResolver.isPrefixActive()).isFalse();
        assertThat(optOutResolver.resolveKey("ateng:realtime:broadcast")).isEqualTo("ateng:realtime:broadcast");
    }

    @Test
    @DisplayName("WebSocket 容器空闲超时预留 (interval + 15s) 缓冲避免容器 1001 抢断 GhostConnectionDetector 4004")
    void testServletContainerIdleTimeoutBuffer() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.realtime.heartbeat.interval=20s",
                        "ateng.boot.realtime.heartbeat.idle-timeout=60s"
                )
                .run(context -> {
                    ServletServerContainerFactoryBean container = context.getBean(ServletServerContainerFactoryBean.class);
                    assertThat(container.getMaxSessionIdleTimeout()).isEqualTo(60_000L + 20_000L + 15_000L);
                });
    }
}
