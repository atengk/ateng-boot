package io.github.atengk.boot.ai.prompt;

/**
 * 提示词缓存失效跨节点集群广播 SPI
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface PromptInvalidationBroadcaster {

    /**
     * 向集群其他实例广播提示词缓存失效/刷新信号
     *
     * @param scope     作用域或租户标识（null 表示全局）
     * @param code      提示词编码（null 表示全量）
     * @param allScopes 是否覆盖全部作用域
     */
    void publishInvalidation(String scope, String code, boolean allScopes);
}
