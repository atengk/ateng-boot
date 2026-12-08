package io.github.atengk.boot.social.template;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.DingtalkAppConfig;
import io.github.atengk.boot.social.config.WecomAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.exception.SocialSnapshotUserException;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.factory.SocialAppFactory;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialAuthState;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.properties.SocialAppItemProperties;
import io.github.atengk.boot.social.provider.DingtalkOAuthProvider;
import io.github.atengk.boot.social.provider.FeishuOAuthProvider;
import io.github.atengk.boot.social.provider.SocialProviderRegistry;
import io.github.atengk.boot.social.provider.WechatOpenOAuthProvider;
import io.github.atengk.boot.social.provider.WecomOAuthProvider;
import io.github.atengk.boot.social.session.NoopSocialSessionManager;
import io.github.atengk.boot.social.spi.SocialUserDetailsService;
import io.github.atengk.boot.social.state.InMemorySocialStateStore;
import io.github.atengk.boot.social.support.SocialRandomUtil;
import io.github.atengk.boot.social.ticket.InMemoryBindTicketStore;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 企业微信、钉钉、飞书与微信开放平台通过 SocialAuthTemplate 发起的全链路集成测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class DomesticProvidersEndToEndTemplateTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private SocialUserDetailsService userDetailsService;
    private AtengSocialProperties properties;
    private SocialAuthTemplate template;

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

        properties = new AtengSocialProperties();
        properties.setAllowedRedirectDomains(List.of("app.example.com"));

        SocialAppItemProperties wecomProps = new SocialAppItemProperties();
        wecomProps.setProvider("WECOM");
        wecomProps.setClientId("ww_corp_01");
        wecomProps.setClientSecret("wecom_secret_001");
        wecomProps.setRedirectUri("https://app.example.com/cb/wecom");
        wecomProps.setWecom(WecomAppConfig.builder().agentId("100001").fetchUserDetail(true).build());
        properties.getApps().put("wecom_app", wecomProps);

        SocialAppItemProperties dingtalkProps = new SocialAppItemProperties();
        dingtalkProps.setProvider("DINGTALK");
        dingtalkProps.setClientId("dt_cid_01");
        dingtalkProps.setClientSecret("dt_secret_001");
        dingtalkProps.setRedirectUri("https://app.example.com/cb/dingtalk");
        dingtalkProps.setDingtalk(DingtalkAppConfig.builder().corpId("dt_corp_01").build());
        properties.getApps().put("dingtalk_app", dingtalkProps);

        SocialAppItemProperties feishuProps = new SocialAppItemProperties();
        feishuProps.setProvider("FEISHU");
        feishuProps.setClientId("fs_cid_01");
        feishuProps.setClientSecret("fs_secret_001");
        feishuProps.setRedirectUri("https://app.example.com/cb/feishu");
        properties.getApps().put("feishu_app", feishuProps);

        SocialAppItemProperties wechatProps = new SocialAppItemProperties();
        wechatProps.setProvider("WECHAT_OPEN");
        wechatProps.setClientId("wx_appid_01");
        wechatProps.setClientSecret("wx_secret_001");
        wechatProps.setRedirectUri("https://app.example.com/cb/wechat");
        wechatProps.setRejectSnapshotUser(true);
        properties.getApps().put("wechat_open_app", wechatProps);

        userDetailsService = mock(SocialUserDetailsService.class);
        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("userDetailsService", userDetailsService);

        SocialProviderRegistry registry = new SocialProviderRegistry(List.of(
                new WecomOAuthProvider(httpClient),
                new DingtalkOAuthProvider(httpClient),
                new FeishuOAuthProvider(httpClient),
                new WechatOpenOAuthProvider(httpClient)
        ));

        template = new SocialAuthTemplate(
                new SocialAppFactory(properties, bf.getBeanProvider(io.github.atengk.boot.social.spi.SocialAppConfigProvider.class), httpClient),
                registry,
                new InMemorySocialStateStore(),
                new InMemoryBindTicketStore(),
                bf.getBeanProvider(SocialUserDetailsService.class),
                new NoopSocialSessionManager(),
                properties,
                null
        );
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @Test
    @DisplayName("SocialAuthTemplate 覆盖企微与钉钉纯换码 exchangeUser 及非直签 AUTHENTICATED")
    void testWecomAndDingtalkThroughTemplate() {
        String wecomUrl = template.getAuthorizeUrl("wecom_app",
                StateContext.builder().tenantId("t_wecom").redirectUrl("https://app.example.com/ok").build());
        String wecomState = extractQueryParam(wecomUrl, "state");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":0,\"access_token\":\"wc_corp_tok\",\"expires_in\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":0,\"userid\":\"wc_uid_1\"}"));

        SocialExchangeResult wecomEx = template.exchangeUser("wecom_app",
                SocialCallback.builder().code("wc_c1").state(wecomState).build());
        assertThat(wecomEx.getSocialUser().getProvider()).isEqualTo("WECOM");
        assertThat(wecomEx.getSocialUser().getScopedUserId()).isEqualTo("ww_corp_01#wc_uid_1");
        assertThat(wecomEx.getStateContext().getTenantId()).isEqualTo("t_wecom");

        String dtUrl = template.getAuthorizeUrl("dingtalk_app");
        String dtState = extractQueryParam(dtUrl, "state");
        when(userDetailsService.loadUserIdBySocialUser(eq("dingtalk_app"), any())).thenReturn("local_dt_user");
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"accessToken\":\"dt_tok\",\"refreshToken\":\"dt_ref\",\"expireIn\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"unionId\":\"dt_u1\",\"openId\":\"dt_o1\",\"nick\":\"钉钉用户\"}"));

        SocialAuthResult dtLogin = template.login("dingtalk_app",
                SocialCallback.builder().authCode("dt_c1").state(dtState).build());
        assertThat(dtLogin.getState()).isEqualTo(SocialAuthState.AUTHENTICATED);
        assertThat(dtLogin.isSessionIssued()).isFalse();
        assertThat(dtLogin.getUserId()).isEqualTo("local_dt_user");
    }

    @Test
    @DisplayName("SocialAuthTemplate 端到端校验飞书默认 S256 PKCE 与微信开放平台 7009 快照虚拟号拦截")
    void testFeishuPkceAndWechatSnapshotGuard() throws InterruptedException {
        String fsUrl = template.getAuthorizeUrl("feishu_app");
        String fsState = extractQueryParam(fsUrl, "state");
        String codeChallenge = extractQueryParam(fsUrl, "code_challenge");
        assertThat(codeChallenge).isNotBlank();
        assertThat(extractQueryParam(fsUrl, "code_challenge_method")).isEqualTo("S256");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"access_token\":\"fs_t\",\"refresh_token\":\"fs_r\",\"expires_in\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"data\":{\"union_id\":\"fs_u1\",\"open_id\":\"fs_o1\",\"tenant_key\":\"fs_tk\"}}"));

        SocialAuthResult fsLogin = template.login("feishu_app",
                SocialCallback.builder().code("fs_c").state(fsState).build());
        assertThat(fsLogin.getState()).isEqualTo(SocialAuthState.REQUIRE_BIND);
        assertThat(fsLogin.getBindTicket()).isNotBlank();

        RecordedRequest fsTokenReq = mockWebServer.takeRequest();
        Map<String, Object> tokenPayload = JsonUtil.parseObject(
                fsTokenReq.getBody().readUtf8(), new TypeReference<Map<String, Object>>() {});
        String sentVerifier = String.valueOf(tokenPayload.get("code_verifier"));
        assertThat(SocialRandomUtil.generatePkceCodeChallenge(sentVerifier)).isEqualTo(codeChallenge);

        // 微信开放平台快照号被 rejectSnapshotUser=true 拦截抛出 7009
        String wxUrl = template.getAuthorizeUrl("wechat_open_app");
        String wxState = extractQueryParam(wxUrl, "state");
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"wx_t\",\"openid\":\"wx_o_snap\",\"is_snapshotuser\":1}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"openid\":\"wx_o_snap\",\"nickname\":\"快照虚拟\"}"));

        assertThatThrownBy(() -> template.exchangeUser("wechat_open_app",
                SocialCallback.builder().code("wx_c_snap").state(wxState).build()))
                .isInstanceOf(SocialSnapshotUserException.class)
                .satisfies(ex -> assertThat(((SocialSnapshotUserException) ex).getResultCode().getCode()).isEqualTo(7009));
    }

    @Test
    @DisplayName("SocialAuthTemplate 续期、HTTP 500 错误码 7013 转译及凭据零明文泄漏")
    void testTemplateRefreshAndErrorMasking() {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"access_token\":\"fs_new\",\"refresh_token\":\"fs_ref_new\",\"expires_in\":7200}"));
        SocialToken refreshed = template.refreshToken("feishu_app", "fs_ref_old");
        assertThat(refreshed.getAccessToken()).isEqualTo("fs_new");

        assertThatThrownBy(() -> template.refreshToken("wecom_app", "rt"))
                .isInstanceOf(SocialUnsupportedOperationException.class);

        String dtUrl = template.getAuthorizeUrl("dingtalk_app");
        String dtState = extractQueryParam(dtUrl, "state");
        mockWebServer.enqueue(new MockResponse().setResponseCode(500)
                .setBody("internal error client_secret=dt_secret_001"));
        assertThatThrownBy(() -> template.exchangeUser("dingtalk_app",
                SocialCallback.builder().code("c").state(dtState).build()))
                .isInstanceOf(SocialHttpException.class)
                .satisfies(ex -> {
                    assertThat(((SocialHttpException) ex).getResultCode().getCode()).isEqualTo(7013);
                    assertThat(ex.getMessage()).doesNotContain("dt_secret_001");
                });

        properties.getApps().get("feishu_app").setClientSecret("");
        String fsUrl2 = template.getAuthorizeUrl("feishu_app");
        String fsState2 = extractQueryParam(fsUrl2, "state");
        assertThatThrownBy(() -> template.exchangeUser("feishu_app",
                SocialCallback.builder().code("c").state(fsState2).build()))
                .isInstanceOf(SocialAuthException.class);
    }

    @Test
    @DisplayName("SocialAuthTemplate 端到端校验企微、钉钉、飞书与微信开放平台 callbackRedirectUri 覆写及回放")
    void testDomesticProvidersCallbackRedirectUriOverrideAndReplay() throws InterruptedException {
        String wecomOverride = "https://app.example.com/portal/cb/wecom";
        String wecomUrl = template.getAuthorizeUrl("wecom_app", StateContext.builder()
                .callbackRedirectUri(wecomOverride)
                .build());
        assertThat(wecomUrl).contains("redirect_uri=" + wecomOverride);

        String dtOverride = "https://app.example.com/portal/cb/dingtalk";
        String dtUrl = template.getAuthorizeUrl("dingtalk_app", StateContext.builder()
                .callbackRedirectUri(dtOverride)
                .build());
        assertThat(dtUrl).contains("redirect_uri=" + dtOverride);

        String wxOverride = "https://app.example.com/portal/cb/wechat";
        String wxUrl = template.getAuthorizeUrl("wechat_open_app", StateContext.builder()
                .callbackRedirectUri(wxOverride)
                .build());
        assertThat(wxUrl).contains("redirect_uri=" + wxOverride);

        String fsOverride = "https://app.example.com/portal/cb/feishu";
        String fsUrl = template.getAuthorizeUrl("feishu_app", StateContext.builder()
                .callbackRedirectUri(fsOverride)
                .redirectUrl("/feishu/home")
                .build());
        assertThat(fsUrl).contains("redirect_uri=" + fsOverride);
        String fsState = extractQueryParam(fsUrl, "state");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"access_token\":\"fs_ov_t\",\"expires_in\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"code\":0,\"data\":{\"union_id\":\"fs_ov_u\",\"open_id\":\"fs_ov_o\",\"tenant_key\":\"tk_ov\"}}"));

        SocialExchangeResult fsResult = template.exchangeUser("feishu_app",
                SocialCallback.builder().code("fs_ov_code").state(fsState).build());
        assertThat(fsResult.getStateContext().getCallbackRedirectUri()).isEqualTo(fsOverride);
        assertThat(fsResult.getStateContext().getRedirectUrl()).isEqualTo("/feishu/home");

        RecordedRequest fsTokenReq = mockWebServer.takeRequest();
        Map<String, Object> tokenPayload = JsonUtil.parseObject(
                fsTokenReq.getBody().readUtf8(), new TypeReference<Map<String, Object>>() {});
        assertThat(tokenPayload.get("redirect_uri")).isEqualTo(fsOverride);
    }

    private static String extractQueryParam(String url, String paramName) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String query = URI.create(url).getRawQuery();
        if (query == null || query.isBlank()) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eqIdx = pair.indexOf('=');
            if (eqIdx > 0 && pair.substring(0, eqIdx).equals(paramName)) {
                return pair.substring(eqIdx + 1);
            }
        }
        return null;
    }
}
