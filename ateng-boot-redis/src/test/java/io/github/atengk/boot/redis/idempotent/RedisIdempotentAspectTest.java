package io.github.atengk.boot.redis.idempotent;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.exception.IdempotentException;
import io.github.atengk.boot.redis.idempotent.annotation.RedisIdempotent;
import io.github.atengk.boot.redis.idempotent.aspect.RedisIdempotentAspect;
import io.github.atengk.boot.redis.idempotent.enums.DuplicateStrategy;
import io.github.atengk.boot.redis.properties.RedisProperties;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * RedisIdempotentAspect 单元测试（覆盖安全 SpEL、全局配置继承、切面顺序、租户隔离、条件与降级）
 *
 * @author Ateng
 * @since 2026-10-27
 */
@DisplayName("RedisIdempotentAspect 单元测试")
class RedisIdempotentAspectTest {

    private final RedissonClient redissonClient = mock(RedissonClient.class);
    private final RScript rScript = mock(RScript.class);

    private Map<String, String> store;
    private Map<String, Long> ttlStore;
    private RedisProperties properties;
    private RedisIdempotentTemplate template;
    private RedisIdempotentAspect aspect;

    @BeforeEach
    void setUp() {
        store = new ConcurrentHashMap<>();
        ttlStore = new ConcurrentHashMap<>();
        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), anyString(), any(RScript.ReturnType.class), anyList(), any(Object[].class)))
                .thenAnswer(invocation -> {
                    String lua = invocation.getArgument(1);
                    List<Object> keys = invocation.getArgument(3);
                    String key = String.valueOf(keys.get(0));
                    Object[] rawAllArgs = invocation.getArguments();
                    Object[] args = java.util.Arrays.copyOfRange(rawAllArgs, 4, rawAllArgs.length);

                    if (lua.equals(RedisIdempotentTemplate.ACQUIRE_OR_INSPECT_SCRIPT)) {
                        String val = String.valueOf(args[0]);
                        long ttlMs = Long.parseLong(String.valueOf(args[1]));
                        String prev = store.putIfAbsent(key, val);
                        if (prev == null) {
                            ttlStore.put(key, ttlMs);
                            return List.of(1L, "");
                        }
                        return List.of(0L, prev);
                    }
                    if (lua.equals(RedisIdempotentTemplate.CAS_TRANSITION_SCRIPT)) {
                        String expected = String.valueOf(args[0]);
                        String target = String.valueOf(args[1]);
                        long ttlMs = Long.parseLong(String.valueOf(args[2]));
                        if (store.replace(key, expected, target)) {
                            ttlStore.put(key, ttlMs);
                            return 1L;
                        }
                        return 0L;
                    }
                    if (lua.equals(RedisIdempotentTemplate.CAS_DELETE_SCRIPT)) {
                        String expected = String.valueOf(args[0]);
                        return store.remove(key, expected) ? 1L : 0L;
                    }
                    return 0L;
                });

        properties = new RedisProperties();
        properties.getIdempotent().setDefaultExpire(Duration.ofMinutes(7));
        template = new RedisIdempotentTemplate(redissonClient, properties);
        aspect = new RedisIdempotentAspect(template, properties);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    static class SampleService {
        @RedisIdempotent(key = "#orderId", expire = "5m", message = "订单处理中，请勿重复操作")
        public String createOrder(String orderId) {
            return "created:" + orderId;
        }

        @RedisIdempotent(key = "#orderId")
        public String inheritGlobalExpire(String orderId) {
            return "inherited:" + orderId;
        }

        @RedisIdempotent(key = "#orderId", tenantIsolated = true, strategy = DuplicateStrategy.REPLAY_RESULT)
        public String replayTenantOrder(String orderId) {
            return "replayed:" + orderId;
        }

        @RedisIdempotent(key = "#orderId", fallbackMethod = "duplicateFallback")
        public String fallbackOnDuplicate(String orderId) {
            return "ok:" + orderId;
        }

        public String duplicateFallback(String orderId, Throwable ex) {
            return "fallback:" + orderId;
        }

        @RedisIdempotent(key = "#emptyVal")
        public String emptySpelMethod(String emptyVal) {
            return "should_fail";
        }
    }

    @Test
    @DisplayName("验证切面顺序优先级、SpEL 动态键放行与重复拦截")
    void testOrderSpelResolutionAndDuplicateBlock() throws Throwable {
        assertThat(aspect.getOrder()).isEqualTo(RedisProperties.IdempotentProperties.DEFAULT_ASPECT_ORDER);
        assertThat(aspect.getOrder()).isLessThan(RedisProperties.LockProperties.DEFAULT_ASPECT_ORDER);

        SampleService target = new SampleService();
        Method method = SampleService.class.getMethod("createOrder", String.class);
        RedisIdempotent annotation = method.getAnnotation(RedisIdempotent.class);

        ProceedingJoinPoint joinPoint = mockJoinPoint(target, method, new Object[]{"ORD_001"}, "created:ORD_001");
        assertThat(aspect.around(joinPoint, annotation)).isEqualTo("created:ORD_001");
        assertThat(ttlStore.get("idempotent:ORD_001")).isEqualTo(Duration.ofMinutes(5).toMillis());

        // 二次重入拦截
        assertThatThrownBy(() -> aspect.around(joinPoint, annotation))
                .isInstanceOf(IdempotentException.class)
                .hasMessage("订单处理中，请勿重复操作");
    }

    @Test
    @DisplayName("验证注解留空 expire 自动继承全局 default-expire 配置（不再硬编码覆盖）")
    void testInheritGlobalDefaultExpire() throws Throwable {
        SampleService target = new SampleService();
        Method method = SampleService.class.getMethod("inheritGlobalExpire", String.class);
        RedisIdempotent annotation = method.getAnnotation(RedisIdempotent.class);

        ProceedingJoinPoint joinPoint = mockJoinPoint(target, method, new Object[]{"ORD_GLOBAL"}, "inherited:ORD_GLOBAL");
        assertThat(aspect.around(joinPoint, annotation)).isEqualTo("inherited:ORD_GLOBAL");
        assertThat(ttlStore.get("idempotent:ORD_GLOBAL")).isEqualTo(Duration.ofMinutes(7).toMillis());
    }

    @Test
    @DisplayName("验证租户隔离、REPLAY_RESULT 重放、fallbackMethod 降级与空 SpEL 报错")
    void testTenantIsolationReplayFallbackAndValidation() throws Throwable {
        SampleService target = new SampleService();
        TenantContextHolder.setTenantId("T99");

        Method replayMethod = SampleService.class.getMethod("replayTenantOrder", String.class);
        ProceedingJoinPoint jp1 = mockJoinPoint(target, replayMethod, new Object[]{"ORD_R1"}, "replayed:ORD_R1");
        assertThat(aspect.around(jp1, replayMethod.getAnnotation(RedisIdempotent.class))).isEqualTo("replayed:ORD_R1");
        assertThat(store).containsKey("idempotent:t:T99:ORD_R1");

        // 第二次直接重放缓存结果
        ProceedingJoinPoint jp2 = mockJoinPoint(target, replayMethod, new Object[]{"ORD_R1"}, "DIFFERENT");
        assertThat(aspect.around(jp2, replayMethod.getAnnotation(RedisIdempotent.class))).isEqualTo("replayed:ORD_R1");

        // fallbackMethod 降级
        Method fbMethod = SampleService.class.getMethod("fallbackOnDuplicate", String.class);
        ProceedingJoinPoint fbJp = mockJoinPoint(target, fbMethod, new Object[]{"ORD_FB"}, "ok:ORD_FB");
        assertThat(aspect.around(fbJp, fbMethod.getAnnotation(RedisIdempotent.class))).isEqualTo("ok:ORD_FB");
        assertThat(aspect.around(fbJp, fbMethod.getAnnotation(RedisIdempotent.class))).isEqualTo("fallback:ORD_FB");

        // 空 SpEL 报 BAD_REQUEST
        Method emptyMethod = SampleService.class.getMethod("emptySpelMethod", String.class);
        ProceedingJoinPoint emptyJp = mockJoinPoint(target, emptyMethod, new Object[]{null}, "never");
        assertThatThrownBy(() -> aspect.around(emptyJp, emptyMethod.getAnnotation(RedisIdempotent.class)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(CommonResultCode.BAD_REQUEST.getCode());
    }

    @Test
    @DisplayName("Duration 时长表达式稳健解析")
    void testDurationParsing() {
        assertThat(RedisIdempotentAspect.parseExpire("10m")).isEqualTo(Duration.ofMinutes(10));
        assertThat(RedisIdempotentAspect.parseExpire("30s")).isEqualTo(Duration.ofSeconds(30));
        assertThat(RedisIdempotentAspect.parseExpire("60")).isEqualTo(Duration.ofSeconds(60));
        assertThat(RedisIdempotentAspect.parseExpire("")).isNull();
        assertThatThrownBy(() -> RedisIdempotentAspect.parseExpire("bad"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private ProceedingJoinPoint mockJoinPoint(Object target, Method method, Object[] args, Object proceedResult) throws Throwable {
        ProceedingJoinPoint jp = mock(ProceedingJoinPoint.class);
        MethodSignature sig = mock(MethodSignature.class);
        when(jp.getTarget()).thenReturn(target);
        when(jp.getSignature()).thenReturn(sig);
        when(sig.getMethod()).thenReturn(method);
        when(jp.getArgs()).thenReturn(args);
        when(jp.proceed()).thenReturn(proceedResult);
        return jp;
    }
}
