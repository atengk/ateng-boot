package io.github.atengk.boot.sample.satoken;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sa-Token 全局 HTTP 级 Same-Token 零信任入站过滤集成测试
 *
 * @author Ateng
 * @since 2026-11-28
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "ateng.boot.satoken.same-token.global-check=true",
        "ateng.boot.satoken.same-token.excludes[0]=/actuator/**",
        "ateng.boot.satoken.same-token.excludes[1]=/sample/satoken/auth/public/ping"
})
@DisplayName("Sa-Token 全局 HTTP Same-Token 入站校验集成测试")
class SampleSaTokenGlobalSameTokenIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("1. 未标注 @CheckSameToken 的常规业务接口在开启 global-check=true 后仍被全局拦截返回 403")
    void shouldInterceptUnannotatedEndpointGlobally() throws Exception {
        mockMvc.perform(get("/sample/satoken/portal/announcement"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.msg").value("微服务内部鉴权凭据无效或已失效"));

        mockMvc.perform(get("/sample/satoken/portal/announcement")
                        .header("SA-SAME-TOKEN", "INVALID_GLOBAL_SECRET"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("2. 携带合法 SA-SAME-TOKEN 或网关别名头 Same-Token 时全局放行并正常响应业务数据")
    void shouldPassWhenValidSameTokenPresent() throws Exception {
        mockMvc.perform(get("/sample/satoken/portal/announcement")
                        .header("SA-SAME-TOKEN", "SATOKEN_INTERNAL_SAME_TOKEN_SECRET_987654"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(get("/sample/satoken/portal/announcement")
                        .header("Same-Token", "SATOKEN_INTERNAL_SAME_TOKEN_SECRET_987654"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("3. 命中 same-token.excludes 白名单的路径无需携带 Same-Token 直接放行")
    void shouldBypassConfiguredExcludes() throws Exception {
        mockMvc.perform(get("/sample/satoken/auth/public/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("pong"));
    }
}
