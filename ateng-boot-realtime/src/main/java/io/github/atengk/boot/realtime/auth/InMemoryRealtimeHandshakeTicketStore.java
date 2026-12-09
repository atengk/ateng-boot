package io.github.atengk.boot.realtime.auth;

import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于单 {@link ReentrantLock} 与有界容量的纯内存握手短票据存储实现
 * <p>
 * 在无 Redis 或单机部署模式下提供线程安全、虚拟线程友好（无 {@code synchronized} Pinning）的
 * 单次消费语义，并严格受 {@code maxEntries} 容量上限约束防止恶意签发导致 OOM。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class InMemoryRealtimeHandshakeTicketStore implements RealtimeHandshakeTicketStore {

    private final int maxEntries;
    private final ReentrantLock storeLock = new ReentrantLock();
    private final Map<String, TicketEntry> entries = new LinkedHashMap<>(16, 0.75f, false);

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
        long expiresAt = System.currentTimeMillis() + Math.max(1L, ttl.toMillis());
        storeLock.lock();
        try {
            long now = System.currentTimeMillis();
            purgeExpiredLocked(now);
            while (entries.size() >= maxEntries) {
                Iterator<Map.Entry<String, TicketEntry>> it = entries.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
            entries.put(ticketId, new TicketEntry(ticket, expiresAt));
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
        storeLock.lock();
        try {
            removed = entries.remove(ticketId);
        } finally {
            if (storeLock.isHeldByCurrentThread()) {
                storeLock.unlock();
            }
        }
        if (removed == null || System.currentTimeMillis() > removed.expiresAt()) {
            return null;
        }
        return removed.ticket();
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

    private void purgeExpiredLocked(long now) {
        Iterator<Map.Entry<String, TicketEntry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (now > it.next().getValue().expiresAt()) {
                it.remove();
            }
        }
    }

    private record TicketEntry(RealtimeHandshakeTicket ticket, long expiresAt) {
        private TicketEntry {
            Objects.requireNonNull(ticket, "ticket must not be null");
        }
    }
}
