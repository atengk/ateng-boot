package io.github.atengk.boot.ai.quota;

import io.github.atengk.boot.ai.properties.AtengAiQuotaProperties;
import io.github.atengk.boot.core.context.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * SaaS 多租户与多用户大模型调用配额风控 Redis 分布式集群实现类
 * <p>
 * 依托 Redis 原子自增（INCRBY）与日度 2 天 / 月度 35 天滑动 TTL，
 * 实现租户总维度、租户+模型隔离维度与租户+用户个人维度的精准多层配额管控。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-04
 */
public class RedisAiQuotaChecker extends DefaultAiQuotaChecker {

    private static final Logger log = LoggerFactory.getLogger(RedisAiQuotaChecker.class);

    private final StringRedisTemplate redisTemplate;

    public RedisAiQuotaChecker(AtengAiQuotaProperties properties, StringRedisTemplate redisTemplate) {
        this(properties, redisTemplate, Clock.systemDefaultZone());
    }

    public RedisAiQuotaChecker(AtengAiQuotaProperties properties, StringRedisTemplate redisTemplate, Clock clock) {
        this(properties, redisTemplate, clock, null, Collections.emptyList(), null);
    }

    public RedisAiQuotaChecker(
            AtengAiQuotaProperties properties,
            StringRedisTemplate redisTemplate,
            Clock clock,
            AiQuotaPolicyResolver policyResolver,
            List<AiUsageSettlementListener> settlementListeners,
            Executor settlementExecutor) {
        super(properties, clock, policyResolver, settlementListeners, settlementExecutor);
        this.redisTemplate = redisTemplate;
    }

    @Override
    public boolean isDistributed() {
        return redisTemplate != null;
    }

    @Override
    public void recordUsage(
            String tenantId,
            String userId,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalTokensUsed,
            boolean cancelled) {
        if (!properties.isEnabled() || TenantContextHolder.isIgnoreTenant()) {
            return;
        }

        String actualTenantId = resolveTenantId(tenantId);
        String cleanUserId = resolveUserId(userId);
        String cleanModel = resolveModelName(modelName);
        String date = QuotaWindow.DAILY.formatBucket(clock);
        String month = QuotaWindow.MONTHLY.formatBucket(clock);

        if (redisTemplate != null) {
            try {
                recordUsageRedisAllLayers(actualTenantId, cleanUserId, cleanModel, date, month, totalTokensUsed);
                dispatchSettlement(actualTenantId, cleanUserId, cleanModel, promptTokens, completionTokens, totalTokensUsed, cancelled);
                return;
            } catch (Throwable t) {
                log.warn("Redis 记录租户配额异常，平滑降级至内存计数: {}", t.getMessage());
            }
        }

        super.recordUsage(tenantId, userId, modelName, promptTokens, completionTokens, totalTokensUsed, cancelled);
    }

    @Override
    public void resetQuota(String tenantId) {
        String actualTenantId = resolveTenantId(tenantId);
        String date = QuotaWindow.DAILY.formatBucket(clock);
        String month = QuotaWindow.MONTHLY.formatBucket(clock);

        if (redisTemplate != null) {
            try {
                redisTemplate.delete(buildKey(buildTenantScope(actualTenantId, QuotaWindow.DAILY), date, "requests"));
                redisTemplate.delete(buildKey(buildTenantScope(actualTenantId, QuotaWindow.DAILY), date, "tokens"));
                redisTemplate.delete(buildKey(buildTenantScope(actualTenantId, QuotaWindow.MONTHLY), month, "requests"));
                redisTemplate.delete(buildKey(buildTenantScope(actualTenantId, QuotaWindow.MONTHLY), month, "tokens"));
                String prefix = properties.getKeyPrefix() != null ? properties.getKeyPrefix() : "ateng:ai:quota:";
                Set<String> extraKeys = redisTemplate.keys(prefix + actualTenantId + ":*");
                if (extraKeys != null && !extraKeys.isEmpty()) {
                    redisTemplate.delete(extraKeys);
                }
            } catch (Throwable t) {
                log.warn("Redis 重置租户配额异常: {}", t.getMessage());
            }
        }
        super.resetQuota(tenantId);
    }

