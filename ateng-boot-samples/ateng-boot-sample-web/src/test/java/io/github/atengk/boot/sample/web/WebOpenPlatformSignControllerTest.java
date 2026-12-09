package io.github.atengk.boot.sample.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.sample.web.dto.OrderSignDTO;
import io.github.atengk.boot.sample.web.sign.SampleOpenPlatformSignKeyProvider;
import io.github.atengk.boot.web.sign.signer.HmacSha256Signer;
import io.github.atengk.boot.web.sign.util.SignCanonicalUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 开放平台多应用签名、防回退、双密钥平滑轮换、Scope 授权、自定义头 XSS 豁免与租户透传端到端集成测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@SpringBootTest(properties = {
        "ateng.boot.web.sign.allow-default-fallback=false",
        "ateng.boot.web.sign.require-nonce-store=true",
        "ateng.boot.web.sign.app-id-header=X-Open-App",
        "ateng.boot.web.sign.timestamp-header=X-Open-Ts",
        "ateng.boot.web.sign.nonce-header=X-Open-Nonce",
        "ateng.boot.web.sign.signature-header=X-Open-Sig",
        "ateng.boot.web.xss.enabled=true",
        "ateng.boot.web.xss.clean-headers=true"
})
@AutoConfigureMockMvc
@DisplayName("开放平台多应用 @ApiSign 与自定义请求头 XSS 自动合并端到端实测")
class WebOpenPlatformSignControllerTest {

