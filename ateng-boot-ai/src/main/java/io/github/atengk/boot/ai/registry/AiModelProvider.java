package io.github.atengk.boot.ai.registry;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import io.github.atengk.boot.ai.properties.AiModelConfig;

/**
 * 大模型与流式模型实例懒加载扩展点 SPI
 * <p>
 * 当 {@link AiModelRegistry} 缓存未命中或动态条目已过期时，按模型标识动态按需加载配置或模型实例。
 * 优先探测 {@link #loadConfig(String)}（若返回有效配置则由注册表统一委托工厂挂载容器监听器与流式取消注册中心）；
 * 若返回 {@code null}，再回落调用 {@link #loadChatModel(String)} 与 {@link #loadStreamingChatModel(String)}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public interface AiModelProvider {

    /**
     * 按模型标识懒加载强类型配置（可选；推荐由工厂统一构建并挂载链路监听器与流式取消能力）
     *
     * @param name 模型标识名称
     * @return 模型配置对象，不支持或不存在时返回 null
     */
    default AiModelConfig loadConfig(String name) {
        return null;
    }

    /**
     * 按模型标识直接懒加载同步聊天模型实例（可选）
     *
     * @param name 模型标识名称
     * @return ChatLanguageModel 实例，不支持或不存在时返回 null
     */
    default ChatLanguageModel loadChatModel(String name) {
        return null;
    }

    /**
     * 按模型标识直接懒加载异步流式聊天模型实例（可选）
     *
     * @param name 模型标识名称
     * @return StreamingChatLanguageModel 实例，不支持或不存在时返回 null
     */
    default StreamingChatLanguageModel loadStreamingChatModel(String name) {
        return null;
    }
}
