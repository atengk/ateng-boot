package io.github.atengk.boot.sample.sms;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.sample.sms.dto.TransientChannelSendRequest;
import io.github.atengk.boot.sms.model.SmsSupplier;
import io.github.atengk.boot.sms.provider.MockSmsProvider;
import io.github.atengk.boot.sms.registry.SmsChannelRegistry;
import io.github.atengk.boot.sms.template.SmsTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 工单 #1226 临时渠道直发与分作用域日预算 Sample 端到端集成测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Sample 临时渠道直发与分作用域预算端到端集成测试")
class SampleSmsTicket1226IntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SmsChannelRegistry channelRegistry;

    @Autowired
    private SmsTemplate smsTemplate;

    @Autowired
    private MockSmsProvider mockSmsProvider;

    @AfterEach
    void cleanup() {
        TenantContextHolder.clear();
        mockSmsProvider.clear();
        if (smsTemplate.getDailyBudgetBreaker() != null) {
            smsTemplate.getDailyBudgetBreaker().reset("tenant-sample-a");
            smsTemplate.getDailyBudgetBreaker().reset("tenant-sample-b");
        }
    }

    @Test
    @DisplayName("POST /sample/sms/channel/test-send 使用临时渠道直发且不写入 SmsChannelRegistry")
    void testTransientChannelSendEndpointWithoutRegistryPollution() throws Exception {
        TransientChannelSendRequest req = TransientChannelSendRequest.builder()
                .phone("13800138111")
                .channelName("transient-preview-01")
                .supplier(SmsSupplier.MOCK)
                .signName("后台预检签名")
                .templateId("TPL_TRANSIENT_PREVIEW")
                .params(Map.of("code", "2468"))
                .bizId("SAMPLE_TRANSIENT_BIZ_1")
                .build();

        mockMvc.perform(post("/sample/sms/channel/test-send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.success", is(true)))
                .andExpect(jsonPath("$.data.channel", is("transient-preview-01")));

        assertFalse(channelRegistry.contains("transient-preview-01"), "临时直发测试渠道不应进入注册中心");
    }

    @Test
    @DisplayName("GET/POST /sample/sms/guard/budget/* 验证多租户分作用域预算独立计数、扣减与重置")
    void testScopedBudgetEndpointsIsolation() throws Exception {
        // 1. tenant-sample-a 配额 3，连续扣减 2 + 1 放行，再扣 1 拒绝
        mockMvc.perform(post("/sample/sms/guard/budget/acquire")
                        .param("scope", "tenant-sample-a")
                        .param("count", "2")
                        .param("quota", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.scope", is("tenant-sample-a")))
                .andExpect(jsonPath("$.data.currentDailyCount", is(2)))
                .andExpect(jsonPath("$.data.remainingQuota", is(1)))
                .andExpect(jsonPath("$.data.acquired", is(true)));

        mockMvc.perform(post("/sample/sms/guard/budget/acquire")
                        .param("scope", "tenant-sample-a")
                        .param("count", "2")
                        .param("quota", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentDailyCount", is(2)))
                .andExpect(jsonPath("$.data.acquired", is(false)));

        // 2. tenant-sample-b 预算完全独立不受影响
        mockMvc.perform(get("/sample/sms/guard/budget/status")
                        .param("scope", "tenant-sample-b")
                        .param("quota", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentDailyCount", is(0)))
                .andExpect(jsonPath("$.data.remainingQuota", is(3)));

        // 3. 重置 tenant-sample-a 计数后恢复为 0
        mockMvc.perform(post("/sample/sms/guard/budget/reset")
                        .param("scope", "tenant-sample-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code", is(200)));

        mockMvc.perform(get("/sample/sms/guard/budget/status")
                        .param("scope", "tenant-sample-a")
                        .param("quota", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.currentDailyCount", is(0)));
    }
}
