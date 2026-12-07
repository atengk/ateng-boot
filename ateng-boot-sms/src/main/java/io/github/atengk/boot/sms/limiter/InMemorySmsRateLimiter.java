package io.github.atengk.boot.sms.limiter;

import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.sms.exception.SmsRateLimitException;
import io.github.atengk.boot.sms.properties.SmsRateLimitProperties;
import io.github.atengk.boot.sms.support.BoundedLruMap;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 纯内存本地滑动窗口短信频控限流器
 * 当应用未接入 Redis 或处于单机离线环境时自动启用，基于有界 LRU 与 ReentrantLock 消除 OOM 与虚拟线程 Pinning 风险
 *
 * @author Ateng
 * @since 2026-11-02
 */
@Slf4j
public class InMemorySmsRateLimiter implements SmsRateLimiter {

    private final SmsRateLimitProperties properties;
    private final Clock clock;
    private final BoundedLruMap<String, Deque<Long>> phoneTimestamps;

    public InMemorySmsRateLimiter(SmsRateLimitProperties properties, int maxEntries, Clock clock) {
        this.properties = properties != null ? properties : new SmsRateLimitProperties();
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.phoneTimestamps = new BoundedLruMap<>(maxEntries);
    }

    public InMemorySmsRateLimiter(SmsRateLimitProperties properties, Clock clock) {
        this(properties, BoundedLruMap.DEFAULT_MAX_ENTRIES, clock);
    }

    public InMemorySmsRateLimiter(SmsRateLimitProperties properties, int maxEntries) {
        this(properties, maxEntries, Clock.systemDefaultZone());
    }

    public InMemorySmsRateLimiter(SmsRateLimitProperties properties) {
        this(properties, BoundedLruMap.DEFAULT_MAX_ENTRIES, Clock.systemDefaultZone());
    }

    public InMemorySmsRateLimiter() {
        this(new SmsRateLimitProperties(), BoundedLruMap.DEFAULT_MAX_ENTRIES, Clock.systemDefaultZone());
    }

    @Override
    public boolean tryAcquire(String phone) {
        try {
            acquire(phone);
            return true;
        } catch (SmsRateLimitException e) {
            return false;
        }
    }

    @Override
    public void acquire(String phone) {
        acquireSingleKey(phone, properties.getPerMinute(), properties.getPerHour(), properties.getPerDay(), false);
    }

    @Override
    public void acquire(String phone, String ip) {
        acquireWithPermit(null, phone, ip);
    }

    @Override
    public void acquire(String namespace, String phone, String ip) {
        acquireWithPermit(namespace, phone, ip);
    }

    @Override
    public SmsRateLimitPermit acquireWithPermit(String namespace, String phone, String ip) {
        BusinessAssert.hasText(phone, "目标手机号不能为空");
        String prefix = (namespace != null && !namespace.isBlank()) ? namespace.trim() + ":" : "";
        String phoneKey = prefix + phone.trim();
        SmsRateLimitPermit.PermitEntry phoneEntry = acquireSingleKey(
                phoneKey,
                properties.getPerMinute(),
                properties.getPerHour(),
                properties.getPerDay(),
                false
        );

        if (ip != null && !ip.isBlank() && properties.isIpEnabled()) {
            String ipKey = prefix + "ip:" + ip.trim();
            try {
                SmsRateLimitPermit.PermitEntry ipEntry = acquireSingleKey(
                        ipKey,
                        properties.getIpPerMinute(),
                        properties.getIpPerHour(),
                        properties.getIpPerDay(),
                        true
                );
                return new SmsRateLimitPermit(java.util.List.of(phoneEntry, ipEntry));
            } catch (SmsRateLimitException ipEx) {
                // IP 维度拦截时立即退还已预扣的手机号配额，防止无辜用户连坐耗尽额度
                rollback(new SmsRateLimitPermit(java.util.List.of(phoneEntry)));
                throw ipEx;
            }
        }
        return new SmsRateLimitPermit(java.util.List.of(phoneEntry));
    }

