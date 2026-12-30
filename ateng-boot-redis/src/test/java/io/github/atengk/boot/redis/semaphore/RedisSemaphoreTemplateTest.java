package io.github.atengk.boot.redis.semaphore;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.semaphore.annotation.RedisSemaphore;
import io.github.atengk.boot.redis.semaphore.aspect.RedisSemaphoreAspect;
import io.github.atengk.boot.redis.semaphore.enums.SemaphoreMode;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RPermitExpirableSemaphore;
import org.redisson.api.RScript;
import org.redisson.api.RSemaphore;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisSemaphoreTemplate、RedisSemaphoreUtil 与 @RedisSemaphore 切面单元测试
 *
 * @author Ateng
 * @since 2026-10-27
 */
@DisplayName("RedisSemaphoreTemplate 与 @RedisSemaphore 单元测试")
class RedisSemaphoreTemplateTest {

    private final RedissonClient redissonClient = mock(RedissonClient.class);
    private final RSemaphore classicSemaphore = mock(RSemaphore.class);
    private final RPermitExpirableSemaphore expirableSemaphore = mock(RPermitExpirableSemaphore.class);
    private final RScript rScript = mock(RScript.class);

    private RedisProperties properties;
    private RedisSemaphoreTemplate template;

    @BeforeEach
    void setUp() {
        when(redissonClient.getSemaphore(anyString())).thenReturn(classicSemaphore);
        when(redissonClient.getPermitExpirableSemaphore(anyString())).thenReturn(expirableSemaphore);
        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        when(expirableSemaphore.isExists()).thenReturn(true);
        when(classicSemaphore.isExists()).thenReturn(true);

        properties = new RedisProperties();
        template = new RedisSemaphoreTemplate(redissonClient, properties);
        RedisSemaphoreUtil.init(template);
    }

    @AfterEach
    void tearDown() {
        RedisSemaphoreUtil.reset();
    }

    static class ExportService {
        @RedisSemaphore(name = "#bizType", totalPermits = 3, waitTimeout = "200ms", leaseTime = "15s", fallbackMethod = "exportFallback")
        public String exportReport(String bizType) {
            return "exported:" + bizType;
        }

        public String exportFallback(String bizType, Throwable ex) {
            return "degraded:" + bizType;
        }
    }

    @Test
    @DisplayName("默认 EXPIRABLE 租约模式：分配 permitId 并在 finally 精准 tryRelease，减少重复 trySetPermits RTT")
    void testExpirableDefaultModeAndReducedInitRtt() throws Exception {
        when(expirableSemaphore.trySetPermits(5)).thenReturn(true);
        when(expirableSemaphore.tryAcquire(2000L, 30000L, TimeUnit.MILLISECONDS)).thenReturn("permit-001", "permit-002");
        when(expirableSemaphore.tryRelease("permit-001")).thenReturn(true);
        when(expirableSemaphore.tryRelease("permit-002")).thenReturn(true);

        String r1 = template.execute("export:job", 5, Duration.ofSeconds(2), () -> "ok-1");
        String r2 = template.execute("export:job", 5, Duration.ofSeconds(2), () -> "ok-2");

        assertThat(r1).isEqualTo("ok-1");
        assertThat(r2).isEqualTo("ok-2");
        // 第二次调用命中本地初始化缓存，不再触发多余 trySetPermits RTT
        verify(expirableSemaphore, times(1)).trySetPermits(5);
        verify(expirableSemaphore).tryRelease("permit-001");
        verify(expirableSemaphore).tryRelease("permit-002");
    }

    @Test
    @DisplayName("EXPIRABLE 多许可申请与异常时确定性释放、争用超时 429 与降级")
    void testExpirableMultiPermitsExceptionTimeoutAndFallback() throws Exception {
        when(expirableSemaphore.tryAcquire(3, 1000L, 30000L, TimeUnit.MILLISECONDS))
                .thenReturn(List.of("p1", "p2", "p3"));
        when(expirableSemaphore.tryRelease(List.of("p1", "p2", "p3"))).thenReturn(3);

        Integer val = template.execute("batch:task", 10, 3, Duration.ofSeconds(1), () -> 42);
        assertThat(val).isEqualTo(42);
        verify(expirableSemaphore).tryRelease(List.of("p1", "p2", "p3"));

        // 业务异常依然释放 permit
        when(expirableSemaphore.tryAcquire(0L, 30000L, TimeUnit.MILLISECONDS)).thenReturn("p-err");
        assertThatThrownBy(() -> template.execute("err:flow", 3, () -> {
            throw new IllegalStateException("业务异常");
        })).isInstanceOf(IllegalStateException.class);
        verify(expirableSemaphore).tryRelease("p-err");

        // 超时无降级抛出 429（保留 messageKey）
        when(expirableSemaphore.tryAcquire(500L, 30000L, TimeUnit.MILLISECONDS)).thenReturn(null);
        assertThatThrownBy(() -> template.execute("busy:sem", 2, Duration.ofMillis(500), () -> "never"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException be = (BusinessException) ex;
                    assertThat(be.getCode()).isEqualTo(CommonResultCode.TOO_MANY_REQUESTS.getCode());
                    assertThat(be.getResultCode()).isEqualTo(CommonResultCode.TOO_MANY_REQUESTS);
                });

        // 超时走降级
        String fb = template.execute("busy:sem", 2, Duration.ofMillis(500), () -> "normal", () -> "fallback");
        assertThat(fb).isEqualTo("fallback");
    }

