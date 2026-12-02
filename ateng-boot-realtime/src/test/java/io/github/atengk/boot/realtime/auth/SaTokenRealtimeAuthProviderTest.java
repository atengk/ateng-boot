package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.model.LoginUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * 基于 Sa-Token 框架的握手鉴权提供者单元测试
 *
 * @author Ateng
 * @since 2026-10-21
 */
@DisplayName("SaTokenRealtimeAuthProvider 握手鉴权测试")
class SaTokenRealtimeAuthProviderTest {

    private final SaTokenRealtimeAuthProvider provider = new SaTokenRealtimeAuthProvider();

    @Test
    @DisplayName("空值或空白 Token 快速失败防御")
    void testBlankToken() {
        assertThat(provider.authenticate(null)).isNull();
        assertThat(provider.authenticate("")).isNull();
        assertThat(provider.authenticate("   ")).isNull();
    }

    @Test
    @DisplayName("有效 Token 解析基础用户 ID 与设备端")
    void testValidTokenBasic() {
        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(() -> StpUtil.getLoginIdByToken("token-001")).thenReturn("1001");
            stpMock.when(() -> StpUtil.getLoginDeviceByToken("token-001")).thenReturn("PC");
            stpMock.when(() -> StpUtil.getTokenSessionByToken("token-001")).thenReturn(null);

            RealtimeAuthPayload payload = provider.authenticate("token-001");

            assertThat(payload).isNotNull();
            assertThat(payload.getUserId()).isEqualTo("1001");
            assertThat(payload.getDeviceType()).isEqualTo("PC");
            assertThat(payload.getTenantId()).isNull();
            assertThat(payload.isAnonymous()).isFalse();
        }
    }

    @Test
    @DisplayName("从 TokenSession 中提取强类型 LoginUser 实体与租户信息")
    void testValidTokenWithLoginUser() {
        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(() -> StpUtil.getLoginIdByToken("token-002")).thenReturn("1002");
            stpMock.when(() -> StpUtil.getLoginDeviceByToken("token-002")).thenReturn("APP");

            SaSession session = mock(SaSession.class);
            LoginUser loginUser = LoginUser.builder()
                    .userId("1002")
                    .userName("zhangsan")
                    .userAccount("zhangsan_acc")
                    .tenantId("666")
                    .build();
            when(session.get(SaTokenConstant.LOGIN_USER_KEY)).thenReturn(loginUser);

            stpMock.when(() -> StpUtil.getTokenSessionByToken("token-002")).thenReturn(session);

            RealtimeAuthPayload payload = provider.authenticate("token-002");

            assertThat(payload).isNotNull();
            assertThat(payload.getUserId()).isEqualTo("1002");
            assertThat(payload.getDeviceType()).isEqualTo("APP");
            assertThat(payload.getTenantId()).isEqualTo(666L);
            assertThat(payload.getExtraAttributes()).containsEntry("userName", "zhangsan");
        }
    }

    @Test
    @DisplayName("多租户复合 LoginId (tenantId_userId) 格式智能拆分提取")
    void testCompositeLoginId() {
        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(() -> StpUtil.getLoginIdByToken("token-003")).thenReturn("999_user888");
            stpMock.when(() -> StpUtil.getLoginDeviceByToken("token-003")).thenReturn("H5");
            stpMock.when(() -> StpUtil.getTokenSessionByToken("token-003")).thenReturn(null);

            RealtimeAuthPayload payload = provider.authenticate("token-003");

            assertThat(payload).isNotNull();
            assertThat(payload.getUserId()).isEqualTo("user888");
            assertThat(payload.getTenantId()).isEqualTo(999L);
            assertThat(payload.getDeviceType()).isEqualTo("H5");
        }
    }

    @Test
    @DisplayName("无效或过期 Token 拒绝认证并返回 null")
    void testInvalidToken() {
        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(() -> StpUtil.getLoginIdByToken("expired-token")).thenReturn(null);

            RealtimeAuthPayload payload = provider.authenticate("expired-token");

            assertThat(payload).isNull();
        }
    }

    @Test
    @DisplayName("配置自定义 loginType 时精准隔离 StpLogic，不接受其他 loginType 的令牌")
    void testCustomLoginTypeIsolation() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setLoginType("admin");

        StpLogic adminLogic = mock(StpLogic.class);
        when(adminLogic.getLoginIdByToken("admin-token-001")).thenReturn("100_admin01");
        when(adminLogic.getLoginDeviceByToken("admin-token-001")).thenReturn("WEB");
        when(adminLogic.getTokenSessionByToken("admin-token-001", false)).thenReturn(null);
        when(adminLogic.getLoginIdByToken("default-user-token")).thenReturn(null);

        SaTokenRealtimeAuthProvider adminProvider = new SaTokenRealtimeAuthProvider(
                properties,
                type -> "admin".equals(type) ? adminLogic : null,
                new DefaultRealtimeUserIdResolver()
        );

        RealtimeAuthPayload okPayload = adminProvider.authenticate("admin-token-001");
        assertThat(okPayload).isNotNull();
        assertThat(okPayload.getUserId()).isEqualTo("admin01");
        assertThat(okPayload.getTenantId()).isEqualTo(100L);
        assertThat(okPayload.getDeviceType()).isEqualTo("WEB");

        assertThat(adminProvider.authenticate("default-user-token")).isNull();
    }

    @Test
    @DisplayName("未注册自定义 loginType（解析器返回 null）时安全拒绝认证并返回 null")
    void testUnregisteredLoginTypeReturnsNull() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setLoginType("missing-domain");

        SaTokenRealtimeAuthProvider authProvider = new SaTokenRealtimeAuthProvider(
                properties,
                type -> null,
                new DefaultRealtimeUserIdResolver()
        );

        assertThat(authProvider.authenticate("any-token")).isNull();
    }

    @Test
    @DisplayName("无租户含下划线用户名 (user_abc) 不误拆，自定义 RealtimeUserIdResolver 优先于 LoginUser")
    void testUnderlinedUserAndCustomResolverPrecedence() {
        // 1. 默认解析器对 user_abc 不误拆
        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(() -> StpUtil.getLoginIdByToken("token-underlined")).thenReturn("user_abc");
            stpMock.when(() -> StpUtil.getLoginDeviceByToken("token-underlined")).thenReturn("PC");
            stpMock.when(() -> StpUtil.getTokenSessionByToken("token-underlined")).thenReturn(null);

            RealtimeAuthPayload payload = provider.authenticate("token-underlined");
            assertThat(payload).isNotNull();
            assertThat(payload.getUserId()).isEqualTo("user_abc");
            assertThat(payload.getTenantId()).isNull();
        }

        // 2. 自定义 RealtimeUserIdResolver 覆盖 LoginUser.userId 与 tenantId
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setLoginType("vip");
        StpLogic vipLogic = mock(StpLogic.class);
        SaSession tokenSession = mock(SaSession.class);
        LoginUser loginUser = LoginUser.builder()
                .userId("raw-u-1")
                .tenantId("999")
                .userName("VipUser")
                .build();
        when(tokenSession.get(SaTokenConstant.LOGIN_USER_KEY)).thenReturn(loginUser);
        when(vipLogic.getLoginIdByToken("vip-token")).thenReturn("acme_raw-u-1");
        when(vipLogic.getLoginDeviceByToken("vip-token")).thenReturn("APP");
        when(vipLogic.getTokenSessionByToken("vip-token", false)).thenReturn(tokenSession);

        RealtimeUserIdResolver customResolver = new RealtimeUserIdResolver() {
            @Override
            public String resolveUserId(String loginType, Object loginId) {
                return "vip-mapped:" + loginId;
            }

            @Override
            public Long resolveTenantId(String loginType, Object loginId) {
                return 777L;
            }
        };

        SaTokenRealtimeAuthProvider customProvider = new SaTokenRealtimeAuthProvider(
                properties,
                type -> vipLogic,
                customResolver
        );

        RealtimeAuthPayload customPayload = customProvider.authenticate("vip-token");
        assertThat(customPayload).isNotNull();
        assertThat(customPayload.getUserId()).isEqualTo("vip-mapped:acme_raw-u-1");
        assertThat(customPayload.getTenantId()).isEqualTo(777L);
        assertThat(customPayload.getExtraAttributes()).containsEntry("userName", "VipUser");
    }
}
