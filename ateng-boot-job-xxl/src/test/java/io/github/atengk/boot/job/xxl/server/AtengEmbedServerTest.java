package io.github.atengk.boot.job.xxl.server;

import com.xxl.job.core.executor.XxlJobExecutor;
import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.job.xxl.properties.XxlJobProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AtengEmbedServer} Netty 业务线程池高并发核心配置单测
 *
 * @author Ateng
 * @since 2026-12-07
 */
class AtengEmbedServerTest {

    @Test
    @DisplayName("默认构建的 bizThreadPool 具备非零核心线程数(16)与空闲超时回收，并发任务直接并行执行不退化串行排队")
    void testDefaultBizThreadPoolConfigAndParallelExecution() throws Exception {
        XxlJobProperties properties = new XxlJobProperties();
        assertThat(properties.getBizThreadCorePoolSize()).isEqualTo(16);
        assertThat(properties.getBizThreadMaxPoolSize()).isEqualTo(200);
        assertThat(properties.getBizThreadQueueCapacity()).isEqualTo(2000);
        assertThat(properties.getBizThreadKeepAlive()).isEqualTo(Duration.ofSeconds(60));
        assertThat(properties.isBizThreadAllowCoreTimeout()).isTrue();

        int port;
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        XxlJobExecutor executor = new XxlJobExecutor();
        executor.setPort(port);

        AtengEmbedServer server = new AtengEmbedServer(properties);
        try {
            server.start(executor, properties, () -> false);
            ThreadPoolExecutor pool = server.getBizThreadPool();
            assertThat(pool).isNotNull();
            assertThat(pool.getCorePoolSize()).isEqualTo(16);
            assertThat(pool.getMaximumPoolSize()).isEqualTo(200);
            assertThat(pool.allowsCoreThreadTimeOut()).isTrue();

            int workers = 4;
            CountDownLatch allRunning = new CountDownLatch(workers);
            Set<String> threadNames = ConcurrentHashMap.newKeySet();
            for (int i = 0; i < workers; i++) {
                pool.execute(() -> {
                    threadNames.add(Thread.currentThread().getName());
                    allRunning.countDown();
                    try {
                        allRunning.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertThat(allRunning.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(threadNames).hasSize(workers);
        } finally {
            server.stop();
        }
    }

    @Test
    @DisplayName("非正数值线程池边界配置安全钳位保护")
    void testInvalidBoundsClampedSafely() {
        XxlJobProperties badProps = new XxlJobProperties();
        badProps.setBizThreadCorePoolSize(0);
        badProps.setBizThreadMaxPoolSize(-10);
        badProps.setBizThreadQueueCapacity(0);
        badProps.setBizThreadKeepAlive(Duration.ZERO);
        badProps.setBizThreadAllowCoreTimeout(false);

        ThreadPoolExecutor pool = AtengEmbedServer.createBizThreadPool(badProps);
        try {
            assertThat(pool.getCorePoolSize()).isEqualTo(1);
            assertThat(pool.getMaximumPoolSize()).isEqualTo(1);
            assertThat(pool.getQueue().remainingCapacity()).isEqualTo(1);
            assertThat(pool.getKeepAliveTime(TimeUnit.SECONDS)).isEqualTo(1L);
            assertThat(pool.allowsCoreThreadTimeOut()).isFalse();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("构造注入 defaultProperties 在 start(..., null, ...) 下仍生效：CIDR 白名单与执行器令牌回退及防重入保护")
    void testDefaultPropertiesCidrAndExecutorTokenFallbackAndReentryGuard() throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();

        // 1. 验证 properties=null 时仍使用构造函数注入的 defaultProperties.cidrWhitelist，且禁止重复 start()
        int port1;
        try (ServerSocket ss = new ServerSocket(0)) {
            port1 = ss.getLocalPort();
        }
        XxlJobProperties cidrProps = new XxlJobProperties();
        cidrProps.setCidrWhitelist(List.of("10.255.255.0/24"));

        XxlJobExecutor executor1 = new XxlJobExecutor();
        executor1.setPort(port1);
        executor1.setAccessToken("exec-secret-99");

        AtengEmbedServer server1 = new AtengEmbedServer(cidrProps);
        try {
            server1.start(executor1, null, () -> false);
            assertThatThrownBy(() -> server1.start(executor1, null, () -> false))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("严禁重复启动");

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port1 + "/beat"))
                    .header("XXL-JOB-ACCESS-TOKEN", "exec-secret-99")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            assertThat(resp.statusCode()).isEqualTo(403);
            assertThat(resp.body()).contains("CIDR whitelist");
        } finally {
            server1.stop();
        }

        // 2. 验证 defaultProperties.accessToken 为空时不覆盖 executor.getAccessToken()，且 stop 后可安全重启
        int port2;
        try (ServerSocket ss = new ServerSocket(0)) {
            port2 = ss.getLocalPort();
        }
        XxlJobProperties tokenFallbackProps = new XxlJobProperties();
        XxlJobExecutor executor2 = new XxlJobExecutor();
        executor2.setPort(port2);
        executor2.setAccessToken("exec-secret-99");

        AtengEmbedServer server2 = new AtengEmbedServer(tokenFallbackProps);
        try {
            server2.start(executor2, null, () -> false);

            HttpRequest badTokenReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port2 + "/beat"))
                    .header("XXL-JOB-ACCESS-TOKEN", "wrong-token")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build();
            HttpResponse<String> badResp = client.send(badTokenReq, HttpResponse.BodyHandlers.ofString());
            assertThat(badResp.statusCode()).isEqualTo(403);
            assertThat(badResp.body()).contains("Invalid AccessToken");

            HttpRequest okTokenReq = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + port2 + "/beat"))
                    .header("XXL-JOB-ACCESS-TOKEN", "exec-secret-99")
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build();
            HttpResponse<String> okResp = client.send(okTokenReq, HttpResponse.BodyHandlers.ofString());
            assertThat(okResp.statusCode()).isEqualTo(200);
        } finally {
            server2.stop();
        }
        // stop 后应可清理句柄并再次 start
        assertThat(server2.getBizThreadPool()).isNull();
        server2.start(executor2, null, () -> false);
        server2.stop();
    }

