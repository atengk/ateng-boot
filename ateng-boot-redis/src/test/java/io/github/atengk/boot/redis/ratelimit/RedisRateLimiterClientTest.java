package io.github.atengk.boot.redis.ratelimit;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.ratelimit.annotation.RedisRateLimit;
import io.github.atengk.boot.redis.ratelimit.aspect.RedisRateLimitAspect;
import io.github.atengk.boot.redis.ratelimit.model.RateLimitResult;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RScript;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 业务级 1-RTT 连续令牌桶限流客户端、静态门面与 @RedisRateLimit 切面单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisRateLimiterClient 与 @RedisRateLimit 单元测试")
class RedisRateLimiterClientTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RScript rScript;

    @Mock
    private RRateLimiter rateLimiter;

    @Mock
    private RBucket<String> bucket;

    private RedisProperties properties;
    private RedisRateLimiterClient client;

    @BeforeEach
    void setUp() {
        properties = new RedisProperties();
        client = new RedisRateLimiterClient(redissonClient, properties);
        RedisRateLimiterUtil.init(client);
    }

    @AfterEach
    void tearDown() {
        RedisRateLimiterUtil.reset();
    }

    static class SmsService {
        @RedisRateLimit(key = "#phone", rate = 2, interval = "1s", fallbackMethod = "sendSmsFallback")
        public String sendSms(String phone) {
            return "sent:" + phone;
        }

        public String sendSmsFallback(String phone, Throwable ex) {
            return "throttled:" + phone;
        }
    }

    @Test
    @DisplayName("1-RTT Lua 令牌桶：放行返回精确 remaining，拒绝返回精确 retryAfterMillis，参数变更即时传递")
    void testTryAcquireWithResultAndInstantRateChange() {
        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterClient.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(List.of("ratelimit:api:order")),
                eq("10"), eq("1000"), eq("1"), eq("60000")))
                .thenReturn(List.of(1L, 9L, 10L, 0L, 1700000000100L));
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterClient.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(List.of("ratelimit:api:order")),
                eq("20"), eq("2000"), eq("5"), eq("60000")))
                .thenReturn(List.of(0L, 2L, 20L, 300L, 1700000001800L));

        RateLimitResult allowed = client.tryAcquireWithResult("api:order", 10L, Duration.ofSeconds(1));
        assertThat(allowed.acquired()).isTrue();
        assertThat(allowed.remaining()).isEqualTo(9L);
        assertThat(allowed.limit()).isEqualTo(10L);
        assertThat(allowed.retryAfterMillis()).isZero();

        // 参数变更（rate=20, interval=2s）无需重建键即时生效
        RateLimitResult rejected = client.tryAcquireWithResult("api:order", 20L, Duration.ofSeconds(2), 5L);
        assertThat(rejected.acquired()).isFalse();
        assertThat(rejected.remaining()).isEqualTo(2L);
        assertThat(rejected.retryAfterMillis()).isEqualTo(300L);
    }

    @Test
    @DisplayName("带超时平滑等待 tryAcquire、有界阻塞 acquire 与 execute 降级闭环")
    void testTimeoutAcquireAndExecuteFallback() {
        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        // 首次被拒（建议 10ms 后重试），第二次放行
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterClient.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), anyList(), any(Object[].class)))
                .thenReturn(
                        List.of(0L, 0L, 10L, 10L, System.currentTimeMillis() + 100),
                        List.of(1L, 0L, 10L, 0L, System.currentTimeMillis() + 100)
                );

        assertThat(client.tryAcquire("rpc:pay", 10L, Duration.ofSeconds(1), 1L, Duration.ofMillis(200))).isTrue();

        // 阻塞 acquire 受 maxAcquireWait 上限保护，超时报 429 杜绝无界挂起
        properties.getRatelimit().setMaxAcquireWait(Duration.ofMillis(50));
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterClient.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), anyList(), any(Object[].class)))
                .thenReturn(List.of(0L, 0L, 10L, 5000L, System.currentTimeMillis() + 5000));
        assertThatThrownBy(() -> client.acquire("rpc:blocked", 10L, Duration.ofSeconds(1)))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getCode())
                .isEqualTo(CommonResultCode.TOO_MANY_REQUESTS.getCode());

        // execute 降级兜底
        String fb = client.execute("rpc:blocked", 10L, Duration.ofSeconds(1), () -> "PRIMARY", () -> "FALLBACK");
        assertThat(fb).isEqualTo("FALLBACK");
    }

    @Test
    @DisplayName("可用令牌查询、原子 updateRate/reset、delete、前缀规范化与原生 RRateLimiter 逃生舱")
    void testAvailablePermitsUpdateRateDeletePrefixAndEscapeHatch() {
        properties.setKeyPrefix("prod");
        properties.getRatelimit().setPrefix("rl");
        client = new RedisRateLimiterClient(redissonClient, properties);

        assertThat(client.resolveKey("sms:send")).isEqualTo("prod:rl:sms:send");
        assertThat(client.resolveKey("rl:sms:send")).isEqualTo("prod:rl:sms:send");
        assertThat(client.resolveKey("prod:rl:sms:send")).isEqualTo("prod:rl:sms:send");

        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        when(rScript.eval(eq(RScript.Mode.READ_ONLY), eq(RedisRateLimiterClient.READ_PERMITS_LUA_SCRIPT),
                eq(RScript.ReturnType.INTEGER), eq(List.of("prod:rl:sms:send")), eq("0"), eq("0")))
                .thenReturn(8L);
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterClient.RESET_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.INTEGER), eq(List.of("prod:rl:sms:send")), eq("50"), eq("1000"), eq("60000")))
                .thenReturn(1L);
        doReturn(bucket).when(redissonClient).getBucket("prod:rl:sms:send", StringCodec.INSTANCE);
        when(bucket.delete()).thenReturn(true);

        assertThat(client.getAvailablePermits("sms:send")).isEqualTo(8L);
        assertThat(client.updateRate("sms:send", 50L, Duration.ofSeconds(1))).isTrue();
        assertThat(client.delete("sms:send")).isTrue();

        // 逃生舱仍可用
        when(redissonClient.getRateLimiter("prod:rl:native:rl")).thenReturn(rateLimiter);
        RRateLimiter nativeLimiter = client.getRateLimiter("native:rl", 10L, Duration.ofSeconds(1), RateType.OVERALL);
        assertThat(nativeLimiter).isSameAs(rateLimiter);
        verify(rateLimiter).trySetRate(RateType.OVERALL, 10L, Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("@RedisRateLimit 切面最外层优先级 (+200)、SpEL 键名解析、降级方法与参数 Fail-Fast 校验")
    void testRateLimitAspectAndValidation() throws Throwable {
        RedisRateLimitAspect aspect = new RedisRateLimitAspect(client, properties);
        assertThat(aspect.getOrder()).isEqualTo(RedisProperties.RateLimitProperties.DEFAULT_ASPECT_ORDER);
        assertThat(aspect.getOrder()).isLessThan(RedisProperties.IdempotentProperties.DEFAULT_ASPECT_ORDER);

        SmsService target = new SmsService();
        Method method = SmsService.class.getMethod("sendSms", String.class);
        RedisRateLimit annotation = method.getAnnotation(RedisRateLimit.class);

        ProceedingJoinPoint jp = mock(ProceedingJoinPoint.class);
        MethodSignature sig = mock(MethodSignature.class);
        when(jp.getTarget()).thenReturn(target);
        when(jp.getSignature()).thenReturn(sig);
        when(sig.getMethod()).thenReturn(method);
        when(jp.getArgs()).thenReturn(new Object[]{"13800001111"});
        when(jp.proceed()).thenReturn("sent:13800001111");

        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        when(rScript.eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterClient.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(List.of("ratelimit:13800001111")), any(Object[].class)))
                .thenReturn(
                        List.of(1L, 1L, 2L, 0L, 1700000000000L),
                        List.of(0L, 0L, 2L, 500L, 1700000000500L)
                );

        assertThat(aspect.around(jp, annotation)).isEqualTo("sent:13800001111");
        assertThat(aspect.around(jp, annotation)).isEqualTo("throttled:13800001111");

        // 入参防御校验
        assertThatThrownBy(() -> client.tryAcquire("", 10, Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.tryAcquire("k", 0, Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.tryAcquire("k", 5, Duration.ofSeconds(1), 6)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.tryAcquire("k", 5, Duration.ofNanos(100))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.tryAcquire("k", 5, Duration.ofSeconds(1), 1, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);

        // SDK 异常转译
        RuntimeException sdkErr = new RuntimeException("connection reset");
        when(rScript.eval(any(), anyString(), any(), anyList(), any(Object[].class))).thenThrow(sdkErr);
        assertThatThrownBy(() -> client.tryAcquire("err:key", 10L, Duration.ofSeconds(1)))
                .isInstanceOf(BusinessException.class)
                .hasCause(sdkErr);
    }
}
