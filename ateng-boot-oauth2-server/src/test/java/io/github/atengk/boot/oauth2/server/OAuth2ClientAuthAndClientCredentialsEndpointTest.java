package io.github.atengk.boot.oauth2.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.PasswordUtil;
import io.github.atengk.boot.oauth2.server.autoconfigure.AtengOAuth2ServerAutoConfiguration;
import io.github.atengk.boot.oauth2.server.client.InMemoryOAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenIssuedEvent;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ServerResultCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2TokenGenerator;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Field;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 客户端认证、{@code client_credentials} 授权流、Web 共存防线与摘要存储离线测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class OAuth2ClientAuthAndClientCredentialsEndpointTest {

    private final WebApplicationContextRunner webRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    ValidationAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    AtengWebAutoConfiguration.class,
                    AtengOAuth2ServerAutoConfiguration.class
            ));

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    void shouldVerifyResultCodeUniquenessAndZeroSecretClientModel() {
        Set<Integer> seenCodes = new HashSet<>();
        for (OAuth2ServerResultCode item : OAuth2ServerResultCode.values()) {
            assertThat(item.getCode()).isBetween(67001, 67999);
            assertThat(seenCodes.add(item.getCode())).isTrue();
        }
        assertThat(seenCodes).hasSize(16);

        for (Field field : OAuth2Client.class.getDeclaredFields()) {
            assertThat(field.getName().toLowerCase()).doesNotContain("secret");
        }
    }

    @Test
    void shouldSupportBasicUrlDecodingPostAuthRejectConflictsAndCoexistWithAtengWeb() {
        String rawSecretWithSpecialChars = "sec+ret/with:special=chars";
        String pbkdf2Secret = PasswordUtil.hash(rawSecretWithSpecialChars, 10_000);

        webRunner
                .withPropertyValues(
                        "ateng.boot.web.long-to-string=true",
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.clients.m2m-basic.client-type=CONFIDENTIAL",
                        "ateng.boot.oauth2.server.clients.m2m-basic.client-secret={pbkdf2}" + pbkdf2Secret,
                        "ateng.boot.oauth2.server.clients.m2m-basic.token-endpoint-auth-methods[0]=CLIENT_SECRET_BASIC",
                        "ateng.boot.oauth2.server.clients.m2m-basic.token-endpoint-auth-methods[1]=CLIENT_SECRET_POST",
                        "ateng.boot.oauth2.server.clients.m2m-basic.authorized-grant-types[0]=CLIENT_CREDENTIALS",
                        "ateng.boot.oauth2.server.clients.m2m-basic.allowed-scopes[0]=api:read",
                        "ateng.boot.oauth2.server.clients.m2m-basic.allowed-scopes[1]=api:write",
                        "ateng.boot.oauth2.server.clients.m2m-basic.access-token-ttl=600s",
                        "ateng.boot.oauth2.server.clients.m2m-basic.tenant-id=tenant-a"
                )
                .withUserConfiguration(EventAndClockTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    MutableTestClock clock = context.getBean(MutableTestClock.class);
                    EventRecorder recorder = context.getBean(EventRecorder.class);

                    // 1. RFC 6749 §2.3.1 URL 编码 Basic 认证成功且保持 expires_in 为原生 JSON Number
                    String basicCred = URLEncoder.encode("m2m-basic", StandardCharsets.UTF_8)
                            + ":" + URLEncoder.encode(rawSecretWithSpecialChars, StandardCharsets.UTF_8);
                    String basicHeader = "Basic " + Base64.getEncoder()
                            .encodeToString(basicCred.getBytes(StandardCharsets.UTF_8));

                    MvcResult tokenResult = mockMvc.perform(post("/oauth2/token")
                                    .header(HttpHeaders.AUTHORIZATION, basicHeader)
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .content("grant_type=client_credentials&scope=api:read"))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                            .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                            .andExpect(jsonPath("$.token_type").value("Bearer"))
                            .andExpect(jsonPath("$.scope").value("api:read"))
                            .andExpect(jsonPath("$.refresh_token").doesNotExist())
                            .andExpect(jsonPath("$.id_token").doesNotExist())
                            .andReturn();

                    JsonNode tokenJson = JsonUtil.readTree(tokenResult.getResponse().getContentAsString());
                    assertThat(tokenJson.get("expires_in").isNumber()).isTrue();
                    assertThat(tokenJson.get("expires_in").asLong()).isEqualTo(600L);

                    String rawAccessToken = tokenJson.get("access_token").asText();
                    assertThat(rawAccessToken).isNotBlank();
                    // 校验持久层仅保存 SHA-256 摘要，用原文查不到记录
                    assertThat(tokenStore.findAccessTokenByHash(rawAccessToken)).isNull();
                    String expectedHash = OAuth2TokenGenerator.hashToken(rawAccessToken);
                    OAuth2AccessToken stored = tokenStore.findAccessTokenByHash(expectedHash);
                    assertThat(stored).isNotNull();
                    assertThat(stored.getTenantId()).isEqualTo("tenant-a");
                    assertThat(stored.getGrantType()).isEqualTo(OAuth2GrantType.CLIENT_CREDENTIALS);

                    // 校验发布零凭据事件
                    assertThat(recorder.events).hasSize(1);
                    OAuth2TokenIssuedEvent evt = recorder.events.get(0);
                    assertThat(evt.getClientId()).isEqualTo("m2m-basic");
                    assertThat(evt.getTenantId()).isEqualTo("tenant-a");
                    assertThat(evt.getScopes()).containsExactly("api:read");

                    // 校验门面 validateAccessToken 与可注入 Clock 过期控制
                    assertThat(template.validateAccessToken(rawAccessToken)).isNotNull();
                    clock.advance(Duration.ofSeconds(601));
                    assertThat(template.validateAccessToken(rawAccessToken)).isNull();

                    // 2. 同时使用 Basic 与表单 client_secret 必须返回 HTTP 400 invalid_request（且不被 GlobalExceptionHandler 包装）
                    mockMvc.perform(post("/oauth2/token")
                                    .header(HttpHeaders.AUTHORIZATION, basicHeader)
                                    .param("grant_type", "client_credentials")
                                    .param("client_id", "m2m-basic")
                                    .param("client_secret", rawSecretWithSpecialChars))
                            .andExpect(status().isBadRequest())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                            .andExpect(jsonPath("$.error").value("invalid_request"))
                            .andExpect(jsonPath("$.code").doesNotExist());

                    // 3. Basic 秘钥错误必须返回 HTTP 401 invalid_client 与 WWW-Authenticate: Basic
                    String wrongBasic = "Basic " + Base64.getEncoder()
                            .encodeToString("m2m-basic:wrong-secret".getBytes(StandardCharsets.UTF_8));
                    mockMvc.perform(post("/oauth2/token")
                                    .header(HttpHeaders.AUTHORIZATION, wrongBasic)
                                    .param("grant_type", "client_credentials"))
                            .andExpect(status().isUnauthorized())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                            .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"oauth2\""))
                            .andExpect(jsonPath("$.error").value("invalid_client"))
                            .andExpect(jsonPath("$.code").doesNotExist());

                    // 4. 越权请求不允许的 scope 返回 HTTP 400 invalid_scope
                    mockMvc.perform(post("/oauth2/token")
                                    .param("grant_type", "client_credentials")
                                    .param("client_id", "m2m-basic")
                                    .param("client_secret", rawSecretWithSpecialChars)
                                    .param("scope", "admin:all"))
                            .andExpect(status().isBadRequest())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                            .andExpect(jsonPath("$.error").value("invalid_scope"));

                    // 5. 不支持的 grant_type 返回 HTTP 400 unsupported_grant_type
                    mockMvc.perform(post("/oauth2/token")
                                    .header(HttpHeaders.AUTHORIZATION, basicHeader)
                                    .param("grant_type", "password"))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("unsupported_grant_type"));
                });
    }

    @Test
    void shouldSupportSymmetricRuntimeClientRegistrationAndNoopVerification() {
        InMemoryOAuth2ClientLoader loader = new InMemoryOAuth2ClientLoader();
        OAuth2Client client = OAuth2Client.builder()
                .clientId("dynamic-service")
                .clientType(OAuth2ClientType.CONFIDENTIAL)
                .addAuthMethod(OAuth2ClientAuthMethod.CLIENT_SECRET_POST)
                .addGrantType(OAuth2GrantType.CLIENT_CREDENTIALS)
                .addAllowedScope("metrics:read")
                .build();

        loader.register(client, "{noop}test-local-secret");
        assertThat(loader.contains("dynamic-service")).isTrue();
        assertThat(loader.verifyClientSecret("dynamic-service", "test-local-secret")).isTrue();
        assertThat(loader.verifyClientSecret("dynamic-service", "wrong")).isFalse();
        assertThat(loader.listClients()).hasSize(1);

        assertThat(loader.unregister("dynamic-service")).isTrue();
        assertThat(loader.contains("dynamic-service")).isFalse();
        assertThat(loader.loadByClientId("dynamic-service")).isNull();
    }

    @Configuration(proxyBeanMethods = false)
    static class EventAndClockTestConfig {

        @Bean
        MutableTestClock mutableTestClock() {
            return new MutableTestClock(Instant.parse("2026-12-14T00:00:00Z"));
        }

        @Bean
        EventRecorder eventRecorder() {
            return new EventRecorder();
        }
    }

    static class EventRecorder implements ApplicationListener<OAuth2TokenIssuedEvent> {
        final List<OAuth2TokenIssuedEvent> events = new ArrayList<>();

        @Override
        public void onApplicationEvent(OAuth2TokenIssuedEvent event) {
            events.add(event);
        }
    }

    static final class MutableTestClock extends Clock {
        private Instant current;

        MutableTestClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration duration) {
            this.current = this.current.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
