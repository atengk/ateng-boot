package io.github.atengk.boot.ai.quota;

/**
 * AI 大模型调用配额风控检查器 SPI
 * <p>
 * 在大模型调用发起前执行租户、模型与用户三维度的日/月额度检查（如调用次数限制、Token 消耗上限等）。
 * 若额度已用尽或超限，必须立即抛出业务异常（如 {@code AiException(AiResultCode.AI_QUOTA_EXCEEDED)}）实现快速失败（Fail-Fast）。
 * 同时提供调用完成（含流式取消）后的消耗记账与异步结算回调触发。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-04
 */
public interface AiQuotaChecker {

    /**
     * 在大模型调用发起前检查配额（向后兼容 3 参签名）
     *
     * @param tenantId     租户标识 (可为 null 或空白)
     * @param modelName    请求的目标模型名称
     * @param promptTokens 预估或已知的输入 Token 数
     * @throws io.github.atengk.boot.ai.exception.AiException 若配额超限时抛出
     */
    void checkQuota(String tenantId, String modelName, int promptTokens);

    /**
     * 在大模型调用发起前检查租户 + 模型 + 用户多层配额
     *
     * @param tenantId     租户标识 (可为 null 或空白)
     * @param userId       用户标识 (可为 null 或空白)
     * @param modelName    请求的目标模型名称
     * @param promptTokens 预估或已知的输入 Token 数
     */
    default void checkQuota(String tenantId, String userId, String modelName, int promptTokens) {
        checkQuota(tenantId, modelName, promptTokens);
    }

    /**
     * 在大模型调用成功后记录实际消耗的配额（向后兼容 3 参签名）
     *
     * @param tenantId        租户标识 (可为 null 或空白)
     * @param modelName       请求的目标模型名称
     * @param totalTokensUsed 实际消耗的 Token 总数 (prompt + completion)
     */
    void recordUsage(String tenantId, String modelName, int totalTokensUsed);

    /**
     * 在大模型调用成功后记录租户 + 模型 + 用户消耗
     *
     * @param tenantId        租户标识
     * @param userId          用户标识 (可为 null)
     * @param modelName       请求的目标模型名称
     * @param totalTokensUsed 实际消耗的 Token 总数
     */
    default void recordUsage(String tenantId, String userId, String modelName, int totalTokensUsed) {
        recordUsage(tenantId, modelName, totalTokensUsed);
    }

    /**
     * 在大模型调用完成或流式取消后记录精确消耗并触发异步结算监听器
     *
     * @param tenantId         租户标识
     * @param userId           用户标识 (可为 null)
     * @param modelName        请求的目标模型名称
     * @param promptTokens     输入 Token 数
     * @param completionTokens 输出 Token 数
     * @param totalTokensUsed  总消耗 Token 数
     * @param cancelled        是否因客户端断连/主动取消流触发的估算记账
     */
    default void recordUsage(
            String tenantId,
            String userId,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalTokensUsed,
            boolean cancelled) {
        recordUsage(tenantId, userId, modelName, totalTokensUsed);
    }

    /**
     * 获取指定租户今日累计总调用次数
     *
     * @param tenantId 租户标识
     * @return 今日累计调用次数
     */
    long getDailyRequests(String tenantId);

    /**
     * 获取指定租户指定模型今日累计调用次数
     *
     * @param tenantId  租户标识
     * @param modelName 模型名称
     * @return 今日累计调用次数
     */
    default long getDailyRequests(String tenantId, String modelName) {
        return getDailyRequests(tenantId);
    }

    /**
     * 获取指定租户今日累计总 Token 消耗量
     *
     * @param tenantId 租户标识
     * @return 今日累计 Token 消耗量
     */
    long getDailyTokens(String tenantId);

    /**
     * 获取指定租户指定模型今日累计 Token 消耗量
     *
     * @param tenantId  租户标识
     * @param modelName 模型名称
     * @return 今日累计 Token 消耗量
     */
    default long getDailyTokens(String tenantId, String modelName) {
        return getDailyTokens(tenantId);
    }

    /**
     * 获取指定租户下指定用户今日累计调用次数
     */
    default long getUserDailyRequests(String tenantId, String userId) {
        return 0L;
    }

    /**
     * 获取指定租户下指定用户今日累计 Token 消耗量
     */
    default long getUserDailyTokens(String tenantId, String userId) {
        return 0L;
    }

    /**
     * 获取指定租户（或指定模型）当月累计调用次数
     */
    default long getMonthlyRequests(String tenantId, String modelName) {
        return 0L;
    }

    /**
     * 获取指定租户（或指定模型）当月累计 Token 消耗量
     */
    default long getMonthlyTokens(String tenantId, String modelName) {
        return 0L;
    }

    /**
     * 重置指定租户今日配额计数
     *
     * @param tenantId 租户标识
     */
    void resetQuota(String tenantId);

    /**
     * 重置指定租户指定模型今日配额计数
     *
     * @param tenantId  租户标识
     * @param modelName 模型名称
     */
    default void resetQuota(String tenantId, String modelName) {
        resetQuota(tenantId);
    }

    /**
     * 判断当前是否工作在分布式集群模式
     *
     * @return true 为分布式模式，false 为单机内存模式
     */
    boolean isDistributed();

    /**
     * 兼容调用配额预检：当 {@code userId} 为空时退化调用 3 参向后兼容签名
     */
    static void checkQuotaCompat(AiQuotaChecker quotaChecker, String tenantId, String userId, String modelName, int promptTokens) {
        if (quotaChecker == null) {
            return;
        }
        if (userId != null && !userId.isBlank()) {
            quotaChecker.checkQuota(tenantId, userId, modelName, promptTokens);
        } else {
            quotaChecker.checkQuota(tenantId, modelName, promptTokens);
        }
    }

    /**
     * 兼容调用配额记账：当 {@code userId} 为空且非流式取消记账时退化调用 3 参向后兼容签名
     */
    static void recordUsageCompat(
            AiQuotaChecker quotaChecker,
            String tenantId,
            String userId,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalTokensUsed,
            boolean cancelled) {
        if (quotaChecker == null) {
            return;
        }
        if ((userId != null && !userId.isBlank()) || cancelled) {
            quotaChecker.recordUsage(tenantId, userId, modelName, promptTokens, completionTokens, totalTokensUsed, cancelled);
        } else {
            quotaChecker.recordUsage(tenantId, modelName, totalTokensUsed);
        }
    }
}
