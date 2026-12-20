package io.github.atengk.boot.milvus.langchain4j;

import io.github.atengk.boot.milvus.properties.MilvusConsistencyLevel;
import io.github.atengk.boot.milvus.properties.MilvusLangChain4jProperties;
import io.github.atengk.boot.milvus.template.MilvusTemplate;
import io.milvus.v2.common.IndexParam;
import org.springframework.util.Assert;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Milvus 动态多集合向量存储工厂 (MilvusEmbeddingStoreFactory)
 * <p>
 * 打破全局单一集合名称与固定维度的限制，支持按 {@code (collectionName, dimension, metricType, indexType)}
 * 组合键按需创建、确保集合就绪并缓存多个 {@link MilvusEmbeddingStore} 实例，提供对称的 {@code evict} 与 {@code clear} 管理。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class MilvusEmbeddingStoreFactory {

    private final MilvusTemplate milvusTemplate;
    private final MilvusLangChain4jProperties defaultProperties;
    private final ConcurrentHashMap<StoreKey, MilvusEmbeddingStore> cache = new ConcurrentHashMap<>();
    private final ReentrantLock createLock = new ReentrantLock();

    /**
     * 基于 {@link MilvusTemplate} 与默认配置属性构造动态工厂
     *
     * @param milvusTemplate    核心 Milvus 操作门面
     * @param defaultProperties 默认 LangChain4j 适配配置（可选）
     */
    public MilvusEmbeddingStoreFactory(MilvusTemplate milvusTemplate, MilvusLangChain4jProperties defaultProperties) {
        Assert.notNull(milvusTemplate, "milvusTemplate must not be null");
        this.milvusTemplate = milvusTemplate;
        this.defaultProperties = defaultProperties != null ? defaultProperties : new MilvusLangChain4jProperties();
    }

    /**
     * 按集合名称与向量维度按需获取或创建缓存的 {@link MilvusEmbeddingStore} 实例（沿用全局默认度量/索引与分区键开关）
     *
     * @param collectionName 目标集合名称
     * @param dimension      向量维度（必须大于 0）
     * @return 缓存或新建的 MilvusEmbeddingStore 实例
     */
    public MilvusEmbeddingStore getOrCreate(String collectionName, int dimension) {
        return getOrCreate(
                collectionName,
                dimension,
                defaultProperties.getMetricType(),
                defaultProperties.getIndexType(),
                defaultProperties.isEnableTenantPartitionKey()
        );
    }

    /**
     * 按集合名称、向量维度及指定度量/索引算法按需获取或创建 {@link MilvusEmbeddingStore} 实例
     *
     * @param collectionName 目标集合名称
     * @param dimension      向量维度
     * @param metricType     距离度量类型
     * @param indexType      向量索引算法类型
     * @return 缓存或新建的 MilvusEmbeddingStore 实例
     */
    public MilvusEmbeddingStore getOrCreate(String collectionName,
                                            int dimension,
                                            IndexParam.MetricType metricType,
                                            IndexParam.IndexType indexType) {
        return getOrCreate(
                collectionName,
                dimension,
                metricType,
                indexType,
                defaultProperties.isEnableTenantPartitionKey()
        );
    }

    /**
     * 全参数按需创建、确保集合就绪并缓存 {@link MilvusEmbeddingStore} 实例
     *
     * @param collectionName           目标集合名称
     * @param dimension                向量维度
     * @param metricType               距离度量类型
     * @param indexType                向量索引算法类型
     * @param enableTenantPartitionKey 是否启用静态 {@code tenant_id} PartitionKey 字段
     * @return 缓存或新建的 MilvusEmbeddingStore 实例
     */
    public MilvusEmbeddingStore getOrCreate(String collectionName,
                                            int dimension,
                                            IndexParam.MetricType metricType,
                                            IndexParam.IndexType indexType,
                                            boolean enableTenantPartitionKey) {
        Assert.hasText(collectionName, "collectionName must not be empty");
        Assert.isTrue(dimension > 0, "dimension must be positive");
        String normalizedCollection = collectionName.trim();
        IndexParam.MetricType effectiveMetric = metricType != null ? metricType : IndexParam.MetricType.COSINE;
        IndexParam.IndexType effectiveIndex = indexType != null ? indexType : IndexParam.IndexType.AUTOINDEX;

        StoreKey key = new StoreKey(normalizedCollection, dimension, effectiveMetric, effectiveIndex, enableTenantPartitionKey);
        MilvusEmbeddingStore existing = cache.get(key);
        if (existing != null) {
            return existing;
        }

        createLock.lock();
        try {
            existing = cache.get(key);
            if (existing != null) {
                return existing;
            }
            MilvusConsistencyLevel consistency = defaultProperties.getConsistencyLevel();
            MilvusEmbeddingStore created = MilvusEmbeddingStore.builder()
                    .template(milvusTemplate)
                    .collectionName(normalizedCollection)
                    .vectorFieldName(defaultProperties.getVectorFieldName())
                    .idFieldName(defaultProperties.getIdFieldName())
                    .textFieldName(defaultProperties.getTextFieldName())
                    .tenantFieldName(defaultProperties.getTenantFieldName())
                    .partitionName(defaultProperties.getPartitionName())
                    .dimension(dimension)
                    .metricType(effectiveMetric)
                    .indexType(effectiveIndex)
                    .autoCreateCollection(defaultProperties.isAutoCreateCollection())
                    .enableTenantPartitionKey(enableTenantPartitionKey)
                    .consistencyLevel(consistency)
                    .build();
            if (defaultProperties.isAutoCreateCollection()) {
                created.ensureCollectionExists();
            }
            cache.put(key, created);
            return created;
        } finally {
            if (createLock.isHeldByCurrentThread()) {
                createLock.unlock();
            }
        }
    }

    /**
     * 驱逐指定集合名称下的所有缓存实例
     *
     * @param collectionName 目标集合名称
     * @return 若存在被驱逐条目返回 true
     */
    public boolean evict(String collectionName) {
        if (collectionName == null || collectionName.isBlank()) {
            return false;
        }
        String normalized = collectionName.trim();
        return cache.keySet().removeIf(k -> k.collectionName().equals(normalized));
    }

    /**
     * 精确驱逐指定集合名称与维度对应的缓存实例
     *
     * @param collectionName 目标集合名称
     * @param dimension      向量维度
     * @return 若存在被驱逐条目返回 true
     */
    public boolean evict(String collectionName, int dimension) {
        if (collectionName == null || collectionName.isBlank() || dimension <= 0) {
            return false;
        }
        String normalized = collectionName.trim();
        return cache.keySet().removeIf(k -> k.collectionName().equals(normalized) && k.dimension() == dimension);
    }

    /**
     * 清空工厂内的全部缓存向量存储实例
     */
    public void clear() {
        cache.clear();
    }

    /**
     * 获取当前已缓存的向量存储实例数量
     *
     * @return 实例数量
     */
    public int size() {
        return cache.size();
    }

    private record StoreKey(
            String collectionName,
            int dimension,
            IndexParam.MetricType metricType,
            IndexParam.IndexType indexType,
            boolean enableTenantPartitionKey
    ) {
        private StoreKey {
            Objects.requireNonNull(collectionName, "collectionName");
            Objects.requireNonNull(metricType, "metricType");
            Objects.requireNonNull(indexType, "indexType");
        }
    }
}
