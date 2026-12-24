package io.github.atengk.boot.wechat.mp.token;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.support.WechatMpSanitizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;

/**
 * 基于可选 {@link StringRedisTemplate} 的微信小程序访问令牌分布式存储实现
 * <ul>
 *     <li>主令牌键：{@code {keyPrefix}{appId}}，纯 String 存储便于运维核查；</li>
 *     <li>刷新互斥锁：{@code {keyPrefix}lock:{appId}}，{@code SET NX PX} 唯一随机令牌与 Lua 原子比对释锁；</li>
 *     <li>强刷冷却键：{@code {keyPrefix}cooldown:{appId}}，{@code SET NX PX} 实现跨 Pod 原子冷却；</li>
 *     <li>Fail-Open 冷却降级：Redis 异常时记录脱敏告警并在 {@code redisFailureCooldown} 窗口内平滑切换至本地兜底存储。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Slf4j
public class RedisWechatMpAccessTokenStore implements WechatMpAccessTokenStore {

    private static final String DEFAULT_KEY_PREFIX = "ateng:wechat:mp:token:";
    private static final String LOCK_TOKEN_PREFIX = "redis:";
    private static final String LOCAL_TOKEN_PREFIX = "local:";
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = createUnlockScript();

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;
    private final Duration failureCooldown;
    private final InMemoryWechatMpAccessTokenStore fallbackStore;
    private final Clock clock;

    private volatile long degradedUntilMillis = 0L;

    public RedisWechatMpAccessTokenStore(StringRedisTemplate redisTemplate, WechatMpProperties properties) {
        this(redisTemplate, properties, Clock.systemUTC());
    }

    public RedisWechatMpAccessTokenStore(StringRedisTemplate redisTemplate,
                                         WechatMpProperties properties,
                                         Clock clock) {
        this.redisTemplate = redisTemplate;
        WechatMpProperties.TokenProperties tokenProps = (properties != null && properties.getToken() != null)
                ? properties.getToken() : new WechatMpProperties.TokenProperties();
        String prefix = tokenProps.getKeyPrefix();
        this.keyPrefix = (prefix != null && !prefix.isBlank()) ? prefix.trim() : DEFAULT_KEY_PREFIX;
        Duration cooldown = tokenProps.getRedisFailureCooldown();
        this.failureCooldown = (cooldown != null && !cooldown.isNegative()) ? cooldown : Duration.ofSeconds(5);
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.fallbackStore = new InMemoryWechatMpAccessTokenStore(tokenProps.getMaxInMemorySize(), this.clock);
    }

    @Override
    public String get(String appId) {
        if (appId == null || appId.isBlank()) {
            return null;
        }
        if (isDegraded()) {
            return fallbackStore.get(appId);
        }
        try {
            String value = redisTemplate.opsForValue().get(tokenKey(appId));
            return (value != null && !value.isBlank()) ? value : null;
        } catch (Exception ex) {
            enterDegradedMode("get", appId, ex);
            return fallbackStore.get(appId);
        }
    }

    @Override
    public void put(String appId, String accessToken, Duration ttl) {
        if (appId == null || appId.isBlank() || accessToken == null || accessToken.isBlank()
                || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        if (isDegraded()) {
            fallbackStore.put(appId, accessToken, ttl);
            return;
        }
        try {
            redisTemplate.opsForValue().set(tokenKey(appId), accessToken, ttl);
        } catch (Exception ex) {
            enterDegradedMode("put", appId, ex);
            fallbackStore.put(appId, accessToken, ttl);
        }
    }

    @Override
    public void evict(String appId) {
        if (appId == null || appId.isBlank()) {
            return;
        }
        fallbackStore.evict(appId);
        if (isDegraded()) {
            return;
        }
        try {
            redisTemplate.delete(tokenKey(appId));
        } catch (Exception ex) {
            enterDegradedMode("evict", appId, ex);
        }
    }

    @Override
    public String tryLock(String appId, Duration lockTimeout) {
        if (appId == null || appId.isBlank()) {
            return null;
        }
        if (isDegraded()) {
            return fallbackStore.tryLock(appId, lockTimeout);
        }
        Duration effectiveTimeout = (lockTimeout != null && !lockTimeout.isZero() && !lockTimeout.isNegative())
                ? lockTimeout : Duration.ofSeconds(15);
        String lockToken = LOCK_TOKEN_PREFIX + IdUtil.fastSimpleUUID();
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(lockKey(appId), lockToken, effectiveTimeout);
            return Boolean.TRUE.equals(acquired) ? lockToken : null;
        } catch (Exception ex) {
            enterDegradedMode("tryLock", appId, ex);
            return fallbackStore.tryLock(appId, effectiveTimeout);
        }
    }

    @Override
    public void unlock(String appId, String lockToken) {
        if (appId == null || appId.isBlank() || lockToken == null || lockToken.isBlank()) {
            return;
        }
        if (lockToken.startsWith(LOCAL_TOKEN_PREFIX)) {
            fallbackStore.unlock(appId, lockToken);
            return;
        }
        try {
            redisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(lockKey(appId)), lockToken);
        } catch (Exception ex) {
            enterDegradedMode("unlock", appId, ex);
        }
    }

    @Override
    public boolean tryAcquireForceRefreshCooldown(String appId, Duration cooldown) {
        if (appId == null || appId.isBlank() || cooldown == null || cooldown.isZero() || cooldown.isNegative()) {
            return true;
        }
        if (isDegraded()) {
            return fallbackStore.tryAcquireForceRefreshCooldown(appId, cooldown);
        }
        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(cooldownKey(appId), "1", cooldown);
            return Boolean.TRUE.equals(acquired);
        } catch (Exception ex) {
            enterDegradedMode("cooldown", appId, ex);
            return fallbackStore.tryAcquireForceRefreshCooldown(appId, cooldown);
        }
    }

    @Override
    public boolean isDistributed() {
        return true;
    }

    /**
     * 当前是否处于 Redis 故障冷却降级期
     *
     * @return true 表示临时降级走本地兜底存储
     */
    public boolean isDegraded() {
        return clock.millis() < degradedUntilMillis;
    }

    String tokenKey(String appId) {
        return keyPrefix + appId;
    }

    String lockKey(String appId) {
        return keyPrefix + "lock:" + appId;
    }

    String cooldownKey(String appId) {
        return keyPrefix + "cooldown:" + appId;
    }

    private void enterDegradedMode(String op, String appId, Exception ex) {
        long cooldownMillis = failureCooldown.toMillis();
        if (cooldownMillis > 0) {
            degradedUntilMillis = clock.millis() + cooldownMillis;
        }
        log.warn("微信令牌 Redis 操作异常，已 Fail-Open 降级至本地缓存: op={}, appId={}, cooldown={}, error={}",
                op, appId, failureCooldown, WechatMpSanitizer.sanitizeMessage(ex.getMessage()));
    }

    private static DefaultRedisScript<Long> createUnlockScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptText("if redis.call('get', KEYS[1]) == ARGV[1] then "
                + "return redis.call('del', KEYS[1]) "
                + "else return 0 end");
        script.setResultType(Long.class);
        return script;
    }
}
