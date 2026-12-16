package io.github.atengk.boot.ai.quota;

import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.properties.AtengAiQuotaProperties;
import io.github.atengk.boot.core.context.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SaaS 多租户配额风控检查器双模自适应单元测试
 *
 * @author Ateng
 * @since 2026-11-04
 */
class DefaultAiQuotaCheckerTest {

    private AtengAiQuotaProperties properties;

    @BeforeEach
    void setUp() {
        properties = new AtengAiQuotaProperties();
        properties.setEnabled(true);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("配额开关禁用时所有检查与累计记录均静默跳过")
    void testQuotaDisabled() {
        properties.setEnabled(false);
        properties.setDailyRequestLimit(1);
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(properties);

        assertThat(checker.isDistributed()).isFalse();

        // 即使连续记录多次也不触发超额熔断
        checker.recordUsage("tenant-01", "model", 100);
        checker.recordUsage("tenant-01", "model", 100);

        assertThatCode(() -> checker.checkQuota("tenant-01", "model", 10))
                .doesNotThrowAnyException();
        assertThat(checker.getDailyRequests("tenant-01")).isEqualTo(0);
        assertThat(checker.getDailyTokens("tenant-01")).isEqualTo(0);
    }

    @Test
    @DisplayName("租户上下文标记 isIgnoreTenant 时自动绕过配额风控检查")
    void testIgnoreTenantBypass() {
        properties.setDailyRequestLimit(1);
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(properties);

        checker.recordUsage("tenant-01", "model", 100);

        // 正常情况下再次调用会触发超额
        assertThatThrownBy(() -> checker.checkQuota("tenant-01", "model", 10))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode());

        // 开启忽略租户后绕过检查
        TenantContextHolder.setIgnoreTenant(true);
        assertThatCode(() -> checker.checkQuota("tenant-01", "model", 10))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("单机内存模式：单日调用次数超额时即刻 Fail-Fast 阻断")
    void testMemoryDailyRequestLimitExceeded() {
        properties.setDailyRequestLimit(2);
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(properties);

        // 第 1 次调用通过并记录
        assertThatCode(() -> checker.checkQuota("tenant-01", "model", 10)).doesNotThrowAnyException();
        checker.recordUsage("tenant-01", "model", 50);

        // 第 2 次调用通过并记录
        assertThatCode(() -> checker.checkQuota("tenant-01", "model", 10)).doesNotThrowAnyException();
        checker.recordUsage("tenant-01", "model", 50);

        assertThat(checker.getDailyRequests("tenant-01")).isEqualTo(2);

        // 第 3 次调用应被即刻阻断
        assertThatThrownBy(() -> checker.checkQuota("tenant-01", "model", 10))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode())
                .hasMessageContaining("今日 AI 调用次数已达上限 (2/2 次)");
    }

