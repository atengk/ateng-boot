package io.github.atengk.boot.sample.social;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.sample.social.listener.SampleSocialEventListener;
import io.github.atengk.boot.sample.social.service.SampleSocialUserDetailsService;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.session.NoopSocialSessionManager;
import io.github.atengk.boot.social.session.SocialSessionManager;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 默认非直签模式（session.auto-issue=false）端到端行为专项测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
@SpringBootTest(properties = "ateng.boot.social.session.auto-issue=false")
@AutoConfigureMockMvc
class SampleNonAutoIssueModeTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SocialHttpClient socialHttpClient;

    @Autowired
    private SocialSessionManager socialSessionManager;

    @Autowired
    private SampleSocialEventListener eventListener;

    @Autowired
    private SampleSocialUserDetailsService userDetailsService;

    private MockWebServer mockWebServer;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();
        socialHttpClient.setUrlRewriter(originalUrl -> {
            URI uri = URI.create(originalUrl);
            String pathAndQuery = (uri.getRawPath() != null ? uri.getRawPath() : "")
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
            return mockWebServer.url(pathAndQuery).toString();
        });
    }

    @AfterEach
    void tearDown() throws IOException {
        socialHttpClient.setUrlRewriter(null);
        mockWebServer.shutdown();
        eventListener.reset();
        userDetailsService.reset();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("非直签模式下装配 NoopSocialSessionManager、纯换码保留上下文、编排登录返回 AUTHENTICATED 且不签发会话")
    void testNonAutoIssueExchangeAndAuthenticatedState() throws Exception {
        assertThat(socialSessionManager).isInstanceOf(NoopSocialSessionManager.class);

        // 1. 纯换码端点返回 SocialExchangeResult + StateContext
        MvcResult renderEx = mockMvc.perform(get("/sample/social/exchange/render/github_app")
                        .param("tenantId", "tenant_non_issue"))
                .andExpect(status().isOk())
                .andReturn();
        String exUrl = objectMapper.readTree(renderEx.getResponse().getContentAsString()).get("data").asText();
        String exState = exUrl.substring(exUrl.indexOf("state=") + 6).split("&")[0];

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"gh_t1\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(jsonOk("{\"id\":1001,\"login\":\"ateng_normal\",\"name\":\"阿腾测试用户\"}"));
        mockWebServer.enqueue(jsonOk("[]"));

        mockMvc.perform(get("/sample/social/exchange/callback/github_app")
                        .param("code", "code_ex")
                        .param("state", exState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("1001"))
                .andExpect(jsonPath("$.data.stateContext.tenantId").value("tenant_non_issue"));

        // 2. 编排登录端点对已绑定用户返回 AUTHENTICATED 且 tokenInfo=null / sessionIssued=false
        MvcResult renderLogin = mockMvc.perform(get("/sample/social/login/render/github_app")).andReturn();
        String loginUrl = objectMapper.readTree(renderLogin.getResponse().getContentAsString()).get("data").asText();
        String loginState = loginUrl.substring(loginUrl.indexOf("state=") + 6).split("&")[0];

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"gh_t2\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(jsonOk("{\"id\":1001,\"login\":\"ateng_normal\",\"name\":\"阿腾测试用户\"}"));
        mockWebServer.enqueue(jsonOk("[]"));

        MvcResult loginResult = mockMvc.perform(get("/sample/social/login/callback/github_app")
                        .param("code", "code_login")
                        .param("state", loginState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("AUTHENTICATED"))
                .andExpect(jsonPath("$.data.userId").value("user_bound_1001"))
                .andExpect(jsonPath("$.data.sessionIssued").value(false))
                .andReturn();
        JsonNode dataNode = objectMapper.readTree(loginResult.getResponse().getContentAsString()).get("data");
        assertThat(dataNode.path("tokenInfo").isNull() || dataNode.path("tokenInfo").isMissingNode()).isTrue();

        mockMvc.perform(get("/sample/social/custom/audit-events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.eventType=='AUTHENTICATED')].details",
                        hasItem(containsString("sessionIssued=false"))));
    }

    private static MockResponse jsonOk(String json) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody(json);
    }
}
