package io.github.atengk.boot.job.local.alert;

import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Redis 分布式告警防风暴状态存储单元测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("RedisJobAlertStateStore 分布式防风暴状态共享与 Fail-Open 测试")
class RedisJobAlertStateStoreTest {

    @Test
    @DisplayName("多实例共享去重：跨节点首发即送、静默期抑制、跨窗聚合总结及唯一自愈恢复通知")
    void testCrossInstanceDeduplicationAndSingleRecovery() {
        InMemoryFakeRedisTemplate sharedRedis = new InMemoryFakeRedisTemplate();
        List<JobAlertContext> dispatched = new CopyOnWriteArrayList<>();
        JobAlertHandler handler = dispatched::add;

        String prefix = JobIdentitySupport.resolveNamespacedKeyPrefix(
                null, JobIdentitySupport.DEFAULT_ALERT_KEY_PREFIX, "order-service");
        RedisJobAlertStateStore nodeAStore = new RedisJobAlertStateStore(sharedRedis, prefix);
        RedisJobAlertStateStore nodeBStore = new RedisJobAlertStateStore(sharedRedis, prefix);

        AntiStormJobAlertAggregator nodeAAgg = new AntiStormJobAlertAggregator(
                handler, true, Duration.ofSeconds(10), true, nodeAStore);
        AntiStormJobAlertAggregator nodeBAgg = new AntiStormJobAlertAggregator(
                handler, true, Duration.ofSeconds(10), true, nodeBStore);

        Instant t0 = Instant.parse("2026-12-16T10:00:00Z");

        // 1. 节点 A 首次失败 -> 首发即送
        nodeAAgg.handleAlert(JobAlertContext.builder()
                .jobName("reconcileJob")
                .triggerType(TriggerType.CRON)
                .traceId("t-a-1")
                .alertType(JobAlertContext.ALERT_TYPE_FAILED)
                .errorMsg("DB connection refused")
                .timestamp(t0)
                .build());

        assertThat(dispatched).hasSize(1);
        assertThat(nodeBAgg.isSuppressed("reconcileJob")).isFalse(); // count=1, >1 才为 suppressed
        assertThat(nodeBAgg.getSuppressedFailureCount("reconcileJob")).isEqualTo(1);

        // 2. 节点 B 在 3 秒后失败（处于 10s 静默期内）-> 共享状态拦截，抑制重复告警，仅累加次数
        nodeBAgg.handleAlert(JobAlertContext.builder()
                .jobName("reconcileJob")
                .triggerType(TriggerType.CRON)
                .traceId("t-b-2")
                .alertType(JobAlertContext.ALERT_TYPE_FAILED)
                .errorMsg("DB timeout")
                .timestamp(t0.plusSeconds(3))
                .build());

        assertThat(dispatched).hasSize(1);
        assertThat(nodeAAgg.isSuppressed("reconcileJob")).isTrue();
        assertThat(nodeAAgg.getSuppressedFailureCount("reconcileJob")).isEqualTo(2);

        // 3. 节点 B 在第 12 秒再次失败（跨过 10s 静默窗口）-> 发送阶段总结提醒
        nodeBAgg.handleAlert(JobAlertContext.builder()
                .jobName("reconcileJob")
                .triggerType(TriggerType.CRON)
                .traceId("t-b-3")
                .alertType(JobAlertContext.ALERT_TYPE_FAILED)
                .errorMsg("Pool exhausted")
                .timestamp(t0.plusSeconds(12))
                .build());

        assertThat(dispatched).hasSize(2);
        assertThat(dispatched.get(1).getErrorMsg()).contains("【持续故障提醒】").contains("累计异常 3 次");

        // 4. 节点 A 和节点 B 先后报告恢复成功 -> 仅首个清理节点发出唯一一次自愈通知
        nodeAAgg.handleSuccess("reconcileJob", TriggerType.CRON, "t-a-ok", 45L);
        nodeBAgg.handleSuccess("reconcileJob", TriggerType.CRON, "t-b-ok", 50L);

        assertThat(dispatched).hasSize(3);
        assertThat(dispatched.get(2).getAlertType()).isEqualTo(JobAlertContext.ALERT_TYPE_RECOVERY);
        assertThat(dispatched.get(2).getErrorMsg()).contains("3 次异常后成功自愈");
        assertThat(nodeAAgg.getState("reconcileJob")).isNull();
        assertThat(sharedRedis.hashDb).doesNotContainKey("ateng:job:alert:order-service:reconcileJob");
    }

