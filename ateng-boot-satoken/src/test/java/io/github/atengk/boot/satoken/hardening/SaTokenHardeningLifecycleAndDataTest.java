package io.github.atengk.boot.satoken.hardening;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.exception.ApiDisabledException;
import cn.dev33.satoken.exception.DisableServiceException;
import cn.dev33.satoken.exception.FirewallCheckException;
import cn.dev33.satoken.exception.NotHttpBasicAuthException;
import cn.dev33.satoken.exception.NotHttpDigestAuthException;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.exception.NotRoleException;
import cn.dev33.satoken.exception.TotpAuthException;
import cn.dev33.satoken.listener.SaTokenEventCenter;
import cn.dev33.satoken.listener.SaTokenListener;
import cn.dev33.satoken.listener.SaTokenListenerForSimple;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.parameter.SaLogoutParameter;
import cn.dev33.satoken.stp.parameter.enums.SaLogoutMode;
import cn.dev33.satoken.stp.parameter.enums.SaLogoutRange;
import cn.dev33.satoken.stp.parameter.enums.SaReplacedRange;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForHttpMethod;
import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration;
import io.github.atengk.boot.satoken.autoconfigure.SaTokenMetricsConfiguration;
import io.github.atengk.boot.satoken.cache.CachedStpInterface;
import io.github.atengk.boot.satoken.cache.PermissionCacheService;
import io.github.atengk.boot.satoken.cache.UserRolePermissionLoader;
import io.github.atengk.boot.satoken.cluster.broadcaster.SaTokenClusterBroadcaster;
import io.github.atengk.boot.satoken.cluster.listener.SaTokenClusterSyncListener;
import io.github.atengk.boot.satoken.context.SaTokenAsyncContextSnapshotProvider;
import io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder;
import io.github.atengk.boot.satoken.dao.SaTokenRedisDao;
import io.github.atengk.boot.satoken.defense.LoginFailureLockService;
import io.github.atengk.boot.satoken.event.SaBeforeKickoutEvent;
import io.github.atengk.boot.satoken.event.SaBeforeLogoutEvent;
import io.github.atengk.boot.satoken.event.SaBeforeReplacedEvent;
import io.github.atengk.boot.satoken.event.SaLoginEvent;
import io.github.atengk.boot.satoken.event.SaRenewTimeoutEvent;
import io.github.atengk.boot.satoken.event.SaTokenEventPublisher;
import io.github.atengk.boot.satoken.handler.SaTokenExceptionHandler;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.openapi.SaTokenOpenApiCustomizer;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.provider.SaTokenCurrentTenantProvider;
import io.github.atengk.boot.satoken.provider.SaTokenCurrentUserProvider;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Sa-Token 配置 Fail-Fast、静态门面生命周期对称清理、异常细分脱敏、指标、异步透传、单飞缓存与 1.46.0 API 加固测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("Sa-Token 生命周期、配置、异常、指标与缓存存储加固测试")
class SaTokenHardeningLifecycleAndDataTest {

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
        SaTokenRouteContextHolder.clear();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("1. SaTokenProperties Validator 启动期 Fail-Fast 阻断非法阈值、负 TTL 与 CRLF 注入")
    void testPropertiesValidatorFailFast() {
        SaTokenProperties props = new SaTokenProperties();
        props.getToken().setTimeout(Duration.ofSeconds(-5));
        props.getToken().setMaxLoginCount(0);
        props.getToken().setTokenName("bad\r\nheader");
        props.getToken().getCookie().setSameSite("InvalidSite");
        props.getToken().getCookie().getExtraAttrs().put("Partitioned", "true\r\nSet-Cookie: evil=1");
        props.getSameToken().setHeaderName("X-Bad\nName");
        props.getPermissionCache().setEmptyTtl(Duration.ofSeconds(-1));
        props.getOnlineSession().setMaxScanLimit(0);
        props.getChallengeToken().setMaxLocalEntries(0);

        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(props, "saTokenProperties");
        props.validate(props, errors);

        assertThat(errors.hasFieldErrors("token.timeout")).isTrue();
        assertThat(errors.hasFieldErrors("token.maxLoginCount")).isTrue();
        assertThat(errors.hasFieldErrors("token.tokenName")).isTrue();
        assertThat(errors.hasFieldErrors("token.cookie.sameSite")).isTrue();
        assertThat(errors.hasFieldErrors("token.cookie.extraAttrs")).isTrue();
        assertThat(errors.hasFieldErrors("sameToken.headerName")).isTrue();
        assertThat(errors.hasFieldErrors("permissionCache.emptyTtl")).isTrue();
        assertThat(errors.hasFieldErrors("onlineSession.maxScanLimit")).isTrue();
        assertThat(errors.hasFieldErrors("challengeToken.maxLocalEntries")).isTrue();

        // 默认基线配置与 kebab-case 枚举值零错误
        SaTokenProperties valid = new SaTokenProperties();
        valid.getToken().setReplacedRange("all-device-type");
        valid.getToken().setReplacedLoginExitMode("old-device");
        BeanPropertyBindingResult cleanErrors = new BeanPropertyBindingResult(valid, "saTokenProperties");
        valid.validate(valid, cleanErrors);
        assertThat(cleanErrors.hasErrors()).isFalse();
    }

