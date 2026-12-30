package io.github.atengk.boot.job.local.alert;

import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator.JobAlertState;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于本地内存与条带 {@link ReentrantLock} 的告警防风暴状态存储实现
 * <p>
 * 使用 64 条带锁保证首发判定、计数累加与静默窗口跃迁的严格原子性，杜绝 JDK 21+ 虚拟线程 Pinning。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class InMemoryJobAlertStateStore implements JobAlertStateStore {

    private static final int LOCK_STRIPES = 64;
    private static final int DEFAULT_MAX_ENTRIES = 4096;

    private final int maxEntries;
    private final ConcurrentMap<String, JobAlertState> stateMap = new ConcurrentHashMap<>();
    private final ReentrantLock[] stripeLocks = createStripeLocks();

    public InMemoryJobAlertStateStore() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public InMemoryJobAlertStateStore(int maxEntries) {
        this.maxEntries = maxEntries > 0 ? maxEntries : DEFAULT_MAX_ENTRIES;
    }

    private static ReentrantLock[] createStripeLocks() {
        ReentrantLock[] locks = new ReentrantLock[LOCK_STRIPES];
        for (int i = 0; i < LOCK_STRIPES; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    private ReentrantLock stripeLockFor(String jobName) {
        int index = (jobName.hashCode() & Integer.MAX_VALUE) % LOCK_STRIPES;
        return stripeLocks[index];
    }

    @Override
    public AlertDecision recordFailure(String jobName,
                                       Instant now,
                                       Duration silenceWindow,
                                       String errorMsg,
                                       Throwable throwable,
                                       String traceId) {
        if (jobName == null || jobName.isBlank()) {
            return null;
        }
        String key = jobName.trim();
        Instant effectiveNow = now != null ? now : Instant.now();
        Duration effectiveWindow = normalizeWindow(silenceWindow);

        ReentrantLock lock = stripeLockFor(key);
        lock.lock();
        try {
            JobAlertState existing = stateMap.get(key);
            if (existing == null) {
                evictOldestIfFull();
                JobAlertState created = new JobAlertState(key, effectiveNow, errorMsg, throwable, traceId);
                stateMap.put(key, created);
                return new AlertDecision(
                        AlertAction.FIRST_STRIKE,
                        1,
                        effectiveNow,
                        effectiveNow,
                        effectiveNow,
                        errorMsg,
                        traceId
                );
            }

            int count = existing.incrementFailure(effectiveNow, errorMsg, throwable, traceId);
            boolean periodic = existing.tryTriggerPeriodicAlert(effectiveNow, effectiveWindow);
            AlertAction action = periodic ? AlertAction.PERIODIC_SUMMARY : AlertAction.SUPPRESSED;
            return new AlertDecision(
                    action,
                    count,
                    existing.getFirstFailureTime(),
                    existing.getLastFailureTime(),
                    existing.getLastAlertTime(),
                    existing.getLatestErrorMsg(),
                    existing.getLatestTraceId()
            );
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public RecoverySnapshot clearOnSuccess(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return null;
        }
        String key = jobName.trim();
        ReentrantLock lock = stripeLockFor(key);
        lock.lock();
        try {
            JobAlertState removed = stateMap.remove(key);
            if (removed == null) {
                return null;
            }
            return new RecoverySnapshot(
                    key,
                    removed.getFirstFailureTime(),
                    removed.getLastFailureTime(),
                    removed.getLastAlertTime(),
                    removed.getFailureCount(),
                    removed.getLatestErrorMsg(),
                    removed.getLatestTraceId()
            );
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public JobAlertState getState(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return null;
        }
        return stateMap.get(jobName.trim());
    }

    @Override
    public void reset(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return;
        }
        String key = jobName.trim();
        ReentrantLock lock = stripeLockFor(key);
        lock.lock();
        try {
            stateMap.remove(key);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public void clearAll() {
        stateMap.clear();
    }

    @Override
    public String getStoreName() {
        return "LOCAL";
    }

    private void evictOldestIfFull() {
        if (stateMap.size() < maxEntries) {
            return;
        }
        String oldestKey = null;
        Instant oldestTime = null;
        for (java.util.Map.Entry<String, JobAlertState> entry : stateMap.entrySet()) {
            JobAlertState st = entry.getValue();
            Instant lastTime = st != null ? st.getLastFailureTime() : null;
            if (oldestKey == null || (lastTime != null && (oldestTime == null || lastTime.isBefore(oldestTime)))) {
                oldestKey = entry.getKey();
                oldestTime = lastTime;
            }
        }
        if (oldestKey != null) {
            stateMap.remove(oldestKey);
        }
    }

    private static Duration normalizeWindow(Duration silenceWindow) {
        if (silenceWindow != null && !silenceWindow.isNegative() && !silenceWindow.isZero()) {
            return silenceWindow;
        }
        return Duration.ofMinutes(5);
    }
}
