package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.code.SocialResultCode;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialUser;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * WechatOpenOAuthProvider 移动 App 原生 directExchangeUser 直传换码单元测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
class WechatOpenOAuthProviderTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private WechatOpenOAuthProvider provider;
    private SocialAppConfig config;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();
        httpClient = new RestClientSocialHttpClient(Duration.ofSeconds(3), Duration.ofSeconds(3), null);
        httpClient.setUrlRewriter(url -> {
            URI uri = URI.create(url);
            String pathAndQuery = (uri.getRawPath() != null ? uri.getRawPath() : "")
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
            return mockWebServer.url(pathAndQuery).toString();
        });
        provider = new WechatOpenOAuthProvider(httpClient);
        config = SocialAppConfig.builder()
                .appKey("wx_mobile_app")
                .provider("WECHAT_OPEN")
                .clientId("wx_app_id_mobile")
                .clientSecret("wx_secret_mobile_999")
                .build();
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @Test
    @DisplayName("directExchangeUser: 跳过 state 与 redirect_uri 直接换取 openId、unionId、资料与 SocialToken")
    void testDirectExchangeUserSuccess() throws InterruptedException {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"wx_app_tok\",\"refresh_token\":\"wx_app_ref\","
                        + "\"expires_in\":7200,\"scope\":\"snsapi_userinfo\","
                        + "\"openid\":\"wx_app_open_1\",\"unionid\":\"wx_app_union_1\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"openid\":\"wx_app_open_1\",\"unionid\":\"wx_app_union_1\","
                        + "\"nickname\":\"微信App用户\",\"headimgurl\":\"https://img.example.com/u1.png\"}"));

        SocialUser user = provider.directExchangeUser(config,
                SocialCallback.builder().code("native_wx_code").build());

        assertThat(user.getProvider()).isEqualTo("WECHAT_OPEN");
        assertThat(user.getAppKey()).isEqualTo("wx_mobile_app");
        assertThat(user.getProviderUserId()).isEqualTo("wx_app_open_1");
        assertThat(user.getOpenId()).isEqualTo("wx_app_open_1");
        assertThat(user.getUnionId()).isEqualTo("wx_app_union_1");
        assertThat(user.getNickname()).isEqualTo("微信App用户");
        assertThat(user.getAvatar()).isEqualTo("https://img.example.com/u1.png");
        assertThat(user.getToken()).isNotNull();
        assertThat(user.getToken().getAccessToken()).isEqualTo("wx_app_tok");
        assertThat(user.getToken().getRefreshToken()).isEqualTo("wx_app_ref");

        RecordedRequest tokenReq = mockWebServer.takeRequest();
        assertThat(tokenReq.getPath())
                .startsWith("/sns/oauth2/access_token")
                .contains("appid=wx_app_id_mobile")
                .contains("code=native_wx_code")
                .contains("grant_type=authorization_code")
                .doesNotContain("redirect_uri")
                .doesNotContain("state=");
        RecordedRequest userReq = mockWebServer.takeRequest();
        assertThat(userReq.getPath()).startsWith("/sns/userinfo");
    }

    @Test
    @DisplayName("directExchangeUser: extra.fetchUserInfo=false 时跳过 sns/userinfo 请求")
    void testDirectExchangeUserSkipUserInfo() {
        SocialAppConfig baseOnlyConfig = SocialAppConfig.builder()
                .appKey("wx_mobile_base")
                .provider("WECHAT_OPEN")
                .clientId("wx_app_id_mobile")
                .clientSecret("wx_secret_mobile_999")
                .extra(Map.of("fetchUserInfo", "false"))
                .build();

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"wx_base_tok\",\"expires_in\":7200,"
                        + "\"openid\":\"wx_base_open\",\"unionid\":\"wx_base_union\"}"));

        SocialUser user = provider.directExchangeUser(baseOnlyConfig,
                SocialCallback.builder().code("base_code").build());

        assertThat(user.getOpenId()).isEqualTo("wx_base_open");
        assertThat(user.getUnionId()).isEqualTo("wx_base_union");
        assertThat(user.getUsername()).isEqualTo("wx_base_open");
        assertThat(mockWebServer.getRequestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("directExchangeUser: 缺失 code 或回调含 error 时抛出受控 SocialAuthException 并脱敏密钥")
    void testDirectExchangeUserMissingCodeOrError() {
        assertThatThrownBy(() -> provider.directExchangeUser(config, SocialCallback.builder().build()))
                .isInstanceOf(SocialAuthException.class)
                .satisfies(ex -> assertThat(((SocialAuthException) ex).getResultCode())
                        .isEqualTo(SocialResultCode.SOCIAL_AUTH_FAILED));

        assertThatThrownBy(() -> provider.directExchangeUser(config, SocialCallback.builder().code("   ").build()))
                .isInstanceOf(SocialAuthException.class);

        assertThatThrownBy(() -> provider.directExchangeUser(config,
                SocialCallback.builder().error("access_denied").errorDescription("denied wx_secret_mobile_999").build()))
                .isInstanceOf(SocialAuthException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("wx_secret_mobile_999"));
    }
}
