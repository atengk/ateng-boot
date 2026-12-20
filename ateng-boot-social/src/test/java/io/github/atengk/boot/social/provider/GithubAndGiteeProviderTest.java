package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.config.GiteeAppConfig;
import io.github.atengk.boot.social.config.GithubAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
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
 * GitHub 与 Gitee 纯原生适配器单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class GithubAndGiteeProviderTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private GithubOAuthProvider githubProvider;
    private GiteeOAuthProvider giteeProvider;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();
        httpClient = new RestClientSocialHttpClient(Duration.ofSeconds(2), Duration.ofSeconds(2), null);
        httpClient.setUrlRewriter(url -> {
            URI uri = URI.create(url);
            String pathAndQuery = (uri.getRawPath() != null ? uri.getRawPath() : "")
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
            return mockWebServer.url(pathAndQuery).toString();
        });
        githubProvider = new GithubOAuthProvider(httpClient);
        giteeProvider = new GiteeOAuthProvider(httpClient);
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @Test
    @DisplayName("GitHub 默认启用 S256 PKCE、不可变数字 ID 与已验证主邮箱筛选")
    void testGithubAuthorizeAndExchangeWithVerifiedEmail() throws InterruptedException {
        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("github_app")
                .provider("GITHUB")
                .clientId("gh_cid")
                .clientSecret("gh_csec")
                .redirectUri("https://app.example.com/cb")
                .github(GithubAppConfig.builder().fetchEmails(true).build())
                .build();

        String authUrl = githubProvider.buildAuthorizeUrl(config, SocialAuthorizeContext.builder()
                .appKey("github_app")
                .state("st_123")
                .codeChallenge("chal_abc")
                .build());
        assertThat(authUrl)
                .contains("code_challenge=chal_abc")
                .contains("code_challenge_method=S256")
                .contains("state=st_123");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"gh_tok_01\",\"token_type\":\"bearer\",\"scope\":\"read:user,user:email\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":9527,\"login\":\"ateng_dev\",\"name\":\"Ateng\",\"email\":\"unverified@example.com\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[{\"email\":\"unverified@example.com\",\"primary\":false,\"verified\":false},"
                        + "{\"email\":\"verified-primary@example.com\",\"primary\":true,\"verified\":true}]"));

        SocialUser user = githubProvider.exchangeUser(config,
                SocialCallback.builder().code("gh_code_01").state("st_123").build(),
                SocialExchangeContext.builder()
                        .appKey("github_app")
                        .stateContext(StateContext.builder().codeVerifier("verifier_xyz").build())
                        .build());

        assertThat(user.getProvider()).isEqualTo("GITHUB");
        assertThat(user.getProviderUserId()).isEqualTo("9527");
        assertThat(user.getUsername()).isEqualTo("ateng_dev");
        assertThat(user.getEmail()).isEqualTo("verified-primary@example.com");
        assertThat(user.getEmailVerified()).isTrue();
        assertThat(user.getToken().getAccessToken()).isEqualTo("gh_tok_01");

        RecordedRequest tokenReq = mockWebServer.takeRequest();
        assertThat(tokenReq.getBody().readUtf8()).contains("code_verifier=verifier_xyz");

        assertThatThrownBy(() -> githubProvider.refreshToken(config, "rt"))
                .isInstanceOf(SocialUnsupportedOperationException.class);
    }

    @Test
    @DisplayName("GitHub 未验证邮箱绝不误标 emailVerified=true")
    void testGithubUnverifiedEmailNotMarkedVerified() {
        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("github_app")
                .provider("GITHUB")
                .clientId("gh_cid")
                .clientSecret("gh_csec")
                .github(GithubAppConfig.builder().fetchEmails(true).build())
                .build();

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"gh_tok_02\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":1002,\"login\":\"u2\",\"email\":\"raw@example.com\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[{\"email\":\"raw@example.com\",\"primary\":true,\"verified\":false}]"));

        SocialUser user = githubProvider.exchangeUser(config,
                SocialCallback.builder().code("c2").build(),
                SocialExchangeContext.builder().appKey("github_app").build());

        assertThat(user.getEmail()).isEqualTo("raw@example.com");
        assertThat(user.getEmailVerified()).isFalse();
    }

    @Test
    @DisplayName("Gitee v5 换码提取数字 ID、confirmed 邮箱与 refreshToken 续期")
    void testGiteeExchangeAndRefreshToken() {
        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("gitee_app")
                .provider("GITEE")
                .clientId("ge_cid")
                .clientSecret("ge_csec")
                .redirectUri("https://app.example.com/cb")
                .gitee(GiteeAppConfig.builder().fetchEmails(true).build())
                .build();

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"ge_tok\",\"refresh_token\":\"ge_ref\",\"expires_in\":86400}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":8866,\"login\":\"ateng_gitee\",\"name\":\"阿腾Gitee\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[{\"email\":\"gitee@example.com\",\"state\":\"confirmed\",\"scope\":[\"primary\"]}]"));

        SocialUser user = giteeProvider.exchangeUser(config,
                SocialCallback.builder().code("ge_code").build(),
                SocialExchangeContext.builder().appKey("gitee_app").build());

        assertThat(user.getProvider()).isEqualTo("GITEE");
        assertThat(user.getProviderUserId()).isEqualTo("8866");
        assertThat(user.getEmail()).isEqualTo("gitee@example.com");
        assertThat(user.getEmailVerified()).isTrue();
        assertThat(user.getToken().getRefreshToken()).isEqualTo("ge_ref");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"ge_tok_new\",\"refresh_token\":\"ge_ref_new\",\"expires_in\":86400}"));
        SocialToken refreshed = giteeProvider.refreshToken(config, "ge_ref");
        assertThat(refreshed.getAccessToken()).isEqualTo("ge_tok_new");
        assertThat(refreshed.getRefreshToken()).isEqualTo("ge_ref_new");
    }

    @Test
    @DisplayName("GitHub 与 Gitee 支持 callbackRedirectUri 按次覆写并在换码阶段一致回放")
    void testGithubAndGiteeCallbackRedirectUriOverrideAndReplay() throws InterruptedException {
        SocialAppConfig githubConfig = SocialAppConfig.builder()
                .appKey("github_app")
                .provider("GITHUB")
                .clientId("gh_cid")
                .clientSecret("gh_csec")
                .redirectUri("https://static.example.com/cb/github")
                .github(GithubAppConfig.builder().fetchEmails(false).build())
                .build();
        String ghOverride = "https://spa-a.example.com/cb/github";

        assertThat(githubProvider.buildAuthorizeUrl(githubConfig,
                SocialAuthorizeContext.builder().appKey("github_app").state("s1").build()))
                .contains("redirect_uri=https://static.example.com/cb/github");
        assertThat(githubProvider.buildAuthorizeUrl(githubConfig,
                SocialAuthorizeContext.builder()
                        .appKey("github_app").state("s1")
                        .callbackRedirectUri(ghOverride)
                        .build()))
                .contains("redirect_uri=" + ghOverride)
                .doesNotContain("static.example.com");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"gh_tok_ov\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":2001,\"login\":\"gh_ov\"}"));

        SocialUser ghUser = githubProvider.exchangeUser(githubConfig,
                SocialCallback.builder().code("gh_c_ov").state("s1").build(),
                SocialExchangeContext.builder()
                        .appKey("github_app")
                        .stateContext(StateContext.builder().callbackRedirectUri(ghOverride).build())
                        .build());
        assertThat(ghUser.getProviderUserId()).isEqualTo("2001");

        RecordedRequest ghTokenReq = mockWebServer.takeRequest();
        assertThat(ghTokenReq.getBody().readUtf8())
                .contains("redirect_uri=https%3A%2F%2Fspa-a.example.com%2Fcb%2Fgithub");
        mockWebServer.takeRequest();

        SocialAppConfig giteeConfig = SocialAppConfig.builder()
                .appKey("gitee_app")
                .provider("GITEE")
                .clientId("ge_cid")
                .clientSecret("ge_csec")
                .redirectUri("https://static.example.com/cb/gitee")
                .gitee(GiteeAppConfig.builder().fetchEmails(false).build())
                .build();
        String geOverride = "https://spa-b.example.com/cb/gitee";

        assertThat(giteeProvider.buildAuthorizeUrl(giteeConfig,
                SocialAuthorizeContext.builder()
                        .appKey("gitee_app").state("s2")
                        .callbackRedirectUri(geOverride)
                        .build()))
                .contains("redirect_uri=" + geOverride)
                .doesNotContain("static.example.com");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"ge_tok_ov\",\"expires_in\":86400}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":3001,\"login\":\"ge_ov\"}"));

        SocialUser geUser = giteeProvider.exchangeUser(giteeConfig,
                SocialCallback.builder().code("ge_c_ov").state("s2").build(),
                SocialExchangeContext.builder()
                        .appKey("gitee_app")
                        .callbackRedirectUri(geOverride)
                        .build());
        assertThat(geUser.getProviderUserId()).isEqualTo("3001");

        RecordedRequest geTokenReq = mockWebServer.takeRequest();
        assertThat(geTokenReq.getBody().readUtf8())
                .contains("redirect_uri=https%3A%2F%2Fspa-b.example.com%2Fcb%2Fgitee");
        mockWebServer.takeRequest();
    }
}
