package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServletServerHttpRequest;

import java.net.URI;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 统一三阶凭据提取器单元测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@DisplayName("RealtimeTokenExtractor 统一三阶令牌提取测试")
class RealtimeTokenExtractorTest {

    @Test
    @DisplayName("显式配置 auth.token-name 时在 Query / Header / Cookie 三阶享有最高优先级")
    void testExplicitTokenNameHighestPriorityAcrossAllTiers() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setTokenName("X-Admin-Token");
        RealtimeTokenExtractor extractor = new RealtimeTokenExtractor(properties);

        // 1. Query: token-name 优先于默认 token
        ServerHttpRequest wsQueryReq = mock(ServerHttpRequest.class);
        when(wsQueryReq.getHeaders()).thenReturn(new HttpHeaders());
        String qToken = extractor.extract(wsQueryReq, Map.of("token", "default-q", "X-Admin-Token", "admin-q"));
        assertThat(qToken).isEqualTo("admin-q");

        // 2. Header: token-name 优先于 Authorization，且兼容裸值与 tokenPrefix
        HttpHeaders bareHeaders = new HttpHeaders();
        bareHeaders.set("Authorization", "Bearer default-h");
        bareHeaders.set("X-Admin-Token", "admin-h-bare");
        ServerHttpRequest wsHeaderBareReq = mock(ServerHttpRequest.class);
        when(wsHeaderBareReq.getHeaders()).thenReturn(bareHeaders);
        assertThat(extractor.extract(wsHeaderBareReq, Map.of())).isEqualTo("admin-h-bare");

        HttpHeaders prefixHeaders = new HttpHeaders();
        prefixHeaders.set("X-Admin-Token", "Bearer admin-h-prefixed");
        ServerHttpRequest wsHeaderPrefixReq = mock(ServerHttpRequest.class);
        when(wsHeaderPrefixReq.getHeaders()).thenReturn(prefixHeaders);
        assertThat(extractor.extract(wsHeaderPrefixReq, Map.of())).isEqualTo("admin-h-prefixed");

        // 仅传前缀无实际令牌内容时应视为未命中，回退次级 Header
        HttpHeaders emptyPrefixedHeaders = new HttpHeaders();
        emptyPrefixedHeaders.set("X-Admin-Token", "Bearer   ");
        emptyPrefixedHeaders.set("Authorization", "Bearer fallback-auth");
        ServerHttpRequest wsEmptyPrefixedReq = mock(ServerHttpRequest.class);
        when(wsEmptyPrefixedReq.getHeaders()).thenReturn(emptyPrefixedHeaders);
        assertThat(extractor.extract(wsEmptyPrefixedReq, Map.of())).isEqualTo("fallback-auth");

        // 3. Cookie: 优先匹配 X-Admin-Token，即使数组中排在 satoken 之后也不串读
        HttpServletRequest sseReq = mock(HttpServletRequest.class);
        when(sseReq.getCookies()).thenReturn(new Cookie[]{
                new Cookie("satoken", "other-domain-token"),
                new Cookie("X-Admin-Token", "admin-cookie-token")
        });
        assertThat(extractor.extract(sseReq)).isEqualTo("admin-cookie-token");
    }

    @Test
    @DisplayName("显式配置 auth.token-name 时 Cookie 阶段替换默认 satoken 兜底，防止串读其他体系 Cookie")
    void testExplicitTokenNamePreventsFallbackToDefaultSatokenCookie() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setTokenName("X-Admin-Token");
        RealtimeTokenExtractor extractor = new RealtimeTokenExtractor(properties);

        HttpServletRequest sseReq = mock(HttpServletRequest.class);
        when(sseReq.getCookies()).thenReturn(new Cookie[]{
                new Cookie("satoken", "legacy-satoken-cookie")
        });
        assertThat(extractor.extract(sseReq)).isNull();

        // 若未配置 token-name 且用户显式设置自定义 cookie-name，即使同时设了非 satoken 仍可匹配；若明确配置 token-name + 非 satoken cookie-name 仍尊重自定义 cookie-name
        properties.getAuth().setCookieName("custom_admin_cookie");
        HttpServletRequest customCookieReq = mock(HttpServletRequest.class);
        when(customCookieReq.getCookies()).thenReturn(new Cookie[]{
                new Cookie("satoken", "legacy-satoken-cookie"),
                new Cookie("custom_admin_cookie", "custom-cookie-val")
        });
        assertThat(extractor.extract(customCookieReq)).isEqualTo("custom-cookie-val");
    }

    @Test
    @DisplayName("未显式配置 auth.token-name 时自动感知目标 StpLogic.getTokenName() 并支持默认 Header: satoken")
    void testDynamicTokenNameFromStpLogic() {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeTokenExtractor extractor = new RealtimeTokenExtractor(properties, () -> "satoken");

        HttpHeaders headers = new HttpHeaders();
        headers.set("satoken", "header-satoken-val");
        ServerHttpRequest wsReq = mock(ServerHttpRequest.class);
        when(wsReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(wsReq.getHeaders()).thenReturn(headers);

        assertThat(extractor.extract(wsReq, Map.of())).isEqualTo("header-satoken-val");

        // 自定义体系 StpLogic.getTokenName() = "X-Member-Token"
        RealtimeTokenExtractor memberExtractor = new RealtimeTokenExtractor(properties, () -> "X-Member-Token");
        HttpServletRequest sseReq = mock(HttpServletRequest.class);
        when(sseReq.getHeader("X-Member-Token")).thenReturn("member-header-val");
        assertThat(memberExtractor.extract(sseReq)).isEqualTo("member-header-val");
    }

    @Test
    @DisplayName("显式配置 auth.token-name 覆盖动态 StpLogic.getTokenName() 且保留 Query/Authorization 次级回退")
    void testExplicitTokenNameOverridesDynamicSupplierWithSafeFallback() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setTokenName("X-Custom-Token");
        RealtimeTokenExtractor extractor = new RealtimeTokenExtractor(properties, () -> "X-Ignored-Dynamic");

        HttpServletRequest sseReq = mock(HttpServletRequest.class);
        when(sseReq.getHeader("X-Ignored-Dynamic")).thenReturn("ignored-token");
        when(sseReq.getHeader("Authorization")).thenReturn("Bearer fallback-bearer");
        assertThat(extractor.extract(sseReq)).isEqualTo("fallback-bearer");

        HttpServletRequest queryReq = mock(HttpServletRequest.class);
        when(queryReq.getParameter("token")).thenReturn("fallback-query");
        when(queryReq.getHeader("Authorization")).thenReturn("Bearer header-lower-than-query");
        assertThat(extractor.extract(queryReq)).isEqualTo("fallback-query");
    }

    @Test
    @DisplayName("空请求与异常动态探测安全防御")
    void testNullAndFailingDynamicSupplierSafety() {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeTokenExtractor extractor = new RealtimeTokenExtractor(properties, () -> {
            throw new IllegalStateException("SaManager not initialized");
        });

        assertThat(extractor.extract((HttpServletRequest) null)).isNull();
        assertThat(extractor.extract((ServerHttpRequest) null, null)).isNull();

        HttpServletRequest sseReq = mock(HttpServletRequest.class);
        when(sseReq.getParameter("token")).thenReturn("safe-query-token");
        assertThat(extractor.extract(sseReq)).isEqualTo("safe-query-token");
    }
}
