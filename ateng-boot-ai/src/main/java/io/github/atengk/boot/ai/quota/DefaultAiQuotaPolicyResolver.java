package io.github.atengk.boot.ai.quota;

import io.github.atengk.boot.ai.properties.AtengAiQuotaProperties;

/**
 * 基于静态 {@link AtengAiQuotaProperties} YAML 属性的默认配额策略解析器
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class DefaultAiQuotaPolicyResolver implements AiQuotaPolicyResolver {

    private final AtengAiQuotaProperties properties;

    public DefaultAiQuotaPolicyResolver(AtengAiQuotaProperties properties) {
        this.properties = properties != null ? properties : new AtengAiQuotaProperties();
    }

    @Override
    public AiQuotaPolicy resolve(String tenantId, String userId, String modelName) {
        return AiQuotaPolicy.builder()
                .tenantDailyRequests(properties.resolveDailyRequestLimit(tenantId))
                .tenantDailyTokens(properties.resolveDailyTokenLimit(tenantId))
                .tenantMonthlyRequests(properties.resolveMonthlyRequestLimit(tenantId))
                .tenantMonthlyTokens(properties.resolveMonthlyTokenLimit(tenantId))
                .modelDailyRequests(properties.resolveModelDailyRequestLimit(modelName))
                .modelDailyTokens(properties.resolveModelDailyTokenLimit(modelName))
                .modelMonthlyRequests(properties.resolveModelMonthlyRequestLimit(modelName))
                .modelMonthlyTokens(properties.resolveModelMonthlyTokenLimit(modelName))
                .userDailyRequests(properties.resolveUserDailyRequestLimit(userId))
                .userDailyTokens(properties.resolveUserDailyTokenLimit(userId))
                .userMonthlyRequests(properties.resolveUserMonthlyRequestLimit(userId))
                .userMonthlyTokens(properties.resolveUserMonthlyTokenLimit(userId))
                .build();
    }
}