    @Test
    @DisplayName("CLASSIC 兼容模式与原子 resetPermits、负数缩容 addPermits/reducePermits 与 drainPermits")
    void testClassicModeAtomicResetAndQuotaAdjustment() throws Exception {
        when(classicSemaphore.trySetPermits(5)).thenReturn(true);
        when(classicSemaphore.tryAcquire(2, Duration.ofSeconds(1))).thenReturn(true);
        when(classicSemaphore.drainPermits()).thenReturn(3);
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.INTEGER), anyList(), any(Object[].class)))
                .thenReturn(1L);

        String res = template.execute("classic:job", 5, 2, Duration.ofSeconds(1), null,
                SemaphoreMode.CLASSIC, null, () -> "classic_ok", null);
        assertThat(res).isEqualTo("classic_ok");
        verify(classicSemaphore).release(2);

        // 原子重置（EXPIRABLE 走 setPermits，CLASSIC 走原子 SET Lua，杜绝 delete 竞态）
        assertThat(template.resetPermits("exp:quota", 20, SemaphoreMode.EXPIRABLE)).isTrue();
        verify(expirableSemaphore).setPermits(20);
        verify(expirableSemaphore, never()).delete();

        assertThat(template.resetPermits("cls:quota", 15, SemaphoreMode.CLASSIC)).isTrue();
        verify(classicSemaphore, never()).delete();

        // 支持正增与负减（reducePermits）
        template.addPermits("exp:quota", 5);
        verify(expirableSemaphore).addPermits(5);
        template.reducePermits("exp:quota", 3);
        verify(expirableSemaphore).addPermits(-3);
        assertThat(template.drainPermits("cls:quota")).isEqualTo(3);
    }

    @Test
    @DisplayName("@RedisSemaphore 声明式切面顺序、SpEL 键名解析与降级回调验证")
    void testRedisSemaphoreAspectOrderSpelAndFallback() throws Throwable {
        RedisSemaphoreAspect aspect = new RedisSemaphoreAspect(template, properties);
        assertThat(aspect.getOrder()).isEqualTo(RedisProperties.SemaphoreProperties.DEFAULT_ASPECT_ORDER);
        assertThat(aspect.getOrder()).isGreaterThan(RedisProperties.IdempotentProperties.DEFAULT_ASPECT_ORDER);
        assertThat(aspect.getOrder()).isLessThan(RedisProperties.LockProperties.DEFAULT_ASPECT_ORDER);

        ExportService target = new ExportService();
        Method method = ExportService.class.getMethod("exportReport", String.class);
        RedisSemaphore annotation = method.getAnnotation(RedisSemaphore.class);

        ProceedingJoinPoint jp = mock(ProceedingJoinPoint.class);
        MethodSignature sig = mock(MethodSignature.class);
        when(jp.getTarget()).thenReturn(target);
        when(jp.getSignature()).thenReturn(sig);
        when(sig.getMethod()).thenReturn(method);
        when(jp.getArgs()).thenReturn(new Object[]{"excel"});
        when(jp.proceed()).thenReturn("exported:excel");

        // 1. 正常放行
        when(expirableSemaphore.tryAcquire(200L, 15000L, TimeUnit.MILLISECONDS)).thenReturn("p-excel");
        assertThat(aspect.around(jp, annotation)).isEqualTo("exported:excel");
        verify(redissonClient).getPermitExpirableSemaphore("semaphore:excel");
        verify(expirableSemaphore).tryRelease("p-excel");

        // 2. 满负荷触发降级
        when(expirableSemaphore.tryAcquire(200L, 15000L, TimeUnit.MILLISECONDS)).thenReturn(null);
        assertThat(aspect.around(jp, annotation)).isEqualTo("degraded:excel");
    }

    @Test
    @DisplayName("前置校验、前缀规范化、SDK 异常转译与静态门面 reset 验证")
    void testValidationPrefixNormalizationAndReset() throws Exception {
        assertThatThrownBy(() -> template.execute("", 5, () -> "fail")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.execute("name", 0, () -> "fail")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.execute("name", 5, 6, Duration.ZERO, () -> "fail")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.addPermits("name", 0)).isInstanceOf(IllegalArgumentException.class);

        RedisProperties customProps = new RedisProperties();
        customProps.setKeyPrefix("prod");
        customProps.getSemaphore().setPrefix("sem");
        RedisSemaphoreTemplate prefixed = new RedisSemaphoreTemplate(redissonClient, customProps);
        when(redissonClient.getSemaphore("prod:sem:export")).thenReturn(classicSemaphore);
        when(classicSemaphore.tryAcquire(1, Duration.ofSeconds(1))).thenReturn(true);
        assertThat(prefixed.tryAcquire("export", Duration.ofSeconds(1))).isTrue();
        verify(redissonClient).getSemaphore("prod:sem:export");

        RedisSemaphoreUtil.reset();
        assertThatThrownBy(() -> RedisSemaphoreUtil.availablePermits("x")).isInstanceOf(IllegalStateException.class);
    }
}
