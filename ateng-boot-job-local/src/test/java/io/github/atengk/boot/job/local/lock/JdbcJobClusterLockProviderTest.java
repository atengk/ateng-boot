package io.github.atengk.boot.job.local.lock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link JdbcJobClusterLockProvider} 纯 ANSI 数据库轻量集群锁测试（基于嵌入式 H2）
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("JdbcJobClusterLockProvider 纯 ANSI JDBC 集群互斥锁测试")
class JdbcJobClusterLockProviderTest {

    private static DataSource createH2DataSource(String mode) {
        String dbName = "job_lock_" + UUID.randomUUID().toString().replace("-", "");
        String url = "jdbc:h2:mem:" + dbName + ";MODE=" + mode + ";DB_CLOSE_DELAY=-1";
        return new DriverManagerDataSource(url, "sa", "");
    }

    @Test
    @DisplayName("MySQL 兼容模式：验证抢锁、续期、最小持有收缩、属主防误删与过期接管")
    void testMysqlModeLifecycleAndClockExpiration() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(createH2DataSource("MySQL"));
        MutableClock clock = new MutableClock(Instant.parse("2026-12-16T00:00:00Z"));

        JdbcJobClusterLockProvider nodeA = new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock", "order-service", "node-A", Duration.ofMinutes(5), true, clock);
        JdbcJobClusterLockProvider nodeB = new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock", "order-service", "node-B", Duration.ofMinutes(5), false, clock);

        assertThat(nodeA.getProviderName()).isEqualTo("JDBC");

        // 1. nodeA 加锁成功，nodeB 抢锁失败（非错误态）
        JobLockHandle handleA = nodeA.tryLock("reconcileJob", Duration.ofSeconds(30));
        assertThat(handleA.isAcquired()).isTrue();
        assertThat(handleA.isError()).isFalse();
        assertThat(nodeA.isLocked("reconcileJob")).isTrue();

        JobLockHandle contendB = nodeB.tryLock("reconcileJob", Duration.ofSeconds(30));
        assertThat(contendB.isAcquired()).isFalse();
        assertThat(contendB.isError()).isFalse();

        // 2. 属主校验：nodeB 不能误释放 nodeA 的锁
        assertThat(nodeB.unlock(JobLockHandle.success("reconcileJob", "fake-owner", clock.instant().plusSeconds(30)))).isFalse();
        assertThat(nodeA.isLocked("reconcileJob")).isTrue();

        // 3. 续期：推进 20 秒后续期 60 秒
        clock.advance(Duration.ofSeconds(20));
        assertThat(nodeA.renew(handleA, Duration.ofSeconds(60))).isTrue();
        clock.advance(Duration.ofSeconds(25));
        // 若未续期（原30s已过15s），现在仍应持有
        assertThat(nodeB.tryLock("reconcileJob", Duration.ofSeconds(30)).isAcquired()).isFalse();

        // 4. 释放后 nodeB 可立即抢占
        assertThat(nodeA.unlock(handleA)).isTrue();
        assertThat(nodeA.isLocked("reconcileJob")).isFalse();

        // 5. minHoldTime 非阻塞收缩：持锁仅 1s 时要求最小持有 5s，释放后 4s 内仍保持锁定，过 5s 后可重新抢锁
        JobLockHandle shortHandle = nodeA.tryLock("reconcileJob", Duration.ofSeconds(30));
        assertThat(shortHandle.isAcquired()).isTrue();
        clock.advance(Duration.ofSeconds(1));
        assertThat(nodeA.unlock(shortHandle, Duration.ofSeconds(5))).isTrue();
        assertThat(nodeB.tryLock("reconcileJob", Duration.ofSeconds(30)).isAcquired()).isFalse();

        clock.advance(Duration.ofSeconds(4));
        JobLockHandle handleB = nodeB.tryLock("reconcileJob", Duration.ofSeconds(10));
        assertThat(handleB.isAcquired()).isTrue();

