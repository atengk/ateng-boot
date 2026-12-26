package io.github.atengk.boot.realtime.autoconfigure;

/**
 * 动态 Sa-Token 令牌名称探测桥接接口
 * <p>
 * 用于隔离顶层 {@link io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor}
 * 与可选 {@code SaTokenRealtimeAuthConfiguration} 配置类之间的直接类依赖，
 * 支持按目标端点 {@code loginType} 动态探测对应 {@code StpLogic.getTokenName()}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@FunctionalInterface
interface RealtimeDynamicTokenNameProvider {

    /**
     * 获取全局默认实时域目标 {@code StpLogic} 对应的默认令牌名称
     *
     * @return 令牌名称（如 {@code "satoken"} 或自定义 {@code tokenName}，未解析到时返回 {@code null}）
     */
    String getTokenName();

    /**
     * 获取指定多账号体系 {@code loginType} 对应的令牌名称（为空时回退全局默认体系）
     *
     * @param loginType 目标账号体系标识（可空）
     * @return 令牌名称（未解析到时返回 {@code null}）
     */
    default String getTokenName(String loginType) {
        return getTokenName();
    }
}
