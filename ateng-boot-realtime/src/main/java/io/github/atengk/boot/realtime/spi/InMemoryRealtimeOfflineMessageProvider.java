package io.github.atengk.boot.realtime.spi;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于内存的有界离线消息提供者
 * <p>
 * 双重防 OOM 物理护栏：单用户最大保留条数（{@code maxMessagesPerUser}）与全局最大用户邮箱上限（{@code maxLocalUsers}），
 * 叠加单条体积限制（{@code maxMessageSize}）、实时 TTL 过滤（含 {@link #getOfflineMessageCount} 一致性口径）及可选多租户隔离。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class InMemoryRealtimeOfflineMessageProvider implements RealtimeOfflineMessageProvider {

    private final int maxMessagesPerUser;
    private final Duration ttl;
    private final int maxLocalUsers;
    private final long maxMessageSizeBytes;
    private final boolean tenantIsolated;
    private final RealtimeMetricsRecorder metricsRecorder;
    private final Map<String, UserMailbox> messageMap = new ConcurrentHashMap<>();
    private final ReentrantLock evictionLock = new ReentrantLock();

    public InMemoryRealtimeOfflineMessageProvider(RealtimeProperties properties) {
        this(properties, RealtimeMetricsRecorder.NOOP);
    }

    public InMemoryRealtimeOfflineMessageProvider(RealtimeProperties properties, RealtimeMetricsRecorder metricsRecorder) {
        this(
                properties != null && properties.getOffline() != null ? properties.getOffline().getMaxMessagesPerUser() : 100,
                properties != null && properties.getOffline() != null ? properties.getOffline().getTtl() : Duration.ofDays(7),
                properties != null && properties.getOffline() != null ? properties.getOffline().getMaxLocalUsers() : 10_000,
                properties != null && properties.getOffline() != null && properties.getOffline().getMaxMessageSize() != null
                        ? properties.getOffline().getMaxMessageSize().toBytes()
                        : 64L * 1024L,
                properties != null && properties.getOffline() != null && properties.getOffline().isTenantIsolated(),
                metricsRecorder
        );
    }

    public InMemoryRealtimeOfflineMessageProvider(int maxMessagesPerUser, Duration ttl) {
        this(maxMessagesPerUser, ttl, 10_000, 64L * 1024L, false, RealtimeMetricsRecorder.NOOP);
    }

    public InMemoryRealtimeOfflineMessageProvider(int maxMessagesPerUser,
                                                  Duration ttl,
                                                  int maxLocalUsers,
                                                  long maxMessageSizeBytes,
                                                  boolean tenantIsolated,
                                                  RealtimeMetricsRecorder metricsRecorder) {
        this.maxMessagesPerUser = Math.max(1, maxMessagesPerUser);
        this.ttl = ttl != null ? ttl : Duration.ofDays(7);
        this.maxLocalUsers = Math.max(1, maxLocalUsers);
        this.maxMessageSizeBytes = maxMessageSizeBytes;
        this.tenantIsolated = tenantIsolated;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    @Override
    public void saveOfflineMessage(Object userId, RealtimeMessage<?> message) {
        saveOfflineMessage(userId, null, message);
    }

    @Override
    public void saveOfflineMessage(Object userId, Long tenantId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return;
        }
        if (message.getTimestamp() == null || message.getTimestamp() <= 0) {
            message.setTimestamp(System.currentTimeMillis());
        }
        if (message.getId() == null || message.getId().isBlank()) {
            message.setId(IdUtil.fastSimpleUUID());
        }
        if (maxMessageSizeBytes > 0L) {
            int sizeBytes = JsonUtil.toJsonString(message).getBytes(StandardCharsets.UTF_8).length;
            if (sizeBytes > maxMessageSizeBytes) {
                metricsRecorder.recordOfflineOperation("reject", "error");
                log.warn("[Realtime-Offline] 单条离线消息体积超出上限 ({}B > {}B)，已拒绝写入: userId={}, messageId={}",
                        sizeBytes, maxMessageSizeBytes, userId, message.getId());
                return;
            }
        }
        String key = buildMailboxKey(userId, tenantId);
        ensureLocalUserCapacity(key);
        while (true) {
            UserMailbox mailbox = messageMap.computeIfAbsent(key, k -> new UserMailbox());
            mailbox.lock.lock();
            try {
                if (mailbox.retired) {
                    continue;
                }
                long now = System.currentTimeMillis();
                long ttlMillis = ttl.toMillis();
                if (ttlMillis > 0) {
                    mailbox.deque.removeIf(msg -> isExpired(msg, now, ttlMillis));
                }
                while (mailbox.deque.size() >= maxMessagesPerUser) {
                    mailbox.deque.pollFirst();
                }
                mailbox.deque.offerLast(message);
                mailbox.lastUpdatedAt = now;
                metricsRecorder.recordOfflineOperation("save", "ok");
                return;
            } finally {
                if (mailbox.lock.isHeldByCurrentThread()) {
                    mailbox.lock.unlock();
                }
            }
        }
    }

    @Override
    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId) {
        return pullAndClearOfflineMessages(userId, null);
    }

    @Override
    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId, Long tenantId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        String key = buildMailboxKey(userId, tenantId);
        UserMailbox mailbox = messageMap.get(key);
        if (mailbox == null) {
            return Collections.emptyList();
        }
        mailbox.lock.lock();
        try {
            if (mailbox.retired || mailbox.deque.isEmpty()) {
                mailbox.retired = true;
                messageMap.remove(key, mailbox);
                return Collections.emptyList();
            }
            long now = System.currentTimeMillis();
            long ttlMillis = ttl.toMillis();
            List<RealtimeMessage<?>> result = new ArrayList<>(mailbox.deque.size());
            for (RealtimeMessage<?> msg : mailbox.deque) {
                if (!isExpired(msg, now, ttlMillis)) {
                    result.add(msg);
                }
            }
            mailbox.deque.clear();
            mailbox.retired = true;
            messageMap.remove(key, mailbox);
            metricsRecorder.recordOfflineOperation("pull", "ok");
            return Collections.unmodifiableList(result);
        } finally {
            if (mailbox.lock.isHeldByCurrentThread()) {
                mailbox.lock.unlock();
            }
        }
    }

    @Override
    public void restoreOfflineMessages(Object userId, Long tenantId, List<RealtimeMessage<?>> messages) {
        if (userId == null || messages == null || messages.isEmpty()) {
            return;
        }
        for (RealtimeMessage<?> msg : messages) {
            if (msg != null) {
                saveOfflineMessage(userId, tenantId, msg);
            }
        }
        metricsRecorder.recordOfflineOperation("restore", "ok");
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, long fromTimestamp) {
        return getOfflineMessagesSince(userId, null, fromTimestamp);
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, Long tenantId, long fromTimestamp) {
        if (userId == null) {
            return Collections.emptyList();
        }
        UserMailbox mailbox = messageMap.get(buildMailboxKey(userId, tenantId));
        if (mailbox == null) {
            return Collections.emptyList();
        }
        mailbox.lock.lock();
        try {
            if (mailbox.retired || mailbox.deque.isEmpty()) {
                return Collections.emptyList();
            }
            long now = System.currentTimeMillis();
            long ttlMillis = ttl.toMillis();
            List<RealtimeMessage<?>> result = new ArrayList<>(mailbox.deque.size());
            for (RealtimeMessage<?> msg : mailbox.deque) {
                if (msg.getTimestamp() != null) {
                    if (isExpired(msg, now, ttlMillis)) {
                        continue;
                    }
                    if (msg.getTimestamp() > fromTimestamp) {
                        result.add(msg);
                    }
                }
            }
            metricsRecorder.recordOfflineOperation("replay", "ok");
            return Collections.unmodifiableList(result);
        } finally {
            if (mailbox.lock.isHeldByCurrentThread()) {
                mailbox.lock.unlock();
            }
        }
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessages(Object userId) {
        return getOfflineMessages(userId, null);
    }

    @Override
    public List<RealtimeMessage<?>> getOfflineMessages(Object userId, Long tenantId) {
        return getOfflineMessagesSince(userId, tenantId, 0L);
    }

    @Override
    public void clearOfflineMessages(Object userId) {
        clearOfflineMessages(userId, null);
    }

    @Override
    public void clearOfflineMessages(Object userId, Long tenantId) {
        if (userId == null) {
            return;
        }
        String key = buildMailboxKey(userId, tenantId);
        UserMailbox mailbox = messageMap.get(key);
        if (mailbox == null) {
            return;
        }
        mailbox.lock.lock();
        try {
            mailbox.deque.clear();
            mailbox.retired = true;
            messageMap.remove(key, mailbox);
        } finally {
            if (mailbox.lock.isHeldByCurrentThread()) {
                mailbox.lock.unlock();
            }
        }
    }

    @Override
    public int getOfflineMessageCount(Object userId) {
        return getOfflineMessageCount(userId, null);
    }

    @Override
    public int getOfflineMessageCount(Object userId, Long tenantId) {
        if (userId == null) {
            return 0;
        }
        UserMailbox mailbox = messageMap.get(buildMailboxKey(userId, tenantId));
        if (mailbox == null) {
            return 0;
        }
        mailbox.lock.lock();
        try {
            if (mailbox.retired || mailbox.deque.isEmpty()) {
                return 0;
            }
            long now = System.currentTimeMillis();
            long ttlMillis = ttl.toMillis();
            if (ttlMillis > 0) {
                mailbox.deque.removeIf(msg -> isExpired(msg, now, ttlMillis));
            }
            return mailbox.deque.size();
        } finally {
            if (mailbox.lock.isHeldByCurrentThread()) {
                mailbox.lock.unlock();
            }
        }
    }

    /**
     * 获取当前内存中缓存的离线用户邮箱总数（供边界测试与诊断观测）
     */
    public int getCachedUserCount() {
        return messageMap.size();
    }

    private void ensureLocalUserCapacity(String targetKey) {
        if (messageMap.containsKey(targetKey) || messageMap.size() < maxLocalUsers) {
            return;
        }
        evictionLock.lock();
        try {
            if (messageMap.containsKey(targetKey) || messageMap.size() < maxLocalUsers) {
                return;
            }
            long now = System.currentTimeMillis();
            long ttlMillis = ttl.toMillis();
            // 1. 优先清理全部已过期/空邮箱
            for (Map.Entry<String, UserMailbox> entry : messageMap.entrySet()) {
                UserMailbox box = entry.getValue();
                if (box.lock.tryLock()) {
                    try {
                        if (ttlMillis > 0) {
                            box.deque.removeIf(msg -> isExpired(msg, now, ttlMillis));
                        }
                        if (box.deque.isEmpty()) {
                            box.retired = true;
                            messageMap.remove(entry.getKey(), box);
                        }
                    } finally {
                        if (box.lock.isHeldByCurrentThread()) {
                            box.lock.unlock();
                        }
                    }
                }
            }
            // 2. 仍超限时按最久未更新时间戳淘汰最旧邮箱，防单机 OOM
            while (messageMap.size() >= maxLocalUsers) {
                String oldestKey = null;
                UserMailbox oldestBox = null;
                long oldestTime = Long.MAX_VALUE;
                for (Map.Entry<String, UserMailbox> entry : messageMap.entrySet()) {
                    long updated = entry.getValue().lastUpdatedAt;
                    if (updated < oldestTime) {
                        oldestTime = updated;
                        oldestKey = entry.getKey();
                        oldestBox = entry.getValue();
                    }
                }
                if (oldestKey == null || oldestBox == null) {
                    break;
                }
                oldestBox.lock.lock();
                try {
                    oldestBox.deque.clear();
                    oldestBox.retired = true;
                    messageMap.remove(oldestKey, oldestBox);
                } finally {
                    if (oldestBox.lock.isHeldByCurrentThread()) {
                        oldestBox.lock.unlock();
                    }
                }
            }
        } finally {
            if (evictionLock.isHeldByCurrentThread()) {
                evictionLock.unlock();
            }
        }
    }

    private String buildMailboxKey(Object userId, Long tenantId) {
        if (tenantIsolated && tenantId != null) {
            return "t:" + tenantId + ":" + userId;
        }
        return String.valueOf(userId);
    }

    private boolean isExpired(RealtimeMessage<?> msg, long now, long ttlMillis) {
        return msg.getTimestamp() != null && ttlMillis > 0 && (now - msg.getTimestamp() > ttlMillis);
    }

    private static final class UserMailbox {
        private final ReentrantLock lock = new ReentrantLock();
        private final Deque<RealtimeMessage<?>> deque = new ArrayDeque<>();
        private volatile long lastUpdatedAt = System.currentTimeMillis();
        private boolean retired = false;
    }
}
