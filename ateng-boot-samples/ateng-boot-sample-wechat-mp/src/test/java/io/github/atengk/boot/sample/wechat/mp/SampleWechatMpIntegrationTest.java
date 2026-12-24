package io.github.atengk.boot.sample.wechat.mp;

import io.github.atengk.boot.sample.wechat.mp.config.InMemoryTenantWechatMpConfigProvider;
import io.github.atengk.boot.sample.wechat.mp.config.SampleWechatMpEvictEventListener;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-wechat-mp} 全领域控制器端到端集成测试
 * 默认离线模式依托本地随机端口 {@code OfflineMockWechatMpServer} 自洽运行
 *
 * @author Ateng
 * @since 2026-12-24
 */
@SpringBootTest
@AutoConfigureMockMvc
class SampleWechatMpIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private WechatMpTemplate wechatMpTemplate;

    @Autowired
    private InMemoryTenantWechatMpConfigProvider tenantConfigProvider;

    @Autowired
    private SampleWechatMpEvictEventListener evictEventListener;

    @AfterEach
    void tearDown() {
        tenantConfigProvider.resetDefaults();
        wechatMpTemplate.evictAllDynamicConfigs();
        evictEventListener.clear();
    }

    @Test
    @DisplayName("登录换码应支持默认静态应用与动态租户应用，且严禁返回明文 sessionKey")
    void shouldCode2SessionForStaticAndDynamicAppsWithoutLeakingSessionKey() throws Exception {
        mockMvc.perform(post("/sample/wechat-mp/auth/code2session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsCode\":\"demo_code_01\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.appKey").value("mall"))
                .andExpect(jsonPath("$.data.openId").value("oDemo_wx_demo_mall_001_demo_code_01"))
                .andExpect(jsonPath("$.data.sessionKeyPresent").value(true))
                .andExpect(jsonPath("$.data.sessionKey").doesNotExist());

        mockMvc.perform(post("/sample/wechat-mp/auth/code2session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appKey\":\"tenant-retail\",\"jsCode\":\"retail_code\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.appKey").value("tenant-retail"))
                .andExpect(jsonPath("$.data.openId").value("oDemo_wx_tenant_retail_001_retail_code"));
    }

    @Test
    @DisplayName("登录换码应拦截空 jsCode 校验异常、过期码 70006 与限流错码 70012")
    void shouldHandleCode2SessionValidationAndErrorMapping() throws Exception {
        mockMvc.perform(post("/sample/wechat-mp/auth/code2session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsCode\":\"\"}"))
                .andExpect(jsonPath("$.code").value(not(200)));

        mockMvc.perform(post("/sample/wechat-mp/auth/code2session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsCode\":\"expired_code\"}"))
                .andExpect(jsonPath("$.code").value(70006));

        mockMvc.perform(post("/sample/wechat-mp/auth/code2session")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsCode\":\"rate_limit_code\"}"))
                .andExpect(jsonPath("$.code").value(70012));
    }

    @Test
    @DisplayName("手机号换取应自动脱敏展示并在水印不匹配时 Fail-Closed 返回 70007")
    void shouldMaskPhoneNumberAndRejectWatermarkMismatch() throws Exception {
        mockMvc.perform(post("/sample/wechat-mp/auth/phone-number")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneCode\":\"valid_phone_code\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.phoneNumber").value("138****8000"))
                .andExpect(jsonPath("$.data.purePhoneNumber").value("138****8000"))
                .andExpect(jsonPath("$.data.watermarkAppId").value("wx_demo_mall_001"));

        mockMvc.perform(post("/sample/wechat-mp/auth/phone-number")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"phoneCode\":\"mismatch_watermark\"}"))
                .andExpect(jsonPath("$.code").value(70007));
    }

    @Test
    @DisplayName("无限制小程序码应返回合法 Data URI，并拦截宽度越界与 JSON 错误体误报")
    void shouldGenerateQrCodeAndDetectJsonErrorBody() throws Exception {
        mockMvc.perform(post("/sample/wechat-mp/marketing/qrcode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scene\":\"camp_2026\",\"page\":\"pages/index/index\",\"envVersion\":\"release\",\"width\":430,\"lineColorR\":16,\"lineColorG\":120,\"lineColorB\":255}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.contentType").value("image/png"))
                .andExpect(jsonPath("$.data.dataUri", startsWith("data:image/png;base64,")));

        mockMvc.perform(post("/sample/wechat-mp/marketing/qrcode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scene\":\"camp_2026\",\"width\":100}"))
                .andExpect(jsonPath("$.code").value(not(200)));

        mockMvc.perform(post("/sample/wechat-mp/marketing/qrcode")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scene\":\"err_page\"}"))
                .andExpect(jsonPath("$.code").value(70008));
    }

    @Test
    @DisplayName("订阅消息应正常下发并在用户拒收时映射 70009")
    void shouldSendSubscribeMessageAndMapRefuseError() throws Exception {
        mockMvc.perform(post("/sample/wechat-mp/marketing/subscribe-message")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toUser\":\"oDemo_user_1\",\"templateId\":\"TMPL_ORDER_SHIPPED_001\",\"page\":\"pages/order/detail\",\"miniprogramState\":\"formal\",\"orderNo\":\"ORD20261224001\",\"expressCompany\":\"顺丰速运\",\"trackingNo\":\"SF1234567890\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accepted").value(true));

        mockMvc.perform(post("/sample/wechat-mp/marketing/subscribe-message")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toUser\":\"refused_user\",\"templateId\":\"TMPL_ORDER_SHIPPED_001\",\"orderNo\":\"ORD20261224002\",\"expressCompany\":\"顺丰速运\",\"trackingNo\":\"SF0987654321\"}"))
                .andExpect(jsonPath("$.code").value(70009));
    }

    @Test
    @DisplayName("受管逃生舱与令牌接口应透传调用并对令牌进行掩码摘要")
    void shouldSupportEscapeHatchAndMaskedTokenStatus() throws Exception {
        mockMvc.perform(post("/sample/wechat-mp/gateway/url-scheme")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jumpPath\":\"pages/activity/index\",\"jumpQuery\":\"id=88\",\"envVersion\":\"trial\",\"expireDays\":7}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.rawResponse", containsString("weixin://dl/business/")));

        mockMvc.perform(get("/sample/wechat-mp/gateway/templates"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.rawResponse", containsString("TMPL_ORDER_SHIPPED_001")));

        mockMvc.perform(get("/sample/wechat-mp/gateway/token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.tokenPreview", containsString("***")))
                .andExpect(jsonPath("$.data.refreshed").value(false));

        mockMvc.perform(post("/sample/wechat-mp/gateway/token/refresh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.tokenPreview", containsString("***")))
                .andExpect(jsonPath("$.data.refreshed").value(true));
    }

    @Test
    @DisplayName("动态租户 SPI、反向解析、零凭据驱逐事件与保留静态配置全量清空应闭环生效")
    void shouldManageDynamicTenantAppsAndPreserveStaticConfigOnEvictAll() throws Exception {
        mockMvc.perform(get("/sample/wechat-mp/apps/exists").param("appKey", "mall"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));

        mockMvc.perform(get("/sample/wechat-mp/apps/resolve-by-appid").param("appId", "wx_tenant_clinic_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.appKey").value("tenant-clinic"))
                .andExpect(jsonPath("$.data.secretConfigured").value(true))
                .andExpect(jsonPath("$.data.appSecret").doesNotExist());

        mockMvc.perform(post("/sample/wechat-mp/apps/dynamic/upsert")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appKey\":\"tenant-vip\",\"appId\":\"wx_tenant_vip_001\",\"appSecret\":\"DEMO_VIP_SECRET\",\"enabled\":true,\"evictCache\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.appKey").value("tenant-vip"))
                .andExpect(jsonPath("$.data.appSecret").doesNotExist());

        mockMvc.perform(post("/sample/wechat-mp/apps/evict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appKey\":\"tenant-vip\",\"evictAccessToken\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(post("/sample/wechat-mp/apps/evict-by-appid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appId\":\"wx_tenant_vip_001\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(post("/sample/wechat-mp/apps/evict-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/sample/wechat-mp/apps/evict-events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].appKey", hasItem("tenant-vip")))
                .andExpect(jsonPath("$.data[0].clearAll", is(true)));

        // 全量清空仅清理动态缓存，静态 YAML 配置 mall 必须保留
        mockMvc.perform(get("/sample/wechat-mp/apps/exists").param("appKey", "mall"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));
    }
}
