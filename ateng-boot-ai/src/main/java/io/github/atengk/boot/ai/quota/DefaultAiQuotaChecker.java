package io.github.atengk.boot.ai.quota;

import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.properties.AtengAiQuotaProperties;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.AsyncUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SaaS 多租户与多用户大模型调用配额风控默认单机内存实现类
 * <p>
 * 支持“租户总维度 + 租户模型维度（受 {@code isolateByModel} 控制）+ 租户用户维度”多层独立日/月窗口校验与记账，
 * 对接 {@link AiQuotaPolicyResolver} 动态策略解析与受管异步 {@link AiUsageSettlementListener} 结算回调。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-04
 */
public class DefaultAiQuotaChecker implements AiQuotaChecker {

    private static final Logger log = LoggerFactory.getLogger(DefaultAiQuotaChecker.class);

    protected static final String DEFAULT_TENANT_ID = "default";
    protected static final String DEFAULT_MODEL_NAME = "default";

    protected final AtengAiQuotaProperties properties;
    protected final Clock clock;
    protected final AiQuotaPolicyResolver policyResolver;
    protected final List<AiUsageSettlementListener> settlementListeners;
    protected final Executor settlementExecutor;
    protected final ConcurrentMap<String, WindowUsage> memoryUsageMap = new ConcurrentHashMap<>();

    public DefaultAiQuotaChecker(AtengAiQuotaProperties properties) {
        this(properties, Clock.systemDefaultZone());
    }

    public DefaultAiQuotaChecker(AtengAiQuotaProperties properties, Clock clock) {
        this(properties, clock, null, Collections.emptyList(), null);
    }

    public DefaultAiQuotaChecker(
            AtengAiQuotaProperties properties,
            Clock clock,
            AiQuotaPolicyResolver policyResolver,
            List<AiUsageSettlementListener> settlementListeners,
            Executor settlementExecutor) {
        this.properties = properties != null ? properties : new AtengAiQuotaProperties();
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.policyResolver = policyResolver != null
                ? policyResolver
                : new DefaultAiQuotaPolicyResolver(this.properties);
        this.settlementListeners = settlementListeners != null
                ? List.copyOf(settlementListeners)
                : Collections.emptyList();
        this.settlementExecutor = settlementExecutor;
    }

    @Override
    public void checkQuota(String tenantId, String modelName, int promptTokens) {
        checkQuota(tenantId, null, modelName, promptTokens);
    }

    @Override
    public void checkQuota(String tenantId, String userId, String modelName, int promptTokens) {
        if (!properties.isEnabled() || TenantContextHolder.isIgnoreTenant()) {
            return;
        }

        String actualTenantId = resolveTenantId(tenantId);
        String cleanUserId = resolveUserId(userId);
        String cleanModel = resolveModelName(modelName);
        AiQuotaPolicy policy = resolvePolicy(actualTenantId, cleanUserId, cleanModel);
        if (policy == null || !policy.hasAnyLimit()) {
            return;
        }

        String date = QuotaWindow.DAILY.formatBucket(clock);
        String month = QuotaWindow.MONTHLY.formatBucket(clock);

        // 1. 租户总维度（日 + 月）
        checkBucketLimits(
                "租户 [" + actualTenantId + "] 今日",
                buildTenantScope(actualTenantId, QuotaWindow.DAILY),
                date,
                QuotaWindow.DAILY,
                policy.tenantDailyRequests(),
                policy.tenantDailyTokens(),
                promptTokens
        );
        checkBucketLimits(
                "租户 [" + actualTenantId + "] 当月",
                buildTenantScope(actualTenantId, QuotaWindow.MONTHLY),
                month,
                QuotaWindow.MONTHLY,
                policy.tenantMonthlyRequests(),
                policy.tenantMonthlyTokens(),
                promptTokens
        );

        // 2. 租户 + 模型隔离维度（日 + 月）
        if (properties.isIsolateByModel()) {
            checkBucketLimits(
                    "租户 [" + actualTenantId + "] 模型 [" + cleanModel + "] 今日",
                    buildModelScope(actualTenantId, cleanModel, QuotaWindow.DAILY),
                    date,
                    QuotaWindow.DAILY,
                    policy.modelDailyRequests(),
                    policy.modelDailyTokens(),
                    promptTokens
            );
            checkBucketLimits(
                    "租户 [" + actualTenantId + "] 模型 [" + cleanModel + "] 当月",
                    buildModelScope(actualTenantId, cleanModel, QuotaWindow.MONTHLY),
                    month,
                    QuotaWindow.MONTHLY,
                    policy.modelMonthlyRequests(),
                    policy.modelMonthlyTokens(),
                    promptTokens
            );
        }

        // 3. 租户 + 用户个人维度（日 + 月）
        if (cleanUserId != null) {
            checkBucketLimits(
                    "租户 [" + actualTenantId + "] 用户 [" + cleanUserId + "] 今日",
                    buildUserScope(actualTenantId, cleanUserId, QuotaWindow.DAILY),
                    date,
                    QuotaWindow.DAILY,
                    policy.userDailyRequests(),
                    policy.userDailyTokens(),
                    promptTokens
            );
            checkBucketLimits(
                    "租户 [" + actualTenantId + "] 用户 [" + cleanUserId + "] 当月",
                    buildUserScope(actualTenantId, cleanUserId, QuotaWindow.MONTHLY),
                    month,
                    QuotaWindow.MONTHLY,
                    policy.userMonthlyRequests(),
                    policy.userMonthlyTokens(),
                    promptTokens
            );
        }
    }

