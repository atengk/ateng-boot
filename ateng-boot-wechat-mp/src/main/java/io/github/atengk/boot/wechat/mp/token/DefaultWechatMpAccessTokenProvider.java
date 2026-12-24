package io.github.atengk.boot.wechat.mp.token;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 默认微信小程序访问令牌供给实现
 * <ul>
 *     <li>优先接入微信 {@code POST /cgi-bin/stable_token}，支持按需切回 {@code GET /cgi-bin/token}；</li>
 *     <li>64 分片 {@link ReentrantLock} 虚拟线程友好单飞 + 可选分布式互斥锁；</li>
 *     <li>CAS 代际比对（{@code failedToken}）防并发强刷风暴 + 独立强刷冷却窗口防触达每日 20 次配额；</li>
 *     <li>临期 {@code expires_in <= refreshAhead} 时钳制 TTL 为 {@code max(1s, expiresIn / 2)}；</li>
 *     <li>锁等待超时按模式分流：{@code useStableToken && !forceRefresh} 允许幂等回源兜底，强刷或旧版直接报错防互踢。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class DefaultWechatMpAccessTokenProvider implements WechatMpAccessTokenProvider {

    private static final String PATH_STABLE_TOKEN = "/cgi-bin/stable_token";
    private static final String PATH_LEGACY_TOKEN = "/cgi-bin/token";
    private static final int LOCK_STRIPE_COUNT = 64;
    private static final long WAIT_BACKOFF_MILLIS = 30L;

    private final WechatMpHttpClient httpClient;
    private final WechatMpAccessTokenStore tokenStore;
    private final WechatMpProperties.TokenProperties tokenProperties;
    private final ReentrantLock[] lockStripes;

    public DefaultWechatMpAccessTokenProvider(WechatMpHttpClient httpClient,
                                             WechatMpAccessTokenStore tokenStore,
                                             WechatMpProperties properties) {
        this(httpClient, tokenStore, properties, Clock.systemUTC());
    }

    public DefaultWechatMpAccessTokenProvider(WechatMpHttpClient httpClient,
                                             WechatMpAccessTokenStore tokenStore,
                                             WechatMpProperties properties,
                                             Clock ignoredClock) {
        if (httpClient == null || tokenStore == null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "WechatMpHttpClient 与 WechatMpAccessTokenStore 不能为空");
        }
        this.httpClient = httpClient;
        this.tokenStore = tokenStore;
        this.tokenProperties = (properties != null && properties.getToken() != null)
                ? properties.getToken() : new WechatMpProperties.TokenProperties();
        this.lockStripes = new ReentrantLock[LOCK_STRIPE_COUNT];
        for (int i = 0; i < LOCK_STRIPE_COUNT; i++) {
            this.lockStripes[i] = new ReentrantLock();
        }
    }

    @Override
    public String getAccessToken(WechatMpAppConfig config) {
        requireConfig(config);
        String cached = tokenStore.get(config.getAppId());
        if (hasText(cached)) {
            return cached;
        }
        return loadWithSingleFlight(config, false, null);
    }

    @Override
    public String forceRefreshAccessToken(WechatMpAppConfig config) {
        requireConfig(config);
        return loadWithSingleFlight(config, true, null);
    }

    @Override
    public String refreshIfMatches(WechatMpAppConfig config, String failedToken) {
        requireConfig(config);
        String cached = tokenStore.get(config.getAppId());
        if (hasText(cached) && !cached.equals(failedToken)) {
            return cached;
        }
        return loadWithSingleFlight(config, true, failedToken);
    }

    @Override
    public void invalidate(String appId) {
        if (hasText(appId)) {
            tokenStore.evict(appId);
        }
    }

    private String loadWithSingleFlight(WechatMpAppConfig config, boolean forceRefreshRequested, String failedToken) {
        String appId = config.getAppId();
        ReentrantLock stripeLock = stripeLockFor(appId);
        stripeLock.lock();
        try {
            String cached = tokenStore.get(appId);
            if (!forceRefreshRequested && hasText(cached)) {
                return cached;
            }
            if (forceRefreshRequested && failedToken != null && hasText(cached) && !cached.equals(failedToken)) {
                return cached;
            }
            return acquireDistributedAndFetch(config, forceRefreshRequested, failedToken);
        } finally {
            if (stripeLock.isHeldByCurrentThread()) {
                stripeLock.unlock();
            }
        }
    }

    private String acquireDistributedAndFetch(WechatMpAppConfig config,
                                              boolean forceRefreshRequested,
                                              String failedToken) {
        String appId = config.getAppId();
        Duration lockTimeout = positiveOrDefault(tokenProperties.getLockTimeout(), Duration.ofSeconds(15));
        Duration lockWait = nonNegativeOrDefault(tokenProperties.getLockWait(), Duration.ofSeconds(3));
        // 严格使用单调时钟 System.nanoTime() 计算等待截止线，避免固定测试 Clock 导致自旋死循环
        long deadlineNanos = System.nanoTime() + lockWait.toNanos();

        String distributedLockToken = null;
        while (true) {
            distributedLockToken = tokenStore.tryLock(appId, lockTimeout);
            if (distributedLockToken != null) {
                break;
            }
            String cached = tokenStore.get(appId);
            if (!forceRefreshRequested && hasText(cached)) {
                return cached;
            }
            if (forceRefreshRequested && failedToken != null && hasText(cached) && !cached.equals(failedToken)) {
                return cached;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                if (tokenProperties.isUseStableToken() && !forceRefreshRequested) {
                    // stable_token(force_refresh=false) 幂等不踢旧令牌，锁等待超时允许兜底直连拉取
                    return fetchAndCacheToken(config, false);
                }
                throw new WechatMpException(
                        WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED,
                        "等待微信访问令牌刷新锁超时（已阻断非幂等并发刷新以防互踢）",
                        config.getAppKey(),
                        null,
                        null
                );
            }
            sleepBriefly(remainingNanos);
        }

        try {
            // 持分布式锁后再次 Double-Check 缓存与 CAS 代际
            String cached = tokenStore.get(appId);
            if (!forceRefreshRequested && hasText(cached)) {
                return cached;
            }
            if (forceRefreshRequested && failedToken != null && hasText(cached) && !cached.equals(failedToken)) {
                return cached;
            }
            return fetchAndCacheToken(config, forceRefreshRequested);
        } finally {
            tokenStore.unlock(appId, distributedLockToken);
        }
    }

    private String fetchAndCacheToken(WechatMpAppConfig config, boolean forceRefreshRequested) {
        boolean effectiveForceRefresh = false;
        if (forceRefreshRequested && tokenProperties.isUseStableToken()) {
            Duration cooldown = nonNegativeOrDefault(tokenProperties.getForceRefreshCooldown(), Duration.ofSeconds(30));
            // 冷却期内自动降级为 force_refresh=false，避免打爆微信每日 20 次强刷硬配额
            effectiveForceRefresh = tokenStore.tryAcquireForceRefreshCooldown(config.getAppId(), cooldown);
        }

        JsonNode root;
        if (tokenProperties.isUseStableToken()) {
            Map<String, Object> body = new LinkedHashMap<>(4);
            body.put("grant_type", "client_credential");
            body.put("appid", config.getAppId());
            body.put("secret", config.getAppSecret());
            body.put("force_refresh", effectiveForceRefresh);
            root = httpClient.postJson(
                    config.getAppKey(),
                    PATH_STABLE_TOKEN,
                    null,
                    body,
                    WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED,
                    config.getAppSecret()
            );
        } else {
            Map<String, String> query = new LinkedHashMap<>(3);
            query.put("grant_type", "client_credential");
            query.put("appid", config.getAppId());
            query.put("secret", config.getAppSecret());
            root = httpClient.getJson(
                    config.getAppKey(),
                    PATH_LEGACY_TOKEN,
                    query,
                    WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED,
                    config.getAppSecret()
            );
        }

        String accessToken = root.path("access_token").asText(null);
        long expiresInSeconds = root.path("expires_in").asLong(0L);
        if (!hasText(accessToken)) {
            throw new WechatMpException(
                    WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED,
                    "微信令牌响应缺少 access_token",
                    config.getAppKey(),
                    null,
                    null
            );
        }
        if (expiresInSeconds <= 0L) {
            throw new WechatMpException(
                    WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED,
                    "微信令牌响应 expires_in 非法: " + expiresInSeconds,
                    config.getAppKey(),
                    null,
                    null
            );
        }

        Duration ttl = computeCacheTtl(expiresInSeconds);
        tokenStore.put(config.getAppId(), accessToken, ttl);
        return accessToken;
    }

    private Duration computeCacheTtl(long expiresInSeconds) {
        long refreshAheadSeconds = nonNegativeOrDefault(tokenProperties.getRefreshAhead(), Duration.ofMinutes(5))
                .getSeconds();
        if (expiresInSeconds > refreshAheadSeconds) {
            return Duration.ofSeconds(expiresInSeconds - refreshAheadSeconds);
        }
        // 临期令牌（expires_in <= refreshAhead）不放弃缓存，钳制为 max(1s, expiresIn / 2) 防窗口击穿
        long clamped = Math.max(1L, expiresInSeconds / 2L);
        return Duration.ofSeconds(clamped);
    }

    private ReentrantLock stripeLockFor(String appId) {
        return lockStripes[Math.floorMod(appId.hashCode(), LOCK_STRIPE_COUNT)];
    }

    private static void sleepBriefly(long remainingNanos) {
        long sleepMillis = Math.min(WAIT_BACKOFF_MILLIS, Math.max(1L, remainingNanos / 1_000_000L));
        try {
            Thread.sleep(sleepMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new WechatMpException(WechatMpResultCode.ACCESS_TOKEN_FETCH_FAILED,
                    "等待微信访问令牌刷新锁时线程被中断", ex);
        }
    }

    private static void requireConfig(WechatMpAppConfig config) {
        if (config == null) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "微信小程序应用配置不能为空");
        }
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static Duration positiveOrDefault(Duration value, Duration fallback) {
        return (value != null && !value.isZero() && !value.isNegative()) ? value : fallback;
    }

    private static Duration nonNegativeOrDefault(Duration value, Duration fallback) {
        return (value != null && !value.isNegative()) ? value : fallback;
    }
}
