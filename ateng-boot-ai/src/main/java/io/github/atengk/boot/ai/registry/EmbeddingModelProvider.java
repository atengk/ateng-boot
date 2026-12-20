package io.github.atengk.boot.ai.registry;

import dev.langchain4j.model.embedding.EmbeddingModel;
import io.github.atengk.boot.ai.properties.AiModelConfig;

/**
 * 向量化模型实例懒加载扩展点 SPI
 * <p>
 * 当 {@link EmbeddingModelRegistry} 缓存未命中或动态条目已过期时，按名称按需加载向量模型配置或实例。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public interface EmbeddingModelProvider {

    /**
     * 按向量模型标识懒加载强类型配置（可选；由注册表统一通过工厂构建实例）
     *
     * @param name 模型标识名称
     * @return 模型配置对象，不支持或不存在时返回 null
     */
    default AiModelConfig loadConfig(String name) {
        return null;
    }

    /**
     * 按向量模型标识直接懒加载 EmbeddingModel 实例（可选）
     *
     * @param name 模型标识名称
     * @return EmbeddingModel 实例，不支持或不存在时返回 null
     */
    default EmbeddingModel loadEmbeddingModel(String name) {
        return null;
    }
}
