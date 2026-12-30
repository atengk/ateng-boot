package io.github.atengk.boot.redis.idempotent;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.exception.IdempotentException;
import io.github.atengk.boot.redis.idempotent.enums.DuplicateStrategy;
import io.github.atengk.boot.redis.idempotent.enums.IdempotentStatus;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.SafeCacheEnvelopeSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisConnectionException;
import org.redisson.client.codec.StringCodec;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisIdempotentTemplate Lua CAS 持有者令牌与三态幂等策略单元测试
 *
 * @author Ateng
 * @since 2026-10-27
 */
@DisplayName("RedisIdempotentTemplate 单元测试")
class RedisIdempotentTemplateTest {

    private final RedissonClient redissonClient = mock(RedissonClient.class);
    private final RScript rScript = mock(RScript.class);
    @SuppressWarnings("unchecked")
    private final RBucket<String> bucket = mock(RBucket.class);

    private Map<String, String> store;
    private Map<String, Long> ttlStore;
    private RedisProperties properties;
    private RedisIdempotentTemplate template;

    public static class OrderReceipt {
        private String orderNo;
        private Long amount;

        public OrderReceipt() {
        }

        public OrderReceipt(String orderNo, Long amount) {
            this.orderNo = orderNo;
            this.amount = amount;
        }

        public String getOrderNo() {
            return orderNo;
        }

        public void setOrderNo(String orderNo) {
            this.orderNo = orderNo;
        }

        public Long getAmount() {
            return amount;
        }

        public void setAmount(Long amount) {
            this.amount = amount;
        }
    }

    @BeforeEach
    void setUp() {
        store = new ConcurrentHashMap<>();
        ttlStore = new ConcurrentHashMap<>();

        doReturn(bucket).when(redissonClient).getBucket(anyString(), eq(StringCodec.INSTANCE));
        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        stubLuaScriptsInMemory();

        properties = new RedisProperties();
        properties.setKeyPrefix("sample:");
        properties.getIdempotent().setPrefix("idemp:");
        properties.getIdempotent().setDefaultExpire(Duration.ofMinutes(5));
        template = new RedisIdempotentTemplate(redissonClient, properties,
                new SafeCacheEnvelopeSerializer(), io.github.atengk.boot.redis.metrics.RedisMetricsRecorder.NOOP);
        RedisIdempotentUtil.init(template);
    }

    @AfterEach
    void tearDown() {
        RedisIdempotentUtil.reset();
    }

    private void stubLuaScriptsInMemory() {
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
    }

    @Test
    @DisplayName("正常执行：抢占 TRYING:<owner> 后通过 CAS 推进为 SUCCESS:<owner> 并写入终态 TTL")
    void testExecuteSuccessAndDualStageTtl() throws Exception {
        properties.getIdempotent().setLockExpire(Duration.ofSeconds(15));
        String result = template.execute("order:1001", Duration.ofMinutes(2), () -> "order_created");

        assertThat(result).isEqualTo("order_created");
        String stored = store.get("sample:idemp:order:1001");
        assertThat(stored).startsWith("SUCCESS:");
        assertThat(IdempotentStatus.fromString(stored)).isEqualTo(IdempotentStatus.SUCCESS);
        assertThat(ttlStore.get("sample:idemp:order:1001")).isEqualTo(Duration.ofMinutes(2).toMillis());
    }

    @Test
    @DisplayName("持有者令牌 CAS 防误删：旧请求占位过期后被新请求接管，旧请求异常绝不误删新请求 Key")
    void testOwnerTokenPreventsStaleCrossDelete() {
        String fullKey = "sample:idemp:order:stale";
        assertThatThrownBy(() -> template.execute("order:stale", Duration.ofMinutes(2), () -> {
            // 模拟当前线程长时间 GC 停顿导致原锁过期，已被并发新请求 B 抢占
            store.put(fullKey, "TRYING:new-request-owner");
            throw new IllegalStateException("旧请求失败");
        })).isInstanceOf(IllegalStateException.class);

        // 新请求 B 的幂等占位必须完好保留，绝不被旧请求误删
        assertThat(store.get(fullKey)).isEqualTo("TRYING:new-request-owner");
    }

