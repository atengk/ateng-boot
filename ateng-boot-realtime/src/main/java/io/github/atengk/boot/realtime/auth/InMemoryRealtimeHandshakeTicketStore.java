package io.github.atengk.boot.realtime.auth;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于单 {@link ReentrantLock}、单调时钟与有界容量的纯内存握手短票据存储实现
 * <p>
 * 在无 Redis 或单机部署模式下提供线程安全、虚拟线程友好（无 {@code synchronized} Pinning）的
 * 单次消费、对称删除与撤销水位语义；采用 {@link System#nanoTime()} 免疫 NTP 墙钟回拨，
 * 实施节流过期清理（避免每次写入全表 O(N) 扫描）与防御拷贝隔离。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class InMemoryRealtimeHandshakeTicketStore implements RealtimeHandshakeTicketStore {

    private static final long PURGE_INTERVAL_NANOS = Duration.ofSeconds(5).toNanos();
    private static final int PURGE_WRITE_STRIDE = 64;

    private final int maxEntries;
    private final ReentrantLock storeLock = new ReentrantLock();
    private final Map<String, TicketEntry> entries = new LinkedHashMap<>(16, 0.75f, false);
    private final Map<String, RevocationEntry> revocations = new LinkedHashMap<>(16, 0.75f, false);

    private long lastPurgeNanos = System.nanoTime();
    private int writesSincePurge = 0;

    public InMemoryRealtimeHandshakeTicketStore() {
        this(10_000);
    }

    public InMemoryRealtimeHandshakeTicketStore(int maxEntries) {
        if (maxEntries < 1) {
            throw new IllegalArgumentException("maxEntries must be >= 1: " + maxEntries);
        }
        this.maxEntries = maxEntries;
    }

    @Override
    public void save(String ticketId, RealtimeHandshakeTicket ticket, Duration ttl) {
        if (ticketId == null || ticketId.isBlank() || ticket == null || ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Invalid handshake ticket save arguments");
        }
        long ttlNanos = Math.max(1_000_000L, ttl.toNanos());
        RealtimeHandshakeTicket defensiveCopy = ticket.copy();
        storeLock.lock();
        try {
            long nowNanos = System.nanoTime();
            long expiresAtNanos = nowNanos + ttlNanos;
            writesSincePurge++;
            if (entries.size() >= maxEntries
                    || writesSincePurge >= PURGE_WRITE_STRIDE
                    || (nowNanos - lastPurgeNanos) >= PURGE_INTERVAL_NANOS) {
                purgeExpiredLocked(nowNanos);
            }
            while (entries.size() >= maxEntries) {
                Iterator<Map.Entry<String, TicketEntry>> it = entries.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
            entries.put(ticketId, new TicketEntry(defensiveCopy, expiresAtNanos));
        } finally {
            if (storeLock.isHeldByCurrentThread()) {
                storeLock.unlock();
            }
        }
    }

    @Override
    public RealtimeHandshakeTicket consume(String ticketId) {
        if (ticketId == null || ticketId.isBlank()) {
            return null;
        }
        TicketEntry removed;
        long nowNanos;
        storeLock.lock();
        try {
            removed = entries.remove(ticketId);
            nowNanos = System.nanoTime();
        } finally {
            if (storeLock.isHeldByCurrentThread()) {
                storeLock.unlock();
            }
        }
        if (removed == null || (nowNanos - removed.expiresAtNanos()) > 0L) {
            return null;
        }
        return removed.ticket().copy();
    }

    @Override
    public boolean delete(String ticketId) {
        if (ticketId == null || ticketId.isBlank()) {
            return false;
        }
        storeLock.lock();
        try {
            return entries.remove(ticketId) != null;
        } finally {
            if (storeLock.isHeldByCurrentThread()) {
                storeLock.unlock();
            }
        }
    }

    @Override
    public void markRevoked(String revocationKey, long revokedAtMillis, Duration ttl) {
        if (revocationKey == null || revocationKey.isBlank() || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        long ttlNanos = Math.max(1_000_000L, ttl.toNanos());
        storeLock.lock();
        try {
            long nowNanos = System.nanoTime();
            purgeExpiredRevocationsLocked(nowNanos);
            while (revocations.size() >= maxEntries) {
                Iterator<Map.Entry<String, RevocationEntry>> it = revocations.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
            RevocationEntry existing = revocations.get(revocationKey);
            long effectiveRevokedAt = existing != null
                    ? Math.max(existing.revokedAtMillis(), revokedAtMillis)
                    : revokedAtMillis;
            revocations.put(revocationKey, new RevocationEntry(effectiveRevokedAt, nowNanos + ttlNanos));
        } finally {
            if (storeLock.isHeldByCurrentThread()) {
                storeLock.unlock();
            }
        }
    }

    @Override
    public long getRevokedAfter(String revocationKey) {
        if (revocationKey == null || revocationKey.isBlank()) {
            return 0L;
        }
        storeLock.lock();
        try {
            RevocationEntry entry = revocations.get(revocationKey);
            if (entry == null) {
                return 0L;
            }
            if ((System.nanoTime() - entry.expiresAtNanos()) > 0L) {
                revocations.remove(revocationKey);
                return 0L;
            }
            return entry.revokedAtMillis();
        } finally {
            if (storeLock.isHeldByCurrentThread()) {
                storeLock.unlock();
            }
        }
    }

    /**
     * 获取当前存储的条目数量（主要用于容量与清理测试验证）
     */
    public int size() {
        storeLock.lock();
        try {
            return entries.size();
        } finally {
            if (storeLock.isHeldByCurrentThread()) {
                storeLock.unlock();
            }
        }
    }

    private void purgeExpiredLocked(long nowNanos) {
        Iterator<Map.Entry<String, TicketEntry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if ((nowNanos - it.next().getValue().expiresAtNanos()) > 0L) {
                it.remove();
            }
        }
        purgeExpiredRevocationsLocked(nowNanos);
        lastPurgeNanos = nowNanos;
        writesSincePurge = 0;
    }

    private void purgeExpiredRevocationsLocked(long nowNanos) {
        Iterator<Map.Entry<String, RevocationEntry>> it = revocations.entrySet().iterator();
        while (it.hasNext()) {
            if ((nowNanos - it.next().getValue().expiresAtNanos()) > 0L) {
                it.remove();
            }
        }
    }

    private record TicketEntry(RealtimeHandshakeTicket ticket, long expiresAtNanos) {
        private TicketEntry {
            Objects.requireNonNull(ticket, "ticket must not be null");
        }
    }

    private record RevocationEntry(long revokedAtMillis, long expiresAtNanos) {
    }
}
