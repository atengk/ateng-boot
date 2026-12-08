package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.config.WecomAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialUser;
import okhttp3.mockwebserver.Dispatcher;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * WecomOAuthProvider 纯 RestClient 适配器与并发防击穿缓存单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class WecomOAuthProviderTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private AtomicLong clockMillis;
    private Clock mutableClock;
    private WecomOAuthProvider provider;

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
        clockMillis = new AtomicLong(1_700_000_000_000L);
        mutableClock = new Clock() {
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
                return Instant.ofEpochMilli(clockMillis.get());
            }
        };
        provider = new WecomOAuthProvider(httpClient, mutableClock);
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @Test
    @DisplayName("默认对接 wwlogin 新版入口，支持配置回退旧版 qrConnect 与非法 loginMode 拦截")
    void testAuthorizeUrlModes() {
        SocialAppConfig wwloginConfig = buildWecomConfig("wecom_1", "ww_corp_01", "100001");
        String wwUrl = provider.buildAuthorizeUrl(wwloginConfig,
                SocialAuthorizeContext.builder().appKey("wecom_1").state("st_ww").build());
        assertThat(wwUrl)
                .startsWith("https://login.work.weixin.qq.com/wwlogin/sso/login")
                .contains("login_type=CorpApp")
                .contains("appid=ww_corp_01")
                .contains("agentid=100001")
                .contains("state=st_ww");

        SocialAppConfig qrConfig = buildWecomConfig("wecom_qr", "ww_corp_01", "100002");
        qrConfig.getWecom().setLoginMode("QRCONNECT");
        String qrUrl = provider.buildAuthorizeUrl(qrConfig,
                SocialAuthorizeContext.builder().appKey("wecom_qr").state("st_qr").build());
        assertThat(qrUrl)
                .startsWith("https://open.work.weixin.qq.com/wwopen/sso/qrConnect")
                .contains("appid=ww_corp_01")
                .contains("agentid=100002")
                .contains("state=st_qr");

        SocialAppConfig badModeConfig = buildWecomConfig("wecom_bad", "ww_corp_01", "100002");
        badModeConfig.getWecom().setLoginMode("UNKNOWN_MODE");
        assertThatThrownBy(() -> provider.buildAuthorizeUrl(badModeConfig, null))
                .isInstanceOf(SocialAuthException.class);
    }

    @Test
    @DisplayName("企微 WWLOGIN 与 QRCONNECT 双模式均支持 callbackRedirectUri 按次覆写")
    void testCallbackRedirectUriOverrideInBothModes() {
        String overrideUri = "https://tenant-b.example.com/cb/wecom";

        SocialAppConfig wwloginConfig = buildWecomConfig("wecom_1", "ww_corp_01", "100001");
        assertThat(provider.buildAuthorizeUrl(wwloginConfig,
                SocialAuthorizeContext.builder()
                        .appKey("wecom_1")
                        .state("st_ww_ov")
                        .callbackRedirectUri(overrideUri)
                        .build()))
                .startsWith("https://login.work.weixin.qq.com/wwlogin/sso/login")
                .contains("redirect_uri=" + overrideUri)
                .doesNotContain("app.example.com");

        SocialAppConfig qrConfig = buildWecomConfig("wecom_qr", "ww_corp_01", "100002");
        qrConfig.getWecom().setLoginMode("QRCONNECT");
        assertThat(provider.buildAuthorizeUrl(qrConfig,
                SocialAuthorizeContext.builder()
                        .appKey("wecom_qr")
                        .state("st_qr_ov")
                        .callbackRedirectUri(overrideUri)
                        .build()))
                .startsWith("https://open.work.weixin.qq.com/wwopen/sso/qrConnect")
                .contains("redirect_uri=" + overrideUri)
                .doesNotContain("app.example.com");
    }

    @Test
    @DisplayName("16线程并发防击穿与提前300秒刷新，及多 (appKey, corpid, agentId) 缓存隔离")
    void testConcurrentGetTokenAndAheadOfTimeRefresh() throws Exception {
        AtomicInteger getTokenHits = new AtomicInteger(0);
        AtomicInteger tokenSeq = new AtomicInteger(0);
        mockWebServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path != null && path.startsWith("/cgi-bin/gettoken")) {
                    getTokenHits.incrementAndGet();
                    int seq = tokenSeq.incrementAndGet();
                    return new MockResponse()
                            .setResponseCode(200)
                            .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .setBody("{\"errcode\":0,\"errmsg\":\"ok\",\"access_token\":\"corp_tok_" + seq
                                    + "\",\"expires_in\":7200}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        SocialAppConfig configA = buildWecomConfig("wecom_app_a", "ww_corp_1", "100001");
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                16, 16, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        try {
            CountDownLatch startLatch = new CountDownLatch(1);
            List<Callable<String>> tasks = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                tasks.add(() -> {
                    startLatch.await();
                    return provider.obtainCorpAccessToken(configA, "100001");
                });
            }
            List<Future<String>> futures = new ArrayList<>();
            for (Callable<String> task : tasks) {
                futures.add(executor.submit(task));
            }
            startLatch.countDown();
            for (Future<String> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo("corp_tok_1");
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(getTokenHits.get()).isEqualTo(1);

        // 7200 - 300 = 6900 秒有效；推进 6899 秒仍命中缓存
        clockMillis.addAndGet(6_899_000L);
        assertThat(provider.obtainCorpAccessToken(configA, "100001")).isEqualTo("corp_tok_1");
        assertThat(getTokenHits.get()).isEqualTo(1);

        // 再推进 1 秒命中提前 300 秒刷新边界，触发新拉取
        clockMillis.addAndGet(1_000L);
        assertThat(provider.obtainCorpAccessToken(configA, "100001")).isEqualTo("corp_tok_2");
        assertThat(getTokenHits.get()).isEqualTo(2);

        // 不同 agentId 与不同 appKey 严格隔离
        SocialAppConfig configOtherAgent = buildWecomConfig("wecom_app_a", "ww_corp_1", "100002");
        assertThat(provider.obtainCorpAccessToken(configOtherAgent, "100002")).isEqualTo("corp_tok_3");
        SocialAppConfig configOtherAppKey = buildWecomConfig("wecom_app_b", "ww_corp_1", "100001");
        assertThat(provider.obtainCorpAccessToken(configOtherAppKey, "100001")).isEqualTo("corp_tok_4");
    }

    @Test
    @DisplayName("user_ticket 换取敏感资料、open_userid 回退及 42001 过期重试")
    void testExchangeUserWithTicketAndTokenRetry() {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":0,\"access_token\":\"expired_tok\",\"expires_in\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":42001,\"errmsg\":\"access_token expired\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":0,\"access_token\":\"fresh_tok\",\"expires_in\":7200}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":0,\"userid\":\"zhangsan\",\"user_ticket\":\"ticket_abc\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":0,\"userid\":\"zhangsan\",\"name\":\"张三\",\"mobile\":\"13800138000\","
                        + "\"email\":\"zhangsan@corp.example.com\",\"avatar\":\"https://img.example.com/zs.png\"}"));

        SocialAppConfig config = buildWecomConfig("wecom_app", "ww_corp_88", "100001");
        SocialUser user = provider.exchangeUser(config,
                SocialCallback.builder().code("wc_code_1").state("st").build(), null);

        assertThat(user.getProvider()).isEqualTo("WECOM");
        assertThat(user.getTenantScopeId()).isEqualTo("ww_corp_88");
        assertThat(user.getProviderUserId()).isEqualTo("zhangsan");
        assertThat(user.getScopedUserId()).isEqualTo("ww_corp_88#zhangsan");
        assertThat(user.getNickname()).isEqualTo("张三");
        assertThat(user.getPhone()).isEqualTo("13800138000");
        assertThat(user.getEmail()).isEqualTo("zhangsan@corp.example.com");
        assertThat(user.getAvatar()).isEqualTo("https://img.example.com/zs.png");
        assertThat(user.getToken().getAccessToken()).isEqualTo("fresh_tok");

        // open_userid 回退且禁用 fetchUserDetail
        config.getWecom().setFetchUserDetail(false);
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"errcode\":0,\"open_userid\":\"wo_open_uid_99\",\"user_ticket\":\"ignored_ticket\"}"));
        SocialUser fallbackUser = provider.exchangeUser(config,
                SocialCallback.builder().code("wc_code_2").build(), null);
        assertThat(fallbackUser.getProviderUserId()).isEqualTo("wo_open_uid_99");
        assertThat(fallbackUser.getScopedUserId()).isEqualTo("ww_corp_88#wo_open_uid_99");
    }

    @Test
    @DisplayName("缺失凭证拦截、HTTP 500 转译 7013、凭据脱敏与 7011 不支持操作")
    void testMissingCredentialsAndErrorMasking() {
        SocialAppConfig missingAgent = buildWecomConfig("wecom_no_agent", "ww_corp", null);
        assertThatThrownBy(() -> provider.exchangeUser(missingAgent, SocialCallback.builder().code("c").build(), null))
                .isInstanceOf(SocialAuthException.class);

        SocialAppConfig config = buildWecomConfig("wecom_err", "ww_corp", "100001");
        config.setClientSecret("super_secret_corp_xyz");
        mockWebServer.enqueue(new MockResponse().setResponseCode(500)
                .setBody("upstream panic secret=super_secret_corp_xyz"));

        assertThatThrownBy(() -> provider.exchangeUser(config, SocialCallback.builder().code("c").build(), null))
                .isInstanceOf(SocialHttpException.class)
                .satisfies(ex -> {
                    SocialHttpException httpEx = (SocialHttpException) ex;
                    assertThat(httpEx.getResultCode().getCode()).isEqualTo(7013);
                    assertThat(httpEx.getMessage()).doesNotContain("super_secret_corp_xyz");
                });

        assertThatThrownBy(() -> provider.refreshToken(config, "rt"))
                .isInstanceOf(SocialUnsupportedOperationException.class);
        assertThatThrownBy(() -> provider.revokeToken(config, "tk"))
                .isInstanceOf(SocialUnsupportedOperationException.class);
    }

    private SocialAppConfig buildWecomConfig(String appKey, String corpId, String agentId) {
        return SocialAppConfig.builder()
                .appKey(appKey)
                .provider("WECOM")
                .clientId(corpId)
                .clientSecret("corp_secret_mock")
                .redirectUri("https://app.example.com/cb/wecom")
                .wecom(WecomAppConfig.builder()
                        .agentId(agentId)
                        .loginMode("WWLOGIN")
                        .wecomLoginType("CorpApp")
                        .fetchUserDetail(true)
                        .build())
                .build();
    }
}