    @Override
    public void recordUsage(String tenantId, String modelName, int totalTokensUsed) {
        recordUsage(tenantId, null, modelName, 0, totalTokensUsed, totalTokensUsed, false);
    }

    @Override
    public void recordUsage(String tenantId, String userId, String modelName, int totalTokensUsed) {
        recordUsage(tenantId, userId, modelName, 0, totalTokensUsed, totalTokensUsed, false);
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

        recordUsageMemoryAllLayers(actualTenantId, cleanUserId, cleanModel, date, month, totalTokensUsed);
        dispatchSettlement(actualTenantId, cleanUserId, cleanModel, promptTokens, completionTokens, totalTokensUsed, cancelled);
    }

    @Override
    public long getDailyRequests(String tenantId) {
        String actualTenantId = resolveTenantId(tenantId);
        return getRequestsInternal(buildTenantScope(actualTenantId, QuotaWindow.DAILY),
                QuotaWindow.DAILY.formatBucket(clock), QuotaWindow.DAILY);
    }

    @Override
    public long getDailyRequests(String tenantId, String modelName) {
        if (!properties.isIsolateByModel()) {
            return getDailyRequests(tenantId);
        }
        String actualTenantId = resolveTenantId(tenantId);
        String cleanModel = resolveModelName(modelName);
        return getRequestsInternal(buildModelScope(actualTenantId, cleanModel, QuotaWindow.DAILY),
                QuotaWindow.DAILY.formatBucket(clock), QuotaWindow.DAILY);
    }

    @Override
    public long getDailyTokens(String tenantId) {
        String actualTenantId = resolveTenantId(tenantId);
        return getTokensInternal(buildTenantScope(actualTenantId, QuotaWindow.DAILY),
                QuotaWindow.DAILY.formatBucket(clock), QuotaWindow.DAILY);
    }

    @Override
    public long getDailyTokens(String tenantId, String modelName) {
        if (!properties.isIsolateByModel()) {
            return getDailyTokens(tenantId);
        }
        String actualTenantId = resolveTenantId(tenantId);
        String cleanModel = resolveModelName(modelName);
        return getTokensInternal(buildModelScope(actualTenantId, cleanModel, QuotaWindow.DAILY),
                QuotaWindow.DAILY.formatBucket(clock), QuotaWindow.DAILY);
    }

    @Override
    public long getUserDailyRequests(String tenantId, String userId) {
        String cleanUser = resolveUserId(userId);
        if (cleanUser == null) {
            return 0L;
        }
        String actualTenantId = resolveTenantId(tenantId);
        return getRequestsInternal(buildUserScope(actualTenantId, cleanUser, QuotaWindow.DAILY),
                QuotaWindow.DAILY.formatBucket(clock), QuotaWindow.DAILY);
    }

    @Override
    public long getUserDailyTokens(String tenantId, String userId) {
        String cleanUser = resolveUserId(userId);
        if (cleanUser == null) {
            return 0L;
        }
        String actualTenantId = resolveTenantId(tenantId);
        return getTokensInternal(buildUserScope(actualTenantId, cleanUser, QuotaWindow.DAILY),
                QuotaWindow.DAILY.formatBucket(clock), QuotaWindow.DAILY);
    }

