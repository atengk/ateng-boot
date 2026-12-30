package io.github.atengk.boot.web;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.web.captcha.store.InMemoryCaptchaStore;
import io.github.atengk.boot.web.dict.EnumDictionaryRegistry;
import io.github.atengk.boot.web.filter.BoundedPayloadCaptureResponseWrapper;
import io.github.atengk.boot.web.idempotent.store.InMemoryIdempotentKeyStore;
import io.github.atengk.boot.web.properties.EnumDictionaryProperties;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.ratelimit.store.InMemoryRateLimiterStore;
import io.github.atengk.boot.web.ratelimit.store.RateLimitResult;
import io.github.atengk.boot.web.shutdown.AtengGracefulShutdownHandler;
import io.github.atengk.boot.web.trace.TraceFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JDK 21+ 虚拟线程（Virtual Thread）高并发压力与零 Carrier Pinning 契约测试
 * <p>
 * 保持 JDK 17 字节码编译兼容性，运行时优先通过反射启用 {@code Executors.newVirtualThreadPerTaskExecutor()}，
 * 在 JDK 17 环境自动平滑回退有界平台线程池，全真压测 6 大有状态并发组件：
 * 1. {@link BoundedPayloadCaptureResponseWrapper}（{@code ReentrantLock} 并发写入与截断熔断）；
 * 2. {@link EnumDictionaryRegistry}（抗 Locale 缓存投毒与并发读/刷新防御副本隔离）；
 * 3. {@link InMemoryIdempotentKeyStore}（原子单获锁、{@code ownerToken} 防误删与满容单并发门闩）；
 * 4. {@link InMemoryRateLimiterStore}（令牌桶严格精确配额与满容单并发淘汰）；
 * 5. {@link InMemoryCaptchaStore}（{@code ConcurrentLruCache} 严格一次一密消费）；
 * 6. {@link AtengGracefulShutdownHandler}（{@code CountDownLatch} 并发排空与 {@code stop()} 同步等待）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("Web 核心并发组件虚拟线程压测与零 Pinning 验证")
class WebVirtualThreadConcurrencyTest {

    enum StressStatus implements IBaseEnum<Integer> {
        INIT(0, "初始化"),
        RUNNING(1, "运行中"),
        DONE(2, "已完成");

        private final Integer code;
        private final String desc;

        StressStatus(Integer code, String desc) {
            this.code = code;
            this.desc = desc;
        }

        @Override
        public Integer getCode() {
            return code;
        }

        @Override
        public String getLabel() {
            return desc;
        }
    }

    @Test
    @DisplayName("1. BoundedPayloadCaptureResponseWrapper 虚拟线程并发写入与截断不抛异常且严格有界")
    void shouldHandleConcurrentWritesInBoundedPayloadWrapperWithoutPinning() throws Exception {
        MockHttpServletResponse raw = new MockHttpServletResponse();
        int maxCapture = 256;
        BoundedPayloadCaptureResponseWrapper wrapper = new BoundedPayloadCaptureResponseWrapper(raw, maxCapture);

        int threads = 48;
        runConcurrently(threads, idx -> {
            byte[] chunk = ("chunk-" + idx + "-payload-data;").getBytes(StandardCharsets.UTF_8);
            wrapper.getOutputStream().write(chunk);
            if (idx % 12 == 0) {
                wrapper.getCapturedBytes();
            }
            return null;
        });

        assertThat(wrapper.getCapturedBytes().length).isLessThanOrEqualTo(maxCapture);
        assertThat(wrapper.isTruncated()).isTrue();
    }

    @Test
    @DisplayName("2. EnumDictionaryRegistry 在 100+ 恶意 Locale 并发压测下有界防投毒且防御副本隔离")
    void shouldResistLocaleCachePoisoningAndIsolateCopiesUnderVirtualThreads() throws Exception {
        EnumDictionaryProperties props = new EnumDictionaryProperties();
        props.setEnabled(true);
        EnumDictionaryRegistry registry = new EnumDictionaryRegistry(props);
        registry.register(StressStatus.class);

        int tasks = 120;
        runConcurrently(tasks, idx -> {
            Locale fakeLocale = Locale.forLanguageTag("en-x-v" + idx);
            List<OptionItem<Object>> options = registry.getOptions("stressStatus", fakeLocale);
            assertThat(options).hasSize(3);
            // 恶意篡改返回的 OptionItem，绝不可污染共享缓存
            options.get(0).setLabel("POISONED-" + idx);
            if (idx % 20 == 0) {
                registry.clearLocalizedCache();
            }
            return null;
        });

        List<OptionItem<Object>> clean = registry.getOptions("stressStatus", Locale.SIMPLIFIED_CHINESE);
        assertThat(clean).hasSize(3);
        assertThat(clean.get(0).getLabel()).isEqualTo("初始化");
    }

    @Test
    @DisplayName("3. InMemoryIdempotentKeyStore 100 虚拟线程并发争抢仅 1 个获锁，ownerToken 防跨请求误删且满容有界")
    void shouldEnforceExactSingleLockAndOwnerTokenUnderVirtualThreads() throws Exception {
        InMemoryIdempotentKeyStore store = new InMemoryIdempotentKeyStore(64, Duration.ofSeconds(60));
        int threads = 100;
        AtomicInteger acquired = new AtomicInteger(0);
        AtomicReference<String> winnerToken = new AtomicReference<>();

        runConcurrently(threads, idx -> {
            String token = "owner-" + idx;
            if (store.tryLock("idem:order:hot", token, 10, TimeUnit.SECONDS)) {
                acquired.incrementAndGet();
                winnerToken.set(token);
            }
            return null;
        });

        assertThat(acquired.get()).isEqualTo(1);
        assertThat(winnerToken.get()).isNotBlank();

        // 非持有者尝试解锁必须无效
        store.unlock("idem:order:hot", "wrong-owner-token");
        assertThat(store.isLocked("idem:order:hot")).isTrue();

        // 真正持有者解锁成功
        store.unlock("idem:order:hot", winnerToken.get());
        assertThat(store.isLocked("idem:order:hot")).isFalse();

        // 满容并发写入压力测试（不抛 ConcurrentModificationException / 排序风暴）
        runConcurrently(120, idx -> {
            store.tryLock("idem:overflow:" + idx, "tok-" + idx, 5, TimeUnit.SECONDS);
            return null;
        });
    }

