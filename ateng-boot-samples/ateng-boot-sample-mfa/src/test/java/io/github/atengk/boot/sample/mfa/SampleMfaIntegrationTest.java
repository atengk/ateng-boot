package io.github.atengk.boot.sample.mfa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.replay.InMemoryMfaReplayGuard;
import io.github.atengk.boot.mfa.replay.MfaReplayGuard;
import io.github.atengk.boot.sample.mfa.dto.CustomOptionsDemoRequest;
import io.github.atengk.boot.sample.mfa.dto.RecoveryConsumeRequest;
import io.github.atengk.boot.sample.mfa.dto.RecoveryGenerateRequest;
import io.github.atengk.boot.sample.mfa.dto.RecoveryVerifySingleRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpEnrollRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpGenerateCodeRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpParseUriRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpStatelessVerifyRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpVerifyRequest;
import io.github.atengk.boot.sample.mfa.service.AccountMfaDemoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-mfa} 三大领域控制器双模自洽端到端集成测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@SpringBootTest
@AutoConfigureMockMvc
class SampleMfaIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MfaReplayGuard replayGuard;

    @Autowired
    private AccountMfaDemoService accountMfaDemoService;

    @AfterEach
    void tearDown() {
        accountMfaDemoService.resetAll();
        if (replayGuard instanceof InMemoryMfaReplayGuard memGuard) {
            memGuard.clearAll();
        }
    }

    @Test
    void shouldCompleteTotpLifecycleVerifyStrictAndReplayClearEndToEnd() throws Exception {
        // 1. 开户生成密钥与 otpauth://totp/ URI
        TotpEnrollRequest enrollReq = new TotpEnrollRequest();
        enrollReq.setAccount("ops-alice@ateng.dev");
        MvcResult enrollRes = mockMvc.perform(post("/sample/mfa/totp/enroll")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(enrollReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.issuer").value("AtengCloudConsole"))
                .andExpect(jsonPath("$.data.account").value("ops-alice@ateng.dev"))
                .andExpect(jsonPath("$.data.otpAuthUri", containsString("otpauth://totp/")))
                .andReturn();

        JsonNode enrollData = objectMapper.readTree(enrollRes.getResponse().getContentAsString()).path("data");
        String secret = enrollData.path("secret").asText();
        String uri = enrollData.path("otpAuthUri").asText();

        // 2. 对称解析 URI 并确认回显密钥已脱敏
        TotpParseUriRequest parseReq = new TotpParseUriRequest();
        parseReq.setUri(uri);
        mockMvc.perform(post("/sample/mfa/totp/parse-uri")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(parseReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.issuer").value("AtengCloudConsole"))
                .andExpect(jsonPath("$.data.maskedSecret").value("****" + secret.substring(secret.length() - 4)));

        // 3. 在固定基准时间戳生成当前动态口令
        long fixedEpoch = 1_700_000_010L;
        TotpGenerateCodeRequest genReq = new TotpGenerateCodeRequest();
        genReq.setSecret(secret);
        genReq.setEpochSeconds(fixedEpoch);
        MvcResult codeRes = mockMvc.perform(post("/sample/mfa/totp/generate-code")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(genReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.digits").value(6))
                .andReturn();

        String otpCode = objectMapper.readTree(codeRes.getResponse().getContentAsString())
                .path("data").path("code").asText();

        // 4. 无状态校验不占防重放水位
        TotpStatelessVerifyRequest statelessReq = new TotpStatelessVerifyRequest();
        statelessReq.setSecret(secret);
        statelessReq.setCode(otpCode);
        statelessReq.setEpochSeconds(fixedEpoch);
        mockMvc.perform(post("/sample/mfa/totp/verify-stateless")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(statelessReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(true));

        // 5. 正式校验首次放行、同窗二次重放拦截
        TotpVerifyRequest verifyReq = new TotpVerifyRequest();
        verifyReq.setSubjectKey("user:ops-alice");
        verifyReq.setSecret(secret);
        verifyReq.setCode(otpCode);
        verifyReq.setEpochSeconds(fixedEpoch);
        mockMvc.perform(post("/sample/mfa/totp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(true))
                .andExpect(jsonPath("$.data.failureReason").value("NONE"))
                .andExpect(jsonPath("$.data.stepDrift").value(0));

        mockMvc.perform(post("/sample/mfa/totp/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.failureReason").value("REPLAYED"));

        // 6. 严苛模式：重放 63003、格式非法 63002、错误口令 63001
        mockMvc.perform(post("/sample/mfa/totp/verify-strict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(MfaResultCode.TOTP_CODE_REPLAYED.getCode()));

        verifyReq.setCode("12-34");
        mockMvc.perform(post("/sample/mfa/totp/verify-strict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(MfaResultCode.TOTP_CODE_FORMAT_INVALID.getCode()));

        verifyReq.setCode("000000");
        mockMvc.perform(post("/sample/mfa/totp/verify-strict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(MfaResultCode.TOTP_CODE_INVALID.getCode()));

        // 7. 对称清理防重放水位并复验放行
        mockMvc.perform(delete("/sample/mfa/totp/replay/user:ops-alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verifyReq.setCode(otpCode);
        mockMvc.perform(post("/sample/mfa/totp/verify-strict")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.valid").value(true));
    }

    @Test
    void shouldCompleteRecoveryCodeGenerateVerifyAndSingleUseConsume() throws Exception {
        RecoveryGenerateRequest genReq = new RecoveryGenerateRequest();
        genReq.setSubjectKey("user:finance-bob");
        genReq.setCount(4);

        MvcResult genRes = mockMvc.perform(post("/sample/mfa/recovery/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(genReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(4))
                .andExpect(jsonPath("$.data.plainCodes", hasSize(4)))
                .andExpect(jsonPath("$.data.hashedCodes", hasSize(4)))
                .andReturn();

        JsonNode data = objectMapper.readTree(genRes.getResponse().getContentAsString()).path("data");
        String firstPlain = data.path("plainCodes").get(1).asText();
        String firstHash = data.path("hashedCodes").get(1).asText();

        // 单条比对（大小写与空格归一化）
        RecoveryVerifySingleRequest singleReq = new RecoveryVerifySingleRequest();
        singleReq.setRawCode(firstPlain.toLowerCase().replace("-", " "));
        singleReq.setHashedCode(firstHash);
        mockMvc.perform(post("/sample/mfa/recovery/verify-single")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(singleReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.matched").value(true))
                .andExpect(jsonPath("$.data.needsRehash").value(false));

        // 账户全量扫描并消费：首次成功且剩余 3 条，二次同一恢复码被拒绝
        RecoveryConsumeRequest consumeReq = new RecoveryConsumeRequest();
        consumeReq.setSubjectKey("user:finance-bob");
        consumeReq.setRawCode(firstPlain.toLowerCase());
        mockMvc.perform(post("/sample/mfa/recovery/consume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(consumeReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.consumed").value(true))
                .andExpect(jsonPath("$.data.matchedIndex").value(1))
                .andExpect(jsonPath("$.data.remainingCount").value(3));

        mockMvc.perform(post("/sample/mfa/recovery/consume")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(consumeReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.consumed").value(false))
                .andExpect(jsonPath("$.data.matchedIndex").value(-1))
                .andExpect(jsonPath("$.data.remainingCount").value(3));
    }

    @Test
    void shouldExposeGovernanceStatusCustomOptionsDemoAuditEventsAndJsr303Guard() throws Exception {
        CustomOptionsDemoRequest customReq = new CustomOptionsDemoRequest();
        customReq.setSubjectKey("tenant-vip:admin-01");
        customReq.setAccount("vip-admin@ateng.dev");
        customReq.setAlgorithm(TotpAlgorithm.SHA256);
        customReq.setDigits(8);
        customReq.setPeriodSeconds(60L);
        customReq.setAllowedSkew(2);
        customReq.setEpochSeconds(1_700_000_040L);

        mockMvc.perform(post("/sample/mfa/governance/custom-options-demo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(customReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.algorithm").value("SHA256"))
                .andExpect(jsonPath("$.data.digits").value(8))
                .andExpect(jsonPath("$.data.firstVerifyValid").value(true))
                .andExpect(jsonPath("$.data.replayBlocked").value(true));

        mockMvc.perform(get("/sample/mfa/governance/status")
                        .param("subjectKey", "tenant-vip:admin-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.defaultIssuer").value("AtengCloudConsole"))
                .andExpect(jsonPath("$.data.replayGuardType").value("InMemoryMfaReplayGuard"))
                .andExpect(jsonPath("$.data.subjectLastAcceptedStep").value("28333334"));

        MvcResult auditRes = mockMvc.perform(get("/sample/mfa/governance/audit-events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(greaterThanOrEqualTo(2))))
                .andReturn();
        assertThat(auditRes.getResponse().getContentAsString()).doesNotContain("secret");

        // JSR-303 参数校验失败守卫
        TotpEnrollRequest invalidReq = new TotpEnrollRequest();
        invalidReq.setAccount("  ");
        mockMvc.perform(post("/sample/mfa/totp/enroll")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));
    }
}
