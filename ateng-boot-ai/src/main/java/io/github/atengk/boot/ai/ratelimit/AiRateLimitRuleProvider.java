package io.github.atengk.boot.ai.ratelimit;

import io.github.atengk.boot.ai.properties.AtengAiRateLimitProperties;

/**
 * AI 动态微观突发限流规则解析扩展点 SPI
 * <p>
 * 支持业务系统无侵入对接数据库套餐或配置中心动态覆盖静态 YAML 限流规则。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface AiRateLimitRuleProvider {

    /**
     * 解析租户与模型维度下生效的限流规则
     *
     * @param properties 静态限流配置属性
     * @param tenantId   租户标识（可为 null）
     * @param userId     用户标识（可为 null）
     * @param modelName  模型标识名称
     * @return 租户/模型级限流规则
     */
    RateLimitRuleResolver.ResolvedRule resolveTenantRule(
            AtengAiRateLimitProperties properties,
            String tenantId,
            String userId,
            String modelName);

    /**
     * 解析租户+用户个人维度下生效的限流规则（默认回落 {@link RateLimitRuleResolver#resolveUserRule}）
     *
     * @param properties 静态限流配置属性
     * @param tenantId   租户标识（可为 null）
     * @param userId     用户标识（可为 null）
     * @param modelName  模型标识名称
     * @return 用户级限流规则
     */
    default RateLimitRuleResolver.ResolvedRule resolveUserRule(
            AtengAiRateLimitProperties properties,
            String tenantId,
            String userId,
            String modelName) {
        return RateLimitRuleResolver.resolveUserRule(properties, tenantId, userId, modelName);
    }
}