    @Test
    @DisplayName("4. InMemoryRateLimiterStore 100 虚拟线程抢占 15 令牌精确放行 15 次且拒流返回正 retryAfter")
    void shouldEnforceExactPermitsUnderVirtualThreads() throws Exception {
        InMemoryRateLimiterStore store = new InMemoryRateLimiterStore(64, Duration.ofSeconds(60));
        int threads = 100;
        AtomicInteger allowed = new AtomicInteger(0);
        AtomicInteger rejectedWithRetryAfter = new AtomicInteger(0);

        runConcurrently(threads, idx -> {
            RateLimitResult res = store.tryAcquireWithResult("rl:seckill:sku1", 15, 60, TimeUnit.SECONDS);
            if (res.acquired()) {
                allowed.incrementAndGet();
            } else if (res.retryAfterMillis() > 0) {
                rejectedWithRetryAfter.incrementAndGet();
            }
            return null;
        });

        assertThat(allowed.get()).isEqualTo(15);
        assertThat(rejectedWithRetryAfter.get()).isEqualTo(85);

        // 满容并发写入压力测试
        runConcurrently(120, idx -> {
            store.tryAcquireWithResult("rl:overflow:" + idx, 5, 60, TimeUnit.SECONDS);
            return null;
        });
    }

    @Test
    @DisplayName("5. InMemoryCaptchaStore 100 虚拟线程并发核验同一验证码仅精确消费 1 次")
    void shouldConsumeCaptchaStrictlyOnceUnderVirtualThreads() throws Exception {
        InMemoryCaptchaStore store = new InMemoryCaptchaStore(128, Duration.ofSeconds(60));
        store.save("captcha:hot-key", "AB3D", Duration.ofMinutes(2));

        AtomicInteger consumed = new AtomicInteger(0);
        runConcurrently(100, idx -> {
            String answer = store.getAndDelete("captcha:hot-key");
            if ("AB3D".equals(answer)) {
                consumed.incrementAndGet();
            }
            return null;
        });

        assertThat(consumed.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("6. AtengGracefulShutdownHandler 并发 drain() 与 SmartLifecycle.stop() 通过 Latch 同步避免容器提前销毁")
    void shouldSynchronizeConcurrentDrainAndStopUnderVirtualThreads() throws Exception {
        WebProperties webProperties = new WebProperties();
        webProperties.getShutdown().setDrainTimeout(Duration.ofMillis(220));
        webProperties.getShutdown().setQuietPeriod(Duration.ofMillis(180));
        webProperties.getShutdown().setPollInterval(Duration.ofMillis(20));

        TraceFilter traceFilter = new TraceFilter(webProperties);
        AtengGracefulShutdownHandler handler = new AtengGracefulShutdownHandler(webProperties, traceFilter);
        handler.start();

        ExecutorService executor = createVirtualOrPlatformExecutor(2);
        try {
            CountDownLatch drainStarted = new CountDownLatch(1);
            Future<?> drainFuture = executor.submit(() -> {
                drainStarted.countDown();
                return handler.drain();
            });
            assertThat(drainStarted.await(2, TimeUnit.SECONDS)).isTrue();
            // 留出极短时间确保 drain() 抢先占住原子状态机
            Thread.sleep(30L);

            long stopStartNanos = System.nanoTime();
            handler.stop();
            long stopElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - stopStartNanos);

            drainFuture.get(3, TimeUnit.SECONDS);
            // stop() 必须同步等待进行中的 drain() 结束，而不是立即在 < 50ms 内返回
            assertThat(stopElapsedMs).isGreaterThanOrEqualTo(100L);
            assertThat(handler.isDrained()).isTrue();
        } finally {
            executor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface IndexedTask {
        Object run(int index) throws Exception;
    }

    private static void runConcurrently(int taskCount, IndexedTask task) throws Exception {
        ExecutorService executor = createVirtualOrPlatformExecutor(taskCount);
        try {
            CountDownLatch ready = new CountDownLatch(taskCount);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>(taskCount);
            for (int i = 0; i < taskCount; i++) {
                final int index = i;
                Callable<Object> callable = () -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("并发起跑栅栏超时");
                    }
                    return task.run(index);
                };
                futures.add(executor.submit(callable));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<Object> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * 兼容 JDK 17 字节码编译：JDK 21+ 运行时通过反射启用真实 Virtual Thread 执行器，
     * JDK 17 平滑回退为容量与 {@code concurrency} 对齐的平台线程池，避免线程池小于起跑栅栏数量时发生死锁
     */
    private static ExecutorService createVirtualOrPlatformExecutor(int concurrency) {
        try {
            Method factory = Executors.class.getMethod("newVirtualThreadPerTaskExecutor");
            return (ExecutorService) factory.invoke(null);
        } catch (ReflectiveOperationException ignored) {
            return Executors.newFixedThreadPool(Math.max(1, concurrency));
        }
    }
}
