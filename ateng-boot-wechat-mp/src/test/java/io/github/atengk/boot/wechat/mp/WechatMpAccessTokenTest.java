package io.github.atengk.boot.wechat.mp;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.token.DefaultWechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.InMemoryWechatMpAccessTokenStore;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DefaultWechatMpAccessTokenProvider} 并发单飞、CAS 防风暴、冷却降级、临期 TTL 钳制与锁超时分流单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp stable_token 防风暴与双层令牌供给测试")
class WechatMpAccessTokenTest {

    private HttpServer mockServer;

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
    }

    @Test
    @DisplayName("16 线程冷启动并发单飞仅触发 1 次 stable_token 上游请求")
    void sixteenThreadsSingleFlight() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/cgi-bin/stable_token", exchange -> {
            int n = calls.incrementAndGet();
            writeJson(exchange, 200, "{\"access_token\":\"tok-" + n + "\",\"expires_in\":7200}");
        });
        mockServer.start();

        WechatMpProperties props = baseProps(baseUrl(mockServer));
        InMemoryWechatMpAccessTokenStore store = new InMemoryWechatMpAccessTokenStore(100);
        DefaultWechatMpAccessTokenProvider provider = new DefaultWechatMpAccessTokenProvider(
                new WechatMpHttpClient(props, false), store, props);
        WechatMpAppConfig config = WechatMpAppConfig.of("main", "app-01", "sec-01");

        int threadCount = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < threadCount; i++) {
                futures.add(pool.submit(() -> {
                    startGate.await();
                    return provider.getAccessToken(config);
                }));
            }
            startGate.countDown();
            for (Future<String> future : futures) {
                assertThat(future.get()).isEqualTo("tok-1");
            }
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("Clock 推进验证 refreshAhead、临期 TTL 钳制与非法 expires_in 报错")
    void refreshAheadAndShortExpiresInClamping() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger expiresIn = new AtomicInteger(7200);
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/cgi-bin/stable_token", exchange -> {
            int n = calls.incrementAndGet();
            writeJson(exchange, 200, "{\"access_token\":\"tok-" + n + "\",\"expires_in\":" + expiresIn.get() + "}");
        });
        mockServer.start();

        MutableClock clock = new MutableClock(Instant.parse("2026-12-24T00:00:00Z"));
        WechatMpProperties props = baseProps(baseUrl(mockServer));
        props.getToken().setRefreshAhead(Duration.ofSeconds(300));
        InMemoryWechatMpAccessTokenStore store = new InMemoryWechatMpAccessTokenStore(100, clock);
        DefaultWechatMpAccessTokenProvider provider = new DefaultWechatMpAccessTokenProvider(
                new WechatMpHttpClient(props, false), store, props, clock);
        WechatMpAppConfig config = WechatMpAppConfig.of("main", "app-02", "sec-02");

        // 7200 - 300 = 6900s
        assertThat(provider.getAccessToken(config)).isEqualTo("tok-1");
        clock.advance(Duration.ofSeconds(6899));
        assertThat(provider.getAccessToken(config)).isEqualTo("tok-1");
        clock.advance(Duration.ofSeconds(1));

        // 临期 expires_in = 120 <= refreshAhead(300)，钳制 TTL = max(1, 120/2) = 60s
        expiresIn.set(120);
        assertThat(provider.getAccessToken(config)).isEqualTo("tok-2");
        clock.advance(Duration.ofSeconds(59));
        assertThat(provider.getAccessToken(config)).isEqualTo("tok-2");
        clock.advance(Duration.ofSeconds(1));

        // expires_in <= 0 抛出 ACCESS_TOKEN_FETCH_FAILED
        expiresIn.set(0);
        assertThatThrownBy(() -> provider.getAccessToken(config))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED.getCode());
    }

    @Test
    @DisplayName("CAS 代际比对与 30s 强刷冷却窗口降级 force_refresh=false")
    void casRefreshAndCooldownDowngrade() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        List<Boolean> forceFlags = new ArrayList<>();
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/cgi-bin/stable_token", exchange -> {
            String req = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode node = JsonUtil.readTree(req);
            forceFlags.add(node.path("force_refresh").asBoolean(false));
            int n = calls.incrementAndGet();
            writeJson(exchange, 200, "{\"access_token\":\"tok-" + n + "\",\"expires_in\":7200}");
        });
        mockServer.start();

        MutableClock clock = new MutableClock(Instant.parse("2026-12-24T00:00:00Z"));
        WechatMpProperties props = baseProps(baseUrl(mockServer));
        props.getToken().setForceRefreshCooldown(Duration.ofSeconds(30));
        InMemoryWechatMpAccessTokenStore store = new InMemoryWechatMpAccessTokenStore(100, clock);
        DefaultWechatMpAccessTokenProvider provider = new DefaultWechatMpAccessTokenProvider(
                new WechatMpHttpClient(props, false), store, props, clock);
        WechatMpAppConfig config = WechatMpAppConfig.of("main", "app-03", "sec-03");

        String t1 = provider.getAccessToken(config);
        String t2 = provider.refreshIfMatches(config, t1);
        assertThat(t2).isEqualTo("tok-2");
        // 第二次携带旧 failedToken=t1，缓存已更新为 t2，直接复用不发起请求
        assertThat(provider.refreshIfMatches(config, t1)).isEqualTo("tok-2");
        assertThat(calls.get()).isEqualTo(2);

        // 冷却期内再次强刷，自动降级为 force_refresh=false
        provider.forceRefreshAccessToken(config);
        clock.advance(Duration.ofSeconds(31));
        provider.forceRefreshAccessToken(config);

        assertThat(forceFlags).containsExactly(false, true, false, true);
    }

    @Test
    @DisplayName("支持切回旧版 GET /cgi-bin/token 与锁等待超时分流策略")
    void legacyTokenAndLockTimeoutBranching() throws Exception {
        AtomicInteger legacyHits = new AtomicInteger();
        AtomicInteger stableHits = new AtomicInteger();
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/cgi-bin/token", exchange -> {
            int n = legacyHits.incrementAndGet();
            writeJson(exchange, 200, "{\"access_token\":\"legacy-" + n + "\",\"expires_in\":7200}");
        });
        mockServer.createContext("/cgi-bin/stable_token", exchange -> {
            int n = stableHits.incrementAndGet();
            writeJson(exchange, 200, "{\"access_token\":\"stable-" + n + "\",\"expires_in\":7200}");
        });
        mockServer.start();

        WechatMpAppConfig config = WechatMpAppConfig.of("main", "app-04", "sec-04");

        // stable_token 非强刷模式：锁超时允许幂等兜底直连（独立存储实例防与后续用例串缓存）
        WechatMpProperties stableProps = baseProps(baseUrl(mockServer));
        stableProps.getToken().setUseStableToken(true);
        stableProps.getToken().setLockWait(Duration.ofMillis(40));
        DefaultWechatMpAccessTokenProvider stableProvider = new DefaultWechatMpAccessTokenProvider(
                new WechatMpHttpClient(stableProps, false), newAlwaysLockedStore(), stableProps);
        assertThat(stableProvider.getAccessToken(config)).isEqualTo("stable-1");
        assertThat(stableHits.get()).isEqualTo(1);
        // 强刷模式下锁超时抛 ACCESS_TOKEN_FETCH_FAILED
        assertThatThrownBy(() -> stableProvider.forceRefreshAccessToken(config))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED.getCode());

        // 旧版 /cgi-bin/token 正常获取与锁超时报错防互踢
        WechatMpProperties legacyProps = baseProps(baseUrl(mockServer));
        legacyProps.getToken().setUseStableToken(false);
        legacyProps.getToken().setLockWait(Duration.ofMillis(40));
        DefaultWechatMpAccessTokenProvider legacyOk = new DefaultWechatMpAccessTokenProvider(
                new WechatMpHttpClient(legacyProps, false), new InMemoryWechatMpAccessTokenStore(10), legacyProps);
        assertThat(legacyOk.getAccessToken(config)).isEqualTo("legacy-1");

        DefaultWechatMpAccessTokenProvider legacyLocked = new DefaultWechatMpAccessTokenProvider(
                new WechatMpHttpClient(legacyProps, false), newAlwaysLockedStore(), legacyProps);
        assertThatThrownBy(() -> legacyLocked.getAccessToken(config))
                .isInstanceOf(WechatMpException.class)
                .extracting("code").isEqualTo(WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED.getCode());
    }

    private static WechatMpAccessTokenStore newAlwaysLockedStore() {
        return new InMemoryWechatMpAccessTokenStore(10) {
            @Override
            public String tryLock(String appId, Duration lockTimeout) {
                return null;
            }
        };
    }

    private static WechatMpProperties baseProps(String apiBaseUrl) {
        WechatMpProperties props = new WechatMpProperties();
        props.setApiBaseUrl(apiBaseUrl);
        props.setConnectTimeout(Duration.ofSeconds(2));
        props.setReadTimeout(Duration.ofSeconds(2));
        return props;
    }

    private static String baseUrl(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration delta) {
            current.updateAndGet(now -> now.plus(delta));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
