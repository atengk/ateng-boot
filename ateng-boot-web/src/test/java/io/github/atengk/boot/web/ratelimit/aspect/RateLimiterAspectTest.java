package io.github.atengk.boot.web.ratelimit.aspect;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.ratelimit.annotation.LimitType;
import io.github.atengk.boot.web.ratelimit.annotation.RateLimiter;
import io.github.atengk.boot.web.ratelimit.store.InMemoryRateLimiterStore;
import io.github.atengk.boot.web.ratelimit.store.RateLimiterStore;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 限流防刷 AOP 切面单测
 *
 * @author Ateng
 * @since 2026-10-17
 */
@DisplayName("限流防刷 AOP 切面单测")
class RateLimiterAspectTest {

    private InMemoryRateLimiterStore store;
    private RateLimiterAspect aspect;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        store = new InMemoryRateLimiterStore();
        aspect = new RateLimiterAspect(store);
        request = new MockHttpServletRequest("GET", "/api/test");
        response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request, response));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        UserContextHolder.remove();
        TenantContextHolder.clear();
        store.destroy();
    }

    @Test
    @DisplayName("限流切面正常放行与超限拦截 429 及写入 Retry-After 头")
    void shouldBlockAndSetRetryAfterHeader() throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleService.class.getMethod("limitedMethod", String.class);

        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"order123"});
        when(joinPoint.proceed()).thenReturn("success");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());
        when(signature.getName()).thenReturn("limitedMethod");

        RateLimiter rateLimiter = method.getAnnotation(RateLimiter.class);

        // 第 1 次放行
        Object r1 = aspect.around(joinPoint, rateLimiter);
        assertThat(r1).isEqualTo("success");

        // 第 2 次放行（限流 2 次）
        Object r2 = aspect.around(joinPoint, rateLimiter);
        assertThat(r2).isEqualTo("success");

        // 第 3 次拦截抛出 429 异常，并检查 Retry-After 响应头
        assertThatThrownBy(() -> aspect.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("访问过于频繁");

        // 连续令牌桶 2 permits / 60s -> 下一枚令牌精确等待 ~30s（不再盲目硬编码整窗 60s）
        assertThat(response.getHeader("Retry-After")).isEqualTo("30");
    }

    @Test
    @DisplayName("限流切面基于 USER 维度及 SpEL 表达式计算")
    void shouldEvaluateSpelAndUserDimension() throws Throwable {
        UserContextHolder.set("user_999");
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleService.class.getMethod("userSpelMethod", String.class);

        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"paramA"});
        when(joinPoint.proceed()).thenReturn("ok");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getParameterNames()).thenReturn(new String[]{"bizId"});

        RateLimiter rateLimiter = method.getAnnotation(RateLimiter.class);

        // 验证执行通过并复用 expressionCache
        Object result = aspect.around(joinPoint, rateLimiter);
        assertThat(result).isEqualTo("ok");
    }

    @Test
    @DisplayName("限流切面基于 TENANT 维度实现多租户流量隔离与超限熔断")
    void shouldEvaluateTenantDimensionAndIsolate() throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleService.class.getMethod("tenantLimitedMethod", String.class);

        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"DATA_A"});
        when(joinPoint.proceed()).thenReturn("tenant_ok");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());
        when(signature.getName()).thenReturn("tenantLimitedMethod");

        RateLimiter rateLimiter = method.getAnnotation(RateLimiter.class);

        // 1. 租户 1 执行 1 次放行
        TenantContextHolder.setTenantId("tenant_001");
        Object r1 = aspect.around(joinPoint, rateLimiter);
        assertThat(r1).isEqualTo("tenant_ok");

        // 租户 1 执行第 2 次触发超限 429
        assertThatThrownBy(() -> aspect.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("多租户限流已触发");

        // 2. 租户 2 应该不受租户 1 限流影响（流量隔离）
        TenantContextHolder.setTenantId("tenant_002");
        Object r2 = aspect.around(joinPoint, rateLimiter);
        assertThat(r2).isEqualTo("tenant_ok");

        // 租户 2 执行第 2 次也触发超限
        assertThatThrownBy(() -> aspect.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("多租户限流已触发");
    }

    @Test
    @DisplayName("限流切面在未设置租户时自动回退为 default 租户限流")
    void shouldFallbackToDefaultTenantWhenEmpty() throws Throwable {
        TenantContextHolder.clear();
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleService.class.getMethod("tenantLimitedMethod", String.class);

        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"DATA_A"});
        when(joinPoint.proceed()).thenReturn("tenant_ok");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());
        when(signature.getName()).thenReturn("tenantLimitedMethod");

        RateLimiter rateLimiter = method.getAnnotation(RateLimiter.class);

        // 第 1 次放行
        Object r1 = aspect.around(joinPoint, rateLimiter);
        assertThat(r1).isEqualTo("tenant_ok");

        // 第 2 次超限
        assertThatThrownBy(() -> aspect.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("验证切面优先级与 failOpen 容灾降级行为")
    void shouldVerifyOrderAndFailOpen() throws Throwable {
        assertThat(aspect.getOrder()).isEqualTo(RateLimiterAspect.ORDER);
        assertThat(RateLimiterAspect.ORDER).isEqualTo(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 200);

        RateLimiterStore brokenStore = mock(RateLimiterStore.class);
        when(brokenStore.tryAcquire(anyString(), anyLong(), anyLong(), any()))
                .thenThrow(new BusinessException(500, "Redis down"));

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleService.class.getMethod("limitedMethod", String.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"order123"});
        when(joinPoint.proceed()).thenReturn("success");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());
        when(signature.getName()).thenReturn("limitedMethod");
        RateLimiter rateLimiter = method.getAnnotation(RateLimiter.class);

        // 1. failOpen = false (默认) -> 抛出异常
        io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties propsClosed =
                new io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties();
        propsClosed.setFailOpen(false);
        RateLimiterAspect aspectClosed = new RateLimiterAspect(brokenStore, propsClosed);
        assertThatThrownBy(() -> aspectClosed.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Redis down");

        // 2. failOpen = true -> 降级至内存存储放行
        io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties propsOpen =
                new io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties();
        propsOpen.setFailOpen(true);
        RateLimiterAspect aspectOpen = new RateLimiterAspect(brokenStore, propsOpen);
        Object result = aspectOpen.around(joinPoint, rateLimiter);
        assertThat(result).isEqualTo("success");
    }

    @Test
    @DisplayName("IP 维度限流防伪造：直连公网来源伪造 X-Forwarded-For 时始终按真实 RemoteAddr 计入同一限流桶")
    void shouldIgnoreSpoofedForwardedForForIpRateLimit() throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleService.class.getMethod("ipLimitedMethod");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        when(joinPoint.proceed()).thenReturn("ip_ok");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());
        when(signature.getName()).thenReturn("ipLimitedMethod");
        RateLimiter rateLimiter = method.getAnnotation(RateLimiter.class);

        // 第 1 次请求：真实 RemoteAddr 为 203.0.113.77（非授信代理），伪造 X-Forwarded-For: 1.1.1.1
        MockHttpServletRequest req1 = new MockHttpServletRequest("GET", "/api/ip-test");
        req1.setRemoteAddr("203.0.113.77");
        req1.addHeader("X-Forwarded-For", "1.1.1.1");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req1, new MockHttpServletResponse()));
        assertThat(aspect.around(joinPoint, rateLimiter)).isEqualTo("ip_ok");

        // 第 2 次请求：同一攻击者篡改 X-Forwarded-For: 2.2.2.2，仍应命中 203.0.113.77 限流桶并被拦截
        MockHttpServletRequest req2 = new MockHttpServletRequest("GET", "/api/ip-test");
        req2.setRemoteAddr("203.0.113.77");
        req2.addHeader("X-Forwarded-For", "2.2.2.2");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req2, new MockHttpServletResponse()));
        assertThatThrownBy(() -> aspect.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("验证全局 keyPrefix 配置生效及注解显式 prefix 优先级覆盖")
    void shouldRespectGlobalKeyPrefixAndAnnotationOverride() throws Throwable {
        RateLimiterStore spyStore = org.mockito.Mockito.spy(store);
        io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties props =
                new io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties();
        props.setKeyPrefix("gw:rl:");
        RateLimiterAspect customAspect = new RateLimiterAspect(spyStore, props);

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"order123"});
        when(joinPoint.proceed()).thenReturn("success");
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());

        // 1. 注解保持默认 prefix 时，生效全局 keyPrefix ("gw:rl:")
        Method defaultMethod = SampleService.class.getMethod("limitedMethod", String.class);
        when(signature.getMethod()).thenReturn(defaultMethod);
        when(signature.getName()).thenReturn("limitedMethod");
        customAspect.around(joinPoint, defaultMethod.getAnnotation(RateLimiter.class));
        org.mockito.Mockito.verify(spyStore).tryAcquireWithResult(
                org.mockito.ArgumentMatchers.startsWith("gw:rl:default:GET:"),
                anyLong(), anyLong(), any());

        // 2. 注解显式指定自定义 prefix 时，覆盖全局 keyPrefix
        Method customMethod = SampleService.class.getMethod("customPrefixMethod");
        when(signature.getMethod()).thenReturn(customMethod);
        when(signature.getName()).thenReturn("customPrefixMethod");
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        customAspect.around(joinPoint, customMethod.getAnnotation(RateLimiter.class));
        org.mockito.Mockito.verify(spyStore).tryAcquireWithResult(
                org.mockito.ArgumentMatchers.startsWith("custom_rl:default:GET:"),
                anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("includeHeaders=true 放行/阻断均回写 X-RateLimit-Limit 与 X-RateLimit-Remaining；关闭时不输出")
    void shouldWriteRateLimitHeadersWhenEnabledAndOmitWhenDisabled() throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method method = SampleService.class.getMethod("limitedMethod", String.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"hdr-key"});
        when(joinPoint.proceed()).thenReturn("ok");
        when(signature.getMethod()).thenReturn(method);
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());
        when(signature.getName()).thenReturn("limitedMethod");
        RateLimiter rateLimiter = method.getAnnotation(RateLimiter.class);

        // 1. 默认 includeHeaders = true：第 1 次放行剩余 1
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/hdr"), resp1));
        aspect.around(joinPoint, rateLimiter);
        assertThat(resp1.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT)).isEqualTo("2");
        assertThat(resp1.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isEqualTo("1");

        // 第 2 次放行剩余 0
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/hdr"), resp2));
        aspect.around(joinPoint, rateLimiter);
        assertThat(resp2.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT)).isEqualTo("2");
        assertThat(resp2.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isEqualTo("0");

        // 第 3 次 429 阻断：Remaining=0 并同时写出 Retry-After
        MockHttpServletResponse resp3 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/hdr"), resp3));
        assertThatThrownBy(() -> aspect.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class);
        assertThat(resp3.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT)).isEqualTo("2");
        assertThat(resp3.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isEqualTo("0");
        assertThat(resp3.getHeader("Retry-After")).isEqualTo("30");

        // 2. includeHeaders = false：放行和阻断均不输出 X-RateLimit-* 响应头（阻断仅输出 Retry-After）
        io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties disabledProps =
                new io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties();
        disabledProps.setIncludeHeaders(false);
        RateLimiterAspect disabledAspect = new RateLimiterAspect(store, disabledProps);

        MockHttpServletResponse resp4 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/hdr-off"), resp4));
        disabledAspect.around(joinPoint, rateLimiter);
        assertThat(resp4.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT)).isNull();
        assertThat(resp4.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isNull();

        disabledAspect.around(joinPoint, rateLimiter);
        MockHttpServletResponse resp5 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/hdr-off"), resp5));
        assertThatThrownBy(() -> disabledAspect.around(joinPoint, rateLimiter))
                .isInstanceOf(BusinessException.class);
        assertThat(resp5.getHeader("Retry-After")).isEqualTo("30");
        assertThat(resp5.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT)).isNull();
        assertThat(resp5.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isNull();
    }

    @Test
    @DisplayName("failOpen 降级响应头准确查询兜底存储、destroy 确定性清理且剩余探针异常不影响已放行请求")
    void shouldHandleFailOpenHeadersDestroyAndPermitQueryFailureGracefully() throws Throwable {
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method ipMethod = SampleService.class.getMethod("ipLimitedMethod");
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        when(joinPoint.proceed()).thenReturn("ok");
        when(signature.getMethod()).thenReturn(ipMethod);
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());
        when(signature.getName()).thenReturn("ipLimitedMethod");
        RateLimiter singlePermitLimiter = ipMethod.getAnnotation(RateLimiter.class);

        // 1. failOpen=true 时，主存储抛异常 -> 降级至兜底内存存储并正确回写响应头；destroy() 后兜底桶状态清理可再次放行
        RateLimiterStore failingStore = mock(RateLimiterStore.class);
        when(failingStore.tryAcquire(anyString(), anyLong(), anyLong(), any()))
                .thenThrow(new BusinessException(500, "Redis unavailable"));
        io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties failOpenProps =
                new io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties();
        failOpenProps.setFailOpen(true);
        RateLimiterAspect failOpenAspect = new RateLimiterAspect(failingStore, failOpenProps);

        MockHttpServletResponse respOpen1 = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/failover"), respOpen1));
        assertThat(failOpenAspect.around(joinPoint, singlePermitLimiter)).isEqualTo("ok");
        assertThat(respOpen1.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT)).isEqualTo("1");
        assertThat(respOpen1.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isEqualTo("0");

        // 第 2 次应被兜底存储限流
        MockHttpServletResponse respOpenBlocked = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/failover"), respOpenBlocked));
        assertThatThrownBy(() -> failOpenAspect.around(joinPoint, singlePermitLimiter))
                .isInstanceOf(BusinessException.class);
        assertThat(respOpenBlocked.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isEqualTo("0");

        // 触发 destroy() 后兜底存储清理完毕
        failOpenAspect.destroy();
        MockHttpServletResponse respAfterDestroy = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/failover"), respAfterDestroy));
        assertThat(failOpenAspect.around(joinPoint, singlePermitLimiter)).isEqualTo("ok");
        failOpenAspect.destroy();

        // 2. tryAcquire 放行后，getAvailablePermits 异常仅记录告警并保留 Limit 头，绝不中断已获批业务请求
        RateLimiterStore probeFailingStore = mock(RateLimiterStore.class);
        when(probeFailingStore.tryAcquire(anyString(), anyLong(), anyLong(), any())).thenReturn(true);
        when(probeFailingStore.getAvailablePermits(anyString(), anyLong(), anyLong(), any()))
                .thenThrow(new RuntimeException("Read probe timeout"));
        RateLimiterAspect probeFailingAspect = new RateLimiterAspect(probeFailingStore);
        MockHttpServletResponse respProbeErr = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("GET", "/api/probe-err"), respProbeErr));

        assertThat(probeFailingAspect.around(joinPoint, singlePermitLimiter)).isEqualTo("ok");
        assertThat(respProbeErr.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT)).isEqualTo("1");
        assertThat(respProbeErr.getHeader(RateLimiterAspect.HEADER_RATE_LIMIT_REMAINING)).isNull();
    }

    static class SampleService {
        @RateLimiter(count = 2, time = 60, timeUnit = TimeUnit.SECONDS, message = "访问过于频繁，请稍后再试")
        public String limitedMethod(String orderId) {
            return "success";
        }

        @RateLimiter(limitType = LimitType.USER, key = "#bizId", count = 5, time = 10, timeUnit = TimeUnit.SECONDS)
        public String userSpelMethod(String bizId) {
            return "ok";
        }

        @RateLimiter(limitType = LimitType.TENANT, count = 1, time = 60, timeUnit = TimeUnit.SECONDS, message = "多租户限流已触发")
        public String tenantLimitedMethod(String data) {
            return "tenant_ok";
        }

        @RateLimiter(limitType = LimitType.IP, count = 1, time = 60, timeUnit = TimeUnit.SECONDS)
        public String ipLimitedMethod() {
            return "ip_ok";
        }

        @RateLimiter(prefix = "custom_rl:", count = 2, time = 60, timeUnit = TimeUnit.SECONDS)
        public String customPrefixMethod() {
            return "custom_ok";
        }

        @RateLimiter(limitType = LimitType.HEADER, headerName = "X-App-Key", count = 2, time = 60, timeUnit = TimeUnit.SECONDS, message = "应用请求过于频繁")
        public String headerAppKeyMethod() {
            return "header_app_ok";
        }

        @RateLimiter(limitType = LimitType.HEADER, headerName = "X-Tenant-Key", count = 2, time = 60, timeUnit = TimeUnit.SECONDS)
        public String headerTenantKeyMethod() {
            return "header_tenant_ok";
        }

        @RateLimiter(limitType = LimitType.HEADER, count = 2, time = 60, timeUnit = TimeUnit.SECONDS)
        public String headerBlankNameMethod() {
            return "invalid";
        }

        @RateLimiter(key = "#header('X-App-Key') ?: 'anon'", count = 1, time = 60, timeUnit = TimeUnit.SECONDS)
        public String spelHeaderFunctionMethod() {
            return "spel_fn_ok";
        }

        @RateLimiter(key = "#headers['x-app-key']", count = 1, time = 60, timeUnit = TimeUnit.SECONDS)
        public String spelHeadersMapMethod() {
            return "spel_map_ok";
        }

        @RateLimiter(key = "#headers + ':' + #header('X-App-Key')", count = 1, time = 60, timeUnit = TimeUnit.SECONDS)
        public String spelParamShadowMethod(String headers) {
            return "spel_param_ok";
        }
    }

    @Test
    @DisplayName("HEADER 维度按请求头隔离限流，区分不同头名并支持缺失按 IP 兜底与空白 headerName 快速失败")
    void shouldLimitByHeaderWithIsolationIpFallbackAndBlankNameGuard() throws Throwable {
        RateLimiterStore spyStore = org.mockito.Mockito.spy(store);
        RateLimiterAspect spyAspect = new RateLimiterAspect(spyStore);

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        when(joinPoint.proceed()).thenReturn("ok");
        when(signature.getDeclaringTypeName()).thenReturn(SampleService.class.getName());

        Method appKeyMethod = SampleService.class.getMethod("headerAppKeyMethod");
        RateLimiter appKeyAnn = appKeyMethod.getAnnotation(RateLimiter.class);
        when(signature.getMethod()).thenReturn(appKeyMethod);
        when(signature.getName()).thenReturn("headerAppKeyMethod");

        // 1. X-App-Key=app_alpha 连续 2 次放行，第 3 次 429
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/open");
            req.addHeader("X-App-Key", "app_alpha");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req, new MockHttpServletResponse()));
            assertThat(spyAspect.around(joinPoint, appKeyAnn)).isEqualTo("ok");
        }
        MockHttpServletRequest reqAlpha3 = new MockHttpServletRequest("GET", "/api/open");
        reqAlpha3.addHeader("X-App-Key", "app_alpha");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqAlpha3, new MockHttpServletResponse()));
        assertThatThrownBy(() -> spyAspect.around(joinPoint, appKeyAnn))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("应用请求过于频繁");

        // 2. X-App-Key=app_beta 独立桶放行
        MockHttpServletRequest reqBeta = new MockHttpServletRequest("GET", "/api/open");
        reqBeta.addHeader("X-App-Key", "app_beta");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqBeta, new MockHttpServletResponse()));
        assertThat(spyAspect.around(joinPoint, appKeyAnn)).isEqualTo("ok");

        // 3. 不同头名 X-Tenant-Key=app_alpha 不与 X-App-Key=app_alpha 碰撞
        Method tenantKeyMethod = SampleService.class.getMethod("headerTenantKeyMethod");
        when(signature.getMethod()).thenReturn(tenantKeyMethod);
        when(signature.getName()).thenReturn("headerTenantKeyMethod");
        MockHttpServletRequest reqOtherHeader = new MockHttpServletRequest("GET", "/api/open");
        reqOtherHeader.addHeader("X-Tenant-Key", "app_alpha");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(reqOtherHeader, new MockHttpServletResponse()));
        assertThat(spyAspect.around(joinPoint, tenantKeyMethod.getAnnotation(RateLimiter.class))).isEqualTo("ok");

        // 4. 缺失头值回退 anonymous_ip:<clientIp> 且按 IP 隔离
        when(signature.getMethod()).thenReturn(appKeyMethod);
        when(signature.getName()).thenReturn("headerAppKeyMethod");
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest missingReq1 = new MockHttpServletRequest("GET", "/api/open");
            missingReq1.setRemoteAddr("198.51.100.10");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(missingReq1, new MockHttpServletResponse()));
            assertThat(spyAspect.around(joinPoint, appKeyAnn)).isEqualTo("ok");
        }
        MockHttpServletRequest missingReq1Blocked = new MockHttpServletRequest("GET", "/api/open");
        missingReq1Blocked.setRemoteAddr("198.51.100.10");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(missingReq1Blocked, new MockHttpServletResponse()));
        assertThatThrownBy(() -> spyAspect.around(joinPoint, appKeyAnn))
                .isInstanceOf(BusinessException.class);

        MockHttpServletRequest missingReq2 = new MockHttpServletRequest("GET", "/api/open");
        missingReq2.setRemoteAddr("198.51.100.11");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(missingReq2, new MockHttpServletResponse()));
        assertThat(spyAspect.around(joinPoint, appKeyAnn)).isEqualTo("ok");

        // 5. HEADER 维度未指定 headerName 快速失败返回 500
        Method blankNameMethod = SampleService.class.getMethod("headerBlankNameMethod");
        when(signature.getMethod()).thenReturn(blankNameMethod);
        assertThatThrownBy(() -> spyAspect.around(joinPoint, blankNameMethod.getAnnotation(RateLimiter.class)))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(500);

        // 6. 校验生成的键前缀默认按接口路由隔离并携带小写头名
        org.mockito.Mockito.verify(spyStore, org.mockito.Mockito.atLeastOnce()).tryAcquireWithResult(
                eq("rate_limit:header:GET:/api/open:x-app-key:app_alpha"), anyLong(), anyLong(), any());
        org.mockito.Mockito.verify(spyStore, org.mockito.Mockito.atLeastOnce()).tryAcquireWithResult(
                eq("rate_limit:header:GET:/api/open:x-tenant-key:app_alpha"), anyLong(), anyLong(), any());
        org.mockito.Mockito.verify(spyStore, org.mockito.Mockito.atLeastOnce()).tryAcquireWithResult(
                eq("rate_limit:header:GET:/api/open:x-app-key:anonymous_ip:198.51.100.10"), anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("HEADER 维度清洗特殊字符并折叠超长头值为 SHA-256 防键注入与大 Key 膨胀")
    void shouldSanitizeAndHashOverlongHeaderValue() throws Throwable {
        RateLimiterStore spyStore = org.mockito.Mockito.spy(store);
        RateLimiterAspect spyAspect = new RateLimiterAspect(spyStore);

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        Method appKeyMethod = SampleService.class.getMethod("headerAppKeyMethod");
        RateLimiter appKeyAnn = appKeyMethod.getAnnotation(RateLimiter.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        when(joinPoint.proceed()).thenReturn("ok");
        when(signature.getMethod()).thenReturn(appKeyMethod);

        // 带空白、冒号与换行控制符的头值应清洗规整
        MockHttpServletRequest dirtyReq = new MockHttpServletRequest("GET", "/api/open");
        dirtyReq.addHeader("X-App-Key", "  partner:01\r\n  ");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(dirtyReq, new MockHttpServletResponse()));
        spyAspect.around(joinPoint, appKeyAnn);
        org.mockito.Mockito.verify(spyStore).tryAcquireWithResult(
                eq("rate_limit:header:GET:/api/open:x-app-key:partner_01"), anyLong(), anyLong(), any());

        // 超长（>64 字符）头值折叠为 sha256:<hex>
        String longValue = "app_" + "x".repeat(100);
        MockHttpServletRequest longReq = new MockHttpServletRequest("GET", "/api/open");
        longReq.addHeader("X-App-Key", longValue);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(longReq, new MockHttpServletResponse()));
        spyAspect.around(joinPoint, appKeyAnn);
        String expectedHash = io.github.atengk.boot.core.util.DigestUtil.sha256Hex(longValue);
        org.mockito.Mockito.verify(spyStore).tryAcquireWithResult(
                eq("rate_limit:header:GET:/api/open:x-app-key:sha256:" + expectedHash), anyLong(), anyLong(), any());
    }

    @Test
    @DisplayName("SpEL 上下文支持 #header('...') 函数与不覆写同名参数的只读 #headers 映射")
    void shouldSupportReadOnlyHeaderSpelWithoutShadowingMethodParameters() throws Throwable {
        RateLimiterStore spyStore = org.mockito.Mockito.spy(store);
        RateLimiterAspect spyAspect = new RateLimiterAspect(spyStore);

        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        MethodSignature signature = mock(MethodSignature.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.proceed()).thenReturn("ok");

        // 1. #header('X-App-Key') 函数（无头走 ?: 'anon'）
        Method fnMethod = SampleService.class.getMethod("spelHeaderFunctionMethod");
        when(signature.getMethod()).thenReturn(fnMethod);
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        MockHttpServletRequest req1 = new MockHttpServletRequest("GET", "/api/spel");
        req1.addHeader("X-App-Key", "fn-app");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req1, new MockHttpServletResponse()));
        assertThat(spyAspect.around(joinPoint, fnMethod.getAnnotation(RateLimiter.class))).isEqualTo("ok");
        org.mockito.Mockito.verify(spyStore).tryAcquireWithResult(eq("rate_limit:default:GET:/api/spel:fn-app"), anyLong(), anyLong(), any());

        // 2. #headers['x-app-key'] 大小写不敏感只读 Map
        Method mapMethod = SampleService.class.getMethod("spelHeadersMapMethod");
        when(signature.getMethod()).thenReturn(mapMethod);
        MockHttpServletRequest req2 = new MockHttpServletRequest("GET", "/api/spel-map");
        req2.addHeader("X-App-Key", "map-app");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req2, new MockHttpServletResponse()));
        assertThat(spyAspect.around(joinPoint, mapMethod.getAnnotation(RateLimiter.class))).isEqualTo("ok");
        org.mockito.Mockito.verify(spyStore).tryAcquireWithResult(eq("rate_limit:default:GET:/api/spel-map:map-app"), anyLong(), anyLong(), any());

        // 3. 若方法参数本身命名为 headers，绝不被 #headers Map 覆写，且 #header(...) 仍可用
        Method shadowMethod = SampleService.class.getMethod("spelParamShadowMethod", String.class);
        when(signature.getMethod()).thenReturn(shadowMethod);
        when(joinPoint.getArgs()).thenReturn(new Object[]{"bizParamValue"});
        MockHttpServletRequest req3 = new MockHttpServletRequest("GET", "/api/spel-shadow");
        req3.addHeader("X-App-Key", "hdrVal");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req3, new MockHttpServletResponse()));
        assertThat(spyAspect.around(joinPoint, shadowMethod.getAnnotation(RateLimiter.class))).isEqualTo("ok");
        // SpEL 动态键值中的冒号按安全键值段规则清洗为下划线防键名注入
        org.mockito.Mockito.verify(spyStore).tryAcquireWithResult(eq("rate_limit:default:GET:/api/spel-shadow:bizParamValue_hdrVal"), anyLong(), anyLong(), any());
    }
}