        // 6. 模拟 nodeB 宕机导致锁租约过期后，nodeA 通过条件 UPDATE 安全接管，且旧 handleB 无法误删新锁
        clock.advance(Duration.ofSeconds(11));
        JobLockHandle takeoverA = nodeA.tryLock("reconcileJob", Duration.ofSeconds(20));
        assertThat(takeoverA.isAcquired()).isTrue();
        assertThat(nodeB.unlock(handleB)).isFalse();
        assertThat(nodeA.isLocked("reconcileJob")).isTrue();
        assertThat(nodeA.unlock(takeoverA)).isTrue();
    }

    @Test
    @DisplayName("PostgreSQL 兼容模式与命名空间隔离：不同微服务同名任务互不阻塞")
    void testPostgresqlModeAndNamespaceIsolation() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(createH2DataSource("PostgreSQL"));
        MutableClock clock = new MutableClock(Instant.parse("2026-12-16T01:00:00Z"));

        JdbcJobClusterLockProvider orderServiceLock = new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock", "order-service", "order-node-1", Duration.ofMinutes(1), true, clock);
        JdbcJobClusterLockProvider payServiceLock = new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock", "payment-service", "pay-node-1", Duration.ofMinutes(1), false, clock);

        JobLockHandle hOrder = orderServiceLock.tryLock("dailyReconcile", Duration.ofSeconds(30));
        JobLockHandle hPay = payServiceLock.tryLock("dailyReconcile", Duration.ofSeconds(30));

        assertThat(hOrder.isAcquired()).isTrue();
        assertThat(hPay.isAcquired()).isTrue();
        assertThat(orderServiceLock.isLocked("dailyReconcile")).isTrue();
        assertThat(payServiceLock.isLocked("dailyReconcile")).isTrue();

        assertThat(orderServiceLock.unlock(hOrder)).isTrue();
        assertThat(orderServiceLock.isLocked("dailyReconcile")).isFalse();
        assertThat(payServiceLock.isLocked("dailyReconcile")).isTrue();
        assertThat(payServiceLock.unlock(hPay)).isTrue();
    }

    @Test
    @DisplayName("多线程并发抢占同一锁仅有一个线程胜出")
    void testConcurrentContentionSingleWinner() throws Exception {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(createH2DataSource("MySQL"));
        JdbcJobClusterLockProvider lockProvider = new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock", "billing-service", "node-concurrent", Duration.ofSeconds(30), true);

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger winners = new AtomicInteger(0);

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        JobLockHandle handle = lockProvider.tryLock("concurrentBillingJob", Duration.ofSeconds(30));
                        if (handle.isAcquired()) {
                            winners.incrementAndGet();
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(winners.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("缺表且 autoCreateTable=false 时 tryLock 返回错误态句柄；非法表名构造期 Fail-Fast")
    void testMissingTableReturnsErrorAndInvalidTableNameFailsFast() {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(createH2DataSource("MySQL"));
        JdbcJobClusterLockProvider provider = new JdbcJobClusterLockProvider(
                jdbcTemplate, "missing_lock_table", "svc", "node-1", Duration.ofSeconds(30), false);

        JobLockHandle handle = provider.tryLock("someJob", Duration.ofSeconds(10));
        assertThat(handle.isAcquired()).isFalse();
        assertThat(handle.isError()).isTrue();
        assertThat(handle.getError()).isNotNull();

        assertThatThrownBy(() -> new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock; DROP TABLE users", "svc", "node-1", Duration.ofSeconds(30), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("内建 LockProvider 对称返回标准化 getProviderName()")
    void testBuiltInProviderNames() {
        assertThat(new LocalJobClusterLockProvider().getProviderName()).isEqualTo("LOCAL");
        JobClusterLockProvider custom = new JobClusterLockProvider() {
            @Override
            public JobLockHandle tryLock(String jobName, Duration leaseTime) {
                return JobLockHandle.failed(jobName);
            }

            @Override
            public boolean unlock(JobLockHandle handle) {
                return false;
            }
        };
        assertThat(custom.getProviderName()).isEqualTo("CUSTOM");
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
            return ZoneId.of("UTC");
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
