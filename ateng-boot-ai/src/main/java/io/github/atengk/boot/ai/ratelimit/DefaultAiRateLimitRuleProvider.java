package io.github.atengk.boot.ai.ratelimit;

import io.github.atengk.boot.ai.properties.AtengAiRateLimitProperties;

/**
 * 基于静态 {@link AtengAiRateLimitProperties} 与 {@link RateLimitRuleResolver} 的默认限流规则提供者
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class DefaultAiRateLimitRuleProvider implements AiRateLimitRuleProvider {

    @Override
    public RateLimitRuleResolver.ResolvedRule resolveTenantRule(
            AtengAiRateLimitProperties properties,
            String tenantId,
            String userId,
            String modelName) {
        return RateLimitRuleResolver.resolve(properties, tenantId, modelName);
    }

    @Override
    public RateLimitRuleResolver.ResolvedRule resolveUserRule(
            AtengAiRateLimitProperties properties,
            String tenantId,
            String userId,
            String modelName) {
        return RateLimitRuleResolver.resolveUserRule(properties, tenantId, userId, modelName);
    }
}
