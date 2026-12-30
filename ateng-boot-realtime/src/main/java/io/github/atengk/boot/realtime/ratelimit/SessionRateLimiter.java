package io.github.atengk.boot.realtime.ratelimit;

import io.github.atengk.boot.realtime.properties.RealtimeProperties.RateLimitProperties;
import lombok.Getter;

import java.time.Duration;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * 长连接会话级单调时钟滑动窗口限流器
 * <p>
 * 基于 per-session {@link ReentrantLock}（虚拟线程友好、单连接零竞争）与单调时钟双窗口滑动计数算法，
 * 免疫 NTP 墙钟回拨并保证跨秒窗口切换 100% 原子性；
 * <ul>
 *     <li>被拒帧不计入 {@code currentCount}，杜绝下一秒合法窗口被拒绝请求污染；</li>
 *     <li>连续违规计数需经过静默合规时长窗口（默认 {@code 10s}）才自动衰减归零，杜绝“N-1 次违规 + 1 次合法”洗白绕过；</li>
 *     <li>内置独立轻量心跳频控（{@link #tryAcquirePing()}），防止心跳洪泛 DoS 且不占用业务 RPS 配额。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-29
 */
public class SessionRateLimiter {

    private static final long MONOTONIC_ORIGIN_NANOS = System.nanoTime();
    private static final long MONOTONIC_OFFSET_MILLIS = 1_000_000L;
    private static final long DEFAULT_LEGACY_DECAY_MILLIS = 1_000L;
    private static final long DEFAULT_DECAY_MILLIS = 10_000L;
    private static final int DEFAULT_MAX_PINGS_PER_SECOND = 30;

    @Getter
    private final int maxRequestsPerSecond;
    @Getter
    private final int consecutiveViolationsBeforeClose;
    @Getter
    private final int maxPingsPerSecond;
    @Getter
    private final long violationDecayWindowMillis;
    private final LongSupplier timeSupplier;

    private final ReentrantLock stateLock = new ReentrantLock();

    // 业务滑动窗口状态（由 stateLock 原子保护）
    private long currentWindowSecond = -1L;
    private int currentCount = 0;
    private int previousCount = 0;
    private int consecutiveViolations = 0;
    private long lastViolationMillis = Long.MIN_VALUE;

    // 独立心跳滑动窗口状态（由 stateLock 原子保护）
    private long pingWindowSecond = -1L;
    private int pingCurrentCount = 0;
    private int pingPreviousCount = 0;
    private int consecutivePingViolations = 0;
    private long lastPingViolationMillis = Long.MIN_VALUE;

    public SessionRateLimiter(RateLimitProperties properties) {
        this(
                properties != null ? properties.getMaxRequestsPerSecond() : 50,
                properties != null ? properties.getConsecutiveViolationsBeforeClose() : 3,
                properties != null ? properties.getMaxPingsPerSecond() : DEFAULT_MAX_PINGS_PER_SECOND,
                properties != null && properties.getViolationDecayWindow() != null
                        ? properties.getViolationDecayWindow()
                        : Duration.ofMillis(DEFAULT_DECAY_MILLIS),
                SessionRateLimiter::monotonicMillis
        );
    }

    public SessionRateLimiter(int maxRequestsPerSecond, int consecutiveViolationsBeforeClose) {
        this(
                maxRequestsPerSecond,
                consecutiveViolationsBeforeClose,
                DEFAULT_MAX_PINGS_PER_SECOND,
                Duration.ofMillis(DEFAULT_DECAY_MILLIS),
                SessionRateLimiter::monotonicMillis
        );
    }

    public SessionRateLimiter(int maxRequestsPerSecond, int consecutiveViolationsBeforeClose, LongSupplier timeSupplier) {
        this(
                maxRequestsPerSecond,
                consecutiveViolationsBeforeClose,
                DEFAULT_MAX_PINGS_PER_SECOND,
                Duration.ofMillis(DEFAULT_LEGACY_DECAY_MILLIS),
                timeSupplier != null ? timeSupplier : SessionRateLimiter::monotonicMillis
        );
    }

    public SessionRateLimiter(int maxRequestsPerSecond,
                              int consecutiveViolationsBeforeClose,
                              int maxPingsPerSecond,
                              Duration violationDecayWindow,
                              LongSupplier timeSupplier) {
        this.maxRequestsPerSecond = Math.max(1, maxRequestsPerSecond);
        this.consecutiveViolationsBeforeClose = Math.max(0, consecutiveViolationsBeforeClose);
        this.maxPingsPerSecond = Math.max(0, maxPingsPerSecond);
        long decayMs = (violationDecayWindow != null && !violationDecayWindow.isNegative())
                ? violationDecayWindow.toMillis()
                : DEFAULT_DECAY_MILLIS;
        this.violationDecayWindowMillis = decayMs;
        this.timeSupplier = timeSupplier != null ? timeSupplier : SessionRateLimiter::monotonicMillis;
    }

    private static long monotonicMillis() {
        return MONOTONIC_OFFSET_MILLIS + (System.nanoTime() - MONOTONIC_ORIGIN_NANOS) / 1_000_000L;
    }

    /**
     * 尝试获取业务上行访问许可并计算决策（被拒帧绝不计入 currentCount）
     *
     * @return 限流决策结果 (ALLOWED / WARNING / CLOSE)
     */
    public RateLimitDecision tryAcquire() {
        long now = timeSupplier.getAsLong();
        long second = Math.floorDiv(now, 1000L);
        long millisInSecond = Math.floorMod(now, 1000L);

        stateLock.lock();
        try {
            if (currentWindowSecond < 0L) {
                currentWindowSecond = second;
                currentCount = 0;
                previousCount = 0;
            } else if (second > currentWindowSecond) {
                if (second == currentWindowSecond + 1L) {
                    previousCount = currentCount;
                } else {
                    previousCount = 0;
                }
                currentCount = 0;
                currentWindowSecond = second;
            }

            double weight = (1000.0 - millisInSecond) / 1000.0;
            double estimatedIfAllowed = previousCount * weight + (currentCount + 1);
            if (estimatedIfAllowed <= maxRequestsPerSecond) {
                currentCount++;
                if (consecutiveViolations > 0 && hasDecayed(now, lastViolationMillis)) {
                    consecutiveViolations = 0;
                }
                return RateLimitDecision.ALLOWED;
            }

            // 超限：不递增 currentCount，避免惩罚后续合法窗口
            lastViolationMillis = now;
            consecutiveViolations++;
            if (consecutiveViolationsBeforeClose > 0 && consecutiveViolations >= consecutiveViolationsBeforeClose) {
                return RateLimitDecision.CLOSE;
            }
            return RateLimitDecision.WARNING;
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
    }

    /**
     * 尝试获取应用层心跳 {@code ping} 帧独立许可（不消耗业务 RPS 配额，防心跳洪泛 DoS）
     *
     * @return 心跳限流决策结果 (ALLOWED / WARNING / CLOSE)
     */
    public RateLimitDecision tryAcquirePing() {
        if (maxPingsPerSecond <= 0) {
            return RateLimitDecision.ALLOWED;
        }
        long now = timeSupplier.getAsLong();
        long second = Math.floorDiv(now, 1000L);
        long millisInSecond = Math.floorMod(now, 1000L);

        stateLock.lock();
        try {
            if (pingWindowSecond < 0L) {
                pingWindowSecond = second;
                pingCurrentCount = 0;
                pingPreviousCount = 0;
            } else if (second > pingWindowSecond) {
                if (second == pingWindowSecond + 1L) {
                    pingPreviousCount = pingCurrentCount;
                } else {
                    pingPreviousCount = 0;
                }
                pingCurrentCount = 0;
                pingWindowSecond = second;
            }

            double weight = (1000.0 - millisInSecond) / 1000.0;
            double estimatedIfAllowed = pingPreviousCount * weight + (pingCurrentCount + 1);
            if (estimatedIfAllowed <= maxPingsPerSecond) {
                pingCurrentCount++;
                if (consecutivePingViolations > 0 && hasDecayed(now, lastPingViolationMillis)) {
                    consecutivePingViolations = 0;
                }
                return RateLimitDecision.ALLOWED;
            }

            lastPingViolationMillis = now;
            consecutivePingViolations++;
            int closeThreshold = consecutiveViolationsBeforeClose > 0
                    ? Math.max(3, consecutiveViolationsBeforeClose)
                    : 0;
            if (closeThreshold > 0 && consecutivePingViolations >= closeThreshold) {
                return RateLimitDecision.CLOSE;
            }
            return RateLimitDecision.WARNING;
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
    }

    private boolean hasDecayed(long nowMillis, long lastViolationTime) {
        if (violationDecayWindowMillis <= 0L || lastViolationTime == Long.MIN_VALUE) {
            return true;
        }
        return (nowMillis - lastViolationTime) >= violationDecayWindowMillis;
    }

    /**
     * 获取当前业务连续违规次数
     */
    public int getConsecutiveViolations() {
        stateLock.lock();
        try {
            return consecutiveViolations;
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
    }

    /**
     * 获取当前心跳连续违规次数
     */
    public int getConsecutivePingViolations() {
        stateLock.lock();
        try {
            return consecutivePingViolations;
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
    }

    /**
     * 重置限流状态
     */
    public void reset() {
        stateLock.lock();
        try {
            currentWindowSecond = -1L;
            currentCount = 0;
            previousCount = 0;
            consecutiveViolations = 0;
            lastViolationMillis = Long.MIN_VALUE;
            pingWindowSecond = -1L;
            pingCurrentCount = 0;
            pingPreviousCount = 0;
            consecutivePingViolations = 0;
            lastPingViolationMillis = Long.MIN_VALUE;
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
    }
}
