package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.satoken.model.LoginUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 复合 loginId 身份归一化 SPI 单元测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@DisplayName("RealtimeUserIdResolver 复合身份归一化测试")
class RealtimeUserIdResolverTest {

    private final DefaultRealtimeUserIdResolver defaultResolver = new DefaultRealtimeUserIdResolver();

    @Test
    @DisplayName("默认实现：数字租户前缀复合 loginId 与含下划线用户名在握手与无 Session 强退端 100% 对称")
    void testDefaultResolverSymmetryAndUnderlineSafety() {
        // 1. 纯数字用户 ID
        RealtimeUserIdentity plain = defaultResolver.resolve("login", "1001", null);
        assertThat(plain).isEqualTo(RealtimeUserIdentity.of("1001"));

        // 2. 多租户复合 loginId (100_1001)
        RealtimeUserIdentity composite = defaultResolver.resolve("login", "100_1001", null);
        assertThat(composite).isEqualTo(RealtimeUserIdentity.of("1001", 100L));

        // 3. 无租户但用户名本身含下划线 (user_abc)：不可误拆
        RealtimeUserIdentity underlinedUser = defaultResolver.resolve("login", "user_abc", null);
        assertThat(underlinedUser).isEqualTo(RealtimeUserIdentity.of("user_abc", null));

        // 4. 租户 100 下含下划线的用户名 (100_user_abc)：仅按首个下划线剥离合法 Long 租户前缀
        RealtimeUserIdentity tenantUnderlinedUser = defaultResolver.resolve("login", "100_user_abc", null);
        assertThat(tenantUnderlinedUser).isEqualTo(RealtimeUserIdentity.of("user_abc", 100L));

        // 5. 与单参 resolveUserId / resolveTenantId 一致
        assertThat(defaultResolver.resolveUserId("admin", "100_user_abc")).isEqualTo("user_abc");
        assertThat(defaultResolver.resolveTenantId("admin", "100_user_abc")).isEqualTo(100L);
        assertThat(defaultResolver.resolveUserId("admin", "user_abc")).isEqualTo("user_abc");
        assertThat(defaultResolver.resolveTenantId("admin", "user_abc")).isNull();
    }

    @Test
    @DisplayName("默认实现：存在 LoginUser 载荷时精确提取 userId 与 Long tenantId")
    void testDefaultResolverWithLoginUser() {
        LoginUser loginUser = LoginUser.builder()
                .userId("staff_01")
                .tenantId("888")
                .build();

        RealtimeUserIdentity identity = defaultResolver.resolve("admin", "888_staff_01", loginUser);
        assertThat(identity).isEqualTo(RealtimeUserIdentity.of("staff_01", 888L));
    }

    @Test
    @DisplayName("默认实现：null 或空白入参安全防卫返回 null")
    void testNullAndBlankSafety() {
        assertThat(defaultResolver.resolve("login", null, null)).isNull();
        assertThat(defaultResolver.resolve("login", "   ", null)).isNull();
        assertThat(defaultResolver.resolveUserId("login", null)).isNull();
        assertThat(defaultResolver.resolveTenantId("login", "  ")).isNull();
        assertThat(defaultResolver.resolve("login", "_1001", null)).isEqualTo(RealtimeUserIdentity.of("_1001", null));
        assertThat(defaultResolver.resolve("login", "100_", null)).isEqualTo(RealtimeUserIdentity.of("100_", null));
    }

    @Test
    @DisplayName("函数式 SPI：支持一行 Lambda 自定义映射规则且覆盖 LoginUser")
    void testFunctionalLambdaOverride() {
        RealtimeUserIdResolver customResolver = (loginType, loginId) -> loginType + "::" + loginId;
        LoginUser ignoredUser = LoginUser.builder().userId("ignored").tenantId("999").build();

        RealtimeUserIdentity identity = customResolver.resolve("vip", "acme_99", ignoredUser);
        assertThat(identity).isEqualTo(RealtimeUserIdentity.of("vip::acme_99", null));
    }
}
