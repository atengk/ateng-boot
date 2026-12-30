package io.github.atengk.boot.sample.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.sample.web.dto.CaptchaVerifyDTO;
import io.github.atengk.boot.sample.web.dto.TrafficOrderDTO;
import io.github.atengk.boot.web.captcha.properties.CaptchaProperties;
import io.github.atengk.boot.web.captcha.store.CaptchaStore;
import io.github.atengk.boot.web.cors.CorsOriginProvider;
import io.github.atengk.boot.web.handler.ErrorMessageResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web 加固新特性与扩展 SPI 端到端集成测试
 * <p>
 * 覆盖：
 * 1. {@code ResponseStatusException} 精细化转译（404）与 {@link ErrorMessageResolver} SPI 定制；
 * 2. {@link CorsOriginProvider} SPI 动态来源放行与非法 Origin 拦截；
 * 3. {@code @RateLimiters} 多规则叠加限流；
 * 4. {@code Idempotency-Key} 标准幂等请求头与 {@code delKeyOnSuccess = true} 互斥释锁；
 * 5. {@code @ApiVersion(deprecated = true, sunset = ...)} RFC 8594 废弃响应头注入；
 * 6. {@code CaptchaTemplate} 业务场景（{@code scene}）隔离生成与核验；
 * 7. {@code EnumDictionaryRegistry#clearLocalizedCache()} 主动刷新。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
@SpringBootTest(properties = {
        "ateng.boot.web.cors.enabled=true",
        "ateng.boot.web.cors.allow-credentials=true",
        "ateng.boot.web.cors.allowed-origins[0]=https://partner-portal.example.com",
        "ateng.boot.web.cors.allowed-origins[1]=tauri://localhost",
        "ateng.boot.web.cors.allowed-custom-schemes[0]=tauri"
})
@Import(WebHardenedFeaturesSampleTest.CustomSpiConfig.class)
@AutoConfigureMockMvc
@DisplayName("Web 加固新特性与扩展 SPI 端到端测试")
class WebHardenedFeaturesSampleTest {

    @TestConfiguration
    static class CustomSpiConfig {

        @Bean
        CorsOriginProvider sampleDynamicCorsOriginProvider() {
            return origin -> "https://partner-portal.example.com".equals(origin)
                    || "tauri://localhost".equals(origin);
        }

        @Bean
        ErrorMessageResolver sampleErrorMessageResolver() {
            return (key, args, defaultMessage, locale) -> {
                if (CommonResultCode.NOT_FOUND.getMessageKey().equals(key)) {
                    return "[SPI定制] " + defaultMessage;
                }
                return defaultMessage;
            };
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CaptchaStore captchaStore;

    @Autowired
    private CaptchaProperties captchaProperties;

    @Test
    @DisplayName("1. ResponseStatusException 保留原始 HTTP 404 状态码、ErrorMessageResolver SPI 定制 404 文案与枚举缓存刷新")
    void shouldTranslateResponseStatusExceptionAndRefreshEnumCache() throws Exception {
        // 1.1 ResponseStatusException 不被兜底吞为 500，保留 Spring 原生 HTTP 404 状态码
        mockMvc.perform(get("/sample/web/contract/error/status-not-found"))
                .andExpect(status().isNotFound());

        // 1.2 ErrorMessageResolver SPI 对未找到路由的 CommonResultCode.NOT_FOUND 文案执行定制翻译
        mockMvc.perform(get("/sample/web/contract/non-existent-route-for-spi"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.msg").value(org.hamcrest.Matchers.startsWith("[SPI定制] ")));

        // 1.3 EnumDictionaryRegistry#clearLocalizedCache 主动刷新
        mockMvc.perform(post("/sample/web/contract/enums/refresh-cache"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("REFRESHED"));
    }

    @Test
    @DisplayName("2. CorsOriginProvider SPI 与 allowed-custom-schemes 动态放行授权域名及 Tauri 桌面壳，拒绝未授权与黑名单协议")
    void shouldEnforceCustomCorsOriginProviderSpi() throws Exception {
        mockMvc.perform(get("/sample/web/security/cors/ping")
                        .header("Origin", "https://partner-portal.example.com"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://partner-portal.example.com"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));

        // Opt-in 授权的桌面壳协议（tauri://localhost）经 CorsFilter + DefaultCorsProcessor 全链路放行并安全反射 Origin
        mockMvc.perform(get("/sample/web/security/cors/ping")
                        .header("Origin", "tauri://localhost"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "tauri://localhost"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));

        // 未授权自定义协议与永久危险黑名单协议均返回 403 拦截
        mockMvc.perform(get("/sample/web/security/cors/ping")
                        .header("Origin", "capacitor://localhost"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/sample/web/security/cors/ping")
                        .header("Origin", "file://localhost"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/sample/web/security/cors/ping")
                        .header("Origin", "https://localhost.attacker.com"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("3. @RateLimiters 多规则叠加限流：前 2 次放行，第 3 次命中短窗口规则拦截")
    void shouldEnforceRepeatableRateLimitersEndToEnd() throws Exception {
        mockMvc.perform(get("/sample/web/traffic/ratelimit/multi-rule"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/sample/web/traffic/ratelimit/multi-rule"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/sample/web/traffic/ratelimit/multi-rule"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(429))
                .andExpect(jsonPath("$.msg").value("瞬时突发请求过多，请稍后再试"));
    }

    @Test
    @DisplayName("4. Idempotency-Key 标准幂等头强制校验与 delKeyOnSuccess 成功即释锁")
    void shouldSupportIdempotencyKeyHeaderAndReleaseOnSuccess() throws Exception {
        TrafficOrderDTO dto = new TrafficOrderDTO();
        dto.setOrderNo("ORD-HDR-2026");
        dto.setAmount(new BigDecimal("128.00"));
        String body = objectMapper.writeValueAsString(dto);

        // 缺少 Idempotency-Key 头被拦截（400）
        mockMvc.perform(post("/sample/web/traffic/idempotent/header-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        // 首次携带合法 Idempotency-Key 放行，二次重放被 40003 拦截
        String idemKey = "req-" + UUID.randomUUID();
        mockMvc.perform(post("/sample/web/traffic/idempotent/header-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", idemKey)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("HDR_ACCEPTED:ORD-HDR-2026"));

        mockMvc.perform(post("/sample/web/traffic/idempotent/header-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", idemKey)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40003))
                .andExpect(jsonPath("$.msg").value("重复的 Idempotency-Key 请求，已幂等拦截"));

        // delKeyOnSuccess=true 执行完成后立即释放，连续两次串行调用均成功
        String bizNo = "BIZ-MUTEX-" + System.currentTimeMillis();
        mockMvc.perform(post("/sample/web/traffic/idempotent/release-on-success").param("bizNo", bizNo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(post("/sample/web/traffic/idempotent/release-on-success").param("bizNo", bizNo))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("5. @ApiVersion(deprecated=true, sunset=...) 自动注入 RFC 8594 Deprecation 与 Sunset 响应头")
    void shouldInjectRfc8594DeprecationAndSunsetHeaders() throws Exception {
        mockMvc.perform(get("/v1/sample/web/routing/member/legacy-summary"))
                .andExpect(status().isOk())
                .andExpect(header().string("Deprecation", "true"))
                .andExpect(header().string("Sunset", "Wed, 31 Dec 2026 23:59:59 GMT"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.contract").value("deprecated_v1"));
    }

    @Test
    @DisplayName("6. CaptchaTemplate 业务场景（scene）隔离生成与核验：跨场景不可交叉通过")
    void shouldIsolateCaptchaByBusinessScene() throws Exception {
        MvcResult genRes = mockMvc.perform(get("/sample/web/captcha/image").param("scene", "sms-send"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.captchaKey").isNotEmpty())
                .andReturn();
        JsonNode root = objectMapper.readTree(genRes.getResponse().getContentAsString());
        assertThat(root.path("data").path("captchaKey").asText()).isNotBlank();

        // 预设 login 场景验证码，验证跨 scene 失败、同 scene 成功
        String key = UUID.randomUUID().toString().replace("-", "");
        captchaStore.save(captchaProperties.getKeyPrefix() + "s:login:" + key, "P9Q2", Duration.ofMinutes(2));

        CaptchaVerifyDTO verifyDto = new CaptchaVerifyDTO();
        verifyDto.setCaptchaKey(key);
        verifyDto.setCaptchaCode("P9Q2");

        mockMvc.perform(post("/sample/web/captcha/verify-scene")
                        .param("scene", "register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyDto)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(false));

        mockMvc.perform(post("/sample/web/captcha/verify-scene")
                        .param("scene", "login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyDto)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));
    }
}
