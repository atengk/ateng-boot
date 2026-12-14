package io.github.atengk.boot.oauth2.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.RsaUtil;
import io.github.atengk.boot.oauth2.server.autoconfigure.AtengOAuth2ServerAutoConfiguration;
import io.github.atengk.boot.oauth2.server.crypto.LocalRsaJwsKeyManager;
import io.github.atengk.boot.oauth2.server.enums.OAuth2KeyStatus;
import io.github.atengk.boot.oauth2.server.model.OAuth2SigningKey;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * OIDC Discovery 与多公钥轮换 JWKS 端点 {@code MockMvc} 黑盒测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class OAuth2DiscoveryAndJwksEndpointTest {

    private final WebApplicationContextRunner webRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    AtengOAuth2ServerAutoConfiguration.class
            ));

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    void shouldPublishDiscoveryMetadataAndCacheControlHeaders() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://idp.example.com",
                        "ateng.boot.oauth2.server.token.jwks-cache-max-age=600s"
                )
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    mockMvc.perform(get("/.well-known/openid-configuration"))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=600"))
                            .andExpect(jsonPath("$.issuer").value("https://idp.example.com"))
                            .andExpect(jsonPath("$.authorization_endpoint").value("https://idp.example.com/oauth2/authorize"))
                            .andExpect(jsonPath("$.token_endpoint").value("https://idp.example.com/oauth2/token"))
                            .andExpect(jsonPath("$.userinfo_endpoint").value("https://idp.example.com/oauth2/userinfo"))
                            .andExpect(jsonPath("$.jwks_uri").value("https://idp.example.com/oauth2/jwks.json".replace("/oauth2", "/.well-known")))
                            .andExpect(jsonPath("$.revocation_endpoint").value("https://idp.example.com/oauth2/revoke"))
                            .andExpect(jsonPath("$.end_session_endpoint").value("https://idp.example.com/oauth2/logout"))
                            .andExpect(jsonPath("$.id_token_signing_alg_values_supported[0]").value("RS256"))
                            .andExpect(jsonPath("$.code_challenge_methods_supported[0]").value("S256"));
                });
    }

    @Test
    void shouldPublishRetiredAndActiveKeysAndSupportRuntimeRotation() {
        KeyPair activePair = RsaUtil.generateKeyPair();
        KeyPair retiredPair = RsaUtil.generateKeyPair();
        String activePrivatePem = RsaUtil.encodePrivateKeyToPem(activePair.getPrivate());
        String retiredPublicPem = RsaUtil.encodePublicKeyToPem(retiredPair.getPublic());
        String expectedRetiredKid = RsaUtil.computeJwkThumbprint(retiredPair.getPublic());

        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://idp.example.com",
                        "ateng.boot.oauth2.server.jwk.keys[0].kid=key-active-v1",
                        "ateng.boot.oauth2.server.jwk.keys[0].status=ACTIVE",
                        "ateng.boot.oauth2.server.jwk.keys[0].private-key-pem=" + activePrivatePem,
                        "ateng.boot.oauth2.server.jwk.keys[1].status=RETIRED_VERIFY_ONLY",
                        "ateng.boot.oauth2.server.jwk.keys[1].public-key-pem=" + retiredPublicPem
                )
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    LocalRsaJwsKeyManager keyManager = context.getBean(LocalRsaJwsKeyManager.class);

                    // 1. 校验 JWKS 端点同时包含 ACTIVE 与 RETIRED_VERIFY_ONLY 两把公钥
                    MvcResult result = mockMvc.perform(get("/.well-known/jwks.json"))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "public, max-age=600"))
                            .andExpect(jsonPath("$.keys.length()").value(2))
                            .andExpect(jsonPath("$.keys[0].kid").value("key-active-v1"))
                            .andExpect(jsonPath("$.keys[1].kid").value(expectedRetiredKid))
                            .andReturn();

                    String oldJwt = template.signJwt(null, Map.of("sub", "alice", "iss", "https://idp.example.com"));

                    // 2. 运行期平滑轮换新密钥并保留旧激活密钥为 RETIRED_VERIFY_ONLY
                    KeyPair nextPair = RsaUtil.generateKeyPair();
                    keyManager.rotateKey(
                            new OAuth2SigningKey("key-active-v2", "RS256", OAuth2KeyStatus.ACTIVE,
                                    nextPair.getPublic(), nextPair.getPrivate()),
                            true
                    );

                    MvcResult rotatedResult = mockMvc.perform(get("/.well-known/jwks.json"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.keys.length()").value(3))
                            .andExpect(jsonPath("$.keys[0].kid").value("key-active-v2"))
                            .andExpect(jsonPath("$.keys[1].kid").value("key-active-v1"))
                            .andReturn();

                    JsonNode jwksTree = JsonUtil.readTree(rotatedResult.getResponse().getContentAsString());
                    Map<String, Object> oldPublicJwk = JsonUtil.parseMap(jwksTree.get("keys").get(1).toString());
                    RSAPublicKey oldPublicFromJwks = RsaUtil.parsePublicKeyFromJwk(oldPublicJwk);

                    String[] parts = oldJwt.split("\\.");
                    assertThat(RsaUtil.verifySha256(
                            (parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII),
                            Base64.getUrlDecoder().decode(parts[2]),
                            oldPublicFromJwks
                    )).isTrue();
                    assertThat(result.getResponse().getStatus()).isEqualTo(200);
                });
    }
}