    private static final String HEADER_APP = "X-Open-App";
    private static final String HEADER_TS = "X-Open-Ts";
    private static final String HEADER_NONCE = "X-Open-Nonce";
    private static final String HEADER_SIG = "X-Open-Sig";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private final HmacSha256Signer hmacSigner = new HmacSha256Signer();

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("allowDefaultFallback=false 时缺失 X-Open-App 拒绝 401，禁用/过期/越界 IP 应用拒绝 403")
    void shouldEnforceNoFallbackLifecycleAndIpWhitelist() throws Exception {
        // 1. 缺失 X-Open-App -> 401 UNAUTHORIZED
        mockMvc.perform(get("/sample/web/open-platform/orders")
                        .with(req -> {
                            req.setRemoteAddr("127.0.0.1");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(CommonResultCode.UNAUTHORIZED.getCode()));

        // 2. 禁用应用 -> 403 FORBIDDEN
        mockMvc.perform(get("/sample/web/open-platform/orders")
                        .header(HEADER_APP, SampleOpenPlatformSignKeyProvider.APP_PARTNER_DISABLED)
                        .with(req -> {
                            req.setRemoteAddr("127.0.0.1");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(CommonResultCode.FORBIDDEN.getCode()));

        // 3. 过期应用 -> 403 FORBIDDEN
        mockMvc.perform(get("/sample/web/open-platform/orders")
                        .header(HEADER_APP, SampleOpenPlatformSignKeyProvider.APP_PARTNER_EXPIRED)
                        .with(req -> {
                            req.setRemoteAddr("127.0.0.1");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(CommonResultCode.FORBIDDEN.getCode()));

        // 4. 白名单外 IP -> 403 FORBIDDEN
        mockMvc.perform(get("/sample/web/open-platform/orders")
                        .header(HEADER_APP, SampleOpenPlatformSignKeyProvider.APP_PARTNER_ALPHA)
                        .with(req -> {
                            req.setRemoteAddr("203.0.113.99");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(CommonResultCode.FORBIDDEN.getCode()));
    }

    @Test
    @DisplayName("双密钥平滑轮换入站放行 + 主密钥出站加签 + Scope(ALL/ANY) + 租户/用户上下文透传与自定义签名头 XSS 豁免")
    void shouldVerifyDualKeyRotationScopesContextPropagationAndXssBypass() throws Exception {
        // 1. partner-alpha 使用次密钥入站加签，通过 order:* 通配命中 ScopeMode.ALL，注入租户与机器账号且清理恢复
        String ts1 = String.valueOf(System.currentTimeMillis());
        String nonce1 = UUID.randomUUID().toString().replace("-", "");
        String canonical1 = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/sample/web/open-platform/orders", ts1, nonce1, Collections.emptyMap(), DigestUtil.sha256Hex(""));
        String sig1 = hmacSigner.sign(canonical1, SampleOpenPlatformSignKeyProvider.ALPHA_SECONDARY_SECRET);

        MvcResult res1 = mockMvc.perform(get("/sample/web/open-platform/orders")
                        .header(HEADER_APP, SampleOpenPlatformSignKeyProvider.APP_PARTNER_ALPHA)
                        .header(HEADER_TS, ts1)
                        .header(HEADER_NONCE, nonce1)
                        .header(HEADER_SIG, sig1)
                        .with(req -> {
                            req.setRemoteAddr("10.88.1.12");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.appId").value(SampleOpenPlatformSignKeyProvider.APP_PARTNER_ALPHA))
                .andExpect(jsonPath("$.data.tenantId").value("tenant-partner-alpha"))
                .andExpect(jsonPath("$.data.userId").value("bot-partner-alpha"))
                .andExpect(jsonPath("$.data.status").value("ALL_SCOPES_GRANTED"))
                .andReturn();

        // 出站始终采用主密钥签名（与 X-Open-Sig 原始值一致未遭 XSS 过滤修改）
        String respBody = res1.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String respCanonical = SignCanonicalUtil.buildResponseCanonicalString(
                res1.getResponse().getHeader(HEADER_TS),
                res1.getResponse().getHeader(HEADER_NONCE),
                DigestUtil.sha256Hex(respBody.getBytes(StandardCharsets.UTF_8)));
        String respSig = res1.getResponse().getHeader(HEADER_SIG);
        assertThat(hmacSigner.verify(respCanonical, respSig, SampleOpenPlatformSignKeyProvider.ALPHA_PRIMARY_SECRET)).isTrue();
        assertThat(hmacSigner.verify(respCanonical, respSig, SampleOpenPlatformSignKeyProvider.ALPHA_SECONDARY_SECRET)).isFalse();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(UserContextHolder.get()).isNull();

        // 2. partner-limited 仅有 order:read：访问 ALL 模式 /orders 被拒绝 403，访问 ANY 模式 /orders/summary 放行 200
        String ts2 = String.valueOf(System.currentTimeMillis());
        String nonce2 = UUID.randomUUID().toString().replace("-", "");
        String canonical2 = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/sample/web/open-platform/orders", ts2, nonce2, Collections.emptyMap(), DigestUtil.sha256Hex(""));
        mockMvc.perform(get("/sample/web/open-platform/orders")
                        .header(HEADER_APP, SampleOpenPlatformSignKeyProvider.APP_PARTNER_LIMITED)
                        .header(HEADER_TS, ts2)
                        .header(HEADER_NONCE, nonce2)
                        .header(HEADER_SIG, hmacSigner.sign(canonical2, SampleOpenPlatformSignKeyProvider.LIMITED_PRIMARY_SECRET)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(CommonResultCode.FORBIDDEN.getCode()));

        String ts3 = String.valueOf(System.currentTimeMillis());
        String nonce3 = UUID.randomUUID().toString().replace("-", "");
        String canonical3 = SignCanonicalUtil.buildRequestCanonicalString(
                "GET", "/sample/web/open-platform/orders/summary", ts3, nonce3, Collections.emptyMap(), DigestUtil.sha256Hex(""));
        mockMvc.perform(get("/sample/web/open-platform/orders/summary")
                        .header(HEADER_APP, SampleOpenPlatformSignKeyProvider.APP_PARTNER_LIMITED)
                        .header(HEADER_TS, ts3)
                        .header(HEADER_NONCE, nonce3)
                        .header(HEADER_SIG, hmacSigner.sign(canonical3, SampleOpenPlatformSignKeyProvider.LIMITED_PRIMARY_SECRET)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("ANY_SCOPE_GRANTED"));

        // 3. POST 请求体验签与自定义签名头在 XSS 开启环境下不被污染
        OrderSignDTO dto = new OrderSignDTO();
        dto.setOrderNo("ORD-OPEN-99");
        dto.setAmount(new BigDecimal("199.00"));
        String bodyJson = objectMapper.writeValueAsString(dto);
        String ts4 = String.valueOf(System.currentTimeMillis());
        String nonce4 = UUID.randomUUID().toString().replace("-", "");
        String canonical4 = SignCanonicalUtil.buildRequestCanonicalString(
                "POST", "/sample/web/open-platform/orders", ts4, nonce4, Collections.emptyMap(), DigestUtil.sha256Hex(bodyJson));
        mockMvc.perform(post("/sample/web/open-platform/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(HEADER_APP, SampleOpenPlatformSignKeyProvider.APP_PARTNER_ALPHA)
                        .header(HEADER_TS, ts4)
                        .header(HEADER_NONCE, nonce4)
                        .header(HEADER_SIG, hmacSigner.sign(canonical4, SampleOpenPlatformSignKeyProvider.ALPHA_PRIMARY_SECRET))
                        .content(bodyJson)
                        .with(req -> {
                            req.setRemoteAddr("127.0.0.1");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("ORDER_ACCEPTED:ORD-OPEN-99"));
    }
}