    @Override
    public void rollback(SmsRateLimitPermit permit) {
        if (permit == null || permit.isEmpty()) {
            return;
        }
        phoneTimestamps.withLock(view -> {
            for (SmsRateLimitPermit.PermitEntry entry : permit.getEntries()) {
                Deque<Long> queue = view.get(entry.key());
                if (queue != null) {
                    queue.removeLastOccurrence(entry.timestamp());
                    if (queue.isEmpty()) {
                        view.remove(entry.key());
                    }
                }
            }
            return null;
        });
    }

    private SmsRateLimitPermit.PermitEntry acquireSingleKey(String key,
                                                            int perMinute,
                                                            int perHour,
                                                            int perDay,
                                                            boolean ipDimension) {
        BusinessAssert.hasText(key, ipDimension ? "客户端 IP 不能为空" : "目标手机号不能为空");

        long now = clock.millis();
        long oneMinuteAgo = now - 60_000L;
        long oneHourAgo = now - 3_600_000L;
        long oneDayAgo = now - 86_400_000L;
        String targetLabel = ipDimension ? "客户端 IP" : "手机号";

        return phoneTimestamps.withLock(view -> {
            Deque<Long> queue = view.get(key);
            if (queue == null) {
                queue = new ArrayDeque<>();
                view.put(key, queue, q -> isEntryExpired(q, oneDayAgo));
            }

            // 1. 淘汰已超过 24 小时的过期历史时间戳
            while (!queue.isEmpty() && queue.peekFirst() < oneDayAgo) {
                queue.pollFirst();
            }

            // 2. 统计各滑动窗口阶梯的发送条数
            int minuteCount = 0;
            int hourCount = 0;
            int dayCount = queue.size();

            Long oldestMinuteTs = null;
            Long oldestHourTs = null;

            for (Long ts : queue) {
                if (ts >= oneMinuteAgo) {
                    minuteCount++;
                    if (oldestMinuteTs == null) {
                        oldestMinuteTs = ts;
                    }
                }
                if (ts >= oneHourAgo) {
                    hourCount++;
                    if (oldestHourTs == null) {
                        oldestHourTs = ts;
                    }
                }
            }

            // 3. 校验 1 分钟阶梯
            if (perMinute > 0 && minuteCount >= perMinute) {
                long waitMillis = oldestMinuteTs != null ? (oldestMinuteTs + 60_000L - now) : 60_000L;
                long waitSeconds = Math.max(1, waitMillis / 1000);
                log.warn("[InMemorySmsRateLimiter] {}触达 1 分钟发信上限 (当前: {}, 上限: {})", targetLabel, minuteCount, perMinute);
                throw new SmsRateLimitException("短信发送过于频繁，请等待 " + waitSeconds + " 秒后再试", waitSeconds);
            }

            // 4. 校验 1 小时阶梯
            if (perHour > 0 && hourCount >= perHour) {
                long waitMillis = oldestHourTs != null ? (oldestHourTs + 3_600_000L - now) : 3_600_000L;
                long waitSeconds = Math.max(1, waitMillis / 1000);
                log.warn("[InMemorySmsRateLimiter] {}触达 1 小时发信上限 (当前: {}, 上限: {})", targetLabel, hourCount, perHour);
                throw new SmsRateLimitException("短信发送过于频繁，1小时内发送次数已达上限", waitSeconds);
            }

            // 5. 校验 1 天阶梯
            if (perDay > 0 && dayCount >= perDay) {
                log.warn("[InMemorySmsRateLimiter] {}触达单日发信上限 (当前: {}, 上限: {})", targetLabel, dayCount, perDay);
                throw new SmsRateLimitException("今日短信发送次数已达上限，请明天再试", 86400L);
            }

            // 6. 成功记录当前时间戳
            queue.addLast(now);
            return new SmsRateLimitPermit.PermitEntry(key, null, now);
        });
    }

    @Override
    public void reset(String phone) {
        if (phone != null) {
            phoneTimestamps.remove(phone);
        }
    }

    /**
     * 获取当前在存频控键数量（用于监控容量与防泄漏验证）
     *
     * @return 当前追踪的键数量
     */
    public int size() {
        return phoneTimestamps.size();
    }

    private boolean isEntryExpired(Deque<Long> queue, long oneDayAgo) {
        return queue == null || queue.isEmpty() || queue.peekLast() < oneDayAgo;
    }
}
