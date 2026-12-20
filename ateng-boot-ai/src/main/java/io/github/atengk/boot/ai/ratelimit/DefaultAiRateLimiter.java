package io.github.atengk.boot.ai.ratelimit;

import io.github.atengk.boot.ai.properties.AtengAiRateLimitProperties;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单机并发无锁滑动窗口限流器 (In-Memory Concurrent Lock-Free Sliding Window Rate Limiter)
 * <p>
 * 支持租户/模型维度与个人用户双层滑动窗口限流，并通过 {@link AiRateLimitRuleProvider} 支持动态规则覆盖。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-05
 */
public class DefaultAiRateLimiter implements AiRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(DefaultAiRateLimiter.class);

    private static final int DEFAULT_MAX_CAPACITY = 10_000;
    private static final Duration DEFAULT_TRACKER_TTL = Duration.ofMinutes(10);

    private final AtengAiRateLimitProperties properties;
    private final AiRateLimitRuleProvider ruleProvider;
    private final ConcurrentLruCache<String, LockFreeSlidingWindowTracker> trackers;

    public DefaultAiRateLimiter(AtengAiRateLimitProperties properties) {
        this(properties, DEFAULT_MAX_CAPACITY, DEFAULT_TRACKER_TTL, null);
    }

    public DefaultAiRateLimiter(AtengAiRateLimitProperties properties, AiRateLimitRuleProvider ruleProvider) {
        this(properties, DEFAULT_MAX_CAPACITY, DEFAULT_TRACKER_TTL, ruleProvider);
    }

    public DefaultAiRateLimiter(AtengAiRateLimitProperties properties, int maxCapacity, Duration trackerTtl) {
        this(properties, maxCapacity, trackerTtl, null);
    }

    public DefaultAiRateLimiter(
            AtengAiRateLimitProperties properties,
            int maxCapacity,
            Duration trackerTtl,
            AiRateLimitRuleProvider ruleProvider) {
        this.properties = properties != null ? properties : new AtengAiRateLimitProperties();
        this.ruleProvider = ruleProvider != null ? ruleProvider : new DefaultAiRateLimitRuleProvider();
        this.trackers = new ConcurrentLruCache<>(Math.max(128, maxCapacity), trackerTtl);
    }

    @Override
    public boolean tryAcquire(String tenantId, String modelName, int estimatedTokens) {
        return tryAcquire(tenantId, null, modelName, estimatedTokens);
    }

    @Override
    public boolean tryAcquire(String tenantId, String userId, String modelName, int estimatedTokens) {
        if (!properties.isEnabled()) {
            return true;
        }

        String cleanUser = StringUtils.hasText(userId) ? userId.trim() : null;
        RateLimitRuleResolver.ResolvedRule tenantRule = ruleProvider.resolveTenantRule(properties, tenantId, cleanUser, modelName);
        RateLimitRuleResolver.ResolvedRule userRule = cleanUser != null
                ? ruleProvider.resolveUserRule(properties, tenantId, cleanUser, modelName)
                : new RateLimitRuleResolver.ResolvedRule(0, 0);

        boolean hasTenantLimit = tenantRule != null && tenantRule.hasLimit();
        boolean hasUserLimit = userRule != null && userRule.hasLimit();
        if (!hasTenantLimit && !hasUserLimit) {
            return true;
        }

        long now = System.currentTimeMillis();

        // 先检查用户个人层（若触发个人限流，不消耗租户池名额）
        if (hasUserLimit) {
            String userKey = buildUserTrackerKey(tenantId, cleanUser, modelName);
            LockFreeSlidingWindowTracker userTracker = trackers.computeIfAbsent(userKey,
                    k -> new LockFreeSlidingWindowTracker(now));
            if (!userTracker.tryAcquire(now, estimatedTokens, userRule.rps(), userRule.tpm())) {
                log.warn("[AI-RATE-LIMIT] 触发用户个人微观突发限流 [target={}, rpsLimit={}, tpmLimit={}, currentRps={}, currentTpm={}]",
                        userKey, userRule.rps(), userRule.tpm(), userTracker.getCurrentRps(now), userTracker.getCurrentTpm(now));
                return false;
            }
        }

        if (hasTenantLimit) {
            String trackerKey = buildTrackerKey(tenantId, modelName);
            LockFreeSlidingWindowTracker tracker = trackers.computeIfAbsent(trackerKey,
                    k -> new LockFreeSlidingWindowTracker(now));
            if (!tracker.tryAcquire(now, estimatedTokens, tenantRule.rps(), tenantRule.tpm())) {
                log.warn("[AI-RATE-LIMIT] 触发租户微观突发流量限流 [target={}, rpsLimit={}, tpmLimit={}, currentRps={}, currentTpm={}]",
                        trackerKey, tenantRule.rps(), tenantRule.tpm(), tracker.getCurrentRps(now), tracker.getCurrentTpm(now));
                return false;
            }
        }

        return true;
    }

    @Override
    public boolean isDistributed() {
        return false;
    }

    public long getCurrentRps(String tenantId, String modelName) {
        String key = buildTrackerKey(tenantId, modelName);
        LockFreeSlidingWindowTracker tracker = trackers.get(key);
        return tracker != null ? tracker.getCurrentRps(System.currentTimeMillis()) : 0;
    }

    public long getCurrentTpm(String tenantId, String modelName) {
        String key = buildTrackerKey(tenantId, modelName);
        LockFreeSlidingWindowTracker tracker = trackers.get(key);
        return tracker != null ? tracker.getCurrentTpm(System.currentTimeMillis()) : 0;
    }

    public long getUserCurrentRps(String tenantId, String userId, String modelName) {
        if (!StringUtils.hasText(userId)) {
            return 0;
        }
        String key = buildUserTrackerKey(tenantId, userId.trim(), modelName);
        LockFreeSlidingWindowTracker tracker = trackers.get(key);
        return tracker != null ? tracker.getCurrentRps(System.currentTimeMillis()) : 0;
    }

    public void reset() {
        trackers.clear();
    }

    private String buildTrackerKey(String tenantId, String modelName) {
        String cleanTenant = StringUtils.hasText(tenantId) ? tenantId.trim() : "global";
        String cleanModel = StringUtils.hasText(modelName) ? modelName.trim() : "default";
        return cleanTenant + ":" + cleanModel;
    }

    private String buildUserTrackerKey(String tenantId, String userId, String modelName) {
        String cleanTenant = StringUtils.hasText(tenantId) ? tenantId.trim() : "global";
        String cleanModel = StringUtils.hasText(modelName) ? modelName.trim() : "default";
        return cleanTenant + ":user:" + userId + ":" + cleanModel;
    }

    /**
     * 无锁并发滑动窗口计数器实现
     */
    static class LockFreeSlidingWindowTracker {

        private static final int RPS_SLICES = 10;
        private static final long RPS_SLICE_MS = 100L;

        private static final int TPM_SLICES = 60;
        private static final long TPM_SLICE_MS = 1000L;

        private final AtomicReference<WindowSnapshot> snapshotRef;

        public LockFreeSlidingWindowTracker(long initialTimeMs) {
            long rpsSlot = initialTimeMs / RPS_SLICE_MS;
            long tpmSlot = initialTimeMs / TPM_SLICE_MS;
            this.snapshotRef = new AtomicReference<>(new WindowSnapshot(rpsSlot, new long[RPS_SLICES], tpmSlot, new long[TPM_SLICES]));
        }

        public boolean tryAcquire(long nowMs, int tokens, double rpsLimit, long tpmLimit) {
            int tokenAcquire = Math.max(1, tokens);

            while (true) {
                WindowSnapshot current = snapshotRef.get();
                WindowSnapshot rolled = current.advanceTo(nowMs);

                long currentRps = rolled.sumRps();
                long currentTpm = rolled.sumTpm();

                if (rpsLimit > 0 && currentRps + 1 > rpsLimit) {
                    snapshotRef.compareAndSet(current, rolled);
                    return false;
                }
                if (tpmLimit > 0 && currentTpm + tokenAcquire > tpmLimit) {
                    snapshotRef.compareAndSet(current, rolled);
                    return false;
                }

                WindowSnapshot next = rolled.increment(nowMs, 1, tokenAcquire);
                if (snapshotRef.compareAndSet(current, next)) {
                    return true;
                }
            }
        }

        public long getCurrentRps(long nowMs) {
            WindowSnapshot current = snapshotRef.get();
            return current.advanceTo(nowMs).sumRps();
        }

        public long getCurrentTpm(long nowMs) {
            WindowSnapshot current = snapshotRef.get();
            return current.advanceTo(nowMs).sumTpm();
        }

        static class WindowSnapshot {
            final long rpsBaseSlot;
            final long[] rpsCounts;
            final long tpmBaseSlot;
            final long[] tpmCounts;

            WindowSnapshot(long rpsBaseSlot, long[] rpsCounts, long tpmBaseSlot, long[] tpmCounts) {
                this.rpsBaseSlot = rpsBaseSlot;
                this.rpsCounts = rpsCounts;
                this.tpmBaseSlot = tpmBaseSlot;
                this.tpmCounts = tpmCounts;
            }

            WindowSnapshot advanceTo(long nowMs) {
                long currentRpsSlot = nowMs / RPS_SLICE_MS;
                long currentTpmSlot = nowMs / TPM_SLICE_MS;

                long[] newRps = rpsCounts;
                long rpsDiff = currentRpsSlot - rpsBaseSlot;
                if (rpsDiff > 0) {
                    newRps = new long[RPS_SLICES];
                    if (rpsDiff < RPS_SLICES) {
                        System.arraycopy(rpsCounts, (int) rpsDiff, newRps, 0, (int) (RPS_SLICES - rpsDiff));
                    }
                } else {
                    currentRpsSlot = rpsBaseSlot;
                }

                long[] newTpm = tpmCounts;
                long tpmDiff = currentTpmSlot - tpmBaseSlot;
                if (tpmDiff > 0) {
                    newTpm = new long[TPM_SLICES];
                    if (tpmDiff < TPM_SLICES) {
                        System.arraycopy(tpmCounts, (int) tpmDiff, newTpm, 0, (int) (TPM_SLICES - tpmDiff));
                    }
                } else {
                    currentTpmSlot = tpmBaseSlot;
                }

                if (newRps == rpsCounts && newTpm == tpmCounts) {
                    return this;
                }

                return new WindowSnapshot(currentRpsSlot, newRps, currentTpmSlot, newTpm);
            }

            long sumRps() {
                long sum = 0;
                for (long c : rpsCounts) {
                    sum += c;
                }
                return sum;
            }

            long sumTpm() {
                long sum = 0;
                for (long c : tpmCounts) {
                    sum += c;
                }
                return sum;
            }

            WindowSnapshot increment(long nowMs, long rpsIncr, long tpmIncr) {
                WindowSnapshot ready = advanceTo(nowMs);
                long[] nextRps = ready.rpsCounts.clone();
                long[] nextTpm = ready.tpmCounts.clone();

                nextRps[RPS_SLICES - 1] += rpsIncr;
                nextTpm[TPM_SLICES - 1] += tpmIncr;

                return new WindowSnapshot(ready.rpsBaseSlot, nextRps, ready.tpmBaseSlot, nextTpm);
            }
        }
    }
}
