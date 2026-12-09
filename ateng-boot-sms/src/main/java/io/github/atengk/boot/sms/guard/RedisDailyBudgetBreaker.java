package io.github.atengk.boot.sms.guard;

import io.github.atengk.boot.sms.event.SmsBudgetExceededEvent;
import io.github.atengk.boot.sms.exception.SmsBudgetExceededException;
import io.github.atengk.boot.sms.properties.SmsGuardProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Collections;

/**
 * 基于 Redis 与原子 Lua 脚本的分布式单日成本预算熔断器
 *
 * @author Ateng
 * @since 2026-11-02
 */
@Slf4j
public class RedisDailyBudgetBreaker implements DailyBudgetBreaker {

    private static final String KEY_PREFIX = "ateng:sms:guard:budget:";
    private static final String LUA_SCRIPT =
            "local key = KEYS[1]\n" +
            "local count = tonumber(ARGV[1])\n" +
            "local quota = tonumber(ARGV[2])\n" +
            "local current = redis.call('GET', key)\n" +
            "local currNum = 0\n" +
            "if current then\n" +
            "    currNum = tonumber(current)\n" +
            "end\n" +
            "if quota > 0 and (currNum + count > quota) then\n" +
            "    return -1\n" +
            "end\n" +
            "local newTotal = redis.call('INCRBY', key, count)\n" +
            "if currNum == 0 then\n" +
            "    redis.call('EXPIRE', key, 172800)\n" +
            "end\n" +
            "return newTotal\n";

    private final StringRedisTemplate redisTemplate;
    private final SmsGuardProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private final DefaultRedisScript<Long> redisScript;

    public RedisDailyBudgetBreaker(StringRedisTemplate redisTemplate,
                                  SmsGuardProperties properties,
                                  ApplicationEventPublisher eventPublisher,
                                  Clock clock) {
        this.redisTemplate = redisTemplate;
        this.properties = properties != null ? properties : new SmsGuardProperties();
        this.eventPublisher = eventPublisher;
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.redisScript = new DefaultRedisScript<>(LUA_SCRIPT, Long.class);
    }

    public RedisDailyBudgetBreaker(StringRedisTemplate redisTemplate,
                                  SmsGuardProperties properties,
                                  ApplicationEventPublisher eventPublisher) {
        this(redisTemplate, properties, eventPublisher, Clock.systemDefaultZone());
    }

    public RedisDailyBudgetBreaker(StringRedisTemplate redisTemplate, SmsGuardProperties properties) {
        this(redisTemplate, properties, null, Clock.systemDefaultZone());
    }

    private String getTodayKey() {
        return buildTodayKey(null);
    }

    private String buildTodayKey(String normalizedScope) {
        String date = LocalDate.now(clock).format(DateTimeFormatter.ISO_LOCAL_DATE);
        return normalizedScope == null
                ? KEY_PREFIX + date
                : KEY_PREFIX + normalizedScope + ":" + date;
    }

    private static String normalizeScope(String scope) {
        return (scope != null && !scope.isBlank()) ? scope.trim() : null;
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
        String normalizedScope = normalizeScope(scope);
        long effectiveQuota = quotaOverride > 0 ? quotaOverride : getDailyMaxQuota();
        String key = buildTodayKey(normalizedScope);

        Long result;
        try {
            result = redisTemplate.execute(
                    redisScript,
                    Collections.singletonList(key),
                    String.valueOf(count),
                    String.valueOf(effectiveQuota)
            );
        } catch (Exception ex) {
            log.warn("[RedisDailyBudgetBreaker] Redis 通信异常 (scope={})，降级记录日志: {}", normalizedScope, ex.getMessage());
            return true;
        }

        if (result != null && result == -1L) {
            long current = getCurrentDailyCount(normalizedScope);
            int attempted = (int) Math.min(Integer.MAX_VALUE, count);
            if (throwOnExceed) {
                log.error("[RedisDailyBudgetBreaker] 短信单日累计发信量触发硬熔断 (scope={}, 当前累计: {}, 拟发: {}, 配额上限: {})",
                        normalizedScope, current, count, effectiveQuota);
            } else {
                log.warn("[RedisDailyBudgetBreaker] 短信单日累计发信量达到上限 (scope={}, 当前累计: {}, 拟发: {}, 配额上限: {})",
                        normalizedScope, current, count, effectiveQuota);
            }
            if (eventPublisher != null) {
                eventPublisher.publishEvent(
                        new SmsBudgetExceededEvent(this, effectiveQuota, current, attempted, normalizedScope)
                );
            }
            if (throwOnExceed) {
                throw new SmsBudgetExceededException(effectiveQuota, current);
            }
            return false;
        }
        return true;
    }

    @Override
    public long getDailyMaxQuota() {
        return properties.getDailyMaxQuota();
    }

    @Override
    public long getCurrentDailyCount() {
        return getCurrentDailyCount(null);
    }

    @Override
    public long getCurrentDailyCount(String scope) {
        String normalizedScope = normalizeScope(scope);
        try {
            String val = redisTemplate.opsForValue().get(buildTodayKey(normalizedScope));
            return val != null ? Long.parseLong(val) : 0L;
        } catch (Exception ex) {
            log.warn("[RedisDailyBudgetBreaker] 获取单日累计发信量异常 (scope={}): {}", normalizedScope, ex.getMessage());
            return 0L;
        }
    }

    @Override
    public void reset() {
        reset(null);
    }

    @Override
    public void reset(String scope) {
        String normalizedScope = normalizeScope(scope);
        try {
            redisTemplate.delete(buildTodayKey(normalizedScope));
        } catch (Exception ex) {
            log.warn("[RedisDailyBudgetBreaker] 重置单日预算计数器异常 (scope={}): {}", normalizedScope, ex.getMessage());
        }
    }
}
