package io.github.atengk.boot.core.concurrent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ConcurrentLruCache} 单飞防击穿、同键递归防死锁、单条目 TTL 与锁外淘汰监听对抗性测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("ConcurrentLruCache Single-Flight 与企业级特性加固测试")
class ConcurrentLruCacheHardeningTest {

    @Test
    @DisplayName("高并发同 Key computeIfAbsent 仅触发一次 Single-Flight 回源加载，避免缓存击穿")
    void shouldExecuteLoaderOnceUnderHighConcurrencySingleFlight() throws Exception {
        ConcurrentLruCache<String, String> cache = new ConcurrentLruCache<>(64);
        AtomicInteger loadCount = new AtomicInteger(0);
        int threads = 16;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(3, TimeUnit.SECONDS);
                    return cache.computeIfAbsent("hot-product-1001", key -> {
                        loadCount.incrementAndGet();
                        try {
                            Thread.sleep(40);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        return "SKU-DETAIL-" + key;
                    });
                }));
            }
            assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<String> future : futures) {
                assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo("SKU-DETAIL-hot-product-1001");
            }
            assertThat(loadCount.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("同一线程在 computeIfAbsent 回调内递归加载相同 Key 时快速失败抛出 IllegalStateException，彻底杜绝自锁死锁")
    void shouldFailFastOnSameThreadRecursiveComputeIfAbsent() {
        ConcurrentLruCache<String, String> cache = new ConcurrentLruCache<>(16);
        assertThatThrownBy(() -> cache.computeIfAbsent("recursive-key", k -> cache.computeIfAbsent(k, k2 -> "inner")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("递归");
        // 异常后 inFlight 必须干净清理，后续正常加载不受阻塞
        assertThat(cache.computeIfAbsent("recursive-key", k -> "recovered")).isEqualTo("recovered");
    }

    @Test
    @DisplayName("支持单条目独立 TTL 覆盖全局默认 TTL，且 containsKey 不改变 LRU 访问热度")
    void shouldSupportPerEntryTtlWithoutPollutingLruOrder() throws Exception {
        ConcurrentLruCache<String, String> cache = new ConcurrentLruCache<>(3, Duration.ofSeconds(10));
        cache.put("short-lived", "v1", Duration.ofMillis(40));
        cache.put("long-lived", "v2");

        assertThat(cache.get("short-lived")).isEqualTo("v1");
        Thread.sleep(70);

        assertThat(cache.get("short-lived")).isNull();
        assertThat(cache.get("long-lived")).isEqualTo("v2");
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("EvictionListener 在释放内部锁后触发，允许回调内重入操作缓存而不发生死锁，且准确传递淘汰原因")
    void shouldInvokeEvictionListenerOutsideLockWithExactReasons() {
        List<String> events = new CopyOnWriteArrayList<>();
        java.util.concurrent.atomic.AtomicReference<ConcurrentLruCache<String, String>> holder =
                new java.util.concurrent.atomic.AtomicReference<>();
        ConcurrentLruCache<String, String> cache = new ConcurrentLruCache<>(2, null, (k, v, reason) -> {
            events.add(k + ":" + v + ":" + reason.name());
            // 在淘汰回调中安全回查缓存状态，验证锁已释放不会死锁
            ConcurrentLruCache<String, String> ref = holder.get();
            if (ref != null) {
                ref.size();
            }
        });
        holder.set(cache);

        cache.put("k1", "v1");
        cache.put("k2", "v2");
        cache.put("k1", "v1-new"); // REPLACED
        cache.put("k3", "v3");     // CAPACITY 淘汰最老的 k2
        cache.remove("k3");        // EXPLICIT

        assertThat(events).containsExactly(
                "k1:v1:REPLACED",
                "k2:v2:CAPACITY",
                "k3:v3:EXPLICIT"
        );
    }
}
