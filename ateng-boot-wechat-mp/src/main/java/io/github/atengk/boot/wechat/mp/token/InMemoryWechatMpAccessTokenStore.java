package io.github.atengk.boot.wechat.mp.token;

import io.github.atengk.boot.core.util.IdUtil;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 纯 JDK 17 有界 LRU+TTL 访问令牌内存存储实现
 * 全链路采用 {@link ReentrantLock} 杜绝虚拟线程 Carrier Pinning，支持注入 {@link Clock} 实现确定性过期验证
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class InMemoryWechatMpAccessTokenStore implements WechatMpAccessTokenStore {

    private final int maxCapacity;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, TokenEntry> tokens;
    private final Map<String, Long> cooldownExpireAt;
    private final Map<String, LockEntry> locks;

    public InMemoryWechatMpAccessTokenStore(int maxCapacity) {
        this(maxCapacity, Clock.systemUTC());
    }

    public InMemoryWechatMpAccessTokenStore(int maxCapacity, Clock clock) {
        this.maxCapacity = Math.max(1, maxCapacity);
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.tokens = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, TokenEntry> eldest) {
                return size() > InMemoryWechatMpAccessTokenStore.this.maxCapacity;
            }
        };
        this.cooldownExpireAt = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                return size() > InMemoryWechatMpAccessTokenStore.this.maxCapacity;
            }
        };
        this.locks = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, LockEntry> eldest) {
                return size() > InMemoryWechatMpAccessTokenStore.this.maxCapacity;
            }
        };
    }

    @Override
    public String get(String appId) {
        if (appId == null || appId.isBlank()) {
            return null;
        }
        lock.lock();
        try {
            TokenEntry entry = tokens.get(appId);
            if (entry == null) {
                return null;
            }
            if (clock.millis() >= entry.expireAtMillis) {
                tokens.remove(appId);
                return null;
            }
            return entry.token;
        } finally {
            unlockDefensively();
        }
    }

    @Override
    public void put(String appId, String accessToken, Duration ttl) {
        if (appId == null || appId.isBlank() || accessToken == null || accessToken.isBlank()
                || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        lock.lock();
        try {
            long expireAt = clock.millis() + ttl.toMillis();
            tokens.put(appId, new TokenEntry(accessToken, expireAt));
        } finally {
            unlockDefensively();
        }
    }

    @Override
    public void evict(String appId) {
        if (appId == null || appId.isBlank()) {
            return;
        }
        lock.lock();
        try {
            tokens.remove(appId);
        } finally {
            unlockDefensively();
        }
    }

    @Override
    public String tryLock(String appId, Duration lockTimeout) {
        if (appId == null || appId.isBlank()) {
            return null;
        }
        long timeoutMillis = (lockTimeout != null && !lockTimeout.isZero() && !lockTimeout.isNegative())
                ? lockTimeout.toMillis() : 15_000L;
        lock.lock();
        try {
            long now = clock.millis();
            LockEntry existing = locks.get(appId);
            if (existing != null && now < existing.expireAtMillis) {
                return null;
            }
            String token = "local:" + IdUtil.fastSimpleUUID();
            locks.put(appId, new LockEntry(token, now + timeoutMillis));
            return token;
        } finally {
            unlockDefensively();
        }
    }

    @Override
    public void unlock(String appId, String lockToken) {
        if (appId == null || appId.isBlank() || lockToken == null || lockToken.isBlank()) {
            return;
        }
        lock.lock();
        try {
            LockEntry existing = locks.get(appId);
            if (existing != null && lockToken.equals(existing.token)) {
                locks.remove(appId);
            }
        } finally {
            unlockDefensively();
        }
    }

    @Override
    public boolean tryAcquireForceRefreshCooldown(String appId, Duration cooldown) {
        if (appId == null || appId.isBlank()) {
            return true;
        }
        if (cooldown == null || cooldown.isZero() || cooldown.isNegative()) {
            return true;
        }
        lock.lock();
        try {
            long now = clock.millis();
            Long expireAt = cooldownExpireAt.get(appId);
            if (expireAt != null && now < expireAt) {
                return false;
            }
            cooldownExpireAt.put(appId, now + cooldown.toMillis());
            return true;
        } finally {
            unlockDefensively();
        }
    }

    private void unlockDefensively() {
        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }

    private record TokenEntry(String token, long expireAtMillis) {
    }

    private record LockEntry(String token, long expireAtMillis) {
    }
}