    @Override
    public long getMonthlyRequests(String tenantId, String modelName) {
        String actualTenantId = resolveTenantId(tenantId);
        String scope = (properties.isIsolateByModel() && StringUtils.hasText(modelName))
                ? buildModelScope(actualTenantId, resolveModelName(modelName), QuotaWindow.MONTHLY)
                : buildTenantScope(actualTenantId, QuotaWindow.MONTHLY);
        return getRequestsInternal(scope, QuotaWindow.MONTHLY.formatBucket(clock), QuotaWindow.MONTHLY);
    }

    @Override
    public long getMonthlyTokens(String tenantId, String modelName) {
        String actualTenantId = resolveTenantId(tenantId);
        String scope = (properties.isIsolateByModel() && StringUtils.hasText(modelName))
                ? buildModelScope(actualTenantId, resolveModelName(modelName), QuotaWindow.MONTHLY)
                : buildTenantScope(actualTenantId, QuotaWindow.MONTHLY);
        return getTokensInternal(scope, QuotaWindow.MONTHLY.formatBucket(clock), QuotaWindow.MONTHLY);
    }

    @Override
    public void resetQuota(String tenantId) {
        String actualTenantId = resolveTenantId(tenantId);
        memoryUsageMap.remove(buildTenantScope(actualTenantId, QuotaWindow.DAILY));
        memoryUsageMap.remove(buildTenantScope(actualTenantId, QuotaWindow.MONTHLY));
        String modelPrefix = actualTenantId + ":model:";
        String userPrefix = actualTenantId + ":user:";
        memoryUsageMap.keySet().removeIf(k -> k.startsWith(modelPrefix) || k.startsWith(userPrefix));
    }

    @Override
    public void resetQuota(String tenantId, String modelName) {
        String actualTenantId = resolveTenantId(tenantId);
        String cleanModel = resolveModelName(modelName);
        memoryUsageMap.remove(buildModelScope(actualTenantId, cleanModel, QuotaWindow.DAILY));
        memoryUsageMap.remove(buildModelScope(actualTenantId, cleanModel, QuotaWindow.MONTHLY));
    }

    @Override
    public boolean isDistributed() {
        return false;
    }

    protected void checkBucketLimits(
            String labelPrefix,
            String scopeKey,
            String bucket,
            QuotaWindow window,
            long requestLimit,
            long tokenLimit,
            int promptTokens) {
        if (requestLimit <= 0 && tokenLimit <= 0) {
            return;
        }
        long currentRequests = getRequestsInternal(scopeKey, bucket, window);
        long currentTokens = getTokensInternal(scopeKey, bucket, window);

        if (requestLimit > 0 && currentRequests >= requestLimit) {
            log.warn("[AI-QUOTA-BLOCKED] {} AI 调用次数超限: 当前 {} 次, 上限 {} 次, 触发熔断阻断",
                    labelPrefix, currentRequests, requestLimit);
            throw new AiException(AiResultCode.AI_QUOTA_EXCEEDED,
                    String.format("%s AI 调用次数已达上限 (%d/%d 次)", labelPrefix, currentRequests, requestLimit));
        }

        if (tokenLimit > 0 && (currentTokens + promptTokens) > tokenLimit) {
            log.warn("[AI-QUOTA-BLOCKED] {} AI Token 消耗超限: 当前 {} Tokens, 预估需要 {} Tokens, 上限 {} Tokens, 触发熔断阻断",
                    labelPrefix, currentTokens, promptTokens, tokenLimit);
            throw new AiException(AiResultCode.AI_QUOTA_EXCEEDED,
                    String.format("%s AI Token 消耗已达上限 (%d/%d Tokens，本次预估需要 %d Tokens)",
                            labelPrefix, currentTokens, tokenLimit, promptTokens));
        }
    }

    protected long getRequestsInternal(String scopeKey, String bucket, QuotaWindow window) {
        WindowUsage usage = getMemoryUsage(scopeKey, bucket);
        return usage.requests.get();
    }

    protected long getTokensInternal(String scopeKey, String bucket, QuotaWindow window) {
        WindowUsage usage = getMemoryUsage(scopeKey, bucket);
        return usage.tokens.get();
    }