    @Test
    @DisplayName("命名空间隔离：不同应用命名空间对同名任务状态完全隔离，Fail-Open 保障 Redis 故障不丢告警")
    void testNamespaceIsolationAndRedisFailOpen() {
        InMemoryFakeRedisTemplate sharedRedis = new InMemoryFakeRedisTemplate();
        String orderPrefix = JobIdentitySupport.resolveNamespacedKeyPrefix(
                null, JobIdentitySupport.DEFAULT_ALERT_KEY_PREFIX, "order-svc");
        String payPrefix = JobIdentitySupport.resolveNamespacedKeyPrefix(
                null, JobIdentitySupport.DEFAULT_ALERT_KEY_PREFIX, "pay-svc");

        RedisJobAlertStateStore orderStore = new RedisJobAlertStateStore(sharedRedis, orderPrefix);
        RedisJobAlertStateStore payStore = new RedisJobAlertStateStore(sharedRedis, payPrefix);

        Instant now = Instant.now();
        JobAlertStateStore.AlertDecision orderDecision = orderStore.recordFailure(
                "syncJob", now, Duration.ofMinutes(5), "order error", null, "t-1");
        JobAlertStateStore.AlertDecision payDecision = payStore.recordFailure(
                "syncJob", now.plusSeconds(1), Duration.ofMinutes(5), "pay error", null, "t-2");

        // 各自独立首次触发，互不抑制
        assertThat(orderDecision.action()).isEqualTo(JobAlertStateStore.AlertAction.FIRST_STRIKE);
        assertThat(payDecision.action()).isEqualTo(JobAlertStateStore.AlertAction.FIRST_STRIKE);
        assertThat(sharedRedis.hashDb).containsKeys("ateng:job:alert:order-svc:syncJob", "ateng:job:alert:pay-svc:syncJob");

        // 模拟 Redis 临时宕机 -> Fail-Open 无缝切换本地内存状态存储，保证告警动作继续受控流转
        sharedRedis.failOnRedis.set(true);
        JobAlertStateStore.AlertDecision fallbackFirst = orderStore.recordFailure(
                "offlineJob", now, Duration.ofMinutes(5), "down-1", null, "t-down-1");
        JobAlertStateStore.AlertDecision fallbackSecond = orderStore.recordFailure(
                "offlineJob", now.plusSeconds(2), Duration.ofMinutes(5), "down-2", null, "t-down-2");

        assertThat(fallbackFirst.action()).isEqualTo(JobAlertStateStore.AlertAction.FIRST_STRIKE);
        assertThat(fallbackSecond.action()).isEqualTo(JobAlertStateStore.AlertAction.SUPPRESSED);
        assertThat(orderStore.getState("offlineJob").getFailureCount()).isEqualTo(2);

        JobAlertStateStore.RecoverySnapshot recovery = orderStore.clearOnSuccess("offlineJob");
        assertThat(recovery).isNotNull();
        assertThat(recovery.failureCount()).isEqualTo(2);
    }

    /**
     * 线程安全的纯内存假 RedisTemplate：忠实模拟两条防风暴 Lua 脚本与 Hash 查询语义
     */
    private static class InMemoryFakeRedisTemplate extends StringRedisTemplate {
        final ConcurrentHashMap<String, Map<String, String>> hashDb = new ConcurrentHashMap<>();
        final AtomicBoolean failOnRedis = new AtomicBoolean(false);
        private final ReentrantLock lock = new ReentrantLock();

        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            if (failOnRedis.get()) {
                throw new IllegalStateException("Simulated Redis connection refused");
            }
            String key = keys.get(0);
            String lua = script.getScriptAsString();
            lock.lock();
            try {
                if (lua.contains("HINCRBY")) {
                    long nowMs = Long.parseLong(String.valueOf(args[0]));
                    long silenceMs = Long.parseLong(String.valueOf(args[1]));
                    String errorMsg = String.valueOf(args[3]);
                    String traceId = String.valueOf(args[4]);

                    Map<String, String> existing = hashDb.get(key);
                    if (existing == null) {
                        Map<String, String> init = new HashMap<>();
                        init.put("firstFailureMs", String.valueOf(nowMs));
                        init.put("lastFailureMs", String.valueOf(nowMs));
                        init.put("lastAlertMs", String.valueOf(nowMs));
                        init.put("failureCount", "1");
                        init.put("latestErrorMsg", errorMsg);
                        init.put("latestTraceId", traceId);
                        hashDb.put(key, init);
                        @SuppressWarnings("unchecked")
                        T res = (T) Arrays.asList(1L, 1L, String.valueOf(nowMs), String.valueOf(nowMs));
                        return res;
                    }
                    long count = Long.parseLong(existing.get("failureCount")) + 1L;
                    long firstFailureMs = Long.parseLong(existing.get("firstFailureMs"));
                    long lastAlertMs = Long.parseLong(existing.get("lastAlertMs"));
                    existing.put("failureCount", String.valueOf(count));
                    existing.put("lastFailureMs", String.valueOf(nowMs));
                    existing.put("latestErrorMsg", errorMsg);
                    existing.put("latestTraceId", traceId);

                    long action = 0L;
                    if ((nowMs - lastAlertMs) >= silenceMs) {
                        lastAlertMs = nowMs;
                        existing.put("lastAlertMs", String.valueOf(nowMs));
                        action = 2L;
                    }
                    @SuppressWarnings("unchecked")
                    T res = (T) Arrays.asList(action, count, String.valueOf(firstFailureMs), String.valueOf(lastAlertMs));
                    return res;
                }

                // CLEAR_ON_SUCCESS_SCRIPT
                Map<String, String> removed = hashDb.remove(key);
                if (removed == null) {
                    @SuppressWarnings("unchecked")
                    T empty = (T) Collections.emptyList();
                    return empty;
                }
                @SuppressWarnings("unchecked")
                T res = (T) Arrays.asList(
                        removed.get("firstFailureMs"),
                        removed.get("lastFailureMs"),
                        removed.get("lastAlertMs"),
                        removed.get("failureCount"),
                        removed.get("latestErrorMsg"),
                        removed.get("latestTraceId")
                );
                return res;
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <HK, HV> HashOperations<String, HK, HV> opsForHash() {
            HashOperations<String, HK, HV> ops = mock(HashOperations.class);
            when(ops.entries(org.mockito.ArgumentMatchers.anyString())).thenAnswer(inv -> {
                if (failOnRedis.get()) {
                    throw new IllegalStateException("Simulated Redis connection refused");
                }
                String k = inv.getArgument(0);
                Map<String, String> stored = hashDb.get(k);
                return stored != null ? new HashMap<>(stored) : Collections.emptyMap();
            });
            return ops;
        }

        @Override
        public Boolean delete(String key) {
            if (failOnRedis.get()) {
                throw new IllegalStateException("Simulated Redis connection refused");
            }
            return hashDb.remove(key) != null;
        }
    }
}
