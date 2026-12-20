package io.github.atengk.boot.milvus;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.milvus.langchain4j.MilvusEmbeddingStore;
import io.github.atengk.boot.milvus.langchain4j.MilvusEmbeddingStoreFactory;
import io.github.atengk.boot.milvus.properties.MilvusLangChain4jProperties;
import io.github.atengk.boot.milvus.template.MilvusTemplate;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 动态多集合向量存储工厂与静态 PartitionKey Schema 单元测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
class MilvusEmbeddingStoreFactoryTest {

    @AfterEach
    void cleanup() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("动态工厂按不同集合名与维度(1024/1536)独立建表缓存，并支持 evict 与 clear 对称清理")
    void testDynamicFactoryMultiDimensionAndEviction() {
        MilvusTemplate template = Mockito.mock(MilvusTemplate.class);
        when(template.hasCollection(anyString())).thenReturn(false);

        MilvusLangChain4jProperties props = new MilvusLangChain4jProperties();
        props.setAutoCreateCollection(true);

        MilvusEmbeddingStoreFactory factory = new MilvusEmbeddingStoreFactory(template, props);

        MilvusEmbeddingStore store1024 = factory.getOrCreate("kb_bge_large", 1024);
        MilvusEmbeddingStore store1024Cached = factory.getOrCreate("kb_bge_large", 1024);
        MilvusEmbeddingStore store1536 = factory.getOrCreate("kb_openai_small", 1536, IndexParam.MetricType.IP, IndexParam.IndexType.HNSW);

        assertThat(store1024).isSameAs(store1024Cached);
        assertThat(store1024).isNotSameAs(store1536);
        assertThat(store1024.getDimension()).isEqualTo(1024);
        assertThat(store1536.getDimension()).isEqualTo(1536);
        assertThat(store1536.getMetricType()).isEqualTo(IndexParam.MetricType.IP);
        assertThat(factory.size()).isEqualTo(2);

        verify(template, times(1)).createCollectionAndIndex(
                eq("kb_bge_large"), eq("vector"), eq(1024), any(), any(), eq("tenant_id"), eq(false));
        verify(template, times(1)).createCollectionAndIndex(
                eq("kb_openai_small"), eq("vector"), eq(1536), eq(IndexParam.MetricType.IP), eq(IndexParam.IndexType.HNSW), eq("tenant_id"), eq(false));

        assertThat(factory.evict("kb_bge_large", 1024)).isTrue();
        assertThat(factory.size()).isEqualTo(1);
        factory.clear();
        assertThat(factory.size()).isZero();
    }

    @Test
    @DisplayName("开启 enableTenantPartitionKey 后建表 Schema 显式声明 tenant_id VARCHAR 且 isPartitionKey=true")
    void testStaticTenantPartitionKeySchemaCreation() {
        io.milvus.v2.client.MilvusClientV2 mockClient = Mockito.mock(io.milvus.v2.client.MilvusClientV2.class);
        when(mockClient.hasCollection(any())).thenReturn(false);
        when(mockClient.listIndexes(any())).thenReturn(List.of("idx_vector"));
        when(mockClient.getLoadState(any())).thenReturn(true);

        MilvusTemplate realTemplate = new MilvusTemplate(
                mockClient, new io.github.atengk.boot.milvus.properties.AtengMilvusProperties());

        realTemplate.createCollectionAndIndex(
                "kb_partitioned", "vector", 1024,
                IndexParam.MetricType.COSINE, IndexParam.IndexType.AUTOINDEX,
                "tenant_id", true);

        ArgumentCaptor<CreateCollectionReq> reqCaptor = ArgumentCaptor.forClass(CreateCollectionReq.class);
        verify(mockClient, times(1)).createCollection(reqCaptor.capture());

        CreateCollectionReq req = reqCaptor.getValue();
        assertThat(req.getCollectionName()).isEqualTo("kb_partitioned");
        assertThat(req.getEnableDynamicField()).isTrue();
        assertThat(req.getCollectionSchema()).isNotNull();

        List<CreateCollectionReq.FieldSchema> fields = req.getCollectionSchema().getFieldSchemaList();
        assertThat(fields).hasSize(3);
        CreateCollectionReq.FieldSchema tenantField = fields.stream()
                .filter(f -> "tenant_id".equals(f.getName()))
                .findFirst()
                .orElseThrow();
        assertThat(tenantField.getDataType()).isEqualTo(DataType.VarChar);
        assertThat(tenantField.getIsPartitionKey()).isTrue();
    }
}
