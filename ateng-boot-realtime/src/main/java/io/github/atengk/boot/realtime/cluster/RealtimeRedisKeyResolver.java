package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import org.springframework.core.env.Environment;

/**
 * 实时模块 Redis 键与频道名全局前缀统一解析器
 * <p>
 * 无强依赖 {@code ateng-boot-redis} 地从 Spring {@link Environment} 读取 {@code ateng.boot.redis.key-prefix}，
 * 受 {@code ateng.boot.realtime.cluster.apply-redis-key-prefix}（默认 {@code true}）控制，
 * 对齐 {@code RedisProperties#normalizePrefix} 规则幂等拼接全局前缀，防止同 Redis 实例多环境串台。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class RealtimeRedisKeyResolver {

    /**
     * 全局 Redis 键前缀配置项名（与 ateng-boot-redis 保持严格一致）
     */
    public static final String GLOBAL_REDIS_KEY_PREFIX_PROPERTY = "ateng.boot.redis.key-prefix";

    /**
     * 无前缀直通解析器（用于单测或未配置全局前缀的场景）
     */
    public static final RealtimeRedisKeyResolver NOOP = new RealtimeRedisKeyResolver("", false);

    private final String normalizedGlobalPrefix;
    private final boolean applyPrefix;

    public RealtimeRedisKeyResolver(RealtimeProperties properties, Environment environment) {
        this(
                environment != null ? environment.getProperty(GLOBAL_REDIS_KEY_PREFIX_PROPERTY, "") : "",
                properties == null || properties.getCluster() == null || properties.getCluster().isApplyRedisKeyPrefix()
        );
    }

    public RealtimeRedisKeyResolver(String rawGlobalPrefix, boolean applyPrefix) {
        this.applyPrefix = applyPrefix;
        this.normalizedGlobalPrefix = applyPrefix ? normalizePrefix(rawGlobalPrefix) : "";
    }

    /**
     * 是否已激活非空全局 Redis 键前缀
     */
    public boolean isPrefixActive() {
        return applyPrefix && !normalizedGlobalPrefix.isEmpty();
    }

    /**
     * 获取规范化后的全局前缀（含尾部冒号；未启用或为空时返回空字符串）
     */
    public String getNormalizedGlobalPrefix() {
        return normalizedGlobalPrefix;
    }

    /**
     * 对原始 Redis 键或频道名执行幂等全局前缀拼接
     *
     * @param rawKey 原始 Redis 键名或 Pub/Sub 频道名
     * @return 拼接后的最终键名；若已包含相同前缀则幂等原样返回
     */
    public String resolveKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (!isPrefixActive() || trimmed.isEmpty()) {
            return trimmed;
        }
        if (trimmed.startsWith(normalizedGlobalPrefix)) {
            return trimmed;
        }
        if (trimmed.startsWith(":")) {
            return normalizedGlobalPrefix + trimmed.substring(1);
        }
        return normalizedGlobalPrefix + trimmed;
    }

    /**
     * 规范化全局前缀格式（自动去除首尾空白并补齐尾部冒号）
     *
     * @param prefix 原始前缀
     * @return 规范化后的前缀（空输入返回空字符串）
     */
    public static String normalizePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        String trimmed = prefix.trim();
        return trimmed.endsWith(":") ? trimmed : trimmed + ":";
    }
}
