package io.github.atengk.boot.ai.quota;

/**
 * 动态配额策略解析扩展点 SPI
 * <p>
 * 支持业务系统无侵入对接数据库套餐表、配置中心或远程规则服务，动态覆盖静态 YAML 配额配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface AiQuotaPolicyResolver {

    /**
     * 解析指定租户、用户与模型维度下生效的日/月配额策略
     *
     * @param tenantId  租户标识
     * @param userId    用户标识（可为 null）
     * @param modelName 目标模型标识
     * @return 生效的 {@link AiQuotaPolicy}（不可返回 null）
     */
    AiQuotaPolicy resolve(String tenantId, String userId, String modelName);
}
