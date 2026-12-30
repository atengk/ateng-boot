package io.github.atengk.boot.satoken.util;

import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.parameter.SaLoginParameter;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.model.ParsedLoginId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.time.Duration;
import java.util.Collections;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * LoginHelper 登录门面工具类单元测试
 * 验证入参防御、多租户复合 LoginId 编解码、空安全保底返回与权限判定逻辑
 *
 * @author Ateng
 * @since 2026-10-17
 */
@DisplayName("LoginHelper 强类型门面单元测试")
class LoginHelperTest {

    @Test
    @DisplayName("1. buildCompositeLoginId: 智能合成多租户复合主键")
    void testBuildCompositeLoginId() {
        assertThat(LoginHelper.buildCompositeLoginId("tenant-1", "1001"))
                .isEqualTo("tenant-1" + SaTokenConstant.TENANT_DELIMITER + "1001");
        assertThat(LoginHelper.buildCompositeLoginId(null, "1001"))
                .isEqualTo("1001");
        assertThat(LoginHelper.buildCompositeLoginId("  ", "1001"))
                .isEqualTo("1001");
    }

    @Test
    @DisplayName("2. login 参数校验防卫：主体或 userId 为空时快速失败")
    void testLoginValidation() {
        assertThatThrownBy(() -> LoginHelper.login(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("登录主体或用户唯一标识 (userId) 不能为空");

        LoginUser userWithNullId = new LoginUser().setUserId(null);
        assertThatThrownBy(() -> LoginHelper.login(userWithNullId))
                .isInstanceOf(IllegalArgumentException.class);

        LoginUser userWithBlankId = new LoginUser().setUserId("   ");
        assertThatThrownBy(() -> LoginHelper.login(userWithBlankId))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("3. login: 当 loginParameter 为 null 时防御性补齐并正常调用底层")
    void testLoginWithNullLoginParameter() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            cn.dev33.satoken.session.SaSession mockSession = mock(cn.dev33.satoken.session.SaSession.class);
            stpUtilMock.when(StpUtil::getSession).thenReturn(mockSession);

            LoginUser loginUser = LoginUser.builder()
                    .userId("1001")
                    .tenantId("tenant-a")
                    .build();

            // 传入 null loginParameter 不应抛出 NPE
            LoginHelper.login(loginUser, (SaLoginParameter) null);

            // 验证底层 StpUtil.login 被正确调用
            stpUtilMock.verify(() -> StpUtil.login(eq("tenant-a_1001"), any(SaLoginParameter.class)));
            verify(mockSession).set(eq(SaTokenConstant.LOGIN_USER_KEY), anyString());
        }
    }

    @Test
    @DisplayName("4. setLoginUser: 传入 null 时安全移除 Session 对应键")
    void testSetLoginUserNull() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            cn.dev33.satoken.session.SaSession mockSession = mock(cn.dev33.satoken.session.SaSession.class);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(mockSession);

            LoginHelper.setLoginUser(null);
            verify(mockSession).delete(SaTokenConstant.LOGIN_USER_KEY);
        }
    }

    @Test
    @DisplayName("5. getUserId 与 getTenantId: 从复合 LoginId 双向对称剥离还原")
    void testGetUserIdAndTenantIdFromCompositeLoginId() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(null);
            stpUtilMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("tenant-99_user-88");

            assertThat(LoginHelper.getTenantId()).isEqualTo("tenant-99");
            assertThat(LoginHelper.getUserId()).isEqualTo("user-88");
            assertThat(LoginHelper.getUserIdAsLong()).isNull(); // 非数字格式优雅返回 null
        }
    }

    @Test
    @DisplayName("6. getUserIdAsLong: 数字 ID 正常转换，非数字或空保底返回 null")
    void testGetUserIdAsLong() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(null);
            stpUtilMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("10086");

            assertThat(LoginHelper.getUserIdAsLong()).isEqualTo(10086L);
        }
    }

    @Test
    @DisplayName("7. 未登录状态下所有 getter 保底空安全返回")
    void testDefensiveReturnWhenNotLogin() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(StpUtil::isLogin).thenReturn(false);

            assertThat(LoginHelper.getUserId()).isNull();
            assertThat(LoginHelper.getUserIdAsLong()).isNull();
            assertThat(LoginHelper.getUserAccount()).isNull();
            assertThat(LoginHelper.getUserName()).isNull();
            assertThat(LoginHelper.getTenantId()).isNull();
            assertThat(LoginHelper.getDeptId()).isNull();
            assertThat(LoginHelper.getRoles()).isEmpty();
            assertThat(LoginHelper.getPermissions()).isEmpty();
            assertThat(LoginHelper.hasRole("admin")).isFalse();
            assertThat(LoginHelper.hasPermission("order:export")).isFalse();
            assertThat(LoginHelper.isSuperAdmin()).isFalse();
        }
    }

    @Test
    @DisplayName("8. isSuperAdmin: 判定超级管理员角色与通配权限")
    void testIsSuperAdmin() {
        LoginUser adminUser = LoginUser.builder()
                .userId("1")
                .roles(Set.of("admin"))
                .build();
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(StpUtil::getRoleList).thenReturn(java.util.List.of("admin"));
            stpUtilMock.when(StpUtil::getPermissionList).thenReturn(java.util.List.of());

            assertThat(LoginHelper.isSuperAdmin()).isTrue();

            // 大小写无关匹配超管角色
            stpUtilMock.when(StpUtil::getRoleList).thenReturn(java.util.List.of("SUPER_ADMIN"));
            assertThat(LoginHelper.isSuperAdmin()).isTrue();

            // 权威数据源已撤销角色时，即便 Session 内旧 LoginUser 快照残留 admin 也绝不越权放行
            cn.dev33.satoken.session.SaSession mockSession = mock(cn.dev33.satoken.session.SaSession.class);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(mockSession);
            when(mockSession.get(SaTokenConstant.LOGIN_USER_KEY)).thenReturn(adminUser);
            stpUtilMock.when(StpUtil::getRoleList).thenReturn(java.util.List.of("user"));
            assertThat(LoginHelper.isSuperAdmin()).isFalse();
        }
    }

    @Test
    @DisplayName("9. openSafe: Duration 强类型重载与前置卫语句防卫")
    void testOpenSafeDuration() {
        assertThatThrownBy(() -> LoginHelper.openSafe((Duration) null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("维持时长不能为空");

        assertThatThrownBy(() -> LoginHelper.openSafe("pay", (Duration) null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("维持时长不能为空");

        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            LoginHelper.openSafe(Duration.ofMinutes(5));
            stpUtilMock.verify(() -> StpUtil.openSafe(300L));

            LoginHelper.openSafe("payment", Duration.ofSeconds(120));
            stpUtilMock.verify(() -> StpUtil.openSafe("payment", 120L));

            // 零/负数/亚秒 Duration 拒绝
            assertThatThrownBy(() -> LoginHelper.openSafe(Duration.ZERO))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> LoginHelper.openSafe(Duration.ofSeconds(-5)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> LoginHelper.openSafe(Duration.ofMillis(500)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("10. replaced: 顶替下线全局与多设备端对称门面")
    void testReplaced() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            LoginHelper.replaced("user-1");
            stpUtilMock.verify(() -> StpUtil.replaced("user-1"));

            LoginHelper.replaced("user-2", "PC");
            stpUtilMock.verify(() -> StpUtil.replaced("user-2", "PC"));
        }
    }

    @Test
    @DisplayName("11. disable & untieDisable: 账号封禁与解封对称门面（含 Duration 强类型）")
    void testDisableAndUntieDisable() {
        assertThatThrownBy(() -> LoginHelper.disable("user-1", (Duration) null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("封禁时长不能为空");

        assertThatThrownBy(() -> LoginHelper.disable("user-1", "chat", (Duration) null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("封禁时长不能为空");

        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(() -> StpUtil.isDisable("user-1")).thenReturn(true);
            stpUtilMock.when(() -> StpUtil.isDisable("user-1", "chat")).thenReturn(false);
            stpUtilMock.when(() -> StpUtil.getDisableTime("user-1")).thenReturn(3600L);
            stpUtilMock.when(() -> StpUtil.getDisableTime("user-1", "chat")).thenReturn(-2L);

            // Duration 封禁
            LoginHelper.disable("user-1", Duration.ofHours(1));
            stpUtilMock.verify(() -> StpUtil.disable("user-1", 3600L));

            // 服务级封禁
            LoginHelper.disable("user-1", "chat", Duration.ofMinutes(10));
            stpUtilMock.verify(() -> StpUtil.disable("user-1", "chat", 600L));

            // 状态判断与校验
            assertThat(LoginHelper.isDisable("user-1")).isTrue();
            assertThat(LoginHelper.isDisable("user-1", "chat")).isFalse();
            assertThat(LoginHelper.getDisableTime("user-1")).isEqualTo(3600L);
            assertThat(LoginHelper.getDisableTime("user-1", "chat")).isEqualTo(-2L);

            LoginHelper.checkDisable("user-1");
            stpUtilMock.verify(() -> StpUtil.checkDisable("user-1"));

            LoginHelper.checkDisable("user-1", "chat");
            stpUtilMock.verify(() -> StpUtil.checkDisable("user-1", "chat"));

            // 解封
            LoginHelper.untieDisable("user-1");
            stpUtilMock.verify(() -> StpUtil.untieDisable("user-1"));

            LoginHelper.untieDisable("user-1", "chat");
            stpUtilMock.verify(() -> StpUtil.untieDisable("user-1", "chat"));
        }
    }

    @Test
    @DisplayName("12. tokenQuery: 获取指定账号/设备 Token 及有效期")
    void testTokenQueryMethods() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(() -> StpUtil.getTokenValueByLoginId("user-1")).thenReturn("tk-global");
            stpUtilMock.when(() -> StpUtil.getTokenValueByLoginId("user-1", "APP")).thenReturn("tk-app");
            stpUtilMock.when(StpUtil::getTokenTimeout).thenReturn(7200L);
            stpUtilMock.when(StpUtil::getSessionTimeout).thenReturn(14400L);

            assertThat(LoginHelper.getTokenValueByLoginId("user-1")).isEqualTo("tk-global");
            assertThat(LoginHelper.getTokenValueByLoginId("user-1", "APP")).isEqualTo("tk-app");
            assertThat(LoginHelper.getTokenTimeout()).isEqualTo(7200L);
            assertThat(LoginHelper.getSessionTimeout()).isEqualTo(14400L);
        }
    }

    @Test
    @DisplayName("13. checkSelf 与 isSelf: 数据所有权断言与管理员豁免")
    void testCheckSelfAndIsSelf() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            cn.dev33.satoken.session.SaSession mockSession = mock(cn.dev33.satoken.session.SaSession.class);
            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(mockSession);
            stpUtilMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("1001");

            // 1. 本人访问：匹配放行
            LoginHelper.checkSelf("1001");
            LoginHelper.checkSelf(1001L);
            assertThat(LoginHelper.isSelf("1001")).isTrue();
            assertThat(LoginHelper.isSelf(1001L)).isTrue();

            // 2. 他人访问（非管理员）：抛出 403 异常
            assertThatThrownBy(() -> LoginHelper.checkSelf("2002"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("无权访问该资源");
            assertThatThrownBy(() -> LoginHelper.checkSelf(2002L, "自定义越权错误"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("自定义越权错误");
            assertThat(LoginHelper.isSelf("2002")).isFalse();
            assertThat(LoginHelper.isSelf(2002L)).isFalse();

            // 3. 空值防卫
            assertThatThrownBy(() -> LoginHelper.checkSelf((String) null))
                    .isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> LoginHelper.checkSelf((Long) null))
                    .isInstanceOf(BusinessException.class);
            assertThat(LoginHelper.isSelf((String) null)).isFalse();
            assertThat(LoginHelper.isSelf((Long) null)).isFalse();

            // 4. 管理员特权：豁免放行（经由 StpUtil.getRoleList 权威数据源）
            LoginUser adminUser = LoginUser.builder()
                    .userId("1001")
                    .roles(Set.of("admin"))
                    .build();
            when(mockSession.get(SaTokenConstant.LOGIN_USER_KEY)).thenReturn(io.github.atengk.boot.core.util.JsonUtil.toJsonString(adminUser));
            stpUtilMock.when(StpUtil::getRoleList).thenReturn(java.util.List.of("admin"));
            stpUtilMock.when(StpUtil::getPermissionList).thenReturn(java.util.List.of());

            LoginHelper.checkSelf("2002");
            LoginHelper.checkSelf(2002L);
            // isSelf 为纯身份断言，即便管理员比对他人也应返回 false
            assertThat(LoginHelper.isSelf("2002")).isFalse();
            assertThat(LoginHelper.isSelf(2002L)).isFalse();
            // isSelfOrAdmin 支持超管特权豁免判定
            assertThat(LoginHelper.isSelfOrAdmin("2002")).isTrue();
            assertThat(LoginHelper.isSelfOrAdmin(2002L)).isTrue();
        }
    }

    @Test
    @DisplayName("14. checkBelongsToTenant & isBelongsToTenant: 多租户隔离断言与判定")
    void testCheckBelongsToTenant() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(null);
            stpUtilMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("tenant-01_1001");

            // 1. 本租户匹配：放行与布尔判定
            LoginHelper.checkBelongsToTenant("tenant-01");
            assertThat(LoginHelper.isBelongsToTenant("tenant-01")).isTrue();
            assertThat(LoginHelper.isBelongsToTenant("tenant-02")).isFalse();
            assertThat(LoginHelper.isBelongsToTenant((String) null)).isFalse();

            // 2. 跨租户篡改：抛出 403 异常
            assertThatThrownBy(() -> LoginHelper.checkBelongsToTenant("tenant-02"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("非法跨租户数据访问");

            assertThatThrownBy(() -> LoginHelper.checkBelongsToTenant("tenant-02", "跨租户阻止"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("跨租户阻止");

            // 3. 空值防卫
            assertThatThrownBy(() -> LoginHelper.checkBelongsToTenant((String) null))
                    .isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> LoginHelper.checkBelongsToTenant("  "))
                    .isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> LoginHelper.checkBelongsToTenant((Long) null))
                    .isInstanceOf(BusinessException.class);
        }
    }

    @Test
    @DisplayName("15. switchTo & endSwitch: 会话级身份模拟与原始操作人链路保持")
    void testSwitchToAndEndSwitch() {
        // 1. 入参防卫
        assertThatThrownBy(() -> LoginHelper.switchTo((String) null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("目标用户唯一标识不能为空");
        assertThatThrownBy(() -> LoginHelper.switchTo("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.switchTo((Long) null))
                .isInstanceOf(IllegalArgumentException.class);

        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            java.util.Map<String, Object> sessionData = new java.util.HashMap<>();
            cn.dev33.satoken.session.SaSession mockSession = mock(cn.dev33.satoken.session.SaSession.class);
            when(mockSession.get(anyString())).thenAnswer(inv -> sessionData.get(inv.getArgument(0)));
            doAnswer(inv -> {
                sessionData.put(inv.getArgument(0), inv.getArgument(1));
                return mockSession;
            }).when(mockSession).set(anyString(), any());
            doAnswer(inv -> {
                sessionData.remove(inv.getArgument(0));
                return mockSession;
            }).when(mockSession).delete(anyString());

            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(StpUtil::getSession).thenReturn(mockSession);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(mockSession);
            stpUtilMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("1001");

            // 初始登录态
            assertThat(LoginHelper.isRunAs()).isFalse();
            assertThat(LoginHelper.getUserId()).isEqualTo("1001");
            assertThat(LoginHelper.getRealUserId()).isEqualTo("1001");
            assertThat(LoginHelper.getOriginalUserId()).isNull();

            // 首次切换身份至 2002
            LoginHelper.switchTo("2002");
            assertThat(LoginHelper.isRunAs()).isTrue();
            assertThat(LoginHelper.getUserId()).isEqualTo("2002");
            assertThat(LoginHelper.getRealUserId()).isEqualTo("1001");
            assertThat(LoginHelper.getOriginalUserId()).isEqualTo("1001");

            // 连续切换身份至 3003：originalUserId 保持最初的 1001 杜绝链路漂移
            LoginHelper.switchTo(3003L);
            assertThat(LoginHelper.isRunAs()).isTrue();
            assertThat(LoginHelper.getUserId()).isEqualTo("3003");
            assertThat(LoginHelper.getUserIdAsLong()).isEqualTo(3003L);
            assertThat(LoginHelper.getRealUserId()).isEqualTo("1001");
            assertThat(LoginHelper.getOriginalUserId()).isEqualTo("1001");

            // 结束模拟恢复真实身份
            LoginHelper.endSwitch();
            assertThat(LoginHelper.isRunAs()).isFalse();
            assertThat(LoginHelper.getUserId()).isEqualTo("1001");
            assertThat(LoginHelper.getRealUserId()).isEqualTo("1001");
            assertThat(LoginHelper.getOriginalUserId()).isNull();
        }
    }

    @Test
    @DisplayName("16. runAs: 瞬态代码块切换、嵌套栈式保护与异常清理不变量")
    void testRunAsTransientContext() {
        // 1. 入参防卫
        assertThatThrownBy(() -> LoginHelper.runAs((String) null, () -> {}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.runAs("1001", (Runnable) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.runAs("1001", (java.util.function.Supplier<String>) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.runAs((Long) null, () -> {}))
                .isInstanceOf(IllegalArgumentException.class);

        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(() -> StpUtil.getSession(false)).thenReturn(null);
            stpUtilMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("admin-1");

            // 初始真实登录环境
            assertThat(LoginHelper.isRunAs()).isFalse();
            assertThat(LoginHelper.getUserId()).isEqualTo("admin-1");

            // 2. 瞬态执行带返回值
            String result = LoginHelper.runAs("target-user-2", () -> {
                assertThat(LoginHelper.isRunAs()).isTrue();
                assertThat(LoginHelper.getUserId()).isEqualTo("target-user-2");
                assertThat(LoginHelper.getOriginalUserId()).isEqualTo("admin-1");
                return "success-result";
            });
            assertThat(result).isEqualTo("success-result");

            // 执行完毕后现场恢复
            assertThat(LoginHelper.isRunAs()).isFalse();
            assertThat(LoginHelper.getUserId()).isEqualTo("admin-1");
            assertThat(LoginHelper.getOriginalUserId()).isNull();

            // 3. 嵌套 RunAs 闭包
            LoginHelper.runAs(8888L, () -> {
                assertThat(LoginHelper.isRunAs()).isTrue();
                assertThat(LoginHelper.getUserId()).isEqualTo("8888");
                assertThat(LoginHelper.getOriginalUserId()).isEqualTo("admin-1");

                // 内层嵌套
                LoginHelper.runAs(9999L, () -> {
                    assertThat(LoginHelper.isRunAs()).isTrue();
                    assertThat(LoginHelper.getUserId()).isEqualTo("9999");
                    // 原始操作人依然锚定为最初的 admin-1
                    assertThat(LoginHelper.getOriginalUserId()).isEqualTo("admin-1");
                });

                // 内层退出后恢复外层模拟现场
                assertThat(LoginHelper.isRunAs()).isTrue();
                assertThat(LoginHelper.getUserId()).isEqualTo("8888");
                assertThat(LoginHelper.getOriginalUserId()).isEqualTo("admin-1");
            });

            // 外层退出后恢复真实登录人
            assertThat(LoginHelper.isRunAs()).isFalse();
            assertThat(LoginHelper.getUserId()).isEqualTo("admin-1");
            assertThat(LoginHelper.getOriginalUserId()).isNull();

            // 4. 异常分支现场可靠清理防御
            assertThatThrownBy(() -> LoginHelper.runAs("temp-user", () -> {
                assertThat(LoginHelper.isRunAs()).isTrue();
                throw new RuntimeException("业务异常中断");
            })).isInstanceOf(RuntimeException.class).hasMessage("业务异常中断");

            // 发生异常后 ThreadLocal 现场依然确定性清理
            assertThat(LoginHelper.isRunAs()).isFalse();
            assertThat(LoginHelper.getUserId()).isEqualTo("admin-1");
            assertThat(LoginHelper.getOriginalUserId()).isNull();
        }
    }

    @Test
    @DisplayName("17. renewTimeout / renewTimeoutByToken: 强类型 Duration 续期与非法参数快速失败")
    void testRenewTimeoutAndValidation() {
        // 1. 非法 Duration / tokenValue 快速失败防御
        assertThatThrownBy(() -> LoginHelper.renewTimeout(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.renewTimeout(java.time.Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.renewTimeout(java.time.Duration.ofSeconds(-10)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.renewTimeout("admin", java.time.Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.renewTimeoutByToken((String) null, java.time.Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.renewTimeoutByToken("  ", java.time.Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.renewTimeoutByToken("token-1", java.time.Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoginHelper.renewTimeoutByToken("admin", " ", java.time.Duration.ofMinutes(5)))
                .isInstanceOf(IllegalArgumentException.class);

        // 2. 默认账号体系委托 StpUtil.renewTimeout 刷新有效期
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            LoginHelper.renewTimeout(java.time.Duration.ofMinutes(30));
            LoginHelper.renewTimeout("login", java.time.Duration.ofMinutes(10));
            LoginHelper.renewTimeoutByToken("token-abc", java.time.Duration.ofHours(2));
            LoginHelper.renewTimeoutByToken("login", "token-xyz", java.time.Duration.ofMinutes(15));

            stpUtilMock.verify(() -> StpUtil.renewTimeout(1800L));
            stpUtilMock.verify(() -> StpUtil.renewTimeout(600L));
            stpUtilMock.verify(() -> StpUtil.renewTimeout("token-abc", 7200L));
            stpUtilMock.verify(() -> StpUtil.renewTimeout("token-xyz", 900L));
        }

        // 3. 非默认账号体系委托对应 StpLogic.renewTimeout 刷新有效期
        try (MockedStatic<LoginHelper> helperMock = mockStatic(LoginHelper.class, org.mockito.Mockito.CALLS_REAL_METHODS)) {
            cn.dev33.satoken.stp.StpLogic memberLogic = mock(cn.dev33.satoken.stp.StpLogic.class);
            helperMock.when(() -> LoginHelper.getStpLogic("member")).thenReturn(memberLogic);

            LoginHelper.renewTimeout("member", java.time.Duration.ofMinutes(20));
            LoginHelper.renewTimeoutByToken("member", "member-tok-1", java.time.Duration.ofMinutes(45));

            verify(memberLogic).renewTimeout(1200L);
            verify(memberLogic).renewTimeout("member-tok-1", 2700L);
        }
    }

    @Test
    @DisplayName("18. superAdminRoles / superAdminPermissions 可配置收敛与通配符禁用")
    void testConfigurableSuperAdminRolesAndPermissions() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            stpUtilMock.when(StpUtil::isLogin).thenReturn(true);
            stpUtilMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("u-100");
            stpUtilMock.when(StpUtil::getRoleList).thenReturn(java.util.List.of("admin"));
            stpUtilMock.when(StpUtil::getPermissionList).thenReturn(java.util.List.of("*", "*:*:*"));

            // 1. 默认配置兼容："admin" 与 "*" 均判定为超管
            assertThat(LoginHelper.isSuperAdmin()).isTrue();

            // 2. 收敛超管角色为仅 "super_admin"，但保留默认通配符权限时，"*" 仍触发超管
            LoginHelper.setSuperAdminRoles(java.util.List.of("super_admin"));
            assertThat(LoginHelper.isSuperAdmin()).isTrue();

            // 3. 显式配置空权限列表禁用通配符超管判定后，仅携带 "admin" + "*" 返回 false
            LoginHelper.setSuperAdminPermissions(java.util.Collections.emptyList());
            assertThat(LoginHelper.isSuperAdmin()).isFalse();

            // 4. 携带 "super_admin" 角色返回 true
            stpUtilMock.when(StpUtil::getRoleList).thenReturn(java.util.List.of("super_admin"));
            stpUtilMock.when(StpUtil::getPermissionList).thenReturn(java.util.List.of());
            assertThat(LoginHelper.isSuperAdmin()).isTrue();
        } finally {
            LoginHelper.resetSuperAdminConfig();
        }
    }

    @Test
    @DisplayName("19. parseCompositeLoginId 精确拆解复合 loginId：会话优先消歧与无会话保底")
    void testParseCompositeLoginId() {
        try (MockedStatic<StpUtil> stpUtilMock = mockStatic(StpUtil.class)) {
            cn.dev33.satoken.session.SaSession tenantSession = mock(cn.dev33.satoken.session.SaSession.class);
            LoginUser tenantBUser = LoginUser.builder()
                    .tenantId("tenant_B")
                    .userId("operator_88001")
                    .build();
            when(tenantSession.get(SaTokenConstant.LOGIN_USER_KEY)).thenReturn(tenantBUser);
            stpUtilMock.when(() -> StpUtil.getSessionByLoginId("tenant_B_operator_88001", false))
                    .thenReturn(tenantSession);

            // 1. 租户与用户 ID 均含下划线时，依据会话真实 tenantId 精确前缀剥离
            ParsedLoginId withBothUnderscores = LoginHelper.parseCompositeLoginId("tenant_B_operator_88001");
            assertThat(withBothUnderscores.tenantId()).isEqualTo("tenant_B");
            assertThat(withBothUnderscores.userId()).isEqualTo("operator_88001");
            assertThat(withBothUnderscores.rawLoginId()).isEqualTo("tenant_B_operator_88001");

            // 2. 非租户用户且 userId 含下划线时，不被误拆为租户前缀
            cn.dev33.satoken.session.SaSession plainSession = mock(cn.dev33.satoken.session.SaSession.class);
            LoginUser plainUser = LoginUser.builder()
                    .tenantId(null)
                    .userId("cluster_user_888")
                    .build();
            when(plainSession.get(SaTokenConstant.LOGIN_USER_KEY)).thenReturn(plainUser);
            stpUtilMock.when(() -> StpUtil.getSessionByLoginId("cluster_user_888", false))
                    .thenReturn(plainSession);

            ParsedLoginId nonTenantUnderscore = LoginHelper.parseCompositeLoginId("cluster_user_888");
            assertThat(nonTenantUnderscore.tenantId()).isNull();
            assertThat(nonTenantUnderscore.userId()).isEqualTo("cluster_user_888");
            assertThat(nonTenantUnderscore.rawLoginId()).isEqualTo("cluster_user_888");

            // 3. 无会话时按首个下划线降级拆解
            stpUtilMock.when(() -> StpUtil.getSessionByLoginId("tenantA_u1001", false)).thenReturn(null);
            ParsedLoginId fallback = LoginHelper.parseCompositeLoginId("tenantA_u1001");
            assertThat(fallback.tenantId()).isEqualTo("tenantA");
            assertThat(fallback.userId()).isEqualTo("u1001");

            // 4. 无分隔符纯 userId 与空边界入参
            ParsedLoginId pure = LoginHelper.parseCompositeLoginId("1001");
            assertThat(pure.tenantId()).isNull();
            assertThat(pure.userId()).isEqualTo("1001");

            ParsedLoginId nullParsed = LoginHelper.parseCompositeLoginId(null);
            assertThat(nullParsed.tenantId()).isNull();
            assertThat(nullParsed.userId()).isNull();
            assertThat(nullParsed.rawLoginId()).isNull();

            ParsedLoginId blankParsed = LoginHelper.parseCompositeLoginId("   ");
            assertThat(blankParsed.tenantId()).isNull();
            assertThat(blankParsed.userId()).isNull();
        }
    }
}

