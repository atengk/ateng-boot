package io.github.atengk.boot.ai.rag.store;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingStore;
import io.github.atengk.boot.ai.properties.VectorStoreProperties;

/**
 * 可插拔向量存储库提供者 SPI 接口 (VectorStoreProvider)
 * <p>
 * 允许宿主应用在无外部向量引擎（如 {@code AUTO} 模式探测未命中或 {@code CUSTOM} 模式）时，
 * 按需加载持久化快照/分片语料并返回受控向量存储实现，避免单机内存模式在进程重启后索引全量丢失。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface VectorStoreProvider {

    /**
     * 获取或构建向量存储库实例
     *
     * @param properties 向量存储统一强类型配置属性
     * @return 自定义或持久化承载的 {@link EmbeddingStore} 实例；若无需接管并回落框架默认策略则返回 {@code null}
     */
    EmbeddingStore<TextSegment> getEmbeddingStore(VectorStoreProperties properties);
}
