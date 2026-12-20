package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.config.DingtalkAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 钉钉新版 OAuth2、飞书网页应用与微信开放平台网站扫码适配器单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class DingtalkFeishuWechatProviderTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private DingtalkOAuthProvider dingtalkProvider;
    private FeishuOAuthProvider feishuProvider;
    private WechatOpenOAuthProvider wechatOpenProvider;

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
        dingtalkProvider = new DingtalkOAuthProvider(httpClient);
        feishuProvider = new FeishuOAuthProvider(httpClient);
        wechatOpenProvider = new WechatOpenOAuthProvider(httpClient);
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @Test
    @DisplayName("钉钉新版 OAuth2: 组织参数、authCode 换码、unionId/openId 映射与 refreshToken 续期")
    void testDingtalkFlowAndErrors() throws InterruptedException {
        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("dt_app")
                .provider("DINGTALK")
                .clientId("dt_cid")
                .clientSecret("dt_secret_xyz")
                .redirectUri("https://app.example.com/cb/dt")
                .dingtalk(DingtalkAppConfig.builder()
                        .corpId("ding_corp_01")
                        .exclusiveLogin(true)
                        .exclusiveCorpId("ding_exc_01")
                        .orgType("management")
                        .build())
                .build();

        String authUrl = dingtalkProvider.buildAuthorizeUrl(config,
                SocialAuthorizeContext.builder().appKey("dt_app").state("dt_st").build());
        assertThat(authUrl)
                .startsWith("https://login.dingtalk.com/oauth2/auth")
                .contains("corpId=ding_corp_01")
                .contains("exclusiveLogin=true")
                .contains("exclusiveCorpId=ding_exc_01")
                .contains("org_type=management");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"accessToken\":\"dt_tok_1\",\"refreshToken\":\"dt_ref_1\",\"expireIn\":7200,\"corpId\":\"ding_corp_01\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"unionId\":\"dt_union_99\",\"openId\":\"dt_open_88\",\"nick\":\"李四\",\"mobile\":\"13900001111\"}"));

        SocialUser user = dingtalkProvider.exchangeUser(config,
                SocialCallback.builder().authCode("dt_auth_code").state("dt_st").build(),
                SocialExchangeContext.builder().appKey("dt_app").build());

        assertThat(user.getProvider()).isEqualTo("DINGTALK");
        assertThat(user.getUnionId()).isEqualTo("dt_union_99");
        assertThat(user.getOpenId()).isEqualTo("dt_open_88");
        assertThat(user.getProviderUserId()).isEqualTo("dt_union_99");
        assertThat(user.getTenantScopeId()).isEqualTo("ding_corp_01");
        assertThat(user.getNickname()).isEqualTo("李四");

        RecordedRequest tokenReq = mockWebServer.takeRequest();
        assertThat(tokenReq.getBody().readUtf8()).contains("\"grantType\":\"authorization_code\"");
        RecordedRequest userReq = mockWebServer.takeRequest();
        assertThat(userReq.getHeader("x-acs-dingtalk-access-token")).isEqualTo("dt_tok_1");

        // refreshToken
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"accessToken\":\"dt_tok_2\",\"refreshToken\":\"dt_ref_2\",\"expireIn\":7200}"));
        SocialToken refreshed = dingtalkProvider.refreshToken(config, "dt_ref_1");
        assertThat(refreshed.getAccessToken()).isEqualTo("dt_tok_2");
        assertThat(refreshed.getRefreshToken()).isEqualTo("dt_ref_2");

        // HTTP 400 -> 7013 且脱敏 clientSecret
        mockWebServer.enqueue(new MockResponse().setResponseCode(400)
                .setBody("{\"code\":\"invalidClient\",\"message\":\"bad dt_secret_xyz\"}"));
        assertThatThrownBy(() -> dingtalkProvider.exchangeUser(config,
                SocialCallback.builder().code("c").build(), null))
                .isInstanceOf(SocialHttpException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("dt_secret_xyz"));

        assertThatThrownBy(() -> dingtalkProvider.revokeToken(config, "tk"))
                .isInstanceOf(SocialUnsupportedOperationException.class);
    }

    @Test
    @DisplayName("飞书网页应用: 默认 S256 PKCE、tenant_key 映射、union_id/open_id 回退与 refreshToken")
    void testFeishuFlowAndErrors() throws InterruptedException {
        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("fs_app")
                .provider("FEISHU")
                .clientId("cli_fs_01")
                .clientSecret("fs_secret_abc")
                .redirectUri("https://app.example.com/cb/feishu")
                .build();

        assertThat(feishuProvider.isPkceEnabled(config)).isTrue();
        String authUrl = feishuProvider.buildAuthorizeUrl(config,
                SocialAuthorizeContext.builder()
                        .appKey("fs_app")
                        .state("fs_st")
                        .codeChallenge("fs_challenge_s256")
                        .build());
        assertThat(authUrl)
                .startsWith("https://accounts.feishu.cn/open-apis/authen/v1/authorize")
                .contains("code_challenge=fs_challenge_s256")
                .contains("code_challenge_method=S256");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"access_token\":\"fs_tok_1\",\"refresh_token\":\"fs_ref_1\",\"expires_in\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"msg\":\"success\",\"data\":{\"open_id\":\"ou_111\","
                        + "\"name\":\"王五\",\"tenant_key\":\"tk_ent_01\",\"email\":\"w5@feishu.example.com\"}}"));

        SocialUser user = feishuProvider.exchangeUser(config,
                SocialCallback.builder().code("fs_code").state("fs_st").build(),
                SocialExchangeContext.builder()
                        .appKey("fs_app")
                        .stateContext(StateContext.builder().codeVerifier("fs_verifier_xyz").build())
                        .build());

        assertThat(user.getProvider()).isEqualTo("FEISHU");
        assertThat(user.getTenantScopeId()).isEqualTo("tk_ent_01");
        assertThat(user.getProviderUserId()).isEqualTo("ou_111");
        assertThat(user.getScopedUserId()).isEqualTo("tk_ent_01#ou_111");

        RecordedRequest tokenReq = mockWebServer.takeRequest();
        assertThat(tokenReq.getBody().readUtf8()).contains("\"code_verifier\":\"fs_verifier_xyz\"");
        mockWebServer.takeRequest();

        // refreshToken
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"access_token\":\"fs_tok_2\",\"refresh_token\":\"fs_ref_2\",\"expires_in\":7200}"));
        SocialToken refreshed = feishuProvider.refreshToken(config, "fs_ref_1");
        assertThat(refreshed.getAccessToken()).isEqualTo("fs_tok_2");

        // code != 0 业务错误转译与脱敏
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":20003,\"error_description\":\"invalid fs_secret_abc\"}"));
        assertThatThrownBy(() -> feishuProvider.exchangeUser(config,
                SocialCallback.builder().code("c").build(), null))
                .isInstanceOf(SocialAuthException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("fs_secret_abc"));
    }

    @Test
    @DisplayName("微信开放平台扫码: snsapi_login、unionid/openid、is_snapshotuser 识别与续期")
    void testWechatOpenFlowAndSnapshot() {
        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("wx_open_app")
                .provider("WECHAT_OPEN")
                .clientId("wx_appid_01")
                .clientSecret("wx_secret_999")
                .redirectUri("https://app.example.com/cb/wx")
                .build();

        String authUrl = wechatOpenProvider.buildAuthorizeUrl(config,
                SocialAuthorizeContext.builder().appKey("wx_open_app").state("wx_st").build());
        assertThat(authUrl)
                .startsWith("https://open.weixin.qq.com/connect/qrconnect")
                .contains("scope=snsapi_login")
                .endsWith("#wechat_redirect");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"wx_tok_1\",\"refresh_token\":\"wx_ref_1\","
                        + "\"expires_in\":7200,\"openid\":\"wx_open_1\",\"unionid\":\"wx_union_1\",\"is_snapshotuser\":1}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"openid\":\"wx_open_1\",\"nickname\":\"游客用户\",\"unionid\":\"wx_union_1\"}"));

        SocialUser user = wechatOpenProvider.exchangeUser(config,
                SocialCallback.builder().code("wx_code_1").build(), null);

        assertThat(user.getProvider()).isEqualTo("WECHAT_OPEN");
        assertThat(user.getProviderUserId()).isEqualTo("wx_open_1");
        assertThat(user.getOpenId()).isEqualTo("wx_open_1");
        assertThat(user.getUnionId()).isEqualTo("wx_union_1");
        assertThat(user.isSnapshotUser()).isTrue();

        // refreshToken
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"wx_tok_2\",\"refresh_token\":\"wx_ref_2\",\"expires_in\":7200,\"openid\":\"wx_open_1\"}"));
        SocialToken refreshed = wechatOpenProvider.refreshToken(config, "wx_ref_1");
        assertThat(refreshed.getAccessToken()).isEqualTo("wx_tok_2");

        // 缺失 clientSecret 前置阻断
        config.setClientSecret(" ");
        assertThatThrownBy(() -> wechatOpenProvider.exchangeUser(config,
                SocialCallback.builder().code("c").build(), null))
                .isInstanceOf(SocialAuthException.class);
    }

    @Test
    @DisplayName("钉钉、飞书与微信开放平台支持 callbackRedirectUri 按次覆写并在飞书换码阶段一致回放")
    void testCallbackRedirectUriOverrideAndFeishuReplay() throws InterruptedException {
        SocialAppConfig dtConfig = SocialAppConfig.builder()
                .appKey("dt_app")
                .provider("DINGTALK")
                .clientId("dt_cid")
                .clientSecret("dt_csec")
                .redirectUri("https://static.example.com/cb/dt")
                .build();
        assertThat(dingtalkProvider.buildAuthorizeUrl(dtConfig,
                SocialAuthorizeContext.builder().appKey("dt_app").state("s1").build()))
                .contains("redirect_uri=https://static.example.com/cb/dt");
        assertThat(dingtalkProvider.buildAuthorizeUrl(dtConfig,
                SocialAuthorizeContext.builder()
                        .appKey("dt_app").state("s1")
                        .callbackRedirectUri("https://tenant-a.example.com/cb/dt")
                        .build()))
                .contains("redirect_uri=https://tenant-a.example.com/cb/dt")
                .doesNotContain("static.example.com");

        SocialAppConfig wxConfig = SocialAppConfig.builder()
                .appKey("wx_app")
                .provider("WECHAT_OPEN")
                .clientId("wx_cid")
                .clientSecret("wx_csec")
                .redirectUri("https://static.example.com/cb/wx")
                .build();
        assertThat(wechatOpenProvider.buildAuthorizeUrl(wxConfig,
                SocialAuthorizeContext.builder()
                        .appKey("wx_app").state("s2")
                        .callbackRedirectUri("https://tenant-a.example.com/cb/wx")
                        .build()))
                .contains("redirect_uri=https://tenant-a.example.com/cb/wx")
                .doesNotContain("static.example.com");

        SocialAppConfig fsConfig = SocialAppConfig.builder()
                .appKey("fs_app")
                .provider("FEISHU")
                .clientId("fs_cid")
                .clientSecret("fs_csec")
                .redirectUri("https://static.example.com/cb/feishu")
                .build();
        String fsOverrideUri = "https://tenant-a.example.com/cb/feishu";
        assertThat(feishuProvider.buildAuthorizeUrl(fsConfig,
                SocialAuthorizeContext.builder()
                        .appKey("fs_app").state("s3")
                        .callbackRedirectUri(fsOverrideUri)
                        .build()))
                .contains("redirect_uri=" + fsOverrideUri);

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"access_token\":\"fs_tok_ov\",\"expires_in\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"data\":{\"union_id\":\"fs_u_ov\",\"open_id\":\"fs_o_ov\",\"tenant_key\":\"tk_1\"}}"));

        SocialUser fsUser = feishuProvider.exchangeUser(fsConfig,
                SocialCallback.builder().code("fs_code_ov").state("s3").build(),
                SocialExchangeContext.builder()
                        .appKey("fs_app")
                        .stateContext(StateContext.builder().callbackRedirectUri(fsOverrideUri).build())
                        .build());
        assertThat(fsUser.getProviderUserId()).isEqualTo("fs_u_ov");

        RecordedRequest tokenReq = mockWebServer.takeRequest();
        assertThat(tokenReq.getBody().readUtf8()).contains("\"redirect_uri\":\"" + fsOverrideUri + "\"");
        mockWebServer.takeRequest();
    }
}
