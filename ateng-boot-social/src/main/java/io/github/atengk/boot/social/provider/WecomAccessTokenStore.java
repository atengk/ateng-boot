package io.github.atengk.boot.social.provider;

import java.time.Duration;

/**
 * 企业微信应用访问令牌（{@code access_token}）双模缓存 SPI
 * <p>
 * 严格按 {@code (appKey, corpid, agentId)} 三元组隔离存储企业自建应用令牌，
 * 避免多租户与多应用并发场景下互相覆盖或触发上游频控。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public interface WecomAccessTokenStore {

    /**
     * 读取缓存中的企业微信 {@code access_token}
     *
     * @param cacheKey 隔离缓存键（由 {@link #buildCacheKey(String, String, String)} 生成）
     * @return 未过期的访问令牌；不存在或已过期时返回 null
     */
    String get(String cacheKey);

    /**
     * 写入企业微信 {@code access_token} 并设置有效时长
     *
     * @param cacheKey    隔离缓存键
     * @param accessToken 访问令牌
     * @param ttl         已扣除提前刷新窗口后的有效时长（非正值时不缓存）
     */
    void put(String cacheKey, String accessToken, Duration ttl);

    /**
     * 主动驱逐指定缓存键对应的企业微信 {@code access_token}
     *
     * @param cacheKey 隔离缓存键
     */
    void evict(String cacheKey);

    /**
     * 构建严格按 {@code (appKey, corpid, agentId)} 隔离的缓存键
     *
     * @param appKey  社交应用唯一标识
     * @param corpId  企业微信 CorpId
     * @param agentId 企业内部自建应用 AgentId
     * @return 归一化隔离缓存键
     */
    static String buildCacheKey(String appKey, String corpId, String agentId) {
        String safeAppKey = appKey != null ? appKey.trim() : "";
        String safeCorpId = corpId != null ? corpId.trim() : "";
        String safeAgentId = agentId != null ? agentId.trim() : "";
        return safeAppKey + ":" + safeCorpId + ":" + safeAgentId;
    }
}
