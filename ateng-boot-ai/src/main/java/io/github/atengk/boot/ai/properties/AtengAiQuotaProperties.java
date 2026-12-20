package io.github.atengk.boot.ai.properties;

import lombok.Data;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 大模型调用配额与风控强类型配置属性
 *
 * @author Ateng
 * @since 2026-11-04
 */
@Data
public class AtengAiQuotaProperties {

    /**
     * 是否启用租户与用户级大模型调用配额风控
     */
    private boolean enabled = true;

    /**
     * 是否按 modelName 物理隔离各模型配额计数器（默认 true，防止高成本推理模型与轻量模型混用计数器；设为 false 时退回单租户总计模式）
     */
    private boolean isolateByModel = true;

    /**
     * 单租户单日大模型调用次数上限（<= 0 表示不限制）
     */
    private long dailyRequestLimit = 0;

    /**
     * 单租户单日大模型 Token 累计消耗上限（<= 0 表示不限制）
     */
    private long dailyTokenLimit = 0;

    /**
     * 单租户自然月大模型调用次数上限（<= 0 表示不限制）
     */
    private long monthlyRequestLimit = 0;

    /**
     * 单租户自然月大模型 Token 累计消耗上限（<= 0 表示不限制）
     */
    private long monthlyTokenLimit = 0;

    /**
     * 单用户单日大模型调用次数上限（<= 0 表示不限制，仅在上下文携带 userId 时生效）
     */
    private long userDailyRequestLimit = 0;

    /**
     * 单用户单日大模型 Token 累计消耗上限（<= 0 表示不限制，仅在上下文携带 userId 时生效）
     */
    private long userDailyTokenLimit = 0;

    /**
     * 单用户自然月大模型调用次数上限（<= 0 表示不限制）
     */
    private long userMonthlyRequestLimit = 0;

    /**
     * 单用户自然月大模型 Token 累计消耗上限（<= 0 表示不限制）
     */
    private long userMonthlyTokenLimit = 0;

    /**
     * Redis 分布式滑动窗口计数键前缀
     */
    private String keyPrefix = "ateng:ai:quota:";

    /**
     * 针对特定租户定制的单日调用次数上限映射（key 为 tenantId，value 为调用次数上限）
     */
    private Map<String, Long> tenantRequestLimits = new LinkedHashMap<>();

    /**
     * 针对特定租户定制的单日 Token 消耗上限映射（key 为 tenantId，value 为 Token 消耗上限）
     */
    private Map<String, Long> tenantTokenLimits = new LinkedHashMap<>();

    /**
     * 针对特定租户定制的自然月调用次数上限映射
     */
    private Map<String, Long> tenantMonthlyRequestLimits = new LinkedHashMap<>();

    /**
     * 针对特定租户定制的自然月 Token 消耗上限映射
     */
    private Map<String, Long> tenantMonthlyTokenLimits = new LinkedHashMap<>();

    /**
     * 针对特定模型定制的单日调用次数上限映射（key 为 modelName）
     */
    private Map<String, Long> modelRequestLimits = new LinkedHashMap<>();

    /**
     * 针对特定模型定制的单日 Token 消耗上限映射（key 为 modelName）
     */
    private Map<String, Long> modelTokenLimits = new LinkedHashMap<>();

    /**
     * 针对特定模型定制的自然月调用次数上限映射（key 为 modelName）
     */
    private Map<String, Long> modelMonthlyRequestLimits = new LinkedHashMap<>();

    /**
     * 针对特定模型定制的自然月 Token 消耗上限映射（key 为 modelName）
     */
    private Map<String, Long> modelMonthlyTokenLimits = new LinkedHashMap<>();

    /**
     * 针对特定用户定制的单日调用次数上限映射（key 为 userId）
     */
    private Map<String, Long> userRequestLimits = new LinkedHashMap<>();

    /**
     * 针对特定用户定制的单日 Token 消耗上限映射（key 为 userId）
     */
    private Map<String, Long> userTokenLimits = new LinkedHashMap<>();

    /**
     * 针对特定用户定制的自然月调用次数上限映射（key 为 userId）
     */
    private Map<String, Long> userMonthlyRequestLimits = new LinkedHashMap<>();

    /**
     * 针对特定用户定制的自然月 Token 消耗上限映射（key 为 userId）
     */
    private Map<String, Long> userMonthlyTokenLimits = new LinkedHashMap<>();

    public long resolveDailyRequestLimit(String tenantId) {
        return resolveMapOrDefault(tenantRequestLimits, tenantId, dailyRequestLimit);
    }

    public long resolveDailyTokenLimit(String tenantId) {
        return resolveMapOrDefault(tenantTokenLimits, tenantId, dailyTokenLimit);
    }

    public long resolveMonthlyRequestLimit(String tenantId) {
        return resolveMapOrDefault(tenantMonthlyRequestLimits, tenantId, monthlyRequestLimit);
    }

    public long resolveMonthlyTokenLimit(String tenantId) {
        return resolveMapOrDefault(tenantMonthlyTokenLimits, tenantId, monthlyTokenLimit);
    }

    public long resolveModelDailyRequestLimit(String modelName) {
        return resolveMapOrDefault(modelRequestLimits, modelName, 0L);
    }

    public long resolveModelDailyTokenLimit(String modelName) {
        return resolveMapOrDefault(modelTokenLimits, modelName, 0L);
    }

    public long resolveModelMonthlyRequestLimit(String modelName) {
        return resolveMapOrDefault(modelMonthlyRequestLimits, modelName, 0L);
    }

    public long resolveModelMonthlyTokenLimit(String modelName) {
        return resolveMapOrDefault(modelMonthlyTokenLimits, modelName, 0L);
    }

    public long resolveUserDailyRequestLimit(String userId) {
        return resolveMapOrDefault(userRequestLimits, userId, userDailyRequestLimit);
    }

    public long resolveUserDailyTokenLimit(String userId) {
        return resolveMapOrDefault(userTokenLimits, userId, userDailyTokenLimit);
    }

    public long resolveUserMonthlyRequestLimit(String userId) {
        return resolveMapOrDefault(userMonthlyRequestLimits, userId, userMonthlyRequestLimit);
    }

    public long resolveUserMonthlyTokenLimit(String userId) {
        return resolveMapOrDefault(userMonthlyTokenLimits, userId, userMonthlyTokenLimit);
    }

    public Map<String, Long> getTenantRequestLimits() {
        return unmodifiableOrEmpty(tenantRequestLimits);
    }

    public Map<String, Long> getTenantTokenLimits() {
        return unmodifiableOrEmpty(tenantTokenLimits);
    }

    private static long resolveMapOrDefault(Map<String, Long> map, String key, long defaultVal) {
        if (key != null && !key.isBlank() && map != null) {
            Long val = map.get(key.trim());
            if (val != null) {
                return val;
            }
        }
        return defaultVal;
    }

    private static Map<String, Long> unmodifiableOrEmpty(Map<String, Long> map) {
        if (map == null || map.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(map);
    }
}
