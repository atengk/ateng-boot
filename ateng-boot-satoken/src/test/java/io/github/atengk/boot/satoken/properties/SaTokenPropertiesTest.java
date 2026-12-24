package io.github.atengk.boot.satoken.properties;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.spring.SaBeanInject;
import cn.dev33.satoken.spring.SaBeanRegister;
import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration;
import io.github.atengk.boot.satoken.handler.SaTokenExcludedExceptionResolver;
import io.github.atengk.boot.satoken.handler.SaTokenExceptionHandler;
import io.github.atengk.boot.satoken.spi.SaTokenExceptionExclusionMatcher;
import io.github.atengk.boot.satoken.util.LoginHelper;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SaTokenProperties 强类型配置收敛与 SaManagerConfig 双向桥接单元测试
 *
 * @author Ateng
 * @since 2026-10-28
 */
class SaTokenPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengSaTokenAutoConfiguration.class));

    private ApplicationContextRunner saBeanContextRunner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        SaBeanRegister.class,
                        SaBeanInject.class,
                        AtengSaTokenAutoConfiguration.class
                ));
    }

    @AfterEach
    void tearDown() {
        // 重置 SaManager 中的配置，避免单测上下文跨用例污染
        SaManager.setConfig(new SaTokenConfig());
        io.github.atengk.boot.core.context.UserContextHolder.setUserProvider(null);
        io.github.atengk.boot.core.context.TenantContextHolder.setTenantProvider(null);
        io.github.atengk.boot.core.context.UserContextHolder.clear();
        io.github.atengk.boot.core.context.TenantContextHolder.clear();
        io.github.atengk.boot.satoken.util.LoginHelper.resetSuperAdminConfig();
        io.github.atengk.boot.satoken.util.LoginHelper.resetOnlineSessionConfig();
        io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder.clear();
        io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
    }

    @Test
    @DisplayName("验证 TokenProperties 默认配置值符合生产与合规基线")
    void testDefaultTokenProperties() {
        SaTokenProperties properties = new SaTokenProperties();

        assertThat(properties.getPrimaryLoginType()).isEqualTo("login");
        assertThat(properties.getToken()).isNotNull();
        assertThat(properties.getToken().getTimeout()).isEqualTo(Duration.ofDays(1));
        assertThat(properties.getToken().getActiveTimeout()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.getToken().isConcurrent()).isTrue();
        assertThat(properties.getToken().isShare()).isTrue();
        assertThat(properties.getToken().getMaxLoginCount()).isEqualTo(12);
        assertThat(properties.getToken().getTokenStyle()).isEqualTo("uuid");
    }

    @Test
    @DisplayName("验证 LoginDefenseProperties 默认配置包含客户端 IP 双轨熔断与白名单")
    void testDefaultLoginDefenseProperties() {
        SaTokenProperties properties = new SaTokenProperties();
        SaTokenProperties.LoginDefenseProperties defense = properties.getLoginDefense();

        assertThat(defense).isNotNull();
        assertThat(defense.isEnabled()).isFalse();
        assertThat(defense.getMaxRetryCount()).isEqualTo(5);
        assertThat(defense.getLockTime()).isEqualTo(Duration.ofMinutes(15));
        assertThat(defense.getWindowTime()).isEqualTo(Duration.ofMinutes(15));
        assertThat(defense.getIpMaxRetryCount()).isEqualTo(30);
        assertThat(defense.getIpLockTime()).isEqualTo(Duration.ofMinutes(30));
        assertThat(defense.getIpWindowTime()).isEqualTo(Duration.ofMinutes(15));
        assertThat(defense.getIpWhiteList()).containsExactly("127.0.0.1", "0:0:0:0:0:0:0:1", "::1");
    }

    @Test
    @DisplayName("验证自动装配时默认 Token 配置安全桥接至 SaManager.getConfig()")
    void testDefaultConfigBridging() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            SaTokenConfig config = SaManager.getConfig();
            assertThat(config).isNotNull();
            assertThat(config.getTimeout()).isEqualTo(86400L); // 24h
            assertThat(config.getActiveTimeout()).isEqualTo(1800L); // 30m
            assertThat(config.getIsConcurrent()).isTrue();
            assertThat(config.getIsShare()).isTrue();
            assertThat(config.getMaxLoginCount()).isEqualTo(12);
        });
    }

    @Test
    @DisplayName("验证自定义 Duration 配置项正确覆盖并桥接至 SaManager.getConfig()")
    void testCustomConfigBridging() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.primary-login-type=admin",
                        "ateng.boot.satoken.token.timeout=12h",
                        "ateng.boot.satoken.token.active-timeout=15m",
                        "ateng.boot.satoken.token.is-concurrent=false",
                        "ateng.boot.satoken.token.is-share=false",
                        "ateng.boot.satoken.token.max-login-count=5",
                        "ateng.boot.satoken.token.token-style=tik"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties properties = context.getBean(SaTokenProperties.class);
                    assertThat(properties.getPrimaryLoginType()).isEqualTo("admin");
                    assertThat(properties.getToken().getTimeout()).isEqualTo(Duration.ofHours(12));
                    assertThat(properties.getToken().getActiveTimeout()).isEqualTo(Duration.ofMinutes(15));
                    assertThat(properties.getToken().isConcurrent()).isFalse();
                    assertThat(properties.getToken().isShare()).isFalse();
                    assertThat(properties.getToken().getMaxLoginCount()).isEqualTo(5);
                    assertThat(properties.getToken().getTokenStyle()).isEqualTo("tik");

                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config).isNotNull();
                    assertThat(config.getTimeout()).isEqualTo(43200L); // 12h = 43200s
                    assertThat(config.getActiveTimeout()).isEqualTo(900L); // 15m = 900s
                    assertThat(config.getIsConcurrent()).isFalse();
                    assertThat(config.getIsShare()).isFalse();
                    assertThat(config.getMaxLoginCount()).isEqualTo(5);
                    assertThat(config.getTokenStyle()).isEqualTo("tik");
                });
    }

    @Test
    @DisplayName("验证 interceptor.login-type-routes 多账号路由配置绑定与默认值")
    void testInterceptorLoginTypeRoutesBinding() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getInterceptor().getLoginTypeRoutes()).isNotNull().isEmpty();

        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.primary-login-type=admin",
                        "ateng.boot.satoken.interceptor.check-login=true",
                        "ateng.boot.satoken.interceptor.login-type-routes.admin[0]=/admin/**",
                        "ateng.boot.satoken.interceptor.login-type-routes.admin[1]=/sys/**",
                        "ateng.boot.satoken.interceptor.login-type-routes.member[0]=/app/**"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties properties = context.getBean(SaTokenProperties.class);
                    assertThat(properties.getInterceptor().isCheckLogin()).isTrue();
                    assertThat(properties.getInterceptor().getLoginTypeRoutes())
                            .containsEntry("admin", java.util.List.of("/admin/**", "/sys/**"))
                            .containsEntry("member", java.util.List.of("/app/**"));
                });
    }

    @Test
    @DisplayName("验证 SameTokenConstant 常量与默认配置属性对齐")
    void testSameTokenConstantAlignment() {
        assertThat(io.github.atengk.boot.satoken.constant.SaTokenConstant.SAME_TOKEN_HEADER).isEqualTo("SA-SAME-TOKEN");
        SaTokenProperties properties = new SaTokenProperties();
        assertThat(properties.getSameToken().getHeaderName()).isEqualTo("SA-SAME-TOKEN");
        assertThat(properties.getSameToken().isGlobalCheck()).isFalse();
        assertThat(properties.getSameToken().getExcludes())
                .containsExactly("/actuator/**", "/error", "/favicon.ico");
    }

    @Test
    @DisplayName("验证 same-token.global-check 与 excludes 配置绑定")
    void testSameTokenGlobalCheckBinding() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.same-token.global-check=true",
                        "ateng.boot.satoken.same-token.excludes[0]=/actuator/health",
                        "ateng.boot.satoken.same-token.excludes[1]=/open/**"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties props = context.getBean(SaTokenProperties.class);
                    assertThat(props.getSameToken().isGlobalCheck()).isTrue();
                    assertThat(props.getSameToken().getExcludes())
                            .containsExactly("/actuator/health", "/open/**");
                });
    }

    @Test
    @DisplayName("验证 ateng.boot.redis.enabled=false 时确定性装配纯内存模式组件")
    void testRedisDisabledDeterministicInMemoryMode() {
        contextRunner
                .withPropertyValues("ateng.boot.redis.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(io.github.atengk.boot.satoken.cache.PermissionCacheService.class);
                    assertThat(context).doesNotHaveBean("saTokenClusterRedisMessageListenerContainer");
                });
    }

    @Test
    @DisplayName("验证 superAdminRoles 与 superAdminPermissions 默认值、空列表禁用通配符及同步 LoginHelper")
    void testSuperAdminRolesAndPermissionsConfigSync() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getSuperAdminRoles()).containsExactly("admin", "super_admin");
        assertThat(defaults.getSuperAdminPermissions()).containsExactly("*", "*:*:*");

        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.super-admin-roles[0]=super_admin",
                        "ateng.boot.satoken.super-admin-permissions="
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties props = context.getBean(SaTokenProperties.class);
                    assertThat(props.getSuperAdminRoles()).containsExactly("super_admin");
                    assertThat(props.getSuperAdminPermissions()).isEmpty();
                    assertThat(io.github.atengk.boot.satoken.util.LoginHelper.getSuperAdminRoles())
                            .containsExactly("super_admin");
                    assertThat(io.github.atengk.boot.satoken.util.LoginHelper.getSuperAdminPermissions())
                            .isEmpty();
                });
    }

    @Test
    @DisplayName("验证未引入 ateng-boot-mybatis-plus 类路径时自动装配正常启动无 ClassNotFoundException")
    void testAutoConfigurationWithoutMyBatisPlusOnClasspath() {
        contextRunner
                .withClassLoader(new org.springframework.boot.test.context.FilteredClassLoader(
                        io.github.atengk.boot.mybatisplus.context.DataPermissionContextHolder.class
                ))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(io.github.atengk.boot.satoken.interceptor.AtengSaTokenInterceptor.class);
                });
    }

    @Test
    @DisplayName("验证 interceptor.auto-route-annotation-type 默认开启及关闭开关控制 SaAnnotationStrategy 处理器")
    void testAutoRouteAnnotationTypePropertyToggle() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getInterceptor().isAutoRouteAnnotationType()).isTrue();

        contextRunner
                .withPropertyValues("ateng.boot.satoken.interceptor.auto-route-annotation-type=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar.isRegistered()).isTrue();
                });

        contextRunner
                .withPropertyValues("ateng.boot.satoken.interceptor.auto-route-annotation-type=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar.isRegistered()).isFalse();
                });
    }

    @Test
    @DisplayName("验证 tenant.* 请求头租户配置默认值、属性绑定与 TenantHeaderSwitchValidator 默认 SPI 装配")
    void testTenantHeaderPropertiesAndValidatorAutoConfig() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getTenant()).isNotNull();
        assertThat(defaults.getTenant().getHeaderName()).isEqualTo("X-Tenant-Id");
        assertThat(defaults.getTenant().isAllowAnonymousHeader()).isFalse();
        assertThat(defaults.getTenant().getAllowAnonymousHeaderPaths()).isNotNull().isEmpty();
        assertThat(defaults.getTenant().isAllowSuperAdminSwitch()).isFalse();
        assertThat(defaults.getTenant().getPlatformTenantIds()).isEmpty();

        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.tenant.header-name=X-Custom-Tenant",
                        "ateng.boot.satoken.tenant.allow-anonymous-header=true",
                        "ateng.boot.satoken.tenant.allow-anonymous-header-paths[0]=/app/**",
                        "ateng.boot.satoken.tenant.allow-anonymous-header-paths[1]=/public/**",
                        "ateng.boot.satoken.tenant.allow-super-admin-switch=true",
                        "ateng.boot.satoken.tenant.platform-tenant-ids[0]=0",
                        "ateng.boot.satoken.tenant.platform-tenant-ids[1]=platform"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties props = context.getBean(SaTokenProperties.class);
                    assertThat(props.getTenant().getHeaderName()).isEqualTo("X-Custom-Tenant");
                    assertThat(props.getTenant().isAllowAnonymousHeader()).isTrue();
                    assertThat(props.getTenant().getAllowAnonymousHeaderPaths()).containsExactly("/app/**", "/public/**");
                    assertThat(props.getTenant().isAllowSuperAdminSwitch()).isTrue();
                    assertThat(props.getTenant().getPlatformTenantIds()).containsExactly("0", "platform");
                    assertThat(context).hasSingleBean(io.github.atengk.boot.satoken.spi.TenantHeaderSwitchValidator.class);
                });
    }

    @Test
    @DisplayName("验证 allow-anonymous-header=true 与非空 allow-anonymous-header-paths 并存时启动期输出 WARN 提示")
    void testWarnWhenAllowAnonymousHeaderAndPathsBothConfigured() {
        Logger autoConfigLogger = (Logger) LoggerFactory.getLogger(AtengSaTokenAutoConfiguration.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        autoConfigLogger.addAppender(appender);
        try {
            // 1. 同时开启全局开关与非空路径白名单 -> 必须输出 WARN 提示防范误配
            contextRunner
                    .withPropertyValues(
                            "ateng.boot.satoken.tenant.allow-anonymous-header=true",
                            "ateng.boot.satoken.tenant.allow-anonymous-header-paths[0]=/app/**"
                    )
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(appender.list)
                                .anySatisfy(event -> {
                                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                                    assertThat(event.getFormattedMessage())
                                            .contains("allow-anonymous-header")
                                            .contains("allow-anonymous-header-paths");
                                });
                    });

            appender.list.clear();

            // 2. 仅配置路径白名单（全局开关为 false）-> 推荐用法，不输出冗余告警
            contextRunner
                    .withPropertyValues(
                            "ateng.boot.satoken.tenant.allow-anonymous-header=false",
                            "ateng.boot.satoken.tenant.allow-anonymous-header-paths[0]=/app/**"
                    )
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(appender.list)
                                .noneMatch(event -> event.getLevel() == Level.WARN
                                        && event.getFormattedMessage().contains("allow-anonymous-header-paths"));
                    });

            appender.list.clear();

            // 3. 开启全局开关但路径白名单仅含空白项 -> 不误报冗余告警
            contextRunner
                    .withPropertyValues(
                            "ateng.boot.satoken.tenant.allow-anonymous-header=true",
                            "ateng.boot.satoken.tenant.allow-anonymous-header-paths[0]=   "
                    )
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(appender.list)
                                .noneMatch(event -> event.getLevel() == Level.WARN
                                        && event.getFormattedMessage().contains("allow-anonymous-header-paths"));
                    });
        } finally {
            autoConfigLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("验证 interceptor.path-permissions 与 shared-login-type-paths YAML 绑定")
    void testPathPermissionsAndSharedLoginTypePathsBinding() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getInterceptor().getPathPermissions()).isNotNull().isEmpty();
        assertThat(defaults.getInterceptor().getSharedLoginTypePaths()).isNotNull().isEmpty();

        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.interceptor.shared-login-type-paths[0]=/api/system/enums/**",
                        "ateng.boot.satoken.interceptor.path-permissions[0].path-pattern=/api/system/enums/**",
                        "ateng.boot.satoken.interceptor.path-permissions[0].http-method=GET",
                        "ateng.boot.satoken.interceptor.path-permissions[0].permissions[0]=system:enum:list",
                        "ateng.boot.satoken.interceptor.path-permissions[0].mode=AND",
                        "ateng.boot.satoken.interceptor.path-permissions[0].login-type=admin"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties props = context.getBean(SaTokenProperties.class);
                    assertThat(props.getInterceptor().getSharedLoginTypePaths())
                            .containsExactly("/api/system/enums/**");
                    assertThat(props.getInterceptor().getPathPermissions()).hasSize(1);
                    io.github.atengk.boot.satoken.model.PathPermissionRule rule = props.getInterceptor().getPathPermissions().get(0);
                    assertThat(rule.getPathPattern()).isEqualTo("/api/system/enums/**");
                    assertThat(rule.getHttpMethod()).isEqualTo("GET");
                    assertThat(rule.getPermissions()).containsExactly("system:enum:list");
                    assertThat(rule.getMode()).isEqualTo(cn.dev33.satoken.annotation.SaMode.AND);
                    assertThat(rule.getLoginType()).isEqualTo("admin");
                });
    }

    @Test
    @DisplayName("验证 permission-cache.tenant-scoped 默认关闭及显式开启绑定")
    void testPermissionCacheTenantScopedBinding() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getPermissionCache().isTenantScoped()).isFalse();

        contextRunner
                .withPropertyValues("ateng.boot.satoken.permission-cache.tenant-scoped=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties props = context.getBean(SaTokenProperties.class);
                    assertThat(props.getPermissionCache().isTenantScoped()).isTrue();
                });
    }

    @Test
    @DisplayName("验证 online-session.max-scan-limit 与 default-sort-by-login-time-desc 默认值及自定义绑定桥接至 LoginHelper")
    void testOnlineSessionPropertiesBindingAndBridging() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getOnlineSession().getMaxScanLimit()).isEqualTo(2000);
        assertThat(defaults.getOnlineSession().isDefaultSortByLoginTimeDesc()).isTrue();

        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.online-session.max-scan-limit=5000",
                        "ateng.boot.satoken.online-session.default-sort-by-login-time-desc=false"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties props = context.getBean(SaTokenProperties.class);
                    assertThat(props.getOnlineSession().getMaxScanLimit()).isEqualTo(5000);
                    assertThat(props.getOnlineSession().isDefaultSortByLoginTimeDesc()).isFalse();
                    assertThat(io.github.atengk.boot.satoken.util.LoginHelper.getOnlineSessionMaxScanLimit()).isEqualTo(5000);
                    assertThat(io.github.atengk.boot.satoken.util.LoginHelper.isOnlineSessionDefaultSortByLoginTimeDesc()).isFalse();
                });

        LoginHelper.resetOnlineSessionConfig();
        assertThat(LoginHelper.getOnlineSessionMaxScanLimit()).isEqualTo(2000);
        assertThat(LoginHelper.isOnlineSessionDefaultSortByLoginTimeDesc()).isTrue();
    }

    @Test
    @DisplayName("Issue #1176: 同时装配 SaBeanRegister 与 SaBeanInject 且早期触发自动装配时，TokenProperties 仍生效于 SaManager 与 StpLogic")
    void testTokenPropertiesSurviveSaBeanInjectWithEarlyConfigurationInit() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AtengSaTokenAutoConfiguration.class,
                        SaBeanRegister.class,
                        SaBeanInject.class
                ))
                .withUserConfiguration(EarlyAtengBeanConsumerConfig.class)
                .withPropertyValues(
                        "ateng.boot.satoken.token.timeout=24h",
                        "ateng.boot.satoken.token.active-timeout=30m",
                        "ateng.boot.satoken.token.is-concurrent=false",
                        "ateng.boot.satoken.token.is-share=false",
                        "ateng.boot.satoken.token.max-login-count=7",
                        "ateng.boot.satoken.token.token-style=simple-uuid"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenConfig globalConfig = SaManager.getConfig();
                    assertThat(globalConfig).isNotNull();
                    assertThat(globalConfig.getTimeout()).isEqualTo(86400L);
                    assertThat(globalConfig.getActiveTimeout()).isEqualTo(1800L);
                    assertThat(globalConfig.getIsConcurrent()).isFalse();
                    assertThat(globalConfig.getIsShare()).isFalse();
                    assertThat(globalConfig.getMaxLoginCount()).isEqualTo(7);
                    assertThat(globalConfig.getTokenStyle()).isEqualTo("simple-uuid");

                    SaTokenConfig beanConfig = context.getBean(SaTokenConfig.class);
                    assertThat(beanConfig).isSameAs(globalConfig);
                    assertThat(StpUtil.stpLogic.getConfigOrGlobal().getTimeout()).isEqualTo(86400L);
                    assertThat(StpUtil.stpLogic.getConfigOrGlobal().getActiveTimeout()).isEqualTo(1800L);
                    assertThat(LoginHelper.getStpLogic("admin").getConfigOrGlobal().getTimeout()).isEqualTo(86400L);
                    assertThat(LoginHelper.getStpLogic("admin").getConfigOrGlobal().getActiveTimeout()).isEqualTo(1800L);
                });
    }

    @Test
    @DisplayName("Issue #1176: 未显式配置 ateng.boot.satoken.token.* 时，默认生产基线(24h/30m/isShare=true)覆盖 SaBeanRegister 原生默认值")
    void testDefaultTokenPropertiesOverrideSaBeanRegisterDefaults() {
        saBeanContextRunner()
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config.getTimeout()).isEqualTo(86400L);
                    assertThat(config.getActiveTimeout()).isEqualTo(1800L);
                    assertThat(config.getIsConcurrent()).isTrue();
                    assertThat(config.getIsShare()).isTrue();
                    assertThat(config.getMaxLoginCount()).isEqualTo(12);
                    assertThat(config.getTokenStyle()).isEqualTo("uuid");
                });
    }

    @Test
    @DisplayName("Issue #1176: 仅显式配置 sa-token.* 时保留其配置并反向双向同步回 TokenProperties")
    void testExplicitSaTokenPropertiesPreservedAndSyncedBack() {
        saBeanContextRunner()
                .withPropertyValues(
                        "sa-token.timeout=7200",
                        "sa-token.active-timeout=600",
                        "sa-token.is-concurrent=false",
                        "sa-token.is-share=false",
                        "sa-token.max-login-count=3",
                        "sa-token.token-style=random-32"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config.getTimeout()).isEqualTo(7200L);
                    assertThat(config.getActiveTimeout()).isEqualTo(600L);
                    assertThat(config.getIsConcurrent()).isFalse();
                    assertThat(config.getIsShare()).isFalse();
                    assertThat(config.getMaxLoginCount()).isEqualTo(3);
                    assertThat(config.getTokenStyle()).isEqualTo("random-32");

                    SaTokenProperties.TokenProperties tokenProps = context.getBean(SaTokenProperties.class).getToken();
                    assertThat(tokenProps.getTimeout()).isEqualTo(Duration.ofSeconds(7200));
                    assertThat(tokenProps.getActiveTimeout()).isEqualTo(Duration.ofSeconds(600));
                    assertThat(tokenProps.isConcurrent()).isFalse();
                    assertThat(tokenProps.isShare()).isFalse();
                    assertThat(tokenProps.getMaxLoginCount()).isEqualTo(3);
                    assertThat(tokenProps.getTokenStyle()).isEqualTo("random-32");
                });
    }

    @Test
    @DisplayName("Issue #1176: 字段级优先级(显式 ateng.boot.satoken.token.* > 显式 sa-token.* > TokenProperties 默认值)与宽松别名绑定")
    void testFieldLevelPrecedenceAndRelaxedBinding() {
        saBeanContextRunner()
                .withPropertyValues(
                        "sa-token.timeout=7200",
                        "sa-token.active-timeout=600",
                        "sa-token.isShare=false",
                        "ateng.boot.satoken.token.timeout=12h",
                        "ateng.boot.satoken.token.concurrent=false"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config.getTimeout()).isEqualTo(43200L);
                    assertThat(config.getActiveTimeout()).isEqualTo(600L);
                    assertThat(config.getIsConcurrent()).isFalse();
                    assertThat(config.getIsShare()).isFalse();
                    assertThat(config.getMaxLoginCount()).isEqualTo(12);
                    assertThat(config.getTokenStyle()).isEqualTo("uuid");

                    SaTokenProperties.TokenProperties tokenProps = context.getBean(SaTokenProperties.class).getToken();
                    assertThat(tokenProps.getActiveTimeout()).isEqualTo(Duration.ofSeconds(600));
                    assertThat(tokenProps.isShare()).isFalse();
                });
    }

    @Test
    @DisplayName("Issue #1176: active-timeout <= 0 (0s / -1s) 规范化映射为 Sa-Token 原生关闭值 -1L")
    void testNonPositiveActiveTimeoutNormalizedToDisabled() {
        saBeanContextRunner()
                .withPropertyValues(
                        "ateng.boot.satoken.token.active-timeout=0s",
                        "ateng.boot.satoken.token.timeout=-1s"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config.getTimeout()).isEqualTo(-1L);
                    assertThat(config.getActiveTimeout()).isEqualTo(-1L);
                    assertThat(StpUtil.stpLogic.isOpenCheckActiveTimeout()).isFalse();
                });

        saBeanContextRunner()
                .withPropertyValues("sa-token.active-timeout=-1")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config.getActiveTimeout()).isEqualTo(-1L);
                    assertThat(StpUtil.stpLogic.isOpenCheckActiveTimeout()).isFalse();
                    assertThat(context.getBean(SaTokenProperties.class).getToken().getActiveTimeout())
                            .isEqualTo(Duration.ofSeconds(-1));
                });
    }

    @Test
    @DisplayName("Issue #1176: ateng.boot.satoken.enabled=false 时不注册桥接处理器，原生 sa-token.* 保持生效")
    void testDisabledAtengSaTokenLeavesNativeSaTokenConfigUntouched() {
        saBeanContextRunner()
                .withPropertyValues(
                        "ateng.boot.satoken.enabled=false",
                        "ateng.boot.satoken.token.timeout=1h"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(AtengSaTokenAutoConfiguration.class);
                    assertThat(context).doesNotHaveBean("saTokenConfigBeanPostProcessor");
                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config.getTimeout()).isEqualTo(2592000L);
                    assertThat(config.getActiveTimeout()).isEqualTo(-1L);
                });
    }

    @Test
    @DisplayName("Issue #1176: 未加载 SaBeanRegister 时仅配 sa-token.* 仍可通过 Binder 正确生效且不被默认 SaTokenConfig 污染")
    void testExplicitSaTokenPropertiesWithoutSaBeanRegister() {
        contextRunner
                .withPropertyValues(
                        "sa-token.timeout=7200",
                        "sa-token.active-timeout=0",
                        "sa-token.is-share=false"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenConfig config = SaManager.getConfig();
                    assertThat(config.getTimeout()).isEqualTo(7200L);
                    assertThat(config.getActiveTimeout()).isEqualTo(-1L);
                    assertThat(config.getIsShare()).isFalse();

                    SaTokenProperties.TokenProperties tokenProps = context.getBean(SaTokenProperties.class).getToken();
                    assertThat(tokenProps.getTimeout()).isEqualTo(Duration.ofSeconds(7200));
                    assertThat(tokenProps.getActiveTimeout()).isEqualTo(Duration.ofSeconds(-1));
                    assertThat(tokenProps.isShare()).isFalse();
                });
    }

    @Test
    @DisplayName("Issue #1176: 业务侧为特定 StpLogic 注册独立非主 SaTokenConfig Bean 时不被全局桥接覆写")
    void testSecondarySaTokenConfigBeanNotMutatedByGlobalBridge() {
        saBeanContextRunner()
                .withUserConfiguration(SecondarySaTokenConfigHolder.class)
                .withPropertyValues("ateng.boot.satoken.token.timeout=24h")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(SaManager.getConfig().getTimeout()).isEqualTo(86400L);
                    SaTokenConfig secondary = context.getBean("adminSaTokenConfig", SaTokenConfig.class);
                    assertThat(secondary.getTimeout()).isEqualTo(600L);
                    assertThat(secondary.getActiveTimeout()).isEqualTo(120L);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class SecondarySaTokenConfigHolder {

        @Bean
        @Primary
        SaTokenConfig customPrimarySaTokenConfig() {
            return new SaTokenConfig();
        }

        @Bean("adminSaTokenConfig")
        SaTokenConfig adminSaTokenConfig() {
            return new SaTokenConfig().setTimeout(600L).setActiveTimeout(120L);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class EarlyAtengBeanConsumerConfig {

        @Bean
        static org.springframework.beans.factory.config.BeanPostProcessor forceEarlyAtengAutoConfigInit(
                org.springframework.beans.factory.ObjectProvider<SaTokenExceptionHandler> handlerProvider) {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                private boolean triggered;

                @Override
                public Object postProcessBeforeInitialization(Object bean, String beanName) {
                    if (!triggered) {
                        triggered = true;
                        handlerProvider.getIfAvailable();
                    }
                    return bean;
                }
            };
        }
    }

    @Test
    @DisplayName("验证 exception-handler.exclude-paths 绑定、自定义 SPI 装配及 WebMVC 异常解析器自动挂载")
    void testExceptionHandlerExcludePathsBindingAndAutoConfiguration() {
        SaTokenProperties defaults = new SaTokenProperties();
        assertThat(defaults.getExceptionHandler()).isNotNull();
        assertThat(defaults.getExceptionHandler().getExcludePaths()).isNotNull().isEmpty();

        contextRunner
                .withPropertyValues(
                        "ateng.boot.satoken.exception-handler.exclude-paths[0]=/oauth2/**",
                        "ateng.boot.satoken.exception-handler.exclude-paths[1]=/protocol/**",
                        "ateng.boot.satoken.interceptor.enabled=false"
                )
                .withBean(SaTokenExceptionExclusionMatcher.class, () ->
                        (request, exception) -> request != null && "rfc6749".equals(request.getHeader("X-Protocol-Mode")))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SaTokenProperties props = context.getBean(SaTokenProperties.class);
                    assertThat(props.getExceptionHandler().getExcludePaths())
                            .containsExactly("/oauth2/**", "/protocol/**");

                    SaTokenExceptionHandler handler = context.getBean(SaTokenExceptionHandler.class);
                    assertThat(handler.hasExclusionRules()).isTrue();
                    assertThat(handler.shouldExclude(new MockHttpServletRequest("GET", "/oauth2/token"), null)).isTrue();
                    assertThat(handler.shouldExclude(new MockHttpServletRequest("POST", "/protocol/revoke"), null)).isTrue();

                    MockHttpServletRequest spiRequest = new MockHttpServletRequest("GET", "/custom/oidc/jwks");
                    spiRequest.addHeader("X-Protocol-Mode", "rfc6749");
                    assertThat(handler.shouldExclude(spiRequest, null)).isTrue();
                    assertThat(handler.shouldExclude(new MockHttpServletRequest("GET", "/api/admin/users"), null)).isFalse();

                    assertThat(context).hasBean("saTokenExceptionHandlerWebMvcConfigurer");
                    WebMvcConfigurer webMvcConfigurer = context.getBean(
                            "saTokenExceptionHandlerWebMvcConfigurer",
                            WebMvcConfigurer.class
                    );
                    List<HandlerExceptionResolver> resolvers = new ArrayList<>();
                    resolvers.add(new ExceptionHandlerExceptionResolver());
                    webMvcConfigurer.extendHandlerExceptionResolvers(resolvers);
                    webMvcConfigurer.extendHandlerExceptionResolvers(resolvers);
                    assertThat(resolvers).hasSize(2);
                    assertThat(resolvers.get(1)).isInstanceOf(SaTokenExcludedExceptionResolver.class);
                });
    }
}