    @Override
    public void resetQuota(String tenantId, String modelName) {
        String actualTenantId = resolveTenantId(tenantId);
        String cleanModel = resolveModelName(modelName);
        String date = QuotaWindow.DAILY.formatBucket(clock);
        String month = QuotaWindow.MONTHLY.formatBucket(clock);

        if (redisTemplate != null) {
            try {
                redisTemplate.delete(buildKey(buildModelScope(actualTenantId, cleanModel, QuotaWindow.DAILY), date, "requests"));
                redisTemplate.delete(buildKey(buildModelScope(actualTenantId, cleanModel, QuotaWindow.DAILY), date, "tokens"));
                redisTemplate.delete(buildKey(buildModelScope(actualTenantId, cleanModel, QuotaWindow.MONTHLY), month, "requests"));
                redisTemplate.delete(buildKey(buildModelScope(actualTenantId, cleanModel, QuotaWindow.MONTHLY), month, "tokens"));
            } catch (Throwable t) {
                log.warn("Redis 重置模型配额异常: {}", t.getMessage());
            }
        }
        super.resetQuota(tenantId, modelName);
    }

    @Override
    protected long getRequestsInternal(String scopeKey, String bucket, QuotaWindow window) {
        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(buildKey(scopeKey, bucket, "requests"));
                return val != null ? Long.parseLong(val) : 0L;
            } catch (Throwable t) {
                log.warn("Redis 读取请求次数异常，降级至内存缓存: {}", t.getMessage());
            }
        }
        return super.getRequestsInternal(scopeKey, bucket, window);
    }

    @Override
    protected long getTokensInternal(String scopeKey, String bucket, QuotaWindow window) {
        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(buildKey(scopeKey, bucket, "tokens"));
                return val != null ? Long.parseLong(val) : 0L;
            } catch (Throwable t) {
                log.warn("Redis 读取 Token 消耗异常，降级至内存缓存: {}", t.getMessage());
            }
        }
        return super.getTokensInternal(scopeKey, bucket, window);
    }

    private void recordUsageRedisAllLayers(
            String tenantId,
            String userId,
            String modelName,
            String date,
            String month,
            int totalTokensUsed) {
        recordBucketRedis(buildTenantScope(tenantId, QuotaWindow.DAILY), date, QuotaWindow.DAILY, totalTokensUsed);
        recordBucketRedis(buildTenantScope(tenantId, QuotaWindow.MONTHLY), month, QuotaWindow.MONTHLY, totalTokensUsed);

        if (properties.isIsolateByModel()) {
            recordBucketRedis(buildModelScope(tenantId, modelName, QuotaWindow.DAILY), date, QuotaWindow.DAILY, totalTokensUsed);
            recordBucketRedis(buildModelScope(tenantId, modelName, QuotaWindow.MONTHLY), month, QuotaWindow.MONTHLY, totalTokensUsed);
        }

        if (userId != null) {
            recordBucketRedis(buildUserScope(tenantId, userId, QuotaWindow.DAILY), date, QuotaWindow.DAILY, totalTokensUsed);
            recordBucketRedis(buildUserScope(tenantId, userId, QuotaWindow.MONTHLY), month, QuotaWindow.MONTHLY, totalTokensUsed);
        }
    }

    private void recordBucketRedis(String scopeKey, String bucket, QuotaWindow window, int totalTokensUsed) {
        Duration ttl = window.getRedisTtl();
        String reqKey = buildKey(scopeKey, bucket, "requests");
        Long reqCount = redisTemplate.opsForValue().increment(reqKey, 1);
        ensureTtl(reqKey, reqCount, 1, ttl);

        if (totalTokensUsed > 0) {
            String tokenKey = buildKey(scopeKey, bucket, "tokens");
            Long tokenCount = redisTemplate.opsForValue().increment(tokenKey, totalTokensUsed);
            ensureTtl(tokenKey, tokenCount, totalTokensUsed, ttl);
        }
    }

    private void ensureTtl(String key, Long currentVal, long expectedFirstIncrement, Duration ttl) {
        if (currentVal != null && currentVal == expectedFirstIncrement) {
            redisTemplate.expire(key, ttl);
        } else {
            Long remaining = redisTemplate.getExpire(key);
            if (remaining == null || remaining < 0) {
                redisTemplate.expire(key, ttl);
            }
        }
    }

    protected String buildKey(String scopeKey, String bucket, String metricType) {
        String prefix = properties.getKeyPrefix() != null ? properties.getKeyPrefix() : "ateng:ai:quota:";
        return prefix + scopeKey + ":" + bucket + ":" + metricType;
    }
}