    protected void recordUsageMemoryAllLayers(
            String tenantId,
            String userId,
            String modelName,
            String date,
            String month,
            int totalTokensUsed) {
        incrementMemoryBucket(buildTenantScope(tenantId, QuotaWindow.DAILY), date, totalTokensUsed);
        incrementMemoryBucket(buildTenantScope(tenantId, QuotaWindow.MONTHLY), month, totalTokensUsed);
        if (properties.isIsolateByModel()) {
            incrementMemoryBucket(buildModelScope(tenantId, modelName, QuotaWindow.DAILY), date, totalTokensUsed);
            incrementMemoryBucket(buildModelScope(tenantId, modelName, QuotaWindow.MONTHLY), month, totalTokensUsed);
        }
        if (userId != null) {
            incrementMemoryBucket(buildUserScope(tenantId, userId, QuotaWindow.DAILY), date, totalTokensUsed);
            incrementMemoryBucket(buildUserScope(tenantId, userId, QuotaWindow.MONTHLY), month, totalTokensUsed);
        }
    }

    private void incrementMemoryBucket(String scopeKey, String bucket, int totalTokensUsed) {
        WindowUsage usage = getMemoryUsage(scopeKey, bucket);
        usage.requests.incrementAndGet();
        if (totalTokensUsed > 0) {
            usage.tokens.addAndGet(totalTokensUsed);
        }
    }

    protected WindowUsage getMemoryUsage(String scopeKey, String bucket) {
        return memoryUsageMap.compute(scopeKey, (k, existing) -> {
            if (existing == null || !bucket.equals(existing.bucket)) {
                return new WindowUsage(bucket);
            }
            return existing;
        });
    }

    protected AiQuotaPolicy resolvePolicy(String tenantId, String userId, String modelName) {
        AiQuotaPolicy resolved = policyResolver.resolve(tenantId, userId, modelName);
        return resolved != null ? resolved : AiQuotaPolicy.empty();
    }

    protected void dispatchSettlement(
            String tenantId,
            String userId,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalTokensUsed,
            boolean cancelled) {
        if (settlementListeners.isEmpty()) {
            return;
        }
        AiUsageSettlementEvent event = AiUsageSettlementEvent.of(
                tenantId, userId, modelName, promptTokens, completionTokens, totalTokensUsed, cancelled);
        Runnable task = AsyncContext.wrap(() -> {
            for (AiUsageSettlementListener listener : settlementListeners) {
                try {
                    listener.onSettled(event);
                } catch (Throwable t) {
                    log.warn("[AI-QUOTA-SETTLEMENT] AiUsageSettlementListener 回调异常: {}", t.getMessage());
                }
            }
        });
        Executor targetExecutor = settlementExecutor != null ? settlementExecutor : AsyncUtil.getExecutor();
        if (targetExecutor != null) {
            targetExecutor.execute(task);
        } else {
            task.run();
        }
    }

    protected String resolveTenantId(String tenantId) {
        if (tenantId != null && !tenantId.isBlank()) {
            return tenantId.trim();
        }
        String ctxTenant = TenantContextHolder.getTenantId();
        if (ctxTenant != null && !ctxTenant.isBlank()) {
            return ctxTenant.trim();
        }
        return DEFAULT_TENANT_ID;
    }

    protected String resolveUserId(String userId) {
        return StringUtils.hasText(userId) ? userId.trim() : null;
    }

    protected String resolveModelName(String modelName) {
        return StringUtils.hasText(modelName) ? modelName.trim() : DEFAULT_MODEL_NAME;
    }

    protected String getCurrentDate() {
        return QuotaWindow.DAILY.formatBucket(clock);
    }

    protected static String buildTenantScope(String tenantId, QuotaWindow window) {
        return window == QuotaWindow.MONTHLY ? tenantId + ":monthly" : tenantId;
    }

    protected static String buildModelScope(String tenantId, String modelName, QuotaWindow window) {
        return window == QuotaWindow.MONTHLY
                ? tenantId + ":model:" + modelName + ":monthly"
                : tenantId + ":model:" + modelName;
    }

    protected static String buildUserScope(String tenantId, String userId, QuotaWindow window) {
        return window == QuotaWindow.MONTHLY
                ? tenantId + ":user:" + userId + ":monthly"
                : tenantId + ":user:" + userId;
    }

    /**
     * 单机内存并发安全窗口消耗容器
     */
    protected static class WindowUsage {
        final String bucket;
        final AtomicLong requests = new AtomicLong(0);
        final AtomicLong tokens = new AtomicLong(0);

        WindowUsage(String bucket) {
            this.bucket = Objects.requireNonNull(bucket, "bucket must not be null");
        }
    }
}
