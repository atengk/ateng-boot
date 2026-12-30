package io.github.atengk.boot.web.cors;

import io.github.atengk.boot.web.properties.WebProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 动态 CORS 核心组件单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@DisplayName("动态 CORS 核心组件单元测试")
class DynamicCorsTest {

    @Test
    @DisplayName("DefaultCorsOriginProvider: 精确匹配、通配符模式与本地环回放行验证")
    void testDefaultCorsOriginProvider() {
        WebProperties.CorsProperties properties = new WebProperties.CorsProperties();
        properties.setAllowedOrigins(Arrays.asList("https://admin.ateng.com", "https://*.ateng.com"));
        properties.setAllowLocalhost(true);

        DefaultCorsOriginProvider provider = new DefaultCorsOriginProvider(properties);

        // 精确匹配
        assertThat(provider.isAllowed("https://admin.ateng.com")).isTrue();

        // 通配符模式匹配
        assertThat(provider.isAllowed("https://api.ateng.com")).isTrue();
        assertThat(provider.isAllowed("https://shop.ateng.com")).isTrue();

        // 本地开发放行
        assertThat(provider.isAllowed("http://localhost:5173")).isTrue();
        assertThat(provider.isAllowed("http://127.0.0.1:8080")).isTrue();

        // 非法来源拒绝
        assertThat(provider.isAllowed("https://evil.com")).isFalse();
        assertThat(provider.isAllowed("https://ateng.com.evil.com")).isFalse();
        assertThat(provider.isAllowed("")).isFalse();
        assertThat(provider.isAllowed(null)).isFalse();
    }

    @Test
    @DisplayName("DynamicCorsConfigurationSource: 合法来源安全反射 Origin 与凭据配置")
    void testDynamicCorsConfigurationSourceAllowed() {
        WebProperties.CorsProperties properties = new WebProperties.CorsProperties();
        properties.setAllowedOrigins(List.of("https://*.ateng.com"));
        properties.setAllowCredentials(true);
        properties.setExposedHeaders(List.of("X-Trace-Id"));

        DefaultCorsOriginProvider provider = new DefaultCorsOriginProvider(properties);
        DynamicCorsConfigurationSource source = new DynamicCorsConfigurationSource(provider, properties);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Origin", "https://portal.ateng.com");

        CorsConfiguration config = source.getCorsConfiguration(request);

        assertThat(config).isNotNull();
        // 验证动态反射出具体 Origin，而非通配符 *
        assertThat(config.getAllowedOrigins()).containsExactly("https://portal.ateng.com");
        assertThat(config.getAllowCredentials()).isTrue();
        assertThat(config.getExposedHeaders()).contains("X-Trace-Id");
        assertThat(config.getMaxAge()).isEqualTo(3600L);
    }

    @Test
    @DisplayName("DynamicCorsConfigurationSource: 非法来源返回空拒绝配置触发 403 阻断，无 Origin 返回 null")
    void testDynamicCorsConfigurationSourceDenied() {
        WebProperties.CorsProperties properties = new WebProperties.CorsProperties();
        properties.setAllowedOrigins(List.of("https://admin.ateng.com"));

        DefaultCorsOriginProvider provider = new DefaultCorsOriginProvider(properties);
        DynamicCorsConfigurationSource source = new DynamicCorsConfigurationSource(provider, properties);

        // 非法来源返回空允许源的拒绝 CorsConfiguration（驱动 Spring CorsProcessor 返回 403 拦截非预检跨域写请求）
        MockHttpServletRequest requestDenied = new MockHttpServletRequest();
        requestDenied.addHeader("Origin", "https://hacker.com");
        CorsConfiguration deniedConfig = source.getCorsConfiguration(requestDenied);
        assertThat(deniedConfig).isNotNull();
        assertThat(deniedConfig.getAllowedOrigins()).isNullOrEmpty();
        assertThat(deniedConfig.getAllowedOriginPatterns()).isNullOrEmpty();

        // 无 Origin 请求（同源/非浏览器调用）返回 null 直接放行
        MockHttpServletRequest requestNoOrigin = new MockHttpServletRequest();
        assertThat(source.getCorsConfiguration(requestNoOrigin)).isNull();
    }

    @Test
    @DisplayName("DefaultCorsOriginProvider: 未配置 allowedCustomSchemes 时默认 Fail-Closed 拒绝所有非 HTTP 协议")
    void shouldRejectCustomSchemesByDefaultFailClosed() {
        WebProperties.CorsProperties properties = new WebProperties.CorsProperties();
        properties.setAllowLocalhost(true);
        properties.setAllowCredentials(false);
        properties.setAllowedOrigins(Arrays.asList("*", "tauri://localhost", "capacitor://localhost", "app://localhost"));

        DefaultCorsOriginProvider provider = new DefaultCorsOriginProvider(properties);
        assertThat(provider.isAllowed("tauri://localhost")).isFalse();
        assertThat(provider.isAllowed("capacitor://localhost")).isFalse();
        assertThat(provider.isAllowed("app://localhost")).isFalse();
        assertThat(provider.isAllowed("http://localhost:5173")).isTrue();
    }