    @Test
    @DisplayName("单机内存模式：单日 Token 消耗超额时即刻 Fail-Fast 阻断")
    void testMemoryDailyTokenLimitExceeded() {
        properties.setDailyTokenLimit(100);
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(properties);

        // 记录已消耗 70 tokens
        checker.recordUsage("tenant-01", "model", 70);
        assertThat(checker.getDailyTokens("tenant-01")).isEqualTo(70);

        // 本次预计需要 20 tokens (70 + 20 <= 100) -> 允许通过
        assertThatCode(() -> checker.checkQuota("tenant-01", "model", 20)).doesNotThrowAnyException();

        // 本次预计需要 40 tokens (70 + 40 = 110 > 100) -> 触发熔断
        assertThatThrownBy(() -> checker.checkQuota("tenant-01", "model", 40))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode())
                .hasMessageContaining("今日 AI Token 消耗已达上限 (70/100 Tokens，本次预估需要 40 Tokens)");
    }

    @Test
    @DisplayName("特定租户个性化额度定制高于全局默认配置")
    void testCustomTenantLimits() {
        properties.setDailyRequestLimit(1);
        properties.setTenantRequestLimits(Map.of("tenant-vip", 10L));
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(properties);

        // 普通租户在第 1 次调用后即超限
        checker.recordUsage("tenant-standard", "model", 10);
        assertThatThrownBy(() -> checker.checkQuota("tenant-standard", "model", 10))
                .isInstanceOf(AiException.class)
                .hasMessageContaining("已达上限 (1/1 次)");

        // VIP 租户上限为 10，多次调用仍可继续放行
        for (int i = 0; i < 5; i++) {
            checker.recordUsage("tenant-vip", "model", 10);
        }
        assertThatCode(() -> checker.checkQuota("tenant-vip", "model", 10)).doesNotThrowAnyException();
        assertThat(checker.getDailyRequests("tenant-vip")).isEqualTo(5);
    }

    @Test
    @DisplayName("单机内存模式：跨天滑动窗口自动清理与原子计数淘汰")
    void testMemoryDayRollover() {
        properties.setDailyRequestLimit(1);

        Instant day1 = Instant.parse("2026-11-04T10:00:00Z");
        Instant day2 = Instant.parse("2026-11-05T10:00:00Z");

        MutableClock clock = new MutableClock(day1, ZoneId.of("UTC"));
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(properties, clock);

        // Day 1: 消耗完配额
        checker.recordUsage("tenant-01", "model", 10);
        assertThatThrownBy(() -> checker.checkQuota("tenant-01", "model", 10))
                .isInstanceOf(AiException.class);

        // 跨越至 Day 2: 自动归零放行
        clock.setInstant(day2);
        assertThat(checker.getDailyRequests("tenant-01")).isEqualTo(0);
        assertThatCode(() -> checker.checkQuota("tenant-01", "model", 10)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("测试手动重置租户当日额度计数")
    void testResetQuota() {
        properties.setDailyRequestLimit(1);
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(properties);

        checker.recordUsage("tenant-01", "model", 50);
        assertThatThrownBy(() -> checker.checkQuota("tenant-01", "model", 10)).isInstanceOf(AiException.class);

        // 重置后立即恢复可用
        checker.resetQuota("tenant-01");
        assertThat(checker.getDailyRequests("tenant-01")).isEqualTo(0);
        assertThatCode(() -> checker.checkQuota("tenant-01", "model", 10)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Redis 分布式模式：原子自增、TTL 自动延期与超额熔断")
    void testRedisMode() {
        properties.setDailyRequestLimit(2);
        properties.setDailyTokenLimit(500);

        StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = Mockito.mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        DefaultAiQuotaChecker checker = new RedisAiQuotaChecker(properties, redisTemplate);
        assertThat(checker.isDistributed()).isTrue();

        // 模拟 Redis 当前返回调用次数 2 次
        when(valueOps.get(org.mockito.ArgumentMatchers.contains(":requests"))).thenReturn("2");
        when(valueOps.get(org.mockito.ArgumentMatchers.contains(":tokens"))).thenReturn("100");

        assertThatThrownBy(() -> checker.checkQuota("tenant-01", "gpt-4o", 20))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode())
                .hasMessageContaining("今日 AI 调用次数已达上限 (2/2 次)");

        // 模拟记录消耗并触发 TTL 设置
        when(valueOps.increment(org.mockito.ArgumentMatchers.contains(":requests"), eq(1L))).thenReturn(1L);
        when(valueOps.increment(org.mockito.ArgumentMatchers.contains(":tokens"), eq(50L))).thenReturn(50L);

        checker.recordUsage("tenant-01", "gpt-4o", 50);

        verify(redisTemplate, Mockito.atLeastOnce()).expire(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("Redis 异常故障时平滑降级至单机内存计数，保障链路高可用")
    void testRedisFailureGracefulDegradation() {
        properties.setDailyRequestLimit(1);

        StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
        when(redisTemplate.opsForValue()).thenThrow(new RuntimeException("Redis connection refused"));

        DefaultAiQuotaChecker checker = new RedisAiQuotaChecker(properties, redisTemplate);

        // Redis 异常降级至内存计数，依然成功完成记录并在第 2 次触发超额
        checker.recordUsage("tenant-01", "model", 10);
        assertThatThrownBy(() -> checker.checkQuota("tenant-01", "model", 10))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode());
    }

    @Test
    @DisplayName("AiQuotaChecker 对称门面读写契约与分布式标识测试")
    void testAiQuotaCheckerSymmetricFacade() {
        properties.setDailyRequestLimit(10);
        AiQuotaChecker checker = new DefaultAiQuotaChecker(properties);

        assertThat(checker.isDistributed()).isFalse();
        checker.recordUsage("tenant-facade", "model", 100);

        assertThat(checker.getDailyRequests("tenant-facade")).isEqualTo(1);
        assertThat(checker.getDailyTokens("tenant-facade")).isEqualTo(100);

        checker.resetQuota("tenant-facade");
        assertThat(checker.getDailyRequests("tenant-facade")).isEqualTo(0);
        assertThat(checker.getDailyTokens("tenant-facade")).isEqualTo(0);
    }

    @Test
    @DisplayName("Redis 模式并发首请求跳过 1 时防御性补充设置 TTL 避免无界残留")
    void testRedisConcurrentFirstIncrementTtlDefense() {
        properties.setDailyRequestLimit(100);

        StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
        org.springframework.data.redis.core.ValueOperations<String, String> ops = Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);

        // 模拟高并发下 increment 直接返回 2 (跳过了 1)
        when(ops.increment(anyString(), eq(1L))).thenReturn(2L);
        when(ops.increment(anyString(), eq(50L))).thenReturn(100L);
        // 模拟 Redis 中尚未设置 TTL (ttl < 0)
        when(redisTemplate.getExpire(anyString())).thenReturn(-1L);

        RedisAiQuotaChecker checker = new RedisAiQuotaChecker(properties, redisTemplate);
        assertThat(checker.isDistributed()).isTrue();

        checker.recordUsage("tenant-concurrent", "model", 50);

        // 验证即使计数值非 1，也正确触发了 expire 补偿
        verify(redisTemplate, Mockito.atLeastOnce()).expire(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("模型配额默认隔离 (isolateByModel=true) 与合并模式 (isolateByModel=false) 语义校验")
    void testModelIsolationToggleAndModelLimits() {
        properties.setDailyRequestLimit(100);
        properties.setModelRequestLimits(Map.of("gpt-4o", 1L));
        properties.setIsolateByModel(true);

        DefaultAiQuotaChecker isolatedChecker = new DefaultAiQuotaChecker(properties);
        isolatedChecker.recordUsage("tenant-m", "user-1", "gpt-4o", 10, 10, 20, false);

        // gpt-4o 达到模型上限 1 后拦截，但 qwen-plus 依然正常放行
        assertThatThrownBy(() -> isolatedChecker.checkQuota("tenant-m", "user-1", "gpt-4o", 5))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode());
        assertThatCode(() -> isolatedChecker.checkQuota("tenant-m", "user-1", "qwen-plus", 5))
                .doesNotThrowAnyException();

        // isolateByModel=false 时退回租户全局总桶共享计数（不再单独统计模型桶）
        AtengAiQuotaProperties sharedProps = new AtengAiQuotaProperties();
        sharedProps.setDailyRequestLimit(1);
        sharedProps.setModelRequestLimits(Map.of("gpt-4o", 1L));
        sharedProps.setIsolateByModel(false);
        DefaultAiQuotaChecker sharedChecker = new DefaultAiQuotaChecker(sharedProps);
        sharedChecker.recordUsage("tenant-shared", "user-1", "gpt-4o", 5, 5, 10, false);
        assertThatThrownBy(() -> sharedChecker.checkQuota("tenant-shared", "user-1", "qwen-plus", 5))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode());
    }

    @Test
    @DisplayName("租户 + 用户 + 月度窗口三层配额拦截与 Redis 35 天 TTL 验证")
    void testUserAndMonthlyWindowQuotaWithRedisTtl() {
        AtengAiQuotaProperties quotaProps = new AtengAiQuotaProperties();
        quotaProps.setDailyRequestLimit(100);
        quotaProps.setUserDailyRequestLimit(1);
        quotaProps.setMonthlyTokenLimit(500);

        MutableClock fixedClock = new MutableClock(Instant.parse("2026-11-10T08:00:00Z"), ZoneId.of("UTC"));
        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(quotaProps, fixedClock);

        // user-1 用完单日个人配额 (1 次) 被拦截，同租户 user-2 仍可放行
        checker.recordUsage("tenant-u", "user-1", "qwen-plus", 100, 100, 200, false);
        assertThatThrownBy(() -> checker.checkQuota("tenant-u", "user-1", "qwen-plus", 10))
                .isInstanceOf(AiException.class)
                .hasMessageContaining("用户")
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode());
        assertThatCode(() -> checker.checkQuota("tenant-u", "user-2", "qwen-plus", 10))
                .doesNotThrowAnyException();

        // user-2 再次消耗 350 tokens 将超过租户月度上限 (200 + 350 > 500)
        assertThatThrownBy(() -> checker.checkQuota("tenant-u", "user-2", "qwen-plus", 350))
                .isInstanceOf(AiException.class)
                .hasMessageContaining("当月")
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode());

        // Redis 模式下校验模型键包含 modelName 且月度键挂载 35 天 TTL
        StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> ops = Mockito.mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);
        when(ops.increment(anyString(), anyLong())).thenReturn(1L);

        RedisAiQuotaChecker redisChecker = new RedisAiQuotaChecker(quotaProps, redisTemplate, fixedClock, null, null, null);
        redisChecker.recordUsage("tenant-r", "user-r", "gpt-4o", 10, 20, 30, false);

        verify(ops).increment(Mockito.argThat((String k) -> k.contains(":model:gpt-4o:") && k.contains(":2026-11-10:") && k.endsWith(":tokens")), eq(30L));
        verify(ops).increment(Mockito.argThat((String k) -> k.contains(":model:gpt-4o:") && k.contains(":2026-11:") && k.endsWith(":tokens")), eq(30L));
        verify(redisTemplate, Mockito.atLeastOnce()).expire(
                Mockito.argThat((String k) -> k.contains("2026-11")), eq(Duration.ofDays(35)));
    }

    @Test
    @DisplayName("动态策略 SPI (AiQuotaPolicyResolver) 覆盖与异步结算监听器故障隔离验证")
    void testDynamicPolicyResolverAndAsyncSettlementListeners() throws InterruptedException {
        AtengAiQuotaProperties quotaProps = new AtengAiQuotaProperties();
        quotaProps.setDailyRequestLimit(100);

        AiQuotaPolicyResolver resolver = (tenantId, userId, modelName) -> AiQuotaPolicy.builder()
                .tenantDailyRequests(1L)
                .build();

        CountDownLatch latch = new CountDownLatch(1);
        List<AiUsageSettlementEvent> receivedEvents = new CopyOnWriteArrayList<>();
        AtomicInteger failingCalls = new AtomicInteger(0);

        AiUsageSettlementListener brokenListener = event -> {
            failingCalls.incrementAndGet();
            throw new IllegalStateException("下游计费库短暂不可用");
        };
        AiUsageSettlementListener healthyListener = event -> {
            receivedEvents.add(event);
            latch.countDown();
        };

        DefaultAiQuotaChecker checker = new DefaultAiQuotaChecker(
                quotaProps,
                Clock.systemDefaultZone(),
                resolver,
                List.of(brokenListener, healthyListener),
                Runnable::run
        );

        checker.recordUsage("tenant-dyn", "user-dyn", "qwen-max", 12, 8, 20, true);

        // 动态策略覆盖静态配置：仅 1 次即耗尽
        assertThatThrownBy(() -> checker.checkQuota("tenant-dyn", "user-dyn", "qwen-max", 5))
                .isInstanceOf(AiException.class)
                .hasFieldOrPropertyWithValue("code", AiResultCode.AI_QUOTA_EXCEEDED.getCode());

        // 验证异步结算监听器故障隔离与事件字段完整性
        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(failingCalls.get()).isEqualTo(1);
        assertThat(receivedEvents).hasSize(1);
        AiUsageSettlementEvent evt = receivedEvents.get(0);
        assertThat(evt.tenantId()).isEqualTo("tenant-dyn");
        assertThat(evt.userId()).isEqualTo("user-dyn");
        assertThat(evt.modelName()).isEqualTo("qwen-max");
        assertThat(evt.promptTokens()).isEqualTo(12);
        assertThat(evt.completionTokens()).isEqualTo(8);
        assertThat(evt.totalTokens()).isEqualTo(20);
        assertThat(evt.cancelled()).isTrue();
    }

    static class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void setInstant(Instant instant) {
            this.instant = instant;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
