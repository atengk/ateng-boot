package io.github.atengk.boot.redis.bloom;

import io.github.atengk.boot.redis.properties.RedisProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 分布式布隆过滤器单元测试
 * 覆盖原子初始化预热、元素判定、批量操作、80% 容量安全预警与全局 KeyPrefix 隔离
 *
 * @author Ateng
 * @since 2026-10-19
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisBloomFilter 单元测试")
class RedisBloomFilterTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    @SuppressWarnings("rawtypes")
    private RBloomFilter bloomFilterMock;

    private RedisProperties redisProperties;
    private RedisBloomFilter redisBloomFilter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisProperties = new RedisProperties();
        redisProperties.setKeyPrefix("test:");

        lenient().when(redissonClient.getBloomFilter(anyString())).thenReturn(bloomFilterMock);

        redisBloomFilter = new RedisBloomFilter(redissonClient, redisProperties);
    }

    @AfterEach
    void tearDown() {
        // 重置静态上下文，确保零测试污染
        RedisBloomFilter.init(null, null);
    }

    @Test
    @DisplayName("1. 参数防卫与快速失败测试")
    void testValidationAndDefensiveGuard() {
        // filterName 为空拦截
        assertThatThrownBy(() -> redisBloomFilter.tryInit("", 1000, 0.01))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisBloomFilter.contains("  ", "item"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisBloomFilter.add(null, "item"))
                .isInstanceOf(IllegalArgumentException.class);

        // expectedInsertions 非法拦截
        assertThatThrownBy(() -> redisBloomFilter.tryInit("test", 0, 0.01))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisBloomFilter.tryInit("test", -10, 0.01))
                .isInstanceOf(IllegalArgumentException.class);

        // falseProbability 越界拦截
        assertThatThrownBy(() -> redisBloomFilter.tryInit("test", 1000, 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisBloomFilter.tryInit("test", 1000, 1.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisBloomFilter.tryInit("test", 1000, -0.05))
                .isInstanceOf(IllegalArgumentException.class);

        // 静态工具 RedisBloomUtil 同样拦截
        assertThatThrownBy(() -> RedisBloomUtil.tryInit("", 1000, 0.01))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("2. 全局 KeyPrefix 统一分层纳管验证")
    void testBuildKeyPrefix() {
        // 全局前缀为 "test:" 时，"blacklist" -> "test:bloom:blacklist"
        assertThat(redisBloomFilter.buildKey("blacklist")).isEqualTo("test:bloom:blacklist");
        assertThat(RedisBloomUtil.buildKey("blacklist")).isEqualTo("test:bloom:blacklist");

        // 若已携带 bloom: 则不重复添加
        assertThat(redisBloomFilter.buildKey("bloom:user")).isEqualTo("test:bloom:user");

        // 若前缀为空时
        redisProperties.setKeyPrefix("");
        RedisBloomFilter filterWithoutPrefix = new RedisBloomFilter(redissonClient, redisProperties);
        assertThat(filterWithoutPrefix.buildKey("blacklist")).isEqualTo("bloom:blacklist");
    }

    @Test
    @DisplayName("3. 尝试原子初始化 tryInit 行为验证")
    @SuppressWarnings("unchecked")
    void testTryInit() {
        when(bloomFilterMock.tryInit(100_000L, 0.01)).thenReturn(true);
        boolean firstInit = redisBloomFilter.tryInit("order-filter", 100_000L, 0.01);
        assertThat(firstInit).isTrue();
        verify(bloomFilterMock).tryInit(100_000L, 0.01);

        // 二次初始化返回 false（已存在）
        when(bloomFilterMock.tryInit(100_000L, 0.01)).thenReturn(false);
        boolean secondInit = RedisBloomUtil.tryInit("order-filter", 100_000L, 0.01);
        assertThat(secondInit).isFalse();
    }

    @Test
    @DisplayName("4. 单元素添加与判定行为验证")
    @SuppressWarnings("unchecked")
    void testAddAndContains() {
        when(bloomFilterMock.add("user_1001")).thenReturn(true);
        when(bloomFilterMock.contains("user_1001")).thenReturn(true);
        when(bloomFilterMock.contains("user_9999")).thenReturn(false);

        boolean added = redisBloomFilter.add("user_filter", "user_1001");
        assertThat(added).isTrue();

        assertThat(redisBloomFilter.contains("user_filter", "user_1001")).isTrue();
        assertThat(RedisBloomUtil.contains("user_filter", "user_9999")).isFalse();

        // null 元素空安全验证
        assertThat(redisBloomFilter.add("user_filter", null)).isFalse();
        assertThat(redisBloomFilter.contains("user_filter", null)).isFalse();
    }

    @Test
    @DisplayName("5. 批量元素添加与判定行为验证")
    @SuppressWarnings("unchecked")
    void testBatchOperations() {
        List<String> items = Arrays.asList("a", "b", "c", null);
        when(bloomFilterMock.add(Arrays.asList("a", "b", "c"))).thenReturn(2L);

        long addedCount = redisBloomFilter.addAll("batch_filter", items);
        assertThat(addedCount).isEqualTo(2L);

        when(bloomFilterMock.contains("a")).thenReturn(true);
        when(bloomFilterMock.contains("b")).thenReturn(true);
        when(bloomFilterMock.contains("c")).thenReturn(false);

        List<Boolean> results = RedisBloomUtil.containsAll("batch_filter", items);
        assertThat(results).containsExactly(true, true, false, false);

        // 空集合空安全
        assertThat(redisBloomFilter.addAll("batch_filter", Collections.emptyList())).isEqualTo(0L);
        assertThat(redisBloomFilter.containsAll("batch_filter", Collections.emptyList())).isEmpty();
    }

    @Test
    @DisplayName("6. 容量监控与 80% 安全预警阈值验证")
    @SuppressWarnings("unchecked")
    void testCapacityAndUsageRate() {
        when(bloomFilterMock.getExpectedInsertions()).thenReturn(10_000L);
        when(bloomFilterMock.count()).thenReturn(8_000L);
        when(bloomFilterMock.getFalseProbability()).thenReturn(0.01);

        assertThat(redisBloomFilter.getExpectedInsertions("monitor_filter")).isEqualTo(10_000L);
        assertThat(redisBloomFilter.count("monitor_filter")).isEqualTo(8_000L);
        assertThat(redisBloomFilter.getFalseProbability("monitor_filter")).isEqualTo(0.01);

        // 填充率 8000 / 10000 = 0.8
        double usageRate = RedisBloomUtil.getUsageRate("monitor_filter");
        assertThat(usageRate).isEqualTo(0.80);

        // 超过 80% 判定
        assertThat(redisBloomFilter.isOverCapacity("monitor_filter", 0.80)).isTrue();
        assertThat(redisBloomFilter.isOverCapacity("monitor_filter", 0.90)).isFalse();

        // 当触发 add 时自动检查容量预警
        when(bloomFilterMock.add("item_new")).thenReturn(true);
        boolean added = redisBloomFilter.add("monitor_filter", "item_new");
        assertThat(added).isTrue();
    }

    @Test
    @DisplayName("7. 存在性检查与物理销毁对称性验证")
    @SuppressWarnings("unchecked")
    void testExistsAndDelete() {
        when(bloomFilterMock.isExists()).thenReturn(true);
        when(bloomFilterMock.delete()).thenReturn(true);

        assertThat(redisBloomFilter.isExists("temp_filter")).isTrue();
        assertThat(RedisBloomUtil.delete("temp_filter")).isTrue();

        verify(bloomFilterMock).delete();
    }

    @Test
    @DisplayName("8. 未初始化时的快速失败防卫")
    void testUninitializedException() {
        RedisBloomFilter.init(null, null);

        assertThatThrownBy(() -> RedisBloomUtil.contains("test", "item"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RedisBloomFilter 尚未完成初始化");

        assertThatThrownBy(RedisBloomFilter::getInstance)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("9. BloomFilterBootstrap 声明式自动预热调度测试")
    @SuppressWarnings("unchecked")
    void testBloomFilterBootstrap() {
        Map<String, RedisProperties.BloomFilterConfig> configs = new HashMap<>();

        RedisProperties.BloomFilterConfig blacklistConfig = new RedisProperties.BloomFilterConfig();
        blacklistConfig.setExpectedInsertions(500_000L);
        blacklistConfig.setFalseProbability(0.001);
        configs.put("blacklist", blacklistConfig);

        RedisProperties.BloomFilterConfig defaultFilter = new RedisProperties.BloomFilterConfig();
        configs.put("default-filter", defaultFilter);

        redisProperties.setBloomFilters(configs);

        when(bloomFilterMock.tryInit(anyLong(), anyDouble())).thenReturn(true);

        BloomFilterBootstrap bootstrap = new BloomFilterBootstrap(redisBloomFilter, redisProperties);
        bootstrap.afterSingletonsInstantiated();

        verify(bloomFilterMock).tryInit(eq(500_000L), eq(0.001));
        verify(bloomFilterMock).tryInit(eq(100_000L), eq(0.01));
    }

    @Test
    @DisplayName("10. 布隆过滤器键名无冒号前缀规范化与全局/模块前缀幂等去重")
    void testBuildKeyIdempotentNormalization() {
        RedisProperties props = new RedisProperties();
        props.setKeyPrefix("prod");
        RedisBloomFilter prefixedFilter = new RedisBloomFilter(redissonClient, props);
        try {
            assertThat(prefixedFilter.buildKey("blacklist")).isEqualTo("prod:bloom:blacklist");
            assertThat(prefixedFilter.buildKey("bloom:blacklist")).isEqualTo("prod:bloom:blacklist");
            assertThat(prefixedFilter.buildKey("prod:blacklist")).isEqualTo("prod:bloom:blacklist");
            assertThat(prefixedFilter.buildKey("prod:bloom:blacklist")).isEqualTo("prod:bloom:blacklist");
        } finally {
            new RedisBloomFilter(redissonClient, redisProperties);
        }
    }

    @Test
    @DisplayName("11. 加固验证：句柄缓存减少重复 getBloomFilter、采样防 BITCOUNT 雪崩、expire、rebuild 与 thresholdRate 校验")
    @SuppressWarnings("unchecked")
    void testHandleCachingSamplingRebuildExpireAndValidation() {
        // 1. 句柄缓存：同一过滤器多次调用仅触发 1 次 redissonClient.getBloomFilter
        when(bloomFilterMock.add(anyString())).thenReturn(true);
        for (int i = 0; i < 10; i++) {
            redisBloomFilter.add("cached-filter", "item-" + i);
        }
        verify(redissonClient, times(1)).getBloomFilter("test:bloom:cached-filter");
        // 默认 warnCheckIntervalOps=1000，仅写入 10 次绝不触发 O(N) BITCOUNT(count())
        verify(bloomFilterMock, never()).count();

        // 2. 配置采样步长=2 与冷却窗，第 2 次写入采样命中 count() 一次
        redisProperties.getBloom().setWarnCheckIntervalOps(2);
        redisProperties.getBloom().setWarnCooldown(java.time.Duration.ofMinutes(5));
        when(bloomFilterMock.getExpectedInsertions()).thenReturn(100L);
        when(bloomFilterMock.count()).thenReturn(90L);
        redisBloomFilter.add("sampled-filter", "a");
        redisBloomFilter.add("sampled-filter", "b");
        redisBloomFilter.add("sampled-filter", "c");
        redisBloomFilter.add("sampled-filter", "d");
        verify(bloomFilterMock, times(1)).count();

        // 3. expire 与 rebuild（临时键初始化 -> 批量写入 -> rename 切换）
        when(bloomFilterMock.expire(java.time.Duration.ofHours(1))).thenReturn(true);
        assertThat(redisBloomFilter.expire("sampled-filter", java.time.Duration.ofHours(1))).isTrue();

        RBloomFilter<Object> tempMock = org.mockito.Mockito.mock(RBloomFilter.class);
        when(redissonClient.getBloomFilter(org.mockito.ArgumentMatchers.startsWith("test:bloom:rb-filter:rebuild:")))
                .thenReturn(tempMock);
        when(tempMock.add(org.mockito.ArgumentMatchers.anyCollection())).thenReturn(2L);
        long rebuilt = redisBloomFilter.rebuild("rb-filter", 200_000L, 0.005, List.of("x", "y"));
        assertThat(rebuilt).isEqualTo(2L);
        verify(tempMock).tryInit(200_000L, 0.005);
        verify(tempMock).rename("test:bloom:rb-filter");

        // 4. thresholdRate 非法越界快速失败
        assertThatThrownBy(() -> redisBloomFilter.isOverCapacity("sampled-filter", 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisBloomFilter.isOverCapacity("sampled-filter", 1.5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("12. 加固验证：集群他节点 rebuild 触发 Bloom filter config has been changed 时自动驱逐陈旧句柄透明自愈")
    @SuppressWarnings("unchecked")
    void testAutoReloadHandleOnRemoteConfigChanged() {
        RBloomFilter<Object> staleHandle = org.mockito.Mockito.mock(RBloomFilter.class);
        RBloomFilter<Object> freshHandle = org.mockito.Mockito.mock(RBloomFilter.class);
        when(redissonClient.getBloomFilter("test:bloom:reload-filter"))
                .thenReturn(staleHandle)
                .thenReturn(freshHandle);

        when(staleHandle.add("u1")).thenThrow(new RuntimeException("ERR user_script:1: Bloom filter config has been changed"));
        when(freshHandle.add("u1")).thenReturn(true);
        when(freshHandle.contains("u1")).thenReturn(true);

        assertThat(redisBloomFilter.add("reload-filter", "u1")).isTrue();
        assertThat(redisBloomFilter.contains("reload-filter", "u1")).isTrue();
        verify(redissonClient, times(2)).getBloomFilter("test:bloom:reload-filter");
    }
}
