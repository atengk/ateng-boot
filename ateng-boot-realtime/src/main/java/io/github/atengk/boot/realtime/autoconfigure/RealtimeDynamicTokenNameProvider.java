package io.github.atengk.boot.realtime.autoconfigure;

/**
 * 动态 Sa-Token 令牌名称探测桥接接口
 * <p>
 * 用于隔离顶层 {@link io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor}
 * 与可选 {@code SaTokenRealtimeAuthConfiguration} 配置类之间的直接类依赖。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@FunctionalInterface
interface RealtimeDynamicTokenNameProvider {

    /**
     * 获取当前实时域目标 {@code StpLogic} 对应的默认令牌名称
     *
     * @return 令牌名称（如 {@code "satoken"} 或自定义 {@code tokenName}，未解析到时返回 {@code null}）
     */
    String getTokenName();
}
