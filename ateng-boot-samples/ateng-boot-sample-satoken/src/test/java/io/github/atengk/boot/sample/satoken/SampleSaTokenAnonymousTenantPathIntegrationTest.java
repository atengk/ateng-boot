package io.github.atengk.boot.sample.satoken;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.mybatisplus.context.DataPermissionContextHolder;
import io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder;
import io.github.atengk.boot.satoken.spi.TenantHeaderSwitchValidator;
import io.github.atengk.boot.satoken.util.LoginHelper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 路径级匿名租户头白名单（allow-anonymous-header-paths）端到端集成测试
 * <p>
 * 验证在全局 {@code allow-anonymous-header=false} 保持 Fail-Closed 的前提下，仅命中
 * {@code allow-anonymous-header-paths} 的匿名读端点解析并校验 {@code X-Tenant-Id}，
 * 管理端开放路径与未命中路径严格忽略客户端租户头，且与免登录白名单严格正交。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-24
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Import(SampleSaTokenAnonymousTenantPathIntegrationTest.StorefrontTenantValidatorConfig.class)
@TestPropertySource(properties = {
        "ateng.boot.satoken.primary-login-type=admin",
        "ateng.boot.satoken.interceptor.check-login=true",
        "ateng.boot.satoken.interceptor.login-type-routes.admin[0]=/sample/satoken/governance/admin/**",
        "ateng.boot.satoken.interceptor.login-type-routes.member[0]=/sample/satoken/governance/member/**",
        "ateng.boot.satoken.tenant.header-name=X-Tenant-Id",
        "ateng.boot.satoken.tenant.allow-anonymous-header=false",
        "ateng.boot.satoken.tenant.allow-anonymous-header-paths[0]=/sample/satoken/governance/public/storefront/**",
        "ateng.boot.satoken.tenant.allow-anonymous-header-paths[1]=/sample/satoken/governance/shared/enums/**"
})
@DisplayName("Sa-Token 路径级匿名租户头白名单端到端集成测试")
class SampleSaTokenAnonymousTenantPathIntegrationTest {

    @TestConfiguration
    static class StorefrontTenantValidatorConfig {
        @Bean
        TenantHeaderSwitchValidator tenantHeaderSwitchValidator() {
            return (targetTenantId, currentTenantId, loginType, anonymous) ->
                    !"tenant-blocked".equals(targetTenantId);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private String adminToken;

    @BeforeEach
    void syncStaticConfig() {
        LoginHelper.setPrimaryLoginType("admin");
    }

    @AfterAll
    static void restoreStaticDefaults() {
        LoginHelper.setPrimaryLoginType(cn.dev33.satoken.stp.StpUtil.TYPE);
        LoginHelper.resetSuperAdminConfig();
    }

    @AfterEach
    void tearDown() {
        try {
            if (adminToken != null && !adminToken.isBlank()) {
                LoginHelper.logoutByTokenValue("admin", adminToken);
            }
        } finally {
            adminToken = null;
            UserContextHolder.clear();
            TenantContextHolder.clear();
            DataPermissionContextHolder.clear();
            SaTokenRouteContextHolder.clear();
        }
    }

    @Test
    @DisplayName("1. 命中 allow-anonymous-header-paths 的 C 端公开接口解析合法 X-Tenant-Id，未命中公开路径 Fail-Closed 忽略")
    void shouldAllowMatchedStorefrontPathAndIgnoreUnmatchedPublicPaths() throws Exception {
        // 1.1 命中路径白名单的 C 端门店目录 -> 解析合法 X-Tenant-Id 并自动清理
        mockMvc.perform(get("/sample/satoken/governance/public/storefront/catalog")
                        .header("X-Tenant-Id", "tenant-store-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.tenantId").value("tenant-store-01"))
                .andExpect(jsonPath("$.data.scene").value("public-storefront-catalog"));
        assertThat(TenantContextHolder.getTenantId()).isNull();

        // 1.2 未命中路径白名单的管理端登录页公开元数据 -> Fail-Closed 忽略 X-Tenant-Id（含非法格式亦不误抛 400）
        mockMvc.perform(get("/sample/satoken/governance/admin/public/login-meta")
                        .header("X-Tenant-Id", "tenant-store-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.tenantId").doesNotExist())
                .andExpect(jsonPath("$.data.routeLoginType").value("admin"))
                .andExpect(jsonPath("$.data.scene").value("admin-public-login-meta"));
        assertThat(TenantContextHolder.getTenantId()).isNull();

        mockMvc.perform(get("/sample/satoken/governance/admin/public/login-meta")
                        .header("X-Tenant-Id", "../evil-tenant"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.tenantId").doesNotExist());

        // 1.3 未命中路径白名单的普通公开路径 -> 同样 Fail-Closed 忽略
        mockMvc.perform(get("/sample/satoken/governance/public/tenant-config")
                        .header("X-Tenant-Id", "tenant-store-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.tenantId").doesNotExist());
    }

    @Test
    @DisplayName("2. 命中路径白名单时执行格式校验(400)、SPI 校验(403)、活跃会话防绕过及与 check-login 正交拦截(401)")
    void shouldEnforceValidationActiveSessionGuardAndOrthogonalCheckLogin() throws Exception {
        // 2.1 非法租户格式 -> 400 Fail-Fast
        mockMvc.perform(get("/sample/satoken/governance/public/storefront/catalog")
                        .header("X-Tenant-Id", "../etc/passwd"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.success").value(false));
        assertThat(TenantContextHolder.getTenantId()).isNull();

        // 2.2 SPI 拒绝目标租户 -> 403 Fail-Fast
        mockMvc.perform(get("/sample/satoken/governance/public/storefront/catalog")
                        .header("X-Tenant-Id", "tenant-blocked"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.success").value(false));
        assertThat(TenantContextHolder.getTenantId()).isNull();

        // 2.3 携带有效登录会话访问命中路径 -> 按已登录规则锁定会话租户，拒绝走匿名分支
        adminToken = extractToken(mockMvc.perform(post("/sample/satoken/multi-account/admin/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"adm-store-1\",\"username\":\"adm_store\",\"tenantId\":\"tenant-admin-own\","
                                + "\"roles\":[\"operator\"],\"permissions\":[]}"))
                .andExpect(status().isOk())
                .andReturn());

        mockMvc.perform(get("/sample/satoken/governance/public/storefront/catalog")
                        .header("satoken-admin", adminToken)
                        .header("X-Tenant-Id", "tenant-store-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value("adm-store-1"))
                .andExpect(jsonPath("$.data.tenantId").value("tenant-admin-own"));

        // 2.4 与免登录白名单严格正交：命中 allow-anonymous-header-paths 但无注解且未免登录的接口在 check-login=true 下仍拦截 401
        mockMvc.perform(get("/sample/satoken/governance/shared/enums/OrderStatus")
                        .header("X-Tenant-Id", "tenant-store-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.success").value(false));
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    private String extractToken(MvcResult result) throws Exception {
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        return root.path("data").asText();
    }
}
