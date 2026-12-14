package io.github.atengk.boot.oauth2.server.store;

import io.github.atengk.boot.oauth2.server.model.OAuth2ConsentRecord;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;

import java.time.Clock;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于 {@link ReentrantLock} 虚拟线程安全与 LRU 有界容量的内存授权同意记录存储实现
 * 以 {@code (subjectId, tenantId, clientId)} 三元组作为多租户完全隔离键，单节点开箱即用
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryOAuth2ConsentStore implements OAuth2ConsentStore {

    private final long maxEntries;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<ConsentKey, OAuth2ConsentRecord> consents = new LinkedHashMap<>(64, 0.75f, true);

    public InMemoryOAuth2ConsentStore() {
        this(100_000L, Clock.systemUTC());
    }

    public InMemoryOAuth2ConsentStore(long maxEntries, Clock clock) {
        this.maxEntries = maxEntries > 0 ? maxEntries : 100_000L;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public void saveConsent(OAuth2ConsentRecord consent) {
        if (consent == null) {
            return;
        }
        ConsentKey key = new ConsentKey(consent.getSubjectId(), normalizeTenant(consent.getTenantId()), consent.getClientId());
        lock.lock();
        try {
            if (!consents.containsKey(key) && consents.size() >= maxEntries) {
                evictExpiredLocked();
                while (consents.size() >= maxEntries) {
                    Iterator<Map.Entry<ConsentKey, OAuth2ConsentRecord>> it = consents.entrySet().iterator();
                    if (!it.hasNext()) {
                        break;
                    }
                    it.next();
                    it.remove();
                }
            }
            consents.put(key, consent);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public OAuth2ConsentRecord findConsent(String subjectId, String tenantId, String clientId) {
        if (subjectId == null || subjectId.isBlank() || clientId == null || clientId.isBlank()) {
            return null;
        }
        ConsentKey key = new ConsentKey(subjectId.trim(), normalizeTenant(tenantId), clientId.trim());
        lock.lock();
        try {
            OAuth2ConsentRecord record = consents.get(key);
            if (record == null) {
                return null;
            }
            if (record.isExpired(clock.instant())) {
                consents.remove(key);
                return null;
            }
            return record;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void revokeConsent(String subjectId, String tenantId, String clientId) {
        if (subjectId == null || subjectId.isBlank() || clientId == null || clientId.isBlank()) {
            return;
        }
        ConsentKey key = new ConsentKey(subjectId.trim(), normalizeTenant(tenantId), clientId.trim());
        lock.lock();
        try {
            consents.remove(key);
        } finally {
            lock.unlock();
        }
    }

    private void evictExpiredLocked() {
        var now = clock.instant();
        Iterator<Map.Entry<ConsentKey, OAuth2ConsentRecord>> it = consents.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().isExpired(now)) {
                it.remove();
            }
        }
    }

    private static String normalizeTenant(String tenantId) {
        return (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : "";
    }

    private record ConsentKey(String subjectId, String tenantId, String clientId) {
    }
}
