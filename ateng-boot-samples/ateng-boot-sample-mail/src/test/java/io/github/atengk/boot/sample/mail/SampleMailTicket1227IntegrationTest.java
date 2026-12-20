package io.github.atengk.boot.sample.mail;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.sample.mail.dto.DynamicAccountMailRequest;
import io.github.atengk.boot.sample.mail.provider.SampleDatabaseMailAccountProvider;
import io.github.atengk.boot.sample.mail.service.MailScenarioService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 工单 #1227 动态邮箱账号缓存 TTL 与集群驱逐广播样例端到端集成测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("Sample 动态邮箱缓存 TTL 与广播驱逐状态端到端测试")
class SampleMailTicket1227IntegrationTest {

    private static final GreenMail greenMail;
    private static final int smtpPort;

    static {
        ServerSetup setup = new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP);
        greenMail = new GreenMail(setup)
                .withConfiguration(GreenMailConfiguration.aConfig()
                        .withUser("default@example.com", "secret-password-placeholder"));
        greenMail.start();
        smtpPort = greenMail.getSmtp().getPort();
    }

    @AfterAll
    static void tearDownAll() {
        if (greenMail != null) {
            greenMail.stop();
        }
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("ateng.boot.mail.accounts.default.host", () -> "127.0.0.1");
        registry.add("ateng.boot.mail.accounts.default.port", () -> smtpPort);
        registry.add("ateng.boot.mail.accounts.default.ssl", () -> false);
        registry.add("ateng.boot.mail.accounts.ops.host", () -> "127.0.0.1");
        registry.add("ateng.boot.mail.accounts.ops.port", () -> smtpPort);
        registry.add("ateng.boot.mail.accounts.ops.ssl", () -> false);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MailScenarioService mailScenarioService;

    @Autowired
    private SampleDatabaseMailAccountProvider databaseMailAccountProvider;

    @BeforeEach
    void setUp() throws Exception {
        greenMail.purgeEmailFromAllMailboxes();
        mailScenarioService.clearDynamicAccounts();
        databaseMailAccountProvider.resetQueryCount();
    }

    @AfterEach
    void tearDown() {
        mailScenarioService.clearDynamicAccounts();
        databaseMailAccountProvider.deleteAccount("db-ttl-1227");
        databaseMailAccountProvider.resetQueryCount();
        UserContextHolder.clear();
        TenantContextHolder.clear();
        MDC.clear();
    }

    @Test
    @DisplayName("GET /sample/mail/account/dynamic-cache-status 联动发信与广播驱逐反映真实缓存与 TTL 状态")
    void shouldExposeDynamicCacheStatusAndReflectEvictionLifecycle() throws Exception {
        // 1. 初始空动态缓存态状态验证
        mockMvc.perform(get("/sample/mail/account/dynamic-cache-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.dynamicCacheEnabled").value(true))
                .andExpect(jsonPath("$.data.maxDynamicAccounts").value(100))
                .andExpect(jsonPath("$.data.dynamicCacheTtlSeconds").value(1800))
                .andExpect(jsonPath("$.data.dynamicSize").value(0))
                .andExpect(jsonPath("$.data.evictPubSubEnabled").value(true))
                .andExpect(jsonPath("$.data.evictTopic").value("ateng:mail:account:evict"));

        // 2. 通过动态账号发信触发缓存纳管
        databaseMailAccountProvider.saveAccount(
                "db-ttl-1227",
                "127.0.0.1",
                smtpPort,
                "default@example.com",
                "secret-password-placeholder",
                false,
                "ttl1227@example.com",
                "TTL 测试发件人"
        );
        DynamicAccountMailRequest req = DynamicAccountMailRequest.builder()
                .account("db-ttl-1227")
                .to("receiver@example.com")
                .subject("动态缓存状态验证")
                .content("校验动态缓存 TTL 与驱逐广播闭环")
                .build();

        mockMvc.perform(post("/sample/mail/account/dynamic-send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        assertThat(databaseMailAccountProvider.getQueryCount()).isEqualTo(1);

        mockMvc.perform(get("/sample/mail/account/dynamic-cache-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dynamicSize").value(1));

        // 3. 广播驱逐事件后动态缓存归零，再次发信触发 Provider 回源重载
        mockMvc.perform(post("/sample/mail/account/broadcast-evict")
                        .param("accountName", "db-ttl-1227"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));

        mockMvc.perform(get("/sample/mail/account/dynamic-cache-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dynamicSize").value(0));

        mockMvc.perform(post("/sample/mail/account/dynamic-send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk());
        assertThat(databaseMailAccountProvider.getQueryCount()).isEqualTo(2);
    }
}