    @Test
    @DisplayName("重复请求按状态精准分流：TRYING 阻断、SUCCESS 支持 THROW / RETURN_NULL / REPLAY_RESULT")
    void testDuplicateStrategiesAndTryingDistinction() throws Exception {
        // 1. 并发 TRYING 状态无论策略如何均阻断
        store.put("sample:idemp:req:trying", "TRYING:other-owner");
        assertThatThrownBy(() -> template.execute(null, "req:trying", Duration.ofMinutes(1), null, true,
                DuplicateStrategy.RETURN_NULL_ON_SUCCESS, null, () -> "never"))
                .isInstanceOf(IdempotentException.class)
                .hasMessageContaining("正在处理中");

        // 2. RETURN_NULL_ON_SUCCESS：首次执行，重复静默返回 null
        AtomicInteger counter = new AtomicInteger();
        String first = template.execute(null, "req:skip", Duration.ofMinutes(1), null, true,
                DuplicateStrategy.RETURN_NULL_ON_SUCCESS, null, () -> {
                    counter.incrementAndGet();
                    return "DONE";
                });
        String second = template.execute(null, "req:skip", Duration.ofMinutes(1), null, true,
                DuplicateStrategy.RETURN_NULL_ON_SUCCESS, null, () -> {
                    counter.incrementAndGet();
                    return "SHOULD_NOT_RUN";
                });
        assertThat(first).isEqualTo("DONE");
        assertThat(second).isNull();
        assertThat(counter.get()).isEqualTo(1);

        // 3. REPLAY_RESULT：首次缓存纯安全信封，重复直接原样反序列化重放强类型 POJO
        AtomicInteger replayCounter = new AtomicInteger();
        OrderReceipt r1 = template.execute(null, "req:replay", Duration.ofMinutes(1), null, true,
                DuplicateStrategy.REPLAY_RESULT, null, () -> {
                    replayCounter.incrementAndGet();
                    return new OrderReceipt("NO-99", 500L);
                });
        OrderReceipt r2 = template.execute(null, "req:replay", Duration.ofMinutes(1), null, true,
                DuplicateStrategy.REPLAY_RESULT, null, () -> {
                    replayCounter.incrementAndGet();
                    return new OrderReceipt("NO-OTHER", 1L);
                });
        assertThat(replayCounter.get()).isEqualTo(1);
        assertThat(r1.getOrderNo()).isEqualTo("NO-99");
        assertThat(r2).isNotNull();
        assertThat(r2.getOrderNo()).isEqualTo("NO-99");
        assertThat(r2.getAmount()).isEqualTo(500L);
        assertThat(store.get("sample:idemp:req:replay")).doesNotContain("@class");

        // 4. REPLAY_RESULT 超体积护栏：超限时降级仅保留状态凭据，重复请求抛出 IdempotentException
        properties.getIdempotent().setMaxResultSize(DataSize.ofBytes(16));
        String big = template.execute(null, "req:big", Duration.ofMinutes(1), null, true,
                DuplicateStrategy.REPLAY_RESULT, "已提交勿重放", () -> "ABCDEFGHIJKLMNOPQRSTUVWXYZ_1234567890");
        assertThat(big).startsWith("ABC");
        assertThat(store.get("sample:idemp:req:big")).startsWith("SUCCESS:");
        assertThatThrownBy(() -> template.execute(null, "req:big", Duration.ofMinutes(1), null, true,
                DuplicateStrategy.REPLAY_RESULT, "已提交勿重放", () -> "NEVER"))
                .isInstanceOf(IdempotentException.class)
                .hasMessage("已提交勿重放");
    }

    @Test
    @DisplayName("deleteOnFailure=true/false 异常补偿及全局 deleteOnFailure 继承验证")
    void testFailureCompensationAndGlobalInheritance() {
        // deleteOnFailure = true 删除自身 Key
        assertThatThrownBy(() -> template.execute("order:fail1", Duration.ofMinutes(2), () -> {
            throw new IllegalArgumentException("库存不足");
        })).isInstanceOf(IllegalArgumentException.class);
        assertThat(store).doesNotContainKey("sample:idemp:order:fail1");

        // deleteOnFailure = false 标记 FAILED
        assertThatThrownBy(() -> template.execute("order:fail2", Duration.ofMinutes(2), false, () -> {
            throw new IllegalStateException("支付故障");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(store.get("sample:idemp:order:fail2")).startsWith("FAILED:");

        // 继承全局 deleteOnFailure = false
        properties.getIdempotent().setDeleteOnFailure(false);
        assertThatThrownBy(() -> template.execute("order:fail3", Duration.ofMinutes(2), () -> {
            throw new IllegalStateException("全局保留失败态");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(store.get("sample:idemp:order:fail3")).startsWith("FAILED:");
    }

    @Test
    @DisplayName("超长键 SHA-256 折叠、CRLF 控制字符清洗、前缀规范化与非法 TTL Fail-Fast")
    void testKeySanitizationHashFoldingAndValidation() {
        assertThat(template.formatKey("order:1")).isEqualTo("sample:idemp:order:1");
        assertThat(template.formatKey("custom:", "order:2")).isEqualTo("sample:custom:order:2");
        assertThat(template.formatKey("order\r\n:inject\0")).isEqualTo("sample:idemp:order:inject");

        String longKey = "k".repeat(80);
        String folded = template.formatKey(longKey);
        assertThat(folded).startsWith("sample:idemp:sha256:");
        assertThat(folded.length()).isLessThan(90);

        assertThatThrownBy(() -> template.execute("", () -> "ok")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.execute("k", Duration.ZERO, () -> "ok")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.execute("k", Duration.ofSeconds(-1), () -> "ok")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> template.execute("k", (IdempotentSupplier<String, Exception>) null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("对称状态查询（含 prefix 重载）与底层异常因果转译")
    void testSymmetricOpsAndExceptionTranslation() {
        when(bucket.setIfAbsent(eq("TRYING"), any())).thenReturn(true);
        when(bucket.delete()).thenReturn(true);
        when(bucket.get()).thenReturn("SUCCESS_RESULT:owner123:{\"ok\":true}");

        assertThat(template.tryAcquire("p:", "biz:1", Duration.ofMinutes(1))).isTrue();
        template.setSuccess("p:", "biz:1", Duration.ofMinutes(1));
        template.setFailed("p:", "biz:1", Duration.ofMinutes(1));
        assertThat(template.getStatus("p:", "biz:1")).isEqualTo(IdempotentStatus.SUCCESS);
        assertThat(template.isSuccess("p:", "biz:1")).isTrue();
        assertThat(template.isTrying("p:", "biz:1")).isFalse();
        assertThat(template.isFailed("p:", "biz:1")).isFalse();
        assertThat(template.delete("p:", "biz:1")).isTrue();

        RedisConnectionException rootCause = new RedisConnectionException("Redis node unreachable");
        when(rScript.eval(any(), anyString(), any(), anyList(), any(Object[].class))).thenThrow(rootCause);
        assertThatThrownBy(() -> template.execute("error:key", () -> "ok"))
                .isInstanceOf(BusinessException.class)
                .hasCause(rootCause);

        doThrow(rootCause).when(bucket).get();
        assertThatThrownBy(() -> template.getStatus("error:key"))
                .isInstanceOf(BusinessException.class)
                .hasCause(rootCause);
    }
}
