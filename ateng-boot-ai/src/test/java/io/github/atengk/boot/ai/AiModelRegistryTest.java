package io.github.atengk.boot.ai;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import io.github.atengk.boot.ai.context.AiContextHolder;
import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.registry.AiModelRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AI 模型注册中心单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class AiModelRegistryTest {

    private AiModelRegistry registry;
    private ChatLanguageModel defaultChat;
    private StreamingChatLanguageModel defaultStream;
    private ChatLanguageModel deepseekChat;
    private StreamingChatLanguageModel deepseekStream;

    @BeforeEach
    void setUp() {
        registry = new AiModelRegistry();
        defaultChat = Mockito.mock(ChatLanguageModel.class);
        defaultStream = Mockito.mock(StreamingChatLanguageModel.class);
        deepseekChat = Mockito.mock(ChatLanguageModel.class);
        deepseekStream = Mockito.mock(StreamingChatLanguageModel.class);
    }

    @AfterEach
    void tearDown() {
        AiContextHolder.clearAll();
    }

    @Test
    @DisplayName("验证默认模型注册与别名别用")
    void testRegisterDefaultWithAlias() {
        registry.registerDefault(defaultChat, defaultStream, "gpt-4o");

        assertThat(registry.hasModels()).isTrue();
        assertThat(registry.hasChatModel(AiModelRegistry.DEFAULT_MODEL_NAME)).isTrue();
        assertThat(registry.hasChatModel("gpt-4o")).isTrue();

        assertThat(registry.getChatModel()).isSameAs(defaultChat);
        assertThat(registry.getChatModel("gpt-4o")).isSameAs(defaultChat);
        assertThat(registry.getStreamingChatModel()).isSameAs(defaultStream);
        assertThat(registry.getStreamingChatModel("gpt-4o")).isSameAs(defaultStream);
    }

    @Test
    @DisplayName("验证多命名模型注册与独立查找")
    void testRegisterNamedModel() {
        registry.registerDefault(defaultChat, defaultStream, "gpt-4o");
        registry.register("deepseek-r1", deepseekChat, deepseekStream);

        assertThat(registry.hasChatModel("deepseek-r1")).isTrue();
        assertThat(registry.hasStreamingChatModel("deepseek-r1")).isTrue();

        assertThat(registry.getChatModel("deepseek-r1")).isSameAs(deepseekChat);
        assertThat(registry.getStreamingChatModel("deepseek-r1")).isSameAs(deepseekStream);
        assertThat(registry.getModelNames()).containsExactlyInAnyOrder(AiModelRegistry.DEFAULT_MODEL_NAME, "gpt-4o", "deepseek-r1");
    }

    @Test
    @DisplayName("验证基于 AiContextHolder 的线程级动态切源路由")
    void testDynamicRoutingViaContextHolder() {
        registry.registerDefault(defaultChat, defaultStream, "gpt-4o");
        registry.register("deepseek-r1", deepseekChat, deepseekStream);

        // 默认无上下文，应路由至 default
        assertThat(registry.getChatModel()).isSameAs(defaultChat);
        assertThat(registry.getStreamingChatModel()).isSameAs(defaultStream);

        // 使用上下文切换为 deepseek-r1
        try (AiContextHolder.AiModelScope ignored = AiContextHolder.useModel("deepseek-r1")) {
            assertThat(registry.getChatModel()).isSameAs(deepseekChat);
            assertThat(registry.getStreamingChatModel()).isSameAs(deepseekStream);
        }

        // 退出后自动回滚为 default
        assertThat(registry.getChatModel()).isSameAs(defaultChat);
        assertThat(registry.getStreamingChatModel()).isSameAs(defaultStream);
    }

    @Test
    @DisplayName("对抗性测试：上下文切源为不存在模型时应 Fail-Fast 抛出 AI_MODEL_NOT_FOUND 而非静默降级")
    void testContextRoutingNotFoundThrowsFailFast() {
        registry.registerDefault(defaultChat, defaultStream, "gpt-4o");

        try (AiContextHolder.AiModelScope ignored = AiContextHolder.useModel("non-existent-model")) {
            assertThatThrownBy(() -> registry.getChatModel())
                    .isInstanceOf(AiException.class)
                    .satisfies(e -> assertThat(((AiException) e).getResultCode()).isEqualTo(AiResultCode.AI_MODEL_NOT_FOUND));

            assertThatThrownBy(() -> registry.getStreamingChatModel())
                    .isInstanceOf(AiException.class)
                    .satisfies(e -> assertThat(((AiException) e).getResultCode()).isEqualTo(AiResultCode.AI_MODEL_NOT_FOUND));
        }
    }

    @Test
    @DisplayName("验证对称语义完备性：getModelNames 应同时涵盖仅流式或仅同步注册的模型")
    void testGetModelNamesSymmetricCompleteness() {
        registry.registerChatModel("chat-only", defaultChat);
        registry.registerStreamingChatModel("stream-only", defaultStream);

        assertThat(registry.getModelNames()).containsExactlyInAnyOrder("chat-only", "stream-only");
    }

    @Test
    @DisplayName("对抗性测试：查找不存在的模型时抛出 AI_MODEL_NOT_FOUND")
    void testNotFoundThrowsException() {
        assertThatThrownBy(() -> registry.getChatModel("non-existent"))
                .isInstanceOf(AiException.class)
                .satisfies(e -> assertThat(((AiException) e).getResultCode()).isEqualTo(AiResultCode.AI_MODEL_NOT_FOUND));

        assertThatThrownBy(() -> registry.getStreamingChatModel("non-existent"))
                .isInstanceOf(AiException.class)
                .satisfies(e -> assertThat(((AiException) e).getResultCode()).isEqualTo(AiResultCode.AI_MODEL_NOT_FOUND));
    }

    @Test
    @DisplayName("对抗性测试：注册或查询时传入空或空白名称防卫")
    void testBlankNameThrows() {
        assertThatThrownBy(() -> registry.register("   ", defaultChat, defaultStream))
                .isInstanceOf(AiException.class)
                .satisfies(e -> assertThat(((AiException) e).getResultCode()).isEqualTo(AiResultCode.AI_CONFIG_ERROR));

        assertThatThrownBy(() -> registry.getChatModel(null))
                .isInstanceOf(AiException.class)
                .satisfies(e -> assertThat(((AiException) e).getResultCode()).isEqualTo(AiResultCode.AI_MODEL_NOT_FOUND));
    }

    @Test
    @DisplayName("验证模型移除与清空机制")
    void testRemoveAndClear() {
        registry.register("deepseek", deepseekChat, deepseekStream);
        assertThat(registry.hasChatModel("deepseek")).isTrue();

        registry.remove("deepseek");
        assertThat(registry.hasChatModel("deepseek")).isFalse();

        registry.registerDefault(defaultChat, defaultStream, "gpt-4o");
        assertThat(registry.hasModels()).isTrue();

        registry.clear();
        assertThat(registry.hasModels()).isFalse();
    }

    @Test
    @DisplayName("AiModelProvider 懒加载与多线程并发防穿透仅构建一次")
    void testLazyLoadingAndConcurrentSingleBuild() throws Exception {
        java.util.concurrent.atomic.AtomicInteger loadCount = new java.util.concurrent.atomic.AtomicInteger(0);
        io.github.atengk.boot.ai.registry.AiModelProvider provider = new io.github.atengk.boot.ai.registry.AiModelProvider() {
            @Override
            public io.github.atengk.boot.ai.properties.AiModelConfig loadConfig(String name) {
                if (!"tenant-qwen".equals(name)) {
                    return null;
                }
                loadCount.incrementAndGet();
                io.github.atengk.boot.ai.properties.AiModelConfig cfg = new io.github.atengk.boot.ai.properties.AiModelConfig();
                cfg.setBaseUrl("https://api.openai.com/v1");
                cfg.setApiKey("lazy-key");
                cfg.setModelName("qwen-plus");
                return cfg;
            }
        };

        AiModelRegistry lazyRegistry = new AiModelRegistry(
                0,
                null,
                java.util.List.of(provider),
                java.util.Collections.emptyList(),
                null
        );

        int threads = 8;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch startGate = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<ChatLanguageModel>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                startGate.await();
                return lazyRegistry.getChatModel("tenant-qwen");
            }));
        }
        startGate.countDown();
        ChatLanguageModel first = futures.get(0).get();
        for (var f : futures) {
            assertThat(f.get()).isSameAs(first);
        }
        pool.shutdown();

        assertThat(loadCount.get()).isEqualTo(1);
        assertThat(lazyRegistry.hasStreamingChatModel("tenant-qwen")).isTrue();
        lazyRegistry.destroy();
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(first)
                .dispatcher().executorService().isShutdown()).isTrue();
    }

    @Test
    @DisplayName("有界 LRU 与 TTL 淘汰豁免默认静态模型并在逐出、覆盖与注销时关闭旧 OkHttpClient")
    void testBoundedEvictionTtlAndClientCleanup() {
        java.util.concurrent.atomic.AtomicLong nowMs = new java.util.concurrent.atomic.AtomicLong(1_000_000L);
        java.time.Clock mutableClock = new java.time.Clock() {
            @Override public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            @Override public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public long millis() { return nowMs.get(); }
            @Override public java.time.Instant instant() { return java.time.Instant.ofEpochMilli(nowMs.get()); }
        };

        AiModelRegistry boundedRegistry = new AiModelRegistry(
                2,
                java.time.Duration.ofMinutes(10),
                java.util.Collections.emptyList(),
                java.util.Collections.emptyList(),
                null,
                io.github.atengk.boot.ai.factory.OpenAiModelFactory::closeModel,
                mutableClock
        );

        io.github.atengk.boot.ai.properties.AiModelConfig cfg = new io.github.atengk.boot.ai.properties.AiModelConfig();
        cfg.setBaseUrl("https://api.openai.com/v1");
        cfg.setApiKey("test-key");
        cfg.setModelName("gpt-4o");

        var staticChat = io.github.atengk.boot.ai.factory.OpenAiModelFactory.createChatModel(cfg);
        var m1 = io.github.atengk.boot.ai.factory.OpenAiModelFactory.createChatModel(cfg);
        var m2 = io.github.atengk.boot.ai.factory.OpenAiModelFactory.createChatModel(cfg);
        var m3 = io.github.atengk.boot.ai.factory.OpenAiModelFactory.createChatModel(cfg);
        var m3Replacement = io.github.atengk.boot.ai.factory.OpenAiModelFactory.createChatModel(cfg);

        boundedRegistry.registerDefault(staticChat, null, "gpt-4o");
        boundedRegistry.register("dyn-1", m1, null);
        boundedRegistry.register("dyn-2", m2, null);
        // 访问 dyn-1 刷新 LRU 次序，随后插入 dyn-3 应逐出最久未用的 dyn-2
        assertThat(boundedRegistry.getChatModel("dyn-1")).isSameAs(m1);
        boundedRegistry.register("dyn-3", m3, null);

        assertThat(boundedRegistry.hasChatModel("default")).isTrue();
        assertThat(boundedRegistry.hasChatModel("gpt-4o")).isTrue();
        assertThat(boundedRegistry.hasChatModel("dyn-1")).isTrue();
        assertThat(boundedRegistry.hasChatModel("dyn-2")).isFalse();
        assertThat(boundedRegistry.hasChatModel("dyn-3")).isTrue();
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(m2)
                .dispatcher().executorService().isShutdown()).isTrue();
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(staticChat)
                .dispatcher().executorService().isShutdown()).isFalse();

        // 覆盖 dyn-3 应回收旧 m3
        boundedRegistry.register("dyn-3", m3Replacement, null);
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(m3)
                .dispatcher().executorService().isShutdown()).isTrue();

        // 推进时钟超出 TTL：动态模型被清理关闭，静态 default/gpt-4o 豁免淘汰
        nowMs.addAndGet(java.time.Duration.ofMinutes(11).toMillis());
        int evicted = boundedRegistry.evictExpired();
        assertThat(evicted).isEqualTo(2);
        assertThat(boundedRegistry.hasChatModel("default")).isTrue();
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(m1)
                .dispatcher().executorService().isShutdown()).isTrue();
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(m3Replacement)
                .dispatcher().executorService().isShutdown()).isTrue();
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(staticChat)
                .dispatcher().executorService().isShutdown()).isFalse();

        // 注销别名 gpt-4o 不应关闭仍被 default 持有的 staticChat
        boundedRegistry.unregister("gpt-4o");
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(staticChat)
                .dispatcher().executorService().isShutdown()).isFalse();

        boundedRegistry.destroy();
        assertThat(io.github.atengk.boot.ai.factory.OpenAiModelFactory.extractOkHttpClient(staticChat)
                .dispatcher().executorService().isShutdown()).isTrue();
    }
}
