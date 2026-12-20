package io.github.atengk.boot.sample.i18n;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.i18n.template.I18nTemplate;
import io.github.atengk.boot.sample.i18n.config.InMemoryTenantI18nStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-i18n} 多控制器全链路端到端集成测试。
 *
 * @author Ateng
 * @since 2026-12-16
 */
@SpringBootTest
@AutoConfigureMockMvc
class SampleI18nIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InMemoryTenantI18nStore tenantI18nStore;

    @Autowired
    private I18nTemplate i18nTemplate;

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        LocaleContextHolder.resetLocaleContext();
        tenantI18nStore.resetDefaults();
        i18nTemplate.invalidateAll();
    }

    @Test
    @DisplayName("语言协商优先级应严格遵循 Query lang > Header X-Locale > Accept-Language > 默认语种")
    void shouldResolveLocaleWithStrictPriority() throws Exception {
        // Query 压倒 Header 与 Accept-Language
        mockMvc.perform(get("/sample/i18n/integration/locale-probe")
                        .param("lang", "en-US")
                        .header("X-Locale", "zh-CN")
                        .header("Accept-Language", "zh-CN,zh;q=0.9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("en-US"));

        // 无 Query 时 Header X-Locale 生效
        mockMvc.perform(get("/sample/i18n/integration/locale-probe")
                        .header("X-Locale", "en-US")
                        .header("Accept-Language", "zh-CN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("en-US"));

        // 非白名单语种回退至 defaultLocale (zh-CN)
        mockMvc.perform(get("/sample/i18n/integration/locale-probe")
                        .param("lang", "fr-FR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("zh-CN"));
    }

    @Test
    @DisplayName("多租户局部覆写、平台基线兜底与静态 ResourceBundle 回退应协同生效")
    void shouldSupportMultiTenantOverrideAndStaticFallback() throws Exception {
        // 默认作用域命中平台品牌
        mockMvc.perform(get("/sample/i18n/messages/lookup")
                        .param("code", "console.brand")
                        .header("X-Locale", "zh-CN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.message").value("阿腾云企业控制台"))
                .andExpect(jsonPath("$.data.scopes[0]").value("default"));

        // tenant-vip 局部覆写 console.brand，同时回退静态包中的 static.platform.copyright
        mockMvc.perform(get("/sample/i18n/messages/lookup")
                        .param("code", "console.brand")
                        .param("tenantId", "tenant-vip")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.message").value("StarCorp Dedicated Workspace"))
                .andExpect(jsonPath("$.data.scopes[0]").value("tenant:tenant-vip"))
                .andExpect(jsonPath("$.data.scopes[1]").value("default"));

        mockMvc.perform(get("/sample/i18n/messages/lookup")
                        .param("code", "static.platform.copyright")
                        .param("tenantId", "tenant-vip")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.message").value("Ateng Cloud Platform (Static EN)"));
    }

    @Test
    @DisplayName("全量生效词典导出与在线更新热失效后 ETag 应立即变更")
    void shouldExportEffectiveMessagesAndRefreshEtagOnUpdate() throws Exception {
        String firstResponse = mockMvc.perform(get("/sample/i18n/messages/effective")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.etag", startsWith("\"")))
                .andExpect(jsonPath("$.data.messages['console.brand']").value("Ateng Cloud Enterprise Console"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        mockMvc.perform(post("/sample/i18n/messages/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "scope": "default",
                                  "locale": "en-US",
                                  "code": "console.brand",
                                  "message": "Ateng Cloud NextGen Console"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/sample/i18n/messages/effective")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messages['console.brand']").value("Ateng Cloud NextGen Console"))
                .andExpect(jsonPath("$.data.etag", is(not(firstResponse))));
    }

    @Test
    @DisplayName("业务异常状态码转译、动态参数替换、自定义文案防覆盖与校验占位符应全链路生效")
    void shouldTranslateExceptionsAndValidationPlaceholders() throws Exception {
        // IResultCode 默认 messageKey (error.400)
        mockMvc.perform(get("/sample/i18n/errors/bad-request")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("Bad Request"));

        // messageKey + {0} 格式化参数
        mockMvc.perform(get("/sample/i18n/errors/stock-conflict")
                        .param("sku", "SKU-9527")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.msg").value("Insufficient stock for SKU SKU-9527"));

        // customMessage = true 防静默覆写不变量
        mockMvc.perform(get("/sample/i18n/errors/custom-lock")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.msg").value("显式自定义风控锁：订单 #888 已被人工冻结"));

        // Bean Validation {i18n:code:defaultMsg} 与 i18n:code 透传（Fail-Fast 返回首个字段错误）
        mockMvc.perform(post("/sample/i18n/errors/checkout")
                        .header("X-Locale", "en-US")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"skuCode\":\"SKU-9527\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("Customer name is required"));

        mockMvc.perform(post("/sample/i18n/errors/checkout")
                        .header("X-Locale", "en-US")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerName\":\"Alice\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.msg").value("SKU code is required"));
    }

    @Test
    @DisplayName("动态词条更新后应自动失效并刷新 EnumDictionaryController 本地化选项缓存")
    void shouldInvalidateEnumDictionaryCacheWhenI18nMessagesRefresh() throws Exception {
        mockMvc.perform(get("/api/system/enums/orderPaymentStatus")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].label").value("Pending Payment"));

        mockMvc.perform(post("/sample/i18n/messages/update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "scope": "default",
                                  "locale": "en-US",
                                  "code": "enum.OrderPaymentStatusEnum.PENDING",
                                  "message": "Awaiting Settlement"
                                }
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/system/enums/orderPaymentStatus")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].label").value("Awaiting Settlement"));
    }

    @Test
    @DisplayName("受管异步线程池应自动透传 Locale 与租户上下文，且 Excel 导出表头应实时转译")
    void shouldPropagateLocaleInAsyncAndTranslateExcelHeaders() throws Exception {
        mockMvc.perform(get("/sample/i18n/integration/async-lookup")
                        .param("code", "console.brand")
                        .param("tenantId", "tenant-vip")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.locale").value("en-US"))
                .andExpect(jsonPath("$.data.message").value("StarCorp Dedicated Workspace"));

        mockMvc.perform(get("/sample/i18n/integration/excel-headers")
                        .header("X-Locale", "en-US"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasItem("Order No")))
                .andExpect(jsonPath("$.data", hasItem("Customer Name")))
                .andExpect(jsonPath("$.data", hasItem("Paid Amount")));
    }
}
