package io.github.atengk.boot.satoken.handler;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.exception.SaTokenException;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.SaTokenExceptionExclusionMatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

    @Test
    @DisplayName("默认空配置下常规端点与标准协议路径均 100% 保持 HTTP 200 Result 向后兼容语义")
    void shouldKeepDefaultResultContractWhenExcludePathsEmpty() throws Exception {
        SaTokenProperties properties = new SaTokenProperties();
        assertThat(properties.getExceptionHandler().getExcludePaths()).isEmpty();

        SaTokenExceptionHandler handler = new SaTokenExceptionHandler(properties);
        assertThat(handler.hasExclusionRules()).isFalse();

        MockMvc compatMvc = buildMockMvcWithAdvices(
                handler,
                List.of(),
                new ProtocolExceptionAdvice(),
                new DummyGlobalCatchAllAdvice()
        );

        compatMvc.perform(get("/oauth2/token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("invalid_client: client_secret 校验失败"));

        compatMvc.perform(get("/api/admin/not-login"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));

        compatMvc.perform(get("/api/admin/no-perm"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        compatMvc.perform(get("/api/admin/sa-error"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("配置 exclude-paths 后命中路径透传至协议专属 @RestControllerAdvice 输出 HTTP 400/401，未命中路径维持 Result 包装")
    void shouldBypassExcludedProtocolPathsAndDelegateToProtocolAdvice() throws Exception {
        SaTokenProperties properties = new SaTokenProperties();
        properties.getExceptionHandler().setExcludePaths(List.of("/oauth2/**", "/protocol/**"));

        SaTokenExceptionHandler handler = new SaTokenExceptionHandler(properties);
        MockMvc protocolMvc = buildMockMvcWithAdvices(
                handler,
                List.of(),
                // 故意先注册顺序更高的无作用域全局兜底切面，验证协议切面仍优先接管而不被吞并
                new DummyGlobalCatchAllAdvice(),
                new ProtocolExceptionAdvice()
        );

        protocolMvc.perform(get("/oauth2/token"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("invalid_client"))
                .andExpect(jsonPath("$.error_description").value("invalid_client: client_secret 校验失败"))
                .andExpect(jsonPath("$.code").doesNotExist());

        protocolMvc.perform(get("/protocol/userinfo"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE,
                        "Bearer error=\"invalid_token\", error_description=\"access_token expired\""))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("invalid_token"))
                .andExpect(jsonPath("$.code").doesNotExist());

        // 未命中豁免模式的常规管理接口依然返回 HTTP 200 + 统一 Result
        protocolMvc.perform(get("/api/admin/not-login"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));

        protocolMvc.perform(get("/api/admin/no-perm"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403));

        protocolMvc.perform(get("/api/admin/sa-error"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("支持自定义 SaTokenExceptionExclusionMatcher SPI、下游 HandlerExceptionResolver 透传、contextPath 剥离与路径穿越防卫")
    void shouldSupportCustomExclusionMatcherSpiAndDownstreamHandlerExceptionResolverAndBlockTraversal() throws Exception {
        SaTokenProperties properties = new SaTokenProperties();
        properties.getExceptionHandler().setExcludePaths(List.of("/oauth2/**"));

        SaTokenExceptionExclusionMatcher failingMatcher = (request, ex) -> {
            throw new IllegalStateException("模拟损坏的 SPI 匹配器");
        };
        SaTokenExceptionExclusionMatcher headerMatcher = (request, ex) ->
                request != null && "rfc6749".equals(request.getHeader("X-Protocol-Mode"));

        SaTokenExceptionHandler handler = new SaTokenExceptionHandler(properties, List.of(failingMatcher, headerMatcher));

        HandlerExceptionResolver downstreamProtocolResolver = (request, response, h, ex) -> {
            if (ex instanceof NotLoginException) {
                response.setStatus(HttpStatus.UNAUTHORIZED.value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                try {
                    response.getWriter().write("{\"error\":\"invalid_token\",\"source\":\"downstream-resolver\"}");
                } catch (Exception ignored) {
                }
                return new ModelAndView();
            }
            return null;
        };

        MockMvc spiMvc = buildMockMvcWithAdvices(
                handler,
                List.of(downstreamProtocolResolver),
                new DummyGlobalCatchAllAdvice()
        );

        // 1. 通过 SPI 请求头命中豁免且无协议 @RestControllerAdvice 时，透传至下游自定义 HandlerExceptionResolver
        spiMvc.perform(get("/api/admin/not-login").header("X-Protocol-Mode", "rfc6749"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("invalid_token"))
                .andExpect(jsonPath("$.source").value("downstream-resolver"));

        // 未携带协议头则按常规路径处理为 HTTP 200 Result(401)
        spiMvc.perform(get("/api/admin/not-login"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));

        // 2. 验证带 contextPath 场景剥离上下文前缀后仍精准命中 /oauth2/**
        MockHttpServletRequest contextPathRequest = new MockHttpServletRequest("GET", "/gateway/oauth2/token");
        contextPathRequest.setContextPath("/gateway");
        assertThat(handler.shouldExclude(contextPathRequest, new SaTokenException("err"))).isTrue();

        // 3. 验证包含 ".." 路径穿越片段时拒绝路径豁免以防止越权绕过
        MockHttpServletRequest traversalRequest = new MockHttpServletRequest("GET", "/oauth2/../api/admin/users");
        assertThat(handler.shouldExclude(traversalRequest, new NotLoginException("denied", "login", "-1"))).isFalse();
    }

    private MockMvc buildMockMvcWithAdvices(SaTokenExceptionHandler saTokenHandler,
                                            List<HandlerExceptionResolver> downstreamResolvers,
                                            Object... extraAdvices) {
        StaticApplicationContext context = new StaticApplicationContext();
        context.registerBean("saTokenExceptionHandler", SaTokenExceptionHandler.class, () -> saTokenHandler);
        for (int i = 0; i < extraAdvices.length; i++) {
            Object advice = extraAdvices[i];
            @SuppressWarnings("unchecked")
            Class<Object> adviceClass = (Class<Object>) advice.getClass();
            context.registerBean("extraAdvice" + i, adviceClass, () -> advice);
        }
        context.refresh();

        MappingJackson2HttpMessageConverter jacksonConverter = new MappingJackson2HttpMessageConverter();
        ExceptionHandlerExceptionResolver primaryResolver = new ExceptionHandlerExceptionResolver();
        primaryResolver.setMessageConverters(List.of(jacksonConverter));
        primaryResolver.setApplicationContext(context);
        primaryResolver.afterPropertiesSet();

        List<HandlerExceptionResolver> resolvers = new ArrayList<>();
        resolvers.add(primaryResolver);
        SaTokenExcludedExceptionResolver.registerAfterPrimaryResolver(resolvers, saTokenHandler);
        if (downstreamResolvers != null && !downstreamResolvers.isEmpty()) {
            resolvers.addAll(downstreamResolvers);
        }

        return MockMvcBuilders.standaloneSetup(new MixedProtocolAndAdminController())
                .setHandlerExceptionResolvers(resolvers)
                .setMessageConverters(jacksonConverter)
                .build();
    }

    @RestController
    static class MixedProtocolAndAdminController {

        @GetMapping("/oauth2/token")
        public String oauth2TokenError() {
            throw new SaTokenException("invalid_client: client_secret 校验失败");
        }

        @GetMapping("/protocol/userinfo")
        public String protocolUserInfoError() {
            throw NotLoginException.newInstance("oauth2", NotLoginException.TOKEN_TIMEOUT, "access_token expired", null);
        }

        @GetMapping("/api/admin/not-login")
        public String adminNotLogin() {
            throw NotLoginException.newInstance("admin", NotLoginException.NOT_TOKEN, "未登录", null);
        }

        @GetMapping("/api/admin/no-perm")
        public String adminNoPerm() {
            throw new NotPermissionException("sys:user:list", "admin");
        }

        @GetMapping("/api/admin/sa-error")
        public String adminSaError() {
            throw new SaTokenException("管理接口常规 Sa-Token 异常");
        }
    }

    @RestControllerAdvice
    @Order(Ordered.HIGHEST_PRECEDENCE + 200)
    static class ProtocolExceptionAdvice {

        @ExceptionHandler(NotLoginException.class)
        public ResponseEntity<Map<String, Object>> handleProtocolNotLogin(NotLoginException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE,
                            "Bearer error=\"invalid_token\", error_description=\"" + e.getMessage() + "\"")
                    .body(Map.of(
                            "error", "invalid_token",
                            "error_description", e.getMessage()
                    ));
        }

        @ExceptionHandler(SaTokenException.class)
        public ResponseEntity<Map<String, Object>> handleProtocolSaToken(SaTokenException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of(
                            "error", "invalid_client",
                            "error_description", e.getMessage()
                    ));
        }
    }

    @RestControllerAdvice
    @Order(Ordered.HIGHEST_PRECEDENCE + 150)
    static class DummyGlobalCatchAllAdvice {

        @ExceptionHandler(Throwable.class)
        public Result<Void> handleAll(Throwable t) {
            return Result.fail(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(), "global-swallowed");
        }
    }
}