    @Test
    @DisplayName("2. 全量 Token/Cookie 桥接、防火墙禁用 TRACE/CONNECT、自定义 SaTokenListener 共存与容器销毁零残留")
    void testAutoConfigBridgingListenerCoexistenceAndLifecycleCleanup() {
        int listenersBefore = SaTokenEventCenter.getListenerList().size();

        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        SaTokenMetricsConfiguration.class,
                        AtengSaTokenAutoConfiguration.class
                ))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean("customListener", SaTokenListener.class, SaTokenListenerForSimple::new)
                .withPropertyValues(
                        "ateng.boot.satoken.token.token-name=Authorization",
                        "ateng.boot.satoken.token.token-prefix=Bearer",
                        "ateng.boot.satoken.token.replaced-range=ALL_DEVICE_TYPE",
                        "ateng.boot.satoken.token.overflow-logout-mode=KICKOUT",
                        "ateng.boot.satoken.token.logout-range=ACCOUNT",
                        "ateng.boot.satoken.token.cookie.secure=true",
                        "ateng.boot.satoken.token.cookie.same-site=Strict"
                );

        runner.run(context -> {
            assertThat(context).hasNotFailed();
            // 1. 业务自定义 SaTokenListener 与内置 SaTokenEventPublisher 共存不互斥
            assertThat(context).hasSingleBean(SaTokenEventPublisher.class);
            assertThat(context.getBeansOfType(SaTokenListener.class)).hasSize(2);

            // 2. Token 与 Cookie 安全基线全量桥接生效
            SaTokenConfig cfg = SaManager.getConfig();
            assertThat(cfg.getTokenName()).isEqualTo("Authorization");
            assertThat(cfg.getTokenPrefix()).isEqualTo("Bearer");
            assertThat(cfg.getIsReadBody()).isFalse();
            assertThat(cfg.getReplacedRange()).isEqualTo(SaReplacedRange.ALL_DEVICE_TYPE);
            assertThat(cfg.getOverflowLogoutMode()).isEqualTo(SaLogoutMode.KICKOUT);
            assertThat(cfg.getLogoutRange()).isEqualTo(SaLogoutRange.ACCOUNT);
            assertThat(cfg.getCookie().getHttpOnly()).isTrue();
            assertThat(cfg.getCookie().getSecure()).isTrue();
            assertThat(cfg.getCookie().getSameSite()).isEqualTo("Strict");

            // 3. 防火墙默认已剔除 TRACE 与 CONNECT
            assertThat(SaFirewallCheckHookForHttpMethod.instance.allowMethods)
                    .doesNotContain("TRACE", "CONNECT")
                    .contains("GET", "POST");

            // 4. 低基数 Micrometer 指标记录器已装配并可上报
            SaTokenMetricsRecorder recorder = context.getBean(SaTokenMetricsRecorder.class);
            recorder.recordAuthEvent("admin", "login");
            recorder.recordRejection("not_login");
            MeterRegistry registry = context.getBean(MeterRegistry.class);
            assertThat(registry.counter(
                    io.github.atengk.boot.satoken.metrics.SaTokenMetrics.AUTH_EVENTS_METRIC,
                    "login_type", "admin", "event", "login").count())
                    .isEqualTo(1.0);
            assertThat(registry.counter(
                    io.github.atengk.boot.satoken.metrics.SaTokenMetrics.AUTH_REJECTIONS_METRIC,
                    "reason", "not_login").count())
                    .isEqualTo(1.0);

            // 模拟 SaBeanInject 将 publisher 注册到 SaTokenEventCenter，验证容器关闭时对称摘除
            SaTokenEventPublisher publisher = context.getBean(SaTokenEventPublisher.class);
            SaTokenEventCenter.registerListener(publisher);
            assertThat(SaTokenEventCenter.hasListener(publisher)).isTrue();
        });

        // 容器关闭后：监听器已精确摘除、指标 Holder 已复位、ContextProvider 已清空
        assertThat(SaTokenEventCenter.getListenerList().size()).isEqualTo(listenersBefore);
        assertThat(SaTokenMetricsRecorder.Holder.get()).isSameAs(SaTokenMetricsRecorder.NOOP);
        assertThat(UserContextHolder.getUserProvider()).isNull();
        assertThat(TenantContextHolder.getTenantProvider()).isNull();
    }

    @Test
    @DisplayName("3. SaTokenOpenApiCustomizer: Authorization + Bearer 自动生成标准 HTTP Bearer Scheme")
    void testOpenApiBearerScheme() {
        SaTokenProperties props = new SaTokenProperties();
        props.getToken().setTokenName("Authorization");
        props.getToken().setTokenPrefix("Bearer");
        SaTokenOpenApiCustomizer customizer = new SaTokenOpenApiCustomizer(props);

        OpenAPI openApi = new OpenAPI();
        customizer.customise(openApi);

        SecurityScheme scheme = openApi.getComponents().getSecuritySchemes().get("Authorization");
        assertThat(scheme).isNotNull();
        assertThat(scheme.getType()).isEqualTo(SecurityScheme.Type.HTTP);
        assertThat(scheme.getScheme()).isEqualTo("bearer");
    }

    @Test
    @DisplayName("4. SaTokenExceptionHandler: 1.46.0 全量细分异常、封禁秒数/永久修复、maskAuthDetail、useHttpStatus 与日志零明文")
    void testExceptionHandlerFullCoverageMaskingAndHttpStatus() {
        SaTokenProperties props = new SaTokenProperties();
        props.getExceptionHandler().setMaskAuthDetail(true);
        props.getExceptionHandler().setUseHttpStatus(true);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SaTokenMetricsRecorder metrics = new io.github.atengk.boot.satoken.metrics.SaTokenMetrics(registry);
        SaTokenExceptionHandler handler = new SaTokenExceptionHandler(props, List.of(), new MockEnvironment(), metrics);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/secure");
        MockHttpServletResponse res = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, res));

        // 4.1 DisableServiceException: 剩余秒数与永久封禁 (-1)
        Result<Void> tempDisable = handler.handleDisableServiceException(
                new DisableServiceException("login", "u1", "login", 1, 1, 120L));
        assertThat(tempDisable.getCode()).isEqualTo(403);
        assertThat(tempDisable.getMsg()).contains("120 秒");
        assertThat(res.getStatus()).isEqualTo(403);

        Result<Void> permDisable = handler.handleDisableServiceException(
                new DisableServiceException("login", "u1", "login", 1, 1, -1L));
        assertThat(permDisable.getMsg()).contains("永久封禁");

        // 4.2 TOKEN_FREEZE 细分提示
        MockHttpServletResponse freezeHttpRes = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, freezeHttpRes));
        Result<Void> freezeRes = handler.handleNotLoginException(
                NotLoginException.newInstance("login", NotLoginException.TOKEN_FREEZE, "token freeze: secret-raw-token", "secret-raw-token"));
        assertThat(freezeRes.getCode()).isEqualTo(401);
        assertThat(freezeRes.getMsg()).contains("冻结");
        assertThat(freezeRes.getMsg()).doesNotContain("secret-raw-token");
        assertThat(freezeHttpRes.getStatus()).isEqualTo(401);

        // 4.3 maskAuthDetail=true 隐藏内部角色码与权限码
        Result<Void> roleRes = handler.handleNotRoleException(new NotRoleException("finance_super_secret", "login"));
        assertThat(roleRes.getMsg()).doesNotContain("finance_super_secret");
        Result<Void> permRes = handler.handleNotPermissionException(new NotPermissionException("sys:secret:export", "login"));
        assertThat(permRes.getMsg()).doesNotContain("sys:secret:export");

        // 4.4 HTTP Basic / Digest 返回 WWW-Authenticate 挑战头
        MockHttpServletResponse basicRes = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, basicRes));
        Result<Void> basicResult = handler.handleNotHttpBasicAuthException(new NotHttpBasicAuthException());
        assertThat(basicResult.getCode()).isEqualTo(401);
        assertThat(basicRes.getHeader("WWW-Authenticate")).contains("Basic");

        MockHttpServletResponse digestRes = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, digestRes));
        Result<Void> digestResult = handler.handleNotHttpDigestAuthException(new NotHttpDigestAuthException());
        assertThat(digestResult.getCode()).isEqualTo(401);
        assertThat(digestRes.getHeader("WWW-Authenticate")).contains("Digest");

        // 4.5 Totp / ApiDisabled / FirewallCheck
        assertThat(handler.handleTotpAuthException(new TotpAuthException()).getCode()).isEqualTo(401);
        assertThat(handler.handleApiDisabledException(new ApiDisabledException("disabled")).getCode()).isEqualTo(403);
        assertThat(handler.handleFirewallCheckException(new FirewallCheckException("bad host")).getCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("5. SaTokenEventPublisher: doRenewTimeout 参数顺序修正、Before 钩子发布与监听器异常隔离")
    void testEventPublisherRenewOrderBeforeHooksAndIsolation() {
        List<ApplicationEvent> captured = new ArrayList<>();
        ApplicationEventPublisher faultyThenCapture = event -> {
            captured.add((ApplicationEvent) event);
            if (event instanceof SaBeforeLogoutEvent) {
                throw new IllegalStateException("下游监听器故障");
            }
        };

        SaTokenEventPublisher publisher = new SaTokenEventPublisher(faultyThenCapture);
        publisher.doRenewTimeout("admin", "u-100", "tok-secret-999999", 7200L);
        publisher.doBeforeLogout("admin", "u-100", "tok-secret-999999", new SaLogoutParameter());
        publisher.doBeforeKickout("admin", "u-100", "tok-secret-999999", new SaLogoutParameter());
        publisher.doBeforeReplaced("admin", "u-100", "tok-secret-999999", new SaLogoutParameter());

        assertThat(captured).hasSize(4);
        SaRenewTimeoutEvent renew = (SaRenewTimeoutEvent) captured.get(0);
        assertThat(renew.getLoginType()).isEqualTo("admin");
        assertThat(renew.getLoginId()).isEqualTo("u-100");
        assertThat(renew.getTokenValue()).isEqualTo("tok-secret-999999");
        assertThat(renew.getTimeout()).isEqualTo(7200L);
        assertThat(captured.get(1)).isInstanceOf(SaBeforeLogoutEvent.class);
        assertThat(captured.get(2)).isInstanceOf(SaBeforeKickoutEvent.class);
        assertThat(captured.get(3)).isInstanceOf(SaBeforeReplacedEvent.class);
    }

    @Test
    @DisplayName("6. AsyncContext 透传 SaTokenRouteContextHolder 与 RunAs + Web 请求内 RunAs/switchTo 同步覆盖 UserContextHolder")
    void testAsyncContextPropagationAndRunAsUserContextSync() throws Exception {
        SaTokenAsyncContextSnapshotProvider provider = new SaTokenAsyncContextSnapshotProvider();
        AsyncContext.registerSnapshotProvider(provider);
        UserContextHolder.setUserProvider(new SaTokenCurrentUserProvider());
        TenantContextHolder.setTenantProvider(new SaTokenCurrentTenantProvider());
        try {
            // 模拟 Web 拦截器显式压入真实操作人 "real-admin"
            UserContextHolder.set("real-admin");
            SaTokenRouteContextHolder.set("admin");

            AtomicReference<String> workerRoute = new AtomicReference<>();
            AtomicReference<String> workerUser = new AtomicReference<>();
            AtomicReference<String> workerOriginal = new AtomicReference<>();

            LoginHelper.runAs("target-customer-88", () -> {
                // Web 显式栈下，UserContextHolder.get() 立即感知 RunAs 目标用户而非被 real-admin 遮蔽
                assertThat(UserContextHolder.get()).isEqualTo("target-customer-88");
                assertThat(UserContextHolder.isRunAs()).isTrue();
                assertThat(UserContextHolder.getOriginalUserId()).isEqualTo("real-admin");

                // 异步线程池任务自动继承 routeLoginType 与 RunAs 双维身份
                Runnable wrapped = AsyncContext.wrap(() -> {
                    workerRoute.set(SaTokenRouteContextHolder.get());
                    workerUser.set(UserContextHolder.get());
                    workerOriginal.set(LoginHelper.getOriginalUserId());
                });
                ExecutorService pool = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                        new LinkedBlockingQueue<>(), new NamedThreadFactory("satoken-async-test-"));
                try {
                    pool.submit(wrapped).get(5, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                } finally {
                    pool.shutdownNow();
                }
            });

            // 退出 RunAs 后，外层 Web 显式用户精确还原
            assertThat(UserContextHolder.get()).isEqualTo("real-admin");
            assertThat(LoginHelper.isRunAs()).isFalse();
            assertThat(workerRoute.get()).isEqualTo("admin");
            assertThat(workerUser.get()).isEqualTo("target-customer-88");
            assertThat(workerOriginal.get()).isEqualTo("real-admin");
        } finally {
            AsyncContext.unregisterSnapshotProvider(provider);
            UserContextHolder.setUserProvider(null);
            TenantContextHolder.setTenantProvider(null);
        }
    }

    @Test
    @DisplayName("7. LoginHelper 1.46.0 全量增强: 通配符权限、单租户含下划线不误拆、阶梯/永久封禁与 SaLoginEvent 可见 LoginUser")
    void testLoginHelperEnhancementsAnd146Apis() {
        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            stpMock.when(StpUtil::isLogin).thenReturn(true);
            stpMock.when(StpUtil::getPermissionList).thenReturn(List.of("user:*", "order:view"));
            stpMock.when(StpUtil::getRoleList).thenReturn(List.of("ops_*"));

            // 通配符权限与角色匹配
            assertThat(LoginHelper.hasPermission("user:delete")).isTrue();
            assertThat(LoginHelper.hasPermission("finance:pay")).isFalse();
            assertThat(LoginHelper.hasRole("ops_deploy")).isTrue();

            // 单租户 userId 含下划线时，getTenantId() 返回 null 不误拆为租户前缀
            cn.dev33.satoken.session.SaSession plainSession = mock(cn.dev33.satoken.session.SaSession.class);
            when(plainSession.get(io.github.atengk.boot.satoken.constant.SaTokenConstant.LOGIN_USER_KEY))
                    .thenReturn(LoginUser.builder().userId("user_1001").tenantId(null).build());
            stpMock.when(() -> StpUtil.getSession(false)).thenReturn(plainSession);
            stpMock.when(StpUtil::getLoginIdDefaultNull).thenReturn("user_1001");
            assertThat(LoginHelper.getTenantId()).isNull();
            assertThat(LoginHelper.getRealUserId()).isEqualTo("user_1001");

            // 阶梯封禁、永久封禁与非法 level 卫语句
            LoginHelper.disablePermanently("u-bad");
            stpMock.verify(() -> StpUtil.disable("u-bad", -1L));
            LoginHelper.disableLevel("u-bad", "comment", 2, Duration.ofMinutes(10));
            stpMock.verify(() -> StpUtil.disableLevel("u-bad", "comment", 2, 600L));
            assertThatThrownBy(() -> LoginHelper.disableLevel("u-bad", 0, Duration.ofMinutes(1)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> LoginHelper.disable("u-bad", Duration.ZERO))
                    .isInstanceOf(IllegalArgumentException.class);

            // 活跃超时与安全认证剩余时间
            LoginHelper.updateLastActiveToNow();
            stpMock.verify(StpUtil::updateLastActiveToNow);
            stpMock.when(StpUtil::getSafeTime).thenReturn(90L);
            assertThat(LoginHelper.getSafeTime()).isEqualTo(90L);

            // 登录期间 SaLoginEvent 可直接通过 LoginHelper.getLoginUser() 读取完整主体
            AtomicReference<LoginUser> seenDuringEvent = new AtomicReference<>();
            cn.dev33.satoken.session.SaSession loginSession = mock(cn.dev33.satoken.session.SaSession.class);
            stpMock.when(() -> StpUtil.getSession(false)).thenReturn(loginSession);
            stpMock.when(StpUtil::getSession).thenReturn(loginSession);
            when(loginSession.get(io.github.atengk.boot.satoken.constant.SaTokenConstant.LOGIN_USER_KEY)).thenReturn(null);
            stpMock.when(() -> StpUtil.login(eq("t1_u77"), any(cn.dev33.satoken.stp.parameter.SaLoginParameter.class))).thenAnswer(inv -> {
                seenDuringEvent.set(LoginHelper.getLoginUser());
                return null;
            });
            LoginHelper.login(LoginUser.builder().tenantId("t1").userId("u77").userName("Alice").build());
            assertThat(seenDuringEvent.get()).isNotNull();
            assertThat(seenDuringEvent.get().getUserName()).isEqualTo("Alice");
        }
    }

    @Test
    @DisplayName("8. CachedStpInterface: 30 线程 Single-Flight 单飞防击穿、empty-ttl=0 不写永久哨兵与 isDisabled DB 回源")
    void testCachedStpInterfaceSingleFlightEmptyTtlZeroAndDbDisabled() throws Exception {
        AtomicInteger dbLoadCount = new AtomicInteger();
        UserRolePermissionLoader slowLoader = new UserRolePermissionLoader() {
            @Override
            public List<String> loadRolesByUserId(String userId) {
                dbLoadCount.incrementAndGet();
                try {
                    Thread.sleep(40L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return "empty-u".equals(userId) ? List.of() : List.of("editor");
            }

            @Override
            public List<String> loadPermissionsByRole(String roleCode) {
                return List.of("doc:edit");
            }

            @Override
            public boolean isDisabled(String userId, String service, String loginType, String tenantId) {
                return "banned-u".equals(userId) && "login".equals(service);
            }
        };

        PermissionCacheService cacheService = new PermissionCacheService();
        SaTokenProperties props = new SaTokenProperties();
        props.getPermissionCache().setTimeout(Duration.ofSeconds(120));
        props.getPermissionCache().setEmptyTtl(Duration.ZERO);
        CachedStpInterface stpInterface = new CachedStpInterface(slowLoader, cacheService, props);

        // 1. 30 线程并发冷启动加载同一用户角色 -> Single-Flight 合并为仅 1 次 DB 回源
        int threads = 30;
        ExecutorService pool = new ThreadPoolExecutor(threads, threads, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), new NamedThreadFactory("sf-perm-test-"));
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<List<String>>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return stpInterface.getRoleList("hot-u", "login");
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            for (Future<List<String>> f : futures) {
                assertThat(f.get(5, TimeUnit.SECONDS)).containsExactly("editor");
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(dbLoadCount.get()).isEqualTo(1);

        // 2. empty-ttl = 0s 时严禁向缓存写入永久 __EMPTY__ 哨兵键
        assertThat(stpInterface.getRoleList("empty-u", "login")).isEmpty();
        assertThat(cacheService.get(PermissionCacheService.USER_ROLES_PREFIX + "empty-u")).isNull();

        // 3. Sa-Token 1.46.0 StpInterface.isDisabled DB 回源适配
        var disabledInfo = stpInterface.isDisabled("banned-u", "login", "login");
        assertThat(disabledInfo.isDisable).isTrue();
        assertThat(disabledInfo.disableLevel).isEqualTo(1);
        assertThat(disabledInfo.disableTime).isEqualTo(120L);
        assertThat(stpInterface.isDisabled("normal-u", "login", "login").isDisable).isFalse();
    }

    @Test
    @DisplayName("9. SaTokenRedisDao: update 缺失键零额外 RTT + 低版本 KEEPTTL 毫秒降级 + Glob 转义 + Cluster 分片 SCAN 上限")
    void testRedisDaoUpdateFallbackGlobEscapeAndClusterScan() {
        // 1. Glob 元字符转义
        assertThat(SaTokenRedisDao.escapeRedisGlob("a*b?c[0]\\d")).isEqualTo("a\\*b\\?c\\[0\\]\\\\d");

        // 2. update: 键不存在返回 false 时不触发多余 getExpire RTT
        StringRedisTemplate normalRedis = mock(StringRedisTemplate.class);
        when(normalRedis.execute(any(RedisCallback.class))).thenReturn(Boolean.FALSE);
        SaTokenRedisDao normalDao = new SaTokenRedisDao(normalRedis);
        normalDao.update("missing-key", "v");
        verify(normalRedis, never()).getExpire(any(), any());

        // 3. update: Redis < 6.0 KEEPTTL syntax error 时自动切换毫秒级 PTTL + PSETEX 降级
        StringRedisTemplate legacyRedis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(legacyRedis.opsForValue()).thenReturn(valueOps);
        when(legacyRedis.execute(any(RedisCallback.class)))
                .thenThrow(new RuntimeException("ERR syntax error near KEEPTTL"));
        when(legacyRedis.getExpire("k1", TimeUnit.MILLISECONDS)).thenReturn(4500L);

        SaTokenRedisDao legacyDao = new SaTokenRedisDao(legacyRedis);
        legacyDao.update("k1", "val1");
        verify(valueOps).set("k1", "val1", 4500L, TimeUnit.MILLISECONDS);
        // 第二次直接走降级分支，不再重复触发 KEEPTTL 报错
        legacyDao.update("k1", "val2");
        verify(legacyRedis, times(1)).execute(any(RedisCallback.class));
        verify(valueOps).set("k1", "val2", 4500L, TimeUnit.MILLISECONDS);

        // 4. Cluster 多主节点 SCAN + maxScanKeys 上限截断
        StringRedisTemplate clusterRedis = mock(StringRedisTemplate.class);
        when(clusterRedis.getStringSerializer()).thenReturn(StringRedisSerializer.UTF_8);
        when(clusterRedis.execute(any(RedisCallback.class))).thenAnswer(inv -> {
            RedisCallback<?> cb = inv.getArgument(0);
            RedisClusterConnection clusterConn = mock(RedisClusterConnection.class);
            RedisClusterNode master1 = mock(RedisClusterNode.class);
            when(master1.isMaster()).thenReturn(true);
            RedisClusterNode replica = mock(RedisClusterNode.class);
            when(replica.isMaster()).thenReturn(false);
            RedisClusterNode master2 = mock(RedisClusterNode.class);
            when(master2.isMaster()).thenReturn(true);
            when(clusterConn.clusterGetNodes()).thenReturn(List.of(master1, replica, master2));

            @SuppressWarnings("unchecked")
            Cursor<byte[]> c1 = mock(Cursor.class);
            when(c1.hasNext()).thenReturn(true, true, false);
            when(c1.next()).thenReturn("p:k1".getBytes(StandardCharsets.UTF_8), "p:k2".getBytes(StandardCharsets.UTF_8));
            @SuppressWarnings("unchecked")
            Cursor<byte[]> c2 = mock(Cursor.class);
            when(c2.hasNext()).thenReturn(true, false);
            when(c2.next()).thenReturn("p:k3".getBytes(StandardCharsets.UTF_8));

            when(clusterConn.scan(eq(master1), any(ScanOptions.class))).thenReturn(c1);
            when(clusterConn.scan(eq(master2), any(ScanOptions.class))).thenReturn(c2);
            return cb.doInRedis(clusterConn);
        });

        SaTokenRedisDao cappedDao = new SaTokenRedisDao(clusterRedis, 2);
        List<String> keys = cappedDao.searchData("p:", "", 0, 10, true);
        assertThat(keys).hasSize(2);
    }

    @Test
    @DisplayName("10. LoginFailureLockService 对称 unlockAccount/unlockAll + Cluster 频道前缀与踢人前置租户捕获及本机清理")
    void testDefenseSymmetricUnlockAndClusterPrefixAndPreKickoutTenant() {
        // 1. LoginFailureLockService 对称 unlockAccount 与 unlockAll
        SaTokenProperties props = new SaTokenProperties();
        props.getLoginDefense().setEnabled(true);
        props.getLoginDefense().setMaxRetryCount(2);
        props.getLoginDefense().setIpMaxRetryCount(2);
        LoginFailureLockService defense = new LoginFailureLockService(null, props);

        String acct = "sym_unlock_acct";
        String ip = "198.51.100.55";
        try {
            defense.recordFailure(acct, ip);
            defense.recordFailure(acct, ip);
            assertThat(defense.isLocked(acct)).isTrue();
            assertThat(defense.isIpLocked(ip)).isTrue();

            defense.unlockAll(acct, ip);
            assertThat(defense.isLocked(acct)).isFalse();
            assertThat(defense.isIpLocked(ip)).isFalse();
            assertThat(defense.getFailureCount(acct)).isZero();
        } finally {
            defense.unlockAll(acct, ip);
            defense.clearLocalMemory();
        }

        // 2. SaTokenClusterBroadcaster apply-key-prefix 频道隔离
        props.getClusterSync().setApplyKeyPrefix(true);
        MockEnvironment env = new MockEnvironment().withProperty("ateng.boot.redis.key-prefix", "prod-env");
        assertThat(SaTokenClusterBroadcaster.resolveEffectiveChannel(props, env))
                .isEqualTo("prod-env:ateng:satoken:cluster-sync");

        // 3. SaTokenClusterSyncListener 前置钩子捕获跨租户踢人租户并清理发起节点自身本地缓存
        @SuppressWarnings("unchecked")
        ObjectProvider<StringRedisTemplate> redisProvider = mock(ObjectProvider.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisProvider.getIfAvailable()).thenReturn(redisTemplate);
        SaTokenClusterBroadcaster broadcaster = new SaTokenClusterBroadcaster("node-origin", redisProvider, props, env, SaTokenMetricsRecorder.NOOP);
        PermissionCacheService cacheService = new PermissionCacheService();
        SaTokenClusterSyncListener syncListener = new SaTokenClusterSyncListener(broadcaster, cacheService);

        String tenantUserKey = PermissionCacheService.buildUserRolesKey("u88", "login", "tenant_X");
        cacheService.set(tenantUserKey, "[\"vip\"]", 300);

        try (MockedStatic<StpUtil> stpMock = mockStatic(StpUtil.class)) {
            cn.dev33.satoken.session.SaSession session = mock(cn.dev33.satoken.session.SaSession.class);
            when(session.get(io.github.atengk.boot.satoken.constant.SaTokenConstant.LOGIN_USER_KEY))
                    .thenReturn(LoginUser.builder().tenantId("tenant_X").userId("u88").build());
            // BeforeKickout 时 Session 仍存活；Kickout 后 Session 已被删除返回 null
            stpMock.when(() -> StpUtil.getSessionByLoginId("tenant_X_u88", false)).thenReturn(session, (cn.dev33.satoken.session.SaSession) null);

            syncListener.onBeforeKickout(new SaBeforeKickoutEvent(this, "login", "tenant_X_u88", "tk-1", new SaLogoutParameter()));
            syncListener.onKickout(new io.github.atengk.boot.satoken.event.SaKickoutEvent(this, "login", "tenant_X_u88", "tk-1"));

            // 发起节点自身本地缓存已被同步精准清理
            assertThat(cacheService.get(tenantUserKey)).isNull();
            // 广播消息精准携带 tenant_X 与剥离后的纯净 u88，并发送到带前缀频道
            verify(redisTemplate).convertAndSend(eq("prod-env:ateng:satoken:cluster-sync"),
                    org.mockito.ArgumentMatchers.argThat((String payload) ->
                            payload.contains("\"tenantId\":\"tenant_X\"") && payload.contains("\"targetKey\":\"u88\"")));
        }
    }
}
