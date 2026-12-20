package io.github.atengk.boot.ai.prompt;

/**
 * 提示词缓存失效与热刷新事件监听扩展点 SPI
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface PromptInvalidationListener {

    /**
     * 当提示词缓存发生定向失效、热刷新或收到跨节点同步广播时触发
     *
     * @param event 提示词刷新/失效领域事件
     */
    void onInvalidated(PromptRefreshedEvent event);
}
