package io.github.atengk.boot.openapi.group;

import cn.dev33.satoken.annotation.SaIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.SpringUtil;
import io.github.atengk.boot.openapi.customizer.ResultCodeDictionaryCustomizer;
import io.github.atengk.boot.openapi.export.OpenApiExportHelper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 验证 6 个 OpenAPI / Operation 定制器作为全局定制器在 {@code GroupedOpenApi} 多分组下的端到端生效链路。
 *
 * @author Ateng
 * @since 2026-12-06
 */
@SpringBootTest(
        classes = GroupedOpenApiGlobalCustomizerIntegrationTest.TestApp.class,
        properties = {
                "ateng.boot.openapi.enabled=true",
                "ateng.boot.openapi.satoken.enabled=true",
                "ateng.boot.openapi.satoken.token-name=X-Custom-Token",
                "ateng.boot.openapi.security-schemes[0].key=bearer-jwt",
                "ateng.boot.openapi.security-schemes[0].type=http",
                "ateng.boot.openapi.security-schemes[0].scheme=bearer",
                "ateng.boot.openapi.security-schemes[0].name=Authorization",
                "ateng.boot.openapi.security-schemes[0].global=true",
                "ateng.boot.openapi.groups[0].group=alpha",
                "ateng.boot.openapi.groups[0].display-name=Alpha Group",
                "ateng.boot.openapi.groups[0].paths-to-match[0]=/alpha/**",
                "ateng.boot.openapi.groups[1].group=beta",
                "ateng.boot.openapi.groups[1].display-name=Beta Group",
                "ateng.boot.openapi.groups[1].paths-to-match[0]=/beta/**"
        }
)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("GroupedOpenApi 多分组全局 Customizer 端到端集成测试")
class GroupedOpenApiGlobalCustomizerIntegrationTest {

    @AfterAll
    static void cleanUpStaticContext() {
        OpenApiExportHelper.setInstance(null);
        SpringUtil.clear();
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @SpringBootConfiguration
    @EnableAutoConfiguration(excludeName = {
            "io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration"
    })
    @Import(SampleGroupedEndpoints.class)
    static class TestApp {
    }

    @RestController
    static class SampleGroupedEndpoints {

        @GetMapping("/alpha/hello")
        public String alphaHello() {
            return "alpha";
        }

        @SaIgnore
        @GetMapping("/beta/public")
        public String betaPublic() {
            return "beta-public";
        }
    }

    @Test
    @DisplayName("各 GroupedOpenApi 分组均应自动注入 Sa-Token / 配置鉴权方案、状态码字典、全局请求头、标准响应与治理契约")
    void shouldApplyAllGlobalCustomizersToGroupedOpenApiSpecs() throws Exception {
        MvcResult alphaResult = mockMvc.perform(get("/v3/api-docs/alpha"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode alphaDoc = objectMapper.readTree(alphaResult.getResponse().getContentAsString(StandardCharsets.UTF_8));

        // 1. GlobalOpenApiCustomizer: Sa-Token & SecuritySchemes & 状态码字典
        JsonNode schemes = alphaDoc.path("components").path("securitySchemes");
        assertThat(schemes.has("X-Custom-Token")).isTrue();
        assertThat(schemes.has("bearer-jwt")).isTrue();
        assertThat(alphaDoc.path("security").toString()).contains("X-Custom-Token");
        assertThat(alphaDoc.path("info").path("description").asText())
                .contains(ResultCodeDictionaryCustomizer.DICTIONARY_TITLE);

        // 2. GlobalOperationCustomizer: 全局请求头与标准响应
        JsonNode alphaGet = alphaDoc.path("paths").path("/alpha/hello").path("get");
        assertThat(alphaGet.path("parameters").toString()).contains("X-Trace-Id").contains("X-Tenant-Id");
        assertThat(alphaGet.path("responses").has("200")).isTrue();
        assertThat(alphaGet.path("responses").has("400")).isTrue();
        assertThat(alphaGet.path("responses").has("401")).isTrue();
        assertThat(alphaGet.path("responses").has("500")).isTrue();

        // 3. 第二分组同样继承全部全局定制器并由 OperationGovernanceCustomizer 对 @SaIgnore 清空接口级 security
        MvcResult betaResult = mockMvc.perform(get("/v3/api-docs/beta"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode betaDoc = objectMapper.readTree(betaResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(betaDoc.path("components").path("securitySchemes").has("X-Custom-Token")).isTrue();

        JsonNode betaGet = betaDoc.path("paths").path("/beta/public").path("get");
        assertThat(betaGet.path("parameters").toString()).contains("X-Trace-Id");
        assertThat(betaGet.path("security").isArray()).isTrue();
        assertThat(betaGet.path("security")).isEmpty();
    }
}
