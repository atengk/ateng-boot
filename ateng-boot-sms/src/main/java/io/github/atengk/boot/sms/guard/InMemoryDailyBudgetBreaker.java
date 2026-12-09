package io.github.atengk.boot.sms.guard;

import io.github.atengk.boot.sms.event.SmsBudgetExceededEvent;
import io.github.atengk.boot.sms.exception.SmsBudgetExceededException;
import io.github.atengk.boot.sms.properties.SmsGuardProperties;
import io.github.atengk.boot.sms.support.BoundedLruMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 纯内存单日成本预算熔断器默认实现
 * 基于原子 CAS 循环与受管有界 LRU 锁容器（{@link BoundedLruMap}）实现跨日自动翻转与按作用域隔离统计，
 * 全程避免使用 synchronized，保障高并发与虚拟线程运行时下的安全性与单测离线自洽
 *
 * @author Ateng
 * @since 2026-11-02
 */
@Slf4j
public class InMemoryDailyBudgetBreaker implements DailyBudgetBreaker {

    private final SmsGuardProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final AtomicLong currentCount = new AtomicLong(0);
    private final AtomicReference<LocalDate> currentDate;
    private final BoundedLruMap<String, ScopedCounter> scopedCounters;

    public InMemoryDailyBudgetBreaker(SmsGuardProperties properties, ApplicationEventPublisher eventPublisher, Clock clock) {
        this.properties = properties != null ? properties : new SmsGuardProperties();
        this.eventPublisher = eventPublisher;
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.currentDate = new AtomicReference<>(LocalDate.now(this.clock));
        this.scopedCounters = new BoundedLruMap<>(this.properties.getInMemoryMaxEntries());
    }

    public InMemoryDailyBudgetBreaker(SmsGuardProperties properties, ApplicationEventPublisher eventPublisher) {
        this(properties, eventPublisher, Clock.systemDefaultZone());
    }

    public InMemoryDailyBudgetBreaker(SmsGuardProperties properties) {
        this(properties, null, Clock.systemDefaultZone());
    }

    public InMemoryDailyBudgetBreaker() {
        this(new SmsGuardProperties(), null, Clock.systemDefaultZone());
    }

    @Override
    public void checkAndIncrement(int count) throws SmsBudgetExceededException {
        acquireInternal(null, count, 0L, true);
    }

    @Override
    public void checkAndIncrement(String scope, int count) throws SmsBudgetExceededException {
        acquireInternal(scope, count, 0L, true);
    }

    @Override
    public void checkAndIncrement(String scope, long count, long quota) throws SmsBudgetExceededException {
        acquireInternal(scope, count, quota, true);
    }

    @Override
    public boolean tryAcquire(long count) {
        return acquireInternal(null, count, 0L, false);
    }

    @Override
    public boolean tryAcquire(String scope, long count) {
        return acquireInternal(scope, count, 0L, false);
    }

    @Override
    public boolean tryAcquire(String scope, long count, long quota) {
        return acquireInternal(scope, count, quota, false);
    }

    private boolean acquireInternal(String scope, long count, long quotaOverride, boolean throwOnExceed) {
        if (count <= 0) {
            return true;
        }
        long effectiveQuota = quotaOverride > 0 ? quotaOverride : getDailyMaxQuota();
        String normalizedScope = normalizeScope(scope);
        if (normalizedScope == null) {
            return acquireGlobal(count, effectiveQuota, throwOnExceed);
        }
        return acquireScoped(normalizedScope, count, effectiveQuota, throwOnExceed);
    }

    private boolean acquireGlobal(long count, long effectiveQuota, boolean throwOnExceed) {
        // 跨日自然翻转时自动原子归零，防御并发竞态
        LocalDate today = LocalDate.now(clock);
        LocalDate recordedDate = currentDate.get();
        if (!today.equals(recordedDate)) {
            if (currentDate.compareAndSet(recordedDate, today)) {
                currentCount.set(0);
            }
        }

        if (effectiveQuota <= 0) {
            // 0 表示不设硬上限
            currentCount.addAndGet(count);
            return true;
        }

        // CAS 原子竞争累加防并发超限
        while (true) {
            long current = currentCount.get();
            if (current + count > effectiveQuota) {
                return handleBudgetExceeded(null, effectiveQuota, current, count, throwOnExceed);
            }
            if (currentCount.compareAndSet(current, current + count)) {
                return true;
            }
        }
    }

    private boolean acquireScoped(String scope, long count, long effectiveQuota, boolean throwOnExceed) {
        LocalDate today = LocalDate.now(clock);
        Long rejectedCurrent = scopedCounters.withLock(view -> {
            ScopedCounter counter = view.get(scope);
            if (counter == null || !today.equals(counter.date)) {
                counter = new ScopedCounter(today, 0L);
            }
            long current = counter.count;
            if (effectiveQuota > 0 && current + count > effectiveQuota) {
                return current;
            }
            counter.count = current + count;
            view.put(scope, counter, entry -> !today.equals(entry.date));
            return null;
        });

        if (rejectedCurrent != null) {
            return handleBudgetExceeded(scope, effectiveQuota, rejectedCurrent, count, throwOnExceed);
        }
        return true;
    }

    private boolean handleBudgetExceeded(String scope,
                                         long effectiveQuota,
                                         long current,
                                         long attemptedCount,
                                         boolean throwOnExceed) {
        int attempted = (int) Math.min(Integer.MAX_VALUE, attemptedCount);
        if (throwOnExceed) {
            log.error("[DailyBudgetBreaker] 短信单日累计发信量触发硬熔断 (scope={}, 当前累计: {}, 拟增: {}, 配额上限: {})",
                    scope, current, attemptedCount, effectiveQuota);
        } else {
            log.warn("[DailyBudgetBreaker] 短信单日累计发信量达到上限 (scope={}, 当前累计: {}, 拟增: {}, 配额上限: {})",
                    scope, current, attemptedCount, effectiveQuota);
        }
        if (eventPublisher != null) {
            eventPublisher.publishEvent(
                    new SmsBudgetExceededEvent(this, effectiveQuota, current, attempted, scope)
            );
        }
        if (throwOnExceed) {
            throw new SmsBudgetExceededException(effectiveQuota, current);
        }
        return false;
    }

    private static String normalizeScope(String scope) {
        return (scope != null && !scope.isBlank()) ? scope.trim() : null;
    }

    @Override
    public long getDailyMaxQuota() {
        return properties.getDailyMaxQuota();
    }

    @Override
    public long getCurrentDailyCount() {
        LocalDate today = LocalDate.now(clock);
        return today.equals(currentDate.get()) ? currentCount.get() : 0L;
    }

    @Override
    public long getCurrentDailyCount(String scope) {
        String normalizedScope = normalizeScope(scope);
        if (normalizedScope == null) {
            return getCurrentDailyCount();
        }
        LocalDate today = LocalDate.now(clock);
        return scopedCounters.withLock(view -> {
            ScopedCounter counter = view.get(normalizedScope);
            if (counter == null || !today.equals(counter.date)) {
                return 0L;
            }
            return counter.count;
        });
    }

    @Override
    public void reset() {
        currentCount.set(0);
        currentDate.set(LocalDate.now(clock));
    }

    @Override
    public void reset(String scope) {
        String normalizedScope = normalizeScope(scope);
        if (normalizedScope == null) {
            reset();
            return;
        }
        scopedCounters.remove(normalizedScope);
    }

    private static final class ScopedCounter {
        private final LocalDate date;
        private long count;

        private ScopedCounter(LocalDate date, long count) {
            this.date = date;
            this.count = count;
        }
    }
}