    @Test
    @DisplayName("DefaultCorsOriginProvider: Opt-in allowedCustomSchemes 精确放行且严防 allowLocalhost/无协议/通配/默认80端口绕过")
    void shouldAllowOptInCustomSchemesWithStrictIsolationAndPortSemantics() {
        WebProperties.CorsProperties properties = new WebProperties.CorsProperties();
        properties.setAllowLocalhost(true);
        properties.setAllowCredentials(false);
        properties.setAllowedCustomSchemes(Arrays.asList("TAURI", "capacitor", "app", "http", "https"));
        properties.setAllowedOrigins(Arrays.asList(
                "*",
                "*://localhost",
                "localhost",
                "*.mycorp.local",
                "tauri://localhost",
                "app://*.mycorp.local",
                "capacitor://localhost:1420",
                "app://desktop.local:*"
        ));

        DefaultCorsOriginProvider provider = new DefaultCorsOriginProvider(properties);

        // 1. 显式声明自定义协议前缀的精确源、子域通配、显式端口与通配端口均可放行（忽略大小写）
        assertThat(provider.isAllowed("tauri://localhost")).isTrue();
        assertThat(provider.isAllowed("TAURI://LOCALHOST")).isTrue();
        assertThat(provider.isAllowed("app://studio.mycorp.local")).isTrue();
        assertThat(provider.isAllowed("capacitor://localhost:1420")).isTrue();
        assertThat(provider.isAllowed("app://desktop.local")).isTrue();
        assertThat(provider.isAllowed("app://desktop.local:8080")).isTrue();

        // 2. allowLocalhost=true、全局 *、*://localhost、无协议 localhost 与 *.mycorp.local 均不得隐式吸收自定义协议
        assertThat(provider.isAllowed("capacitor://localhost")).isFalse();
        assertThat(provider.isAllowed("app://localhost")).isFalse();
        assertThat(provider.isAllowed("tauri://127.0.0.1")).isFalse();
        assertThat(provider.isAllowed("tauri://studio.mycorp.local")).isFalse();

        // 3. 自定义协议无默认 80 端口：tauri://localhost 不应匹配 :80，显式端口规则不匹配无端口
        assertThat(provider.isAllowed("tauri://localhost:80")).isFalse();
        assertThat(provider.isAllowed("tauri://localhost:1420")).isFalse();
        assertThat(provider.isAllowed("capacitor://localhost:80")).isFalse();

        // 4. 畸形自定义协议 Origin（带路径、userinfo、query、fragment、无 host、含空白）一律拒绝
        assertThat(provider.isAllowed("tauri://localhost/index.html")).isFalse();
        assertThat(provider.isAllowed("tauri://evil@localhost")).isFalse();
        assertThat(provider.isAllowed("tauri://localhost?a=1")).isFalse();
        assertThat(provider.isAllowed("tauri://localhost#hash")).isFalse();
        assertThat(provider.isAllowed("tauri://")).isFalse();
        assertThat(provider.isAllowed("tauri://local host")).isFalse();
    }

    @Test
    @DisplayName("DefaultCorsOriginProvider & DynamicCorsConfigurationSource: 永久危险协议黑名单不可绕过且支持自定义 SPI 接管")
    void shouldPermanentlyBlockDangerousSchemesAndSupportCustomProviderSpi() {
        WebProperties.CorsProperties properties = new WebProperties.CorsProperties();
        properties.setAllowCredentials(true);
        properties.setAllowLocalhost(false);
        properties.setAllowedCustomSchemes(Arrays.asList(
                "javascript", "data", "file", "blob", "vbscript", "about", "mailto",
                "ftp", "ws", "wss", "jndi", "ldap", "tauri://", "*", "tauri"
        ));
        properties.setAllowedOrigins(Arrays.asList(
                "javascript://localhost",
                "file://localhost",
                "data://localhost",
                "blob://localhost",
                "vbscript://localhost",
                "about://localhost",
                "mailto://localhost",
                "ftp://localhost",
                "ws://localhost",
                "jndi://localhost",
                "tauri://localhost"
        ));

        DefaultCorsOriginProvider defaultProvider = new DefaultCorsOriginProvider(properties);
        assertThat(defaultProvider.isAllowed("javascript://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("javascript:alert(1)")).isFalse();
        assertThat(defaultProvider.isAllowed("file://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("file:///etc/passwd")).isFalse();
        assertThat(defaultProvider.isAllowed("data://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("data:text/html,<h1>x</h1>")).isFalse();
        assertThat(defaultProvider.isAllowed("blob://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("vbscript://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("about://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("mailto://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("ftp://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("ws://localhost")).isFalse();
        assertThat(defaultProvider.isAllowed("jndi://localhost")).isFalse();
        // 合法 Opt-in 协议不受同列表中黑名单脏项干扰，精准放行
        assertThat(defaultProvider.isAllowed("tauri://localhost")).isTrue();

        // 自定义 CorsOriginProvider 即使返回恒 true，也必须受 DynamicCorsConfigurationSource 前置黑名单与白名单门禁约束
        CorsOriginProvider permissiveCustomSpi = origin -> true;
        DynamicCorsConfigurationSource source = new DynamicCorsConfigurationSource(permissiveCustomSpi, properties);

        MockHttpServletRequest tauriReq = new MockHttpServletRequest("GET", "/api/desktop/ping");
        tauriReq.addHeader("Origin", "tauri://localhost");
        CorsConfiguration allowedCfg = source.getCorsConfiguration(tauriReq);
        assertThat(allowedCfg).isNotNull();
        assertThat(allowedCfg.getAllowedOrigins()).containsExactly("tauri://localhost");
        assertThat(allowedCfg.getAllowCredentials()).isTrue();

        for (String blockedOrigin : Arrays.asList("file://localhost", "javascript://localhost", "capacitor://localhost")) {
            MockHttpServletRequest blockedReq = new MockHttpServletRequest("GET", "/api/desktop/ping");
            blockedReq.addHeader("Origin", blockedOrigin);
            CorsConfiguration deniedCfg = source.getCorsConfiguration(blockedReq);
            assertThat(deniedCfg).isNotNull();
            assertThat(deniedCfg.getAllowedOrigins()).isNullOrEmpty();
        }
    }
}
