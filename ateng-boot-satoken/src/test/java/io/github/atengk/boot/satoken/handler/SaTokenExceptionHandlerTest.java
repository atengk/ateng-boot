package io.github.atengk.boot.satoken.handler;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotPermissionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SaTokenExceptionHandler 媒体类型兼容与流式端点退避 JSON 输出测试。
 *
 * @author Ateng
 * @since 2026-12-05
 */
@DisplayName("SaTokenExceptionHandler 测试")
class SaTokenExceptionHandlerTest {

    private MockMvc mockMvc;

    @RestController
    static class SseSecurityController {

        @GetMapping(value = "/test/sse-not-login", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        public String triggerNotLogin() {
            throw NotLoginException.newInstance("admin", NotLoginException.KICK_OUT, "token 已被踢下线", null);
        }

        @GetMapping(value = "/test/sse-no-perm", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
        public String triggerNoPermission() {
            throw new NotPermissionException("stream:event:read", "admin");
        }
    }

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new SseSecurityController())
                .setControllerAdvice(new SaTokenExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter())
                .build();
    }

    @Test
    @DisplayName("SSE 请求携带 Accept: text/event-stream 或预设流式 produces 时应稳定输出 JSON 401/403")
    void shouldReturnJsonResultForNotLoginAndPermissionOnSseEndpoints() throws Exception {
        mockMvc.perform(get("/test/sse-not-login").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.msg").value("当前账号已被踢下线"));

        mockMvc.perform(get("/test/sse-not-login"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(401));

        mockMvc.perform(get("/test/sse-no-perm").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(403));
    }
}
