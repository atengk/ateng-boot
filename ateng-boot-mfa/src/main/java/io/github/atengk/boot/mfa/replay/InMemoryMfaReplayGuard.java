package io.github.atengk.boot.mfa.replay;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.core.TotpEngine;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.properties.MfaProperties;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 纯 JDK 17 虚拟线程安全的单机有界内存 {@link MfaReplayGuard} 实现
 * <p>
 * 全链路采用 {@link ReentrantLock} 替代 {@code synchronized} 以彻底消除 JDK 21+ 虚拟线程 Carrier Pinning，
 * 支持可注入 {@link Clock} 实现零睡眠确定性时间窗单测，并通过满容先清过期、再淘汰最早到期条目的有界保护防 OOM。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class InMemoryMfaReplayGuard implements MfaReplayGuard {

    private final int maxEntries;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, ReplayEntry> entries = new HashMap<>(64);

    /**
     * 使用默认容量上限（50000）与 UTC 系统时钟构造
     */
    public InMemoryMfaReplayGuard() {
        this(50_000, Clock.systemUTC());
    }

    /**
     * 指定最大缓存条目上限构造
     *
     * @param maxEntries 最大缓存条目上限（必须 {@code >= 1}）
     */
    public InMemoryMfaReplayGuard(int maxEntries) {
        this(maxEntries, Clock.systemUTC());
    }

    /**
     * 全参构造（支持注入 {@link Clock} 消除时间窗口测试抖动）
     *
     * @param maxEntries 最大缓存条目上限（必须 {@code >= 1}）
     * @param clock      时间源（为空时回退 {@link Clock#systemUTC()}）
     */
    public InMemoryMfaReplayGuard(int maxEntries, Clock clock) {
        if (maxEntries < 1) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "单机防重放缓存最大容量 maxEntries 必须大于等于 1，实际值: " + maxEntries);
        }
        this.maxEntries = maxEntries;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public boolean tryAcquire(String subjectKey, long acceptedStep, Duration ttl) {
        String normalizedKey = validateSubjectKey(subjectKey);
        validateAcceptedStep(acceptedStep);
        long ttlMillis = validatePositiveTtlMillis(ttl);
        long nowMillis = clock.millis();
        long expiresAtMillis = ttlMillis > Long.MAX_VALUE - nowMillis ? Long.MAX_VALUE : nowMillis + ttlMillis;

        lock.lock();
        try {
            ReplayEntry existing = entries.get(normalizedKey);
            if (existing != null) {
                if (!existing.isExpired(nowMillis) && existing.lastAcceptedStep >= acceptedStep) {
                    return false;
                }
                entries.put(normalizedKey, new ReplayEntry(acceptedStep, expiresAtMillis));
                return true;
            }

            if (entries.size() >= maxEntries) {
                evictExpiredLocked(nowMillis);
                if (entries.size() >= maxEntries) {
                    evictEarliestExpiringLocked();
                }
            }
            entries.put(normalizedKey, new ReplayEntry(acceptedStep, expiresAtMillis));
            return true;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public void clear(String subjectKey) {
        String normalizedKey = validateSubjectKey(subjectKey);
        lock.lock();
        try {
            entries.remove(normalizedKey);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public Long getLastAcceptedStep(String subjectKey) {
        String normalizedKey = validateSubjectKey(subjectKey);
        long nowMillis = clock.millis();
        lock.lock();
        try {
            ReplayEntry entry = entries.get(normalizedKey);
            if (entry == null) {
                return null;
            }
            if (entry.isExpired(nowMillis)) {
                entries.remove(normalizedKey);
                return null;
            }
            return entry.lastAcceptedStep;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 清理过期条目并返回当前有效记录数（主要用于监控观测与测试断言）
     *
     * @return 当前尚未过期的防重放记录数
     */
    public int size() {
        long nowMillis = clock.millis();
        lock.lock();
        try {
            evictExpiredLocked(nowMillis);
            return entries.size();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 清空内存中的全部防重放水位记录（主要用于测试隔离）
     */
    public void clearAll() {
        lock.lock();
        try {
            entries.clear();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 校验并返回规整后的主体键
     *
     * @param subjectKey 主体标识
     * @return 去首尾空白的主体标识
     */
    public static String validateSubjectKey(String subjectKey) {
        if (subjectKey == null || subjectKey.isBlank()) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "防重放主体标识 subjectKey 不能为空");
        }
        if (MfaProperties.containsControlChar(subjectKey)) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "防重放主体标识 subjectKey 不允许包含控制字符");
        }
        return subjectKey.trim();
    }

    /**
     * 校验服务端时间步长合法性
     *
     * @param acceptedStep 时间步长
     */
    public static void validateAcceptedStep(long acceptedStep) {
        if (acceptedStep < 0L || acceptedStep > TotpEngine.MAX_SAFE_STEP) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "防重放时间步长 acceptedStep 必须在 [0, " + TotpEngine.MAX_SAFE_STEP + "] 范围内，实际值: "
                            + acceptedStep);
        }
    }

    /**
     * 校验防重放记录 TTL 合法性并换算为正毫秒数
     *
     * @param ttl 过期时长
     * @return 毫秒时长（>= 1）
     */
    public static long validatePositiveTtlMillis(Duration ttl) {
        if (ttl == null || ttl.isNegative() || ttl.isZero()) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "防重放记录 ttl 必须为正数");
        }
        long millis = ttl.toMillis();
        if (millis <= 0L) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "防重放记录 ttl 不能小于 1 毫秒: " + ttl);
        }
        return millis;
    }

    private void evictExpiredLocked(long nowMillis) {
        Iterator<Map.Entry<String, ReplayEntry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().isExpired(nowMillis)) {
                iterator.remove();
            }
        }
    }

    private void evictEarliestExpiringLocked() {
        String targetKey = null;
        long minExpiresAt = Long.MAX_VALUE;
        for (Map.Entry<String, ReplayEntry> item : entries.entrySet()) {
            if (targetKey == null || item.getValue().expiresAtMillis < minExpiresAt) {
                targetKey = item.getKey();
                minExpiresAt = item.getValue().expiresAtMillis;
            }
        }
        if (targetKey != null) {
            entries.remove(targetKey);
        }
    }

    private record ReplayEntry(long lastAcceptedStep, long expiresAtMillis) {
        boolean isExpired(long nowMillis) {
            return nowMillis >= expiresAtMillis;
        }
    }
}
