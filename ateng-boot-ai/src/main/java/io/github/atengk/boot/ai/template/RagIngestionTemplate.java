package io.github.atengk.boot.ai.template;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.properties.AtengAiRagProperties;
import io.github.atengk.boot.ai.rag.fusion.Bm25KeywordRetriever;
import io.github.atengk.boot.ai.rag.ingest.DeduplicationPolicy;
import io.github.atengk.boot.ai.rag.ingest.IngestOptions;
import io.github.atengk.boot.ai.rag.ingest.IngestResult;
import io.github.atengk.boot.ai.rag.parser.DocumentFormat;
import io.github.atengk.boot.ai.rag.parser.DocumentParserManager;
import io.github.atengk.boot.ai.rag.parser.ParseOptions;
import io.github.atengk.boot.ai.rag.parser.ParsedDocument;
import io.github.atengk.boot.ai.rag.splitter.DocumentSplitter;
import io.github.atengk.boot.ai.rag.splitter.ParentChildSplitter;
import io.github.atengk.boot.ai.rag.splitter.RecursiveCharacterSplitter;
import io.github.atengk.boot.ai.rag.splitter.TableSplitter;
import io.github.atengk.boot.ai.rag.splitter.TokenCharacterSplitter;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.AsyncUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.util.Assert;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * RAG 端到端 ETL Ingestion 摄取管道与生命周期治理门面 (RagIngestionTemplate)
 * <p>
 * 自动化编排多源异构文档摄取全流程：
 * 格式嗅探 -> 文本/多模态解析 ({@link DocumentParserManager}) -> 规范化治理元数据注入 ->
 * 长文本/Token预算智能切片 ({@link DocumentSplitter}) -> 批处理向量化计算 -> 向量库持久化 ({@link EmbeddingStore})。
 * <p>
 * 内置 {@code OVERWRITE}（覆盖删除重建）与 {@code SKIP}（SHA-256 幂等跳过）生命周期治理策略，
 * 提供对称级联清理接口 {@link #deleteDocument(String)} 与四维上下文透传异步摄取 {@link #ingestAsync}。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-05
 */
public class RagIngestionTemplate {

    private static final Logger log = LoggerFactory.getLogger(RagIngestionTemplate.class);

    private final DocumentParserManager parserManager;
    private final EmbeddingTemplate embeddingTemplate;
    private final DocumentSplitter defaultSplitter;
    private final ObjectProvider<EmbeddingStore<TextSegment>> defaultStoreProvider;
    private final EmbeddingStore<TextSegment> defaultStore;
    private final Executor executor;
    private final Bm25KeywordRetriever bm25Retriever;
    private volatile long maxDocumentBytes;

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter) {
        this(parserManager, embeddingTemplate, defaultSplitter, (ObjectProvider<EmbeddingStore<TextSegment>>) null, null, null);
    }

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter,
                                EmbeddingStore<TextSegment> defaultStore) {
        this(parserManager, embeddingTemplate, defaultSplitter, defaultStore, null, null);
    }

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter,
                                EmbeddingStore<TextSegment> defaultStore,
                                Executor executor) {
        this(parserManager, embeddingTemplate, defaultSplitter, defaultStore, executor, null);
    }

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter,
                                EmbeddingStore<TextSegment> defaultStore,
                                Executor executor,
                                Bm25KeywordRetriever bm25Retriever) {
        this(parserManager, embeddingTemplate, defaultSplitter, defaultStore, executor, bm25Retriever, null);
    }

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter,
                                EmbeddingStore<TextSegment> defaultStore,
                                Executor executor,
                                Bm25KeywordRetriever bm25Retriever,
                                AtengAiRagProperties.IngestionProperties ingestionProperties) {
        Assert.notNull(parserManager, "parserManager 不能为空");
        Assert.notNull(embeddingTemplate, "embeddingTemplate 不能为空");
        this.parserManager = parserManager;
        this.embeddingTemplate = embeddingTemplate;
        this.defaultSplitter = defaultSplitter != null ? defaultSplitter : new RecursiveCharacterSplitter();
        this.defaultStoreProvider = null;
        this.defaultStore = defaultStore;
        this.executor = executor;
        this.bm25Retriever = bm25Retriever;
        this.maxDocumentBytes = ingestionProperties != null
                ? ingestionProperties.resolveMaxDocumentBytes()
                : AtengAiRagProperties.IngestionProperties.DEFAULT_MAX_DOCUMENT_BYTES;
    }

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter,
                                ObjectProvider<EmbeddingStore<TextSegment>> defaultStoreProvider,
                                Executor executor) {
        this(parserManager, embeddingTemplate, defaultSplitter, defaultStoreProvider, executor, null, null);
    }

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter,
                                ObjectProvider<EmbeddingStore<TextSegment>> defaultStoreProvider,
                                Executor executor,
                                Bm25KeywordRetriever bm25Retriever) {
        this(parserManager, embeddingTemplate, defaultSplitter, defaultStoreProvider, executor, bm25Retriever, null);
    }

    public RagIngestionTemplate(DocumentParserManager parserManager,
                                EmbeddingTemplate embeddingTemplate,
                                DocumentSplitter defaultSplitter,
                                ObjectProvider<EmbeddingStore<TextSegment>> defaultStoreProvider,
                                Executor executor,
                                Bm25KeywordRetriever bm25Retriever,
                                AtengAiRagProperties.IngestionProperties ingestionProperties) {
        Assert.notNull(parserManager, "parserManager 不能为空");
        Assert.notNull(embeddingTemplate, "embeddingTemplate 不能为空");
        this.parserManager = parserManager;
        this.embeddingTemplate = embeddingTemplate;
        this.defaultSplitter = defaultSplitter != null ? defaultSplitter : new RecursiveCharacterSplitter();
        this.defaultStoreProvider = defaultStoreProvider;
        this.defaultStore = null;
        this.executor = executor;
        this.bm25Retriever = bm25Retriever;
        this.maxDocumentBytes = ingestionProperties != null
                ? ingestionProperties.resolveMaxDocumentBytes()
                : AtengAiRagProperties.IngestionProperties.DEFAULT_MAX_DOCUMENT_BYTES;
    }

    // ==================== 同步 Ingest API ====================

    /**
     * 摄取 Spring Resource 文档资源
     *
     * @param resource 待摄取文档资源 (不能为空)
     * @param options  摄取治理参数 (可选)
     * @return 摄取执行结果
     */
    public IngestResult ingest(Resource resource, IngestOptions options) {
        Assert.notNull(resource, "resource 不能为空");
        String filename = resource.getFilename();
        long limit = resolveMaxDocumentBytes(options);
        try {
            long contentLength = resource.contentLength();
            if (contentLength > limit) {
                throw documentTooLargeException(filename, contentLength, limit);
            }
        } catch (IOException ignored) {
            // 部分 Resource 实现无法预知流长度，交给有界流读取在传输期实时拦截
        }
        try (InputStream in = resource.getInputStream()) {
            byte[] bytes = readBoundedBytes(in, limit, filename);
            return doIngestBytes(bytes, filename, options);
        } catch (AiException e) {
            throw e;
        } catch (IOException e) {
            throw new AiException(AiResultCode.AI_PARSE_ERROR, "读取 Resource 资源失败: " + e.getMessage(), e);
        }
    }

    public IngestResult ingest(Resource resource) {
        return ingest(resource, IngestOptions.defaults());
    }

    /**
     * 摄取物理文件 File
     *
     * @param file    待摄取文件 (不能为空且必须存在)
     * @param options 摄取治理参数 (可选)
     * @return 摄取执行结果
     */
    public IngestResult ingest(File file, IngestOptions options) {
        Assert.notNull(file, "file 不能为空");
        Assert.isTrue(file.exists() && file.isFile(), "file 必须存在且为有效文件: " + file.getAbsolutePath());
        long limit = resolveMaxDocumentBytes(options);
        long fileSize = file.length();
        if (fileSize > limit) {
            throw documentTooLargeException(file.getName(), fileSize, limit);
        }
        try (InputStream in = Files.newInputStream(file.toPath())) {
            byte[] bytes = readBoundedBytes(in, limit, file.getName());
            return doIngestBytes(bytes, file.getName(), options);
        } catch (AiException e) {
            throw e;
        } catch (IOException e) {
            throw new AiException(AiResultCode.AI_PARSE_ERROR, "读取物理文件失败: " + e.getMessage(), e);
        }
    }

    public IngestResult ingest(File file) {
        return ingest(file, IngestOptions.defaults());
    }

    /**
     * 摄取输入流 InputStream
     *
     * @param inputStream 输入流 (不能为空)
     * @param filename    文档文件名 (用于格式嗅探，如 "manual.pdf")
     * @param options     摄取治理参数 (可选)
     * @return 摄取执行结果
     */
    public IngestResult ingest(InputStream inputStream, String filename, IngestOptions options) {
        Assert.notNull(inputStream, "inputStream 不能为空");
        long limit = resolveMaxDocumentBytes(options);
        try (InputStream stream = inputStream) {
            byte[] bytes = readBoundedBytes(stream, limit, filename);
            return doIngestBytes(bytes, filename, options);
        } catch (AiException e) {
            throw e;
        } catch (IOException e) {
            throw new AiException(AiResultCode.AI_PARSE_ERROR, "读取输入流数据失败: " + e.getMessage(), e);
        }
    }

    public IngestResult ingest(InputStream inputStream, String filename) {
        return ingest(inputStream, filename, IngestOptions.defaults());
    }

    /**
     * 摄取纯文本或 Markdown 字符串内容
     *
     * @param text     长文本内容 (不能为空)
     * @param docName  文档名称标识
     * @param options  摄取治理参数 (可选)
     * @return 摄取执行结果
     */
    public IngestResult ingest(String text, String docName, IngestOptions options) {
        Assert.hasText(text, "摄取文本内容 text 不能为空");
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        long limit = resolveMaxDocumentBytes(options);
        if (bytes.length > limit) {
            throw documentTooLargeException(docName, bytes.length, limit);
        }
        return doIngestBytes(bytes, StringUtils.hasText(docName) ? docName : "document.txt", options);
    }

    public IngestResult ingest(String text, String docName) {
        return ingest(text, docName, IngestOptions.defaults());
    }

    /**
     * 摄取纯文本或 Markdown 字符串内容 (使用 options 中的 docName 或保底 document.txt)
     *
     * @param text    长文本内容 (不能为空)
     * @param options 摄取治理参数 (可选)
     * @return 摄取执行结果
     */
    public IngestResult ingest(String text, IngestOptions options) {
        String docName = options != null && StringUtils.hasText(options.getDocName()) ? options.getDocName().trim() : "document.txt";
        return ingest(text, docName, options);
    }

    public IngestResult ingest(String text) {
        return ingest(text, "document.txt", IngestOptions.defaults());
    }

    // ==================== 批量 Ingest API ====================

    /**
     * 同步批量摄取 Resource 文档列表
     *
     * @param resources 待摄取文档资源列表 (不能为空)
     * @param options   摄取治理参数 (可选)
     * @return 批量摄取结果列表
     */
    public List<IngestResult> ingestBatch(List<? extends Resource> resources, IngestOptions options) {
        Assert.notNull(resources, "resources 不能为空");
        return resources.stream().map(res -> ingest(res, options)).toList();
    }

    public List<IngestResult> ingestBatch(List<? extends Resource> resources) {
        return ingestBatch(resources, IngestOptions.defaults());
    }

    /**
     * 异步并发批量摄取 Resource 文档，支持完成与异常事件回调
     *
     * @param resources 待摄取文档资源列表 (不能为空)
     * @param options   摄取治理参数 (可选)
     * @param onSuccess 单个资源摄取成功时的回调函数 (可选)
     * @param onError   单个资源摄取失败时的回调函数 (可选)
     * @return 批量执行 CompletableFuture 结果列表
     */
    public CompletableFuture<List<IngestResult>> ingestBatchAsync(
            List<? extends Resource> resources,
            IngestOptions options,
            Consumer<IngestResult> onSuccess,
            Consumer<Throwable> onError) {
        Assert.notNull(resources, "resources 不能为空");
        if (resources.isEmpty()) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }

        List<CompletableFuture<IngestResult>> futures = resources.stream()
                .map(res -> ingestAsync(res, options)
                        .whenComplete((resResult, ex) -> {
                            if (ex != null) {
                                if (onError != null) {
                                    onError.accept(ex);
                                }
                            } else {
                                if (onSuccess != null) {
                                    onSuccess.accept(resResult);
                                }
                            }
                        }))
                .toList();

        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                .thenApply(v -> futures.stream().map(CompletableFuture::join).toList());
    }

    public CompletableFuture<List<IngestResult>> ingestBatchAsync(
            List<? extends Resource> resources,
            IngestOptions options) {
        return ingestBatchAsync(resources, options, null, null);
    }

    public CompletableFuture<List<IngestResult>> ingestBatchAsync(List<? extends Resource> resources) {
        return ingestBatchAsync(resources, IngestOptions.defaults(), null, null);
    }

    // ==================== 异步 Ingest API ====================

    /**
     * 异步多线程摄取 Resource 文档，挂载四维上下文快照
     *
     * @param resource 待摄取文档资源
     * @param options  摄取选项
     * @return 异步 CompletableFuture 结果
     */
    public CompletableFuture<IngestResult> ingestAsync(Resource resource, IngestOptions options) {
        Assert.notNull(resource, "resource 不能为空");
        return supplyAsync(() -> ingest(resource, options));
    }

    public CompletableFuture<IngestResult> ingestAsync(Resource resource) {
        return ingestAsync(resource, IngestOptions.defaults());
    }

    public CompletableFuture<IngestResult> ingestAsync(File file, IngestOptions options) {
        Assert.notNull(file, "file 不能为空");
        return supplyAsync(() -> ingest(file, options));
    }

    public CompletableFuture<IngestResult> ingestAsync(File file) {
        return ingestAsync(file, IngestOptions.defaults());
    }

    public CompletableFuture<IngestResult> ingestAsync(InputStream inputStream, String filename, IngestOptions options) {
        Assert.notNull(inputStream, "inputStream 不能为空");
        return supplyAsync(() -> ingest(inputStream, filename, options));
    }

    public CompletableFuture<IngestResult> ingestAsync(InputStream inputStream, String filename) {
        return ingestAsync(inputStream, filename, IngestOptions.defaults());
    }

    public CompletableFuture<IngestResult> ingestAsync(String text, String docName, IngestOptions options) {
        Assert.hasText(text, "text 不能为空");
        return supplyAsync(() -> ingest(text, docName, options));
    }

    public CompletableFuture<IngestResult> ingestAsync(String text, String docName) {
        return ingestAsync(text, docName, IngestOptions.defaults());
    }

    /**
     * 异步摄取纯文本或 Markdown 字符串内容 (使用 options 中的 docName 或保底 document.txt)
     *
     * @param text    长文本内容 (不能为空)
     * @param options 摄取治理参数 (可选)
     * @return 异步 CompletableFuture 结果
     */
    public CompletableFuture<IngestResult> ingestAsync(String text, IngestOptions options) {
        String docName = options != null && StringUtils.hasText(options.getDocName()) ? options.getDocName().trim() : "document.txt";
        return ingestAsync(text, docName, options);
    }

    public CompletableFuture<IngestResult> ingestAsync(String text) {
        return ingestAsync(text, "document.txt", IngestOptions.defaults());
    }

    // ==================== 级联清理 API ====================

    /**
     * 从指定向量库依据 doc_id 物理级联清空文档所属所有向量切片 (对称运维)
     *
     * @param store 目标向量存储库
     * @param docId 文档唯一业务标识 (不能为空)
     */
    public void deleteDocument(EmbeddingStore<TextSegment> store, String docId) {
        deleteDocument(store, docId, null, null);
    }

    /**
     * 按显式元数据作用域从默认向量库级联清理文档切片（自动叠加当前活跃租户上下文）
     *
     * @param docId         文档唯一业务标识 (不能为空)
     * @param scopeMetadata 额外作用域隔离字段 (如 {@code Map.of("kb_id", "kb-01")}，可选)
     */
    public void deleteDocument(String docId, Map<String, Object> scopeMetadata) {
        deleteDocument(resolveStore(null), docId, null, scopeMetadata);
    }

    /**
     * 按指定租户与额外作用域从指定向量库物理级联清空文档所属向量切片
     *
     * @param store         目标向量存储库
     * @param docId         文档唯一业务标识 (不能为空)
     * @param tenantId      显式指定租户标识（为 null 时自动从当前 {@link TenantContextHolder} 解析，若非 ignoreTenant 则强制拦截隔离）
     * @param scopeMetadata 额外作用域元数据字典 (如 {@code kb_id}，可选)
     */
    public void deleteDocument(EmbeddingStore<TextSegment> store,
                               String docId,
                               String tenantId,
                               Map<String, Object> scopeMetadata) {
        Assert.hasText(docId, "docId 不能为空");
        if (store == null) {
            throw new IllegalArgumentException("目标 EmbeddingStore 不能为空");
        }
        String normalizedDocId = docId.trim();
        String effectiveTenantId = resolveEffectiveTenantId(tenantId);
        Filter filter = buildScopedFilter("doc_id", normalizedDocId, effectiveTenantId, scopeMetadata);
        try {
            store.removeAll(filter);
            log.info("RAG Ingestion: 成功依据 doc_id 级联清理知识库文档切片 [docId={}, tenantId={}]",
                    normalizedDocId, effectiveTenantId);
        } catch (UnsupportedOperationException e) {
            log.warn("目标向量库 [{}] 不支持 removeAll(Filter) 级联物理删除，尝试适配降级清理: {}",
                    store.getClass().getSimpleName(), e.getMessage());
            cleanStoreIfUnsupported(store, normalizedDocId, effectiveTenantId, scopeMetadata);
        }
        syncRemoveBm25(normalizedDocId, effectiveTenantId, scopeMetadata);
    }

    private void cleanStoreIfUnsupported(EmbeddingStore<TextSegment> store,
                                         String docId,
                                         String tenantId,
                                         Map<String, Object> scopeMetadata) {
        if (store == null) {
            return;
        }
        // 尝试针对 RedisEmbeddingStore 反射获取 Jedis 物理清理
        if (store.getClass().getName().contains("RedisEmbeddingStore")) {
            try {
                java.lang.reflect.Field clientField = store.getClass().getDeclaredField("client");
                clientField.setAccessible(true);
                Object jedis = clientField.get(store);

                java.lang.reflect.Field schemaField = store.getClass().getDeclaredField("schema");
                schemaField.setAccessible(true);
                Object schema = schemaField.get(store);

                if (jedis != null && schema != null) {
                    java.lang.reflect.Field prefixField = schema.getClass().getDeclaredField("prefix");
                    prefixField.setAccessible(true);
                    String prefix = (String) prefixField.get(schema);

                    // 防御性使用 SCAN 游标非阻塞遍历，杜绝生产环境 KEYS * 导致 Redis 单线程事件循环瞬时阻塞
                    java.util.Set<String> keys = new java.util.HashSet<>();
                    try {
                        String matchPattern = (prefix != null ? prefix : "") + "*";
                        Class<?> scanParamsClass = Class.forName("redis.clients.jedis.params.ScanParams");
                        Object scanParams = scanParamsClass.getDeclaredConstructor().newInstance();
                        scanParamsClass.getMethod("match", String.class).invoke(scanParams, matchPattern);
                        scanParamsClass.getMethod("count", int.class).invoke(scanParams, 200);

                        java.lang.reflect.Method scanMethod = jedis.getClass().getMethod("scan", String.class, scanParamsClass);
                        String cursor = "0";
                        int scanLimit = 50; // 防御性限制最大迭代 50 轮 (覆盖约 10000 个 Key)，杜绝无界挂死
                        do {
                            Object scanResult = scanMethod.invoke(jedis, cursor, scanParams);
                            cursor = (String) scanResult.getClass().getMethod("getCursor").invoke(scanResult);
                            @SuppressWarnings("unchecked")
                            java.util.List<String> batch = (java.util.List<String>) scanResult.getClass().getMethod("getResult").invoke(scanResult);
                            if (batch != null) {
                                keys.addAll(batch);
                            }
                        } while (!"0".equals(cursor) && --scanLimit > 0);
                    } catch (Exception scanEx) {
                        log.debug("Redis SCAN 迭代失败，降级尝试受限 keys 匹配: {}", scanEx.getMessage());
                        try {
                            java.lang.reflect.Method keysMethod = jedis.getClass().getMethod("keys", String.class);
                            @SuppressWarnings("unchecked")
                            java.util.Set<String> fallbackKeys = (java.util.Set<String>) keysMethod.invoke(jedis, (prefix != null ? prefix : "") + "*");
                            if (fallbackKeys != null) {
                                keys.addAll(fallbackKeys);
                            }
                        } catch (Exception ignored) {
                        }
                    }

                    if (keys != null && !keys.isEmpty()) {
                        int deletedCount = 0;
                        java.lang.reflect.Method delMethod = jedis.getClass().getMethod("del", String.class);
                        java.lang.reflect.Method jsonGetMethod = null;
                        java.lang.reflect.Method hgetAllMethod = null;
                        try {
                            jsonGetMethod = jedis.getClass().getMethod("jsonGet", String.class);
                        } catch (NoSuchMethodException ignored) {
                        }
                        try {
                            hgetAllMethod = jedis.getClass().getMethod("hgetAll", String.class);
                        } catch (NoSuchMethodException ignored) {
                        }

                        for (String key : keys) {
                            boolean match = false;
                            // 优先检查 RedisJSON
                            if (jsonGetMethod != null) {
                                try {
                                    Object jsonObj = jsonGetMethod.invoke(jedis, key);
                                    if (jsonObj != null && String.valueOf(jsonObj).contains(docId)) {
                                        match = true;
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                            // 其次检查 Hash
                            if (!match && hgetAllMethod != null) {
                                try {
                                    @SuppressWarnings("unchecked")
                                    java.util.Map<String, String> data = (java.util.Map<String, String>) hgetAllMethod.invoke(jedis, key);
                                    if (data != null && docId.equals(data.get("doc_id"))
                                            && matchesTenantAndScope(data, tenantId, scopeMetadata)) {
                                        match = true;
                                    }
                                } catch (Exception ignored) {
                                }
                            }

                            if (match) {
                                delMethod.invoke(jedis, key);
                                deletedCount++;
                            }
                        }
                        log.info("RAG Ingestion: Redis 降级清理完成，成功物理清理匹配 [doc_id={}] 的切片 Key 数量: {}", docId, deletedCount);
                    }
                }
            } catch (Exception ex) {
                log.warn("Redis 降级清理切片发生异常 [docId={}]: {}", docId, ex.getMessage());
            }
        }
    }

    /**
     * 从默认向量库依据 doc_id 物理级联清空文档所属所有向量切片
     *
     * @param docId 文档唯一业务标识 (不能为空)
     */
    public void deleteDocument(String docId) {
        deleteDocument(resolveStore(null), docId, null, null);
    }

    // ==================== 核心执行流水线 ====================

    private IngestResult doIngestBytes(byte[] bytes, String defaultDocName, IngestOptions options) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("待摄取文档字节内容不能为空");
        }

        long startNano = System.nanoTime();
        IngestOptions opts = options != null ? options : IngestOptions.defaults();
        String docHash = computeSha256(bytes);

        String docId = StringUtils.hasText(opts.getDocId()) ? opts.getDocId().trim() : UUID.randomUUID().toString();
        String docName = StringUtils.hasText(opts.getDocName())
                ? opts.getDocName().trim()
                : (StringUtils.hasText(defaultDocName) ? defaultDocName.trim() : "document.txt");
        String tenantId = resolveEffectiveTenantId(opts.getTenantId());
        Map<String, Object> scopeMetadata = opts.getScopeMetadata();
        DeduplicationPolicy policy = opts.getPolicy() != null ? opts.getPolicy() : DeduplicationPolicy.OVERWRITE;
        EmbeddingStore<TextSegment> store = resolveStore(opts);

        // 1. 幂等去重生命周期治理（严格携带 tenant_id 与显式 scopeMetadata 进行隔离检索/覆盖）
        if (policy == DeduplicationPolicy.SKIP) {
            boolean alreadyExists = checkDocumentHashExists(store, docHash, tenantId, scopeMetadata);
            if (alreadyExists) {
                Duration duration = Duration.ofNanos(System.nanoTime() - startNano);
                log.info("RAG Ingestion: 文档内容 SHA-256 哈希匹配，触发 SKIP 幂等策略跳过解析与切片 [docId={}, tenantId={}, hash={}]",
                        docId, tenantId, docHash);
                return IngestResult.skipped(docId, docName, docHash, tenantId, duration);
            }
        } else if (policy == DeduplicationPolicy.OVERWRITE) {
            // 覆盖写入：写入前按租户+作用域执行级联清理
            deleteDocument(store, docId, tenantId, scopeMetadata);
        }

        // 2. 格式嗅探与异构文档解析
        ParseOptions parseOptions = opts.getParseOptions() != null
                ? opts.getParseOptions()
                : ParseOptions.ofFilename(docName);
        ParsedDocument parsedDoc = this.parserManager.parse(new ByteArrayInputStream(bytes), parseOptions);
        String text = parsedDoc != null ? parsedDoc.getText() : null;

        if (!StringUtils.hasText(text)) {
            Duration duration = Duration.ofNanos(System.nanoTime() - startNano);
            log.warn("RAG Ingestion: 文档解析后纯文本内容为空 [docId={}, docName={}]", docId, docName);
            return IngestResult.success(docId, docName, docHash, tenantId, 0, Collections.emptyList(), duration, Map.of());
        }

        // 3. 规范化治理元数据注入
        Metadata baseMetadata = new Metadata();
        baseMetadata.put("doc_id", docId);
        baseMetadata.put("doc_name", docName);
        baseMetadata.put("doc_hash", docHash);
        if (StringUtils.hasText(tenantId)) {
            baseMetadata.put("tenant_id", tenantId);
        }
        baseMetadata.put("created_at", Instant.now().toString());

        String userId = UserContextHolder.getUserId();
        if (StringUtils.hasText(userId)) {
            baseMetadata.put("user_id", userId);
        }

        // 合并用户自定义业务元数据与作用域隔离字段
        if (opts.getCustomMetadata() != null && !opts.getCustomMetadata().isEmpty()) {
            opts.getCustomMetadata().forEach((k, v) -> {
                if (v != null) {
                    putSafeMetadata(baseMetadata, k, v);
                }
            });
        }
        if (scopeMetadata != null && !scopeMetadata.isEmpty()) {
            scopeMetadata.forEach((k, v) -> {
                if (StringUtils.hasText(k) && v != null) {
                    putSafeMetadata(baseMetadata, k.trim(), v);
                }
            });
        }

        // 合并解析器产出的文档属性
        if (parsedDoc != null && parsedDoc.getMetadata() != null) {
            parsedDoc.getMetadata().forEach((k, v) -> {
                if (v != null && !baseMetadata.toMap().containsKey(k)) {
                    putSafeMetadata(baseMetadata, k, v);
                }
            });
        }

        // 4. 智能分块切片
        DocumentSplitter splitter = resolveSplitter(opts);
        List<TextSegment> rawSegments = splitter.split(text, baseMetadata);

        if (rawSegments == null || rawSegments.isEmpty()) {
            Duration duration = Duration.ofNanos(System.nanoTime() - startNano);
            return IngestResult.success(docId, docName, docHash, tenantId, 0, Collections.emptyList(), duration, Map.of());
        }

        // 保底注入规范化分块元数据契约 (chunk_index, parent_id)
        List<TextSegment> segments = new ArrayList<>(rawSegments.size());
        for (int i = 0; i < rawSegments.size(); i++) {
            TextSegment seg = rawSegments.get(i);
            Metadata segMeta = seg.metadata() != null ? seg.metadata().copy() : new Metadata();
            if (!segMeta.toMap().containsKey("chunk_index")) {
                segMeta.put("chunk_index", i);
            }
            if (!segMeta.toMap().containsKey("parent_id")) {
                segMeta.put("parent_id", "");
            }
            segments.add(TextSegment.from(seg.text(), segMeta));
        }

        // 5. 批处理向量化计算并持久化至向量库，并同步增量更新 BM25 稀疏倒排索引
        List<String> segmentIds;
        if (StringUtils.hasText(opts.getEmbeddingModelName())) {
            segmentIds = this.embeddingTemplate.ingestAllWithModel(opts.getEmbeddingModelName().trim(), store, segments);
        } else {
            segmentIds = this.embeddingTemplate.ingestAll(store, segments);
        }
        syncAddBm25(segments);

        Duration duration = Duration.ofNanos(System.nanoTime() - startNano);
        log.info("RAG Ingestion: 成功完成文档摄取入库 [docId={}, docName={}, 切片数={}, 耗时={}ms]",
                docId, docName, segments.size(), duration.toMillis());

        return IngestResult.success(docId, docName, docHash, tenantId, segments.size(), segmentIds, duration, Map.of());
    }

    private boolean checkDocumentHashExists(EmbeddingStore<TextSegment> store,
                                            String docHash,
                                            String tenantId,
                                            Map<String, Object> scopeMetadata) {
        if (store == null || !StringUtils.hasText(docHash)) {
            return false;
        }
        try {
            int dim = 1536;
            try {
                dim = this.embeddingTemplate.dimension();
            } catch (Exception ignored) {
                // 无法探测维度时保底回退 1536
            }
            Embedding probe;
            try {
                probe = this.embeddingTemplate.embed("probe").content();
            } catch (Exception e) {
                probe = new Embedding(new float[dim]);
            }

            String normalizedHash = docHash.trim();
            Filter filter = buildScopedFilter("doc_hash", normalizedHash, tenantId, scopeMetadata);
            EmbeddingSearchRequest request = EmbeddingSearchRequest.builder()
                    .queryEmbedding(probe)
                    .filter(filter)
                    .maxResults(1)
                    .build();

            EmbeddingSearchResult<TextSegment> searchResult = store.search(request);
            if (searchResult != null && searchResult.matches() != null && !searchResult.matches().isEmpty()) {
                TextSegment matched = searchResult.matches().get(0).embedded();
                if (matched != null && matched.metadata() != null) {
                    String existingHash = matched.metadata().getString("doc_hash");
                    return normalizedHash.equals(existingHash)
                            && matchesTenantAndScopeMetadata(matched.metadata(), tenantId, scopeMetadata);
                }
            }
        } catch (Exception e) {
            log.warn("RAG Ingestion: 探测知识库文档现有哈希存在性异常，平滑降级执行摄取 [docHash={}, error={}]", docHash, e.getMessage());
        }
        return false;
    }

    /**
     * 根据 IngestOptions 动态解析切片器实例
     *
     * @param options 摄取治理选项
     * @return 生效的 DocumentSplitter 实例
     */
    public DocumentSplitter resolveSplitter(IngestOptions options) {
        if (options != null && options.getSplitter() != null) {
            return options.getSplitter();
        }
        if (options != null && (options.getSplitterType() != null || options.getChunkSize() != null)) {
            AtengAiRagProperties.SplitterType type = options.getSplitterType() != null
                    ? options.getSplitterType()
                    : AtengAiRagProperties.SplitterType.RECURSIVE;
            return switch (type) {
                case RECURSIVE -> {
                    int size = options.getChunkSize() != null ? options.getChunkSize() : RecursiveCharacterSplitter.DEFAULT_CHUNK_SIZE;
                    int overlap = options.getChunkOverlap() != null ? options.getChunkOverlap() : Math.min(RecursiveCharacterSplitter.DEFAULT_CHUNK_OVERLAP, Math.max(0, size / 10));
                    yield new RecursiveCharacterSplitter(size, overlap);
                }
                case TOKEN -> {
                    int size = options.getChunkSize() != null ? options.getChunkSize() : TokenCharacterSplitter.DEFAULT_MAX_TOKENS;
                    int overlap = options.getChunkOverlap() != null ? options.getChunkOverlap() : Math.min(TokenCharacterSplitter.DEFAULT_TOKEN_OVERLAP, Math.max(0, size / 10));
                    yield new TokenCharacterSplitter(size, overlap);
                }
                case PARENT_CHILD -> {
                    int childSize = options.getChunkSize() != null ? options.getChunkSize() : ParentChildSplitter.DEFAULT_CHILD_CHUNK_SIZE;
                    int childOverlap = options.getChunkOverlap() != null ? options.getChunkOverlap() : ParentChildSplitter.DEFAULT_CHILD_CHUNK_OVERLAP;
                    int parentSize = Math.max(childSize * 4, ParentChildSplitter.DEFAULT_PARENT_CHUNK_SIZE);
                    int parentOverlap = Math.max(childOverlap * 2, ParentChildSplitter.DEFAULT_PARENT_CHUNK_OVERLAP);
                    yield new ParentChildSplitter(parentSize, parentOverlap, childSize, childOverlap);
                }
                case TABLE -> {
                    int rows = options.getChunkSize() != null ? options.getChunkSize() : TableSplitter.DEFAULT_ROWS_PER_CHUNK;
                    int overlap = options.getChunkOverlap() != null ? options.getChunkOverlap() : TableSplitter.DEFAULT_ROW_OVERLAP;
                    yield new TableSplitter(rows, overlap);
                }
            };
        }
        return this.defaultSplitter;
    }

    private <T> CompletableFuture<T> supplyAsync(Supplier<T> supplier) {
        if (this.executor != null) {
            Supplier<T> wrapped = AsyncContext.wrapSupplier(supplier);
            return CompletableFuture.supplyAsync(wrapped, this.executor);
        }
        return AsyncUtil.supply(supplier);
    }

    public EmbeddingStore<TextSegment> resolveStore(IngestOptions options) {
        if (options != null && options.getEmbeddingStore() != null) {
            return options.getEmbeddingStore();
        }
        if (this.defaultStoreProvider != null) {
            EmbeddingStore<TextSegment> store = this.defaultStoreProvider.getIfAvailable();
            if (store != null) {
                return store;
            }
        }
        if (this.defaultStore != null) {
            return this.defaultStore;
        }
        return this.embeddingTemplate.resolveDefaultStore();
    }

    private static void putSafeMetadata(Metadata meta, String key, Object val) {
        if (val instanceof Integer i) {
            meta.put(key, i);
        } else if (val instanceof Long l) {
            meta.put(key, l);
        } else if (val instanceof Float f) {
            meta.put(key, f);
        } else if (val instanceof Double d) {
            meta.put(key, d);
        } else if (val instanceof UUID u) {
            meta.put(key, u);
        } else {
            meta.put(key, String.valueOf(val));
        }
    }

    private static String computeSha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 算法在当前运行环境中不可用", e);
        }
    }

    public DocumentParserManager getParserManager() {
        return parserManager;
    }

    public EmbeddingTemplate getEmbeddingTemplate() {
        return embeddingTemplate;
    }

    public DocumentSplitter getDefaultSplitter() {
        return defaultSplitter;
    }

    public Executor getExecutor() {
        return executor;
    }

    public Bm25KeywordRetriever getBm25Retriever() {
        return bm25Retriever;
    }

    public long getMaxDocumentBytes() {
        return maxDocumentBytes;
    }

    public void setMaxDocumentBytes(long maxDocumentBytes) {
        if (maxDocumentBytes <= 0) {
            throw new IllegalArgumentException("maxDocumentBytes 必须大于 0");
        }
        this.maxDocumentBytes = maxDocumentBytes;
    }

    private long resolveMaxDocumentBytes(IngestOptions options) {
        if (options != null && options.getMaxDocumentBytes() != null && options.getMaxDocumentBytes() > 0) {
            return options.getMaxDocumentBytes();
        }
        return this.maxDocumentBytes > 0
                ? this.maxDocumentBytes
                : AtengAiRagProperties.IngestionProperties.DEFAULT_MAX_DOCUMENT_BYTES;
    }

    private static byte[] readBoundedBytes(InputStream in, long maxBytes, String docName) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(8192);
        byte[] chunk = new byte[8192];
        long total = 0L;
        int n;
        while ((n = in.read(chunk)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw documentTooLargeException(docName, total, maxBytes);
            }
            buffer.write(chunk, 0, n);
        }
        return buffer.toByteArray();
    }

    private static AiException documentTooLargeException(String docName, long actualBytes, long maxBytes) {
        String safeName = StringUtils.hasText(docName) ? docName.trim() : "<unknown>";
        return new AiException(
                AiResultCode.AI_DOCUMENT_TOO_LARGE,
                String.format("摄取文档 [%s] 体积超出最大允许限制（当前至少 %d 字节 > 上限 %d 字节）",
                        safeName, actualBytes, maxBytes)
        );
    }

    private static String resolveEffectiveTenantId(String explicitTenantId) {
        if (StringUtils.hasText(explicitTenantId)) {
            return explicitTenantId.trim();
        }
        if (!TenantContextHolder.isIgnoreTenant() && StringUtils.hasText(TenantContextHolder.getTenantId())) {
            return TenantContextHolder.getTenantId().trim();
        }
        return null;
    }

    private static Filter buildScopedFilter(String primaryKey,
                                            String primaryValue,
                                            String tenantId,
                                            Map<String, Object> scopeMetadata) {
        Filter combined = MetadataFilterBuilder.metadataKey(primaryKey).isEqualTo(primaryValue);
        if (StringUtils.hasText(tenantId)) {
            combined = combined.and(MetadataFilterBuilder.metadataKey("tenant_id").isEqualTo(tenantId.trim()));
        }
        if (scopeMetadata != null && !scopeMetadata.isEmpty()) {
            for (Map.Entry<String, Object> entry : scopeMetadata.entrySet()) {
                if (StringUtils.hasText(entry.getKey()) && entry.getValue() != null) {
                    combined = combined.and(buildEqualityFilter(entry.getKey().trim(), entry.getValue()));
                }
            }
        }
        return combined;
    }

    private static Filter buildEqualityFilter(String key, Object value) {
        MetadataFilterBuilder builder = MetadataFilterBuilder.metadataKey(key);
        if (value instanceof Integer i) {
            return builder.isEqualTo(i);
        } else if (value instanceof Long l) {
            return builder.isEqualTo(l);
        } else if (value instanceof Float f) {
            return builder.isEqualTo(f);
        } else if (value instanceof Double d) {
            return builder.isEqualTo(d);
        } else if (value instanceof UUID u) {
            return builder.isEqualTo(u);
        }
        return builder.isEqualTo(String.valueOf(value));
    }

    private static boolean matchesTenantAndScopeMetadata(Metadata metadata,
                                                         String tenantId,
                                                         Map<String, Object> scopeMetadata) {
        if (metadata == null) {
            return !StringUtils.hasText(tenantId) && (scopeMetadata == null || scopeMetadata.isEmpty());
        }
        if (StringUtils.hasText(tenantId) && !tenantId.trim().equals(metadata.getString("tenant_id"))) {
            return false;
        }
        if (scopeMetadata != null && !scopeMetadata.isEmpty()) {
            Map<String, Object> map = metadata.toMap();
            for (Map.Entry<String, Object> entry : scopeMetadata.entrySet()) {
                if (StringUtils.hasText(entry.getKey()) && entry.getValue() != null) {
                    Object actual = map.get(entry.getKey().trim());
                    if (actual == null || !String.valueOf(entry.getValue()).equals(String.valueOf(actual))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static boolean matchesTenantAndScope(Map<String, String> metadataMap,
                                                 String tenantId,
                                                 Map<String, Object> scopeMetadata) {
        if (metadataMap == null) {
            return !StringUtils.hasText(tenantId) && (scopeMetadata == null || scopeMetadata.isEmpty());
        }
        if (StringUtils.hasText(tenantId) && !tenantId.trim().equals(metadataMap.get("tenant_id"))) {
            return false;
        }
        if (scopeMetadata != null && !scopeMetadata.isEmpty()) {
            for (Map.Entry<String, Object> entry : scopeMetadata.entrySet()) {
                if (StringUtils.hasText(entry.getKey()) && entry.getValue() != null) {
                    String actual = metadataMap.get(entry.getKey().trim());
                    if (actual == null || !String.valueOf(entry.getValue()).equals(actual)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private void syncAddBm25(List<TextSegment> segments) {
        if (this.bm25Retriever != null && segments != null && !segments.isEmpty()) {
            this.bm25Retriever.addSegments(segments);
        }
    }

    private void syncRemoveBm25(String docId, String tenantId, Map<String, Object> scopeMetadata) {
        if (this.bm25Retriever == null || !StringUtils.hasText(docId)) {
            return;
        }
        String normalizedDocId = docId.trim();
        boolean hasTenant = StringUtils.hasText(tenantId);
        boolean hasScope = scopeMetadata != null && !scopeMetadata.isEmpty();
        if (!hasTenant && !hasScope) {
            this.bm25Retriever.removeByDocId(normalizedDocId);
            return;
        }
        this.bm25Retriever.clearByFilter(meta -> meta != null
                && normalizedDocId.equals(meta.getString("doc_id"))
                && matchesTenantAndScopeMetadata(meta, tenantId, scopeMetadata));
    }
}