    @Test
    @DisplayName("边界值全覆盖：core>max 校准、负值与亚秒 keepAlive 精度、null 兜底及队列打满快速失败")
    void testAdvancedBoundsAndExhaustedRejection() throws Exception {
        XxlJobProperties nullFallback = AtengEmbedServer.createBizThreadPool(null) != null ? null : new XxlJobProperties();
        ThreadPoolExecutor defaultPool = AtengEmbedServer.createBizThreadPool(nullFallback);
        try {
            assertThat(defaultPool.getCorePoolSize()).isEqualTo(16);
            assertThat(defaultPool.getMaximumPoolSize()).isEqualTo(200);
            assertThat(defaultPool.getQueue().remainingCapacity()).isEqualTo(2000);
        } finally {
            defaultPool.shutdownNow();
        }

        XxlJobProperties invertedProps = new XxlJobProperties();
        invertedProps.setBizThreadCorePoolSize(300);
        invertedProps.setBizThreadMaxPoolSize(200);
        invertedProps.setBizThreadKeepAlive(Duration.ofSeconds(-5));
        ThreadPoolExecutor invertedPool = AtengEmbedServer.createBizThreadPool(invertedProps);
        try {
            assertThat(invertedPool.getCorePoolSize()).isEqualTo(300);
            assertThat(invertedPool.getMaximumPoolSize()).isEqualTo(300);
            assertThat(invertedPool.getKeepAliveTime(TimeUnit.MILLISECONDS)).isEqualTo(1000L);
        } finally {
            invertedPool.shutdownNow();
        }

        XxlJobProperties subSecondProps = new XxlJobProperties();
        subSecondProps.setBizThreadKeepAlive(Duration.ofMillis(500));
        ThreadPoolExecutor subSecondPool = AtengEmbedServer.createBizThreadPool(subSecondProps);
        try {
            assertThat(subSecondPool.getKeepAliveTime(TimeUnit.MILLISECONDS)).isEqualTo(500L);
        } finally {
            subSecondPool.shutdownNow();
        }

        XxlJobProperties tinyProps = new XxlJobProperties();
        tinyProps.setBizThreadCorePoolSize(1);
        tinyProps.setBizThreadMaxPoolSize(1);
        tinyProps.setBizThreadQueueCapacity(1);
        tinyProps.setBizThreadAllowCoreTimeout(false);
        ThreadPoolExecutor tinyPool = AtengEmbedServer.createBizThreadPool(tinyProps);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            tinyPool.execute(() -> {
                entered.countDown();
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            tinyPool.execute(() -> {
                try {
                    release.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertThatThrownBy(() -> tinyPool.execute(() -> {}))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("EXHAUSTED");
        } finally {
            release.countDown();
            tinyPool.shutdownNow();
        }
    }
}
