package io.github.atengk.boot.ai.routing;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;
import io.github.atengk.boot.ai.observability.FallbackTokenEstimator;
import io.github.atengk.boot.ai.quota.AiQuotaChecker;
import io.github.atengk.boot.ai.ratelimit.AiRateLimiter;
import io.github.atengk.boot.ai.registry.AiModelRegistry;
import io.github.atengk.boot.ai.tenant.AiTenantModelResolver;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 动态路由与多模型切源流式聊天模型代理
 * 贯通运行时流式模型路由优先级：AiContextHolder 线程级切源 > AiTenantModelResolver (多租户动态切源) > @AiAgent(model) 接口静态配置 > 默认主配置模型
 * 同时内置配额风控守卫、提示词复合入参替换与 Token 消耗自动统计流水线。
 *
 * @author Ateng
 * @since 2026-11-04
 */
public class DynamicRoutingStreamingChatLanguageModel implements StreamingChatLanguageModel {

    private static final Logger log = LoggerFactory.getLogger(DynamicRoutingStreamingChatLanguageModel.class);

    private final AiModelRegistry registry;
    private final String configuredModelName;
    private final AiTenantModelResolver tenantModelResolver;
    private final AiQuotaChecker quotaChecker;
    private final AiRateLimiter rateLimiter;

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName) {
        this(registry, configuredModelName, null, null, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName, AiTenantModelResolver tenantModelResolver) {
        this(registry, configuredModelName, tenantModelResolver, null, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName,
                                                   AiTenantModelResolver tenantModelResolver, AiQuotaChecker quotaChecker) {
        this(registry, configuredModelName, tenantModelResolver, quotaChecker, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName,
                                                   AiTenantModelResolver tenantModelResolver, AiQuotaChecker quotaChecker,
                                                   AiRateLimiter rateLimiter) {
        this.registry = Objects.requireNonNull(registry, "AiModelRegistry 不能为空");
        this.configuredModelName = StringUtils.hasText(configuredModelName) ? configuredModelName.trim() : "";
        this.tenantModelResolver = tenantModelResolver;
        this.quotaChecker = quotaChecker;
        this.rateLimiter = rateLimiter;
    }

    /**
     * 动态推导当前应生效的目标大模型名称
     * 优先级：AiContextHolder (线程级) > AiTenantModelResolver (多租户动态切源) > configuredModelName (@AiAgent 静态配置) > 默认模型
     *
     * @return 生效的目标模型名称
     */
    public String resolveModelName() {
        return DynamicRoutingSupport.resolveModelName(configuredModelName, tenantModelResolver);
    }

    /**
     * 动态推导当前应生效的底层流式大模型实例
     *
     * @return 生效的 StreamingChatLanguageModel
     */
    public StreamingChatLanguageModel resolveModel() {
        return resolveModel(resolveModelName());
    }

    /**
     * 根据指定模型名称获取生效的 StreamingChatLanguageModel
     *
     * @param modelName 目标模型名称
     * @return 生效的 StreamingChatLanguageModel
     */
    public StreamingChatLanguageModel resolveModel(String modelName) {
        if (StringUtils.hasText(modelName)) {
            return registry.getStreamingChatModel(modelName);
        }
        return registry.getStreamingChatModel(AiModelRegistry.DEFAULT_MODEL_NAME);
    }

    @Override
    public void generate(List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler) {
        executeWithRouting(messages, handler, (model, preprocessed, wrappedHandler) -> model.generate(preprocessed, wrappedHandler));
    }

    @Override
    public void generate(List<ChatMessage> messages, List<ToolSpecification> toolSpecifications, StreamingResponseHandler<AiMessage> handler) {
        executeWithRouting(messages, handler, (model, preprocessed, wrappedHandler) -> model.generate(preprocessed, toolSpecifications, wrappedHandler));
    }

    @Override
    public void generate(List<ChatMessage> messages, ToolSpecification toolSpecification, StreamingResponseHandler<AiMessage> handler) {
        executeWithRouting(messages, handler, (model, preprocessed, wrappedHandler) -> model.generate(preprocessed, toolSpecification, wrappedHandler));
    }

    @FunctionalInterface
    private interface StreamingExecutor {
        void execute(StreamingChatLanguageModel model, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler);
    }

    private void executeWithRouting(List<ChatMessage> messages,
                                    StreamingResponseHandler<AiMessage> handler,
                                    StreamingExecutor executor) {
        Objects.requireNonNull(handler, "StreamingResponseHandler 不能为空");
        List<ChatMessage> preprocessed = preprocessMessages(messages);
        String modelName = resolveModelName();
        StreamingChatLanguageModel model = resolveModel(modelName);

        String tenantId = !TenantContextHolder.isIgnoreTenant() ? TenantContextHolder.getTenantId() : null;
        String normalizedTenantId = StringUtils.hasText(tenantId) ? tenantId.trim() : null;
        String userId = UserContextHolder.getUserId();
        boolean quotaActive = quotaChecker != null && (normalizedTenantId != null || StringUtils.hasText(userId));
        int promptTokens = (rateLimiter != null || quotaActive)
                ? FallbackTokenEstimator.estimatePromptTokens(preprocessed)
                : 0;
        if (rateLimiter != null) {
            rateLimiter.acquire(normalizedTenantId, userId, modelName, promptTokens);
        }
        if (quotaActive) {
            quotaChecker.checkQuota(normalizedTenantId, userId, modelName, promptTokens);
        }

        StreamingResponseHandler<AiMessage> wrappedHandler = quotaActive
                ? new RoutingStreamingQuotaTrackingHandler(handler, quotaChecker, normalizedTenantId, userId, modelName, preprocessed)
                : handler;

        executor.execute(model, preprocessed, wrappedHandler);
    }

    private List<ChatMessage> preprocessMessages(List<ChatMessage> messages) {
        return DynamicRoutingSupport.preprocessMessages(messages);
    }

    private static class RoutingStreamingQuotaTrackingHandler implements StreamingResponseHandler<AiMessage> {

        private final StreamingResponseHandler<AiMessage> delegate;
        private final AiQuotaChecker quotaChecker;
        private final String tenantId;
        private final String userId;
        private final String modelName;
        private final List<ChatMessage> messages;
        private final StringBuilder outputBuffer = new StringBuilder();
        private final AtomicBoolean settled = new AtomicBoolean(false);

        RoutingStreamingQuotaTrackingHandler(StreamingResponseHandler<AiMessage> delegate,
                                            AiQuotaChecker quotaChecker,
                                            String tenantId,
                                            String userId,
                                            String modelName,
                                            List<ChatMessage> messages) {
            this.delegate = delegate;
            this.quotaChecker = quotaChecker;
            this.tenantId = tenantId;
            this.userId = userId;
            this.modelName = modelName;
            this.messages = messages;
        }

        @Override
        public void onNext(String token) {
            if (token != null) {
                outputBuffer.append(token);
            }
            delegate.onNext(token);
        }

        @Override
        public void onComplete(Response<AiMessage> response) {
            if (settled.compareAndSet(false, true)) {
                try {
                    String promptText = FallbackTokenEstimator.extractPromptText(messages);
                    String replyText = (response != null && response.content() != null && response.content().text() != null)
                            ? response.content().text()
                            : outputBuffer.toString();
                    TokenUsage fallback = FallbackTokenEstimator.estimate(promptText, replyText);
                    TokenUsage usage = response != null ? response.tokenUsage() : null;
                    int inTokens = (usage != null && usage.inputTokenCount() != null) ? usage.inputTokenCount()
                            : (fallback.inputTokenCount() != null ? fallback.inputTokenCount() : 0);
                    int outTokens = (usage != null && usage.outputTokenCount() != null) ? usage.outputTokenCount()
                            : (fallback.outputTokenCount() != null ? fallback.outputTokenCount() : 0);
                    int totalTokens = (usage != null && usage.totalTokenCount() != null && usage.totalTokenCount() > 0)
                            ? usage.totalTokenCount()
                            : (inTokens + outTokens);
                    quotaChecker.recordUsage(tenantId, userId, modelName, inTokens, outTokens, totalTokens, false);
                } catch (Throwable t) {
                    log.warn("流式智能体调用完成后记录配额消耗失败: {}", t.getMessage());
                }
            }
            delegate.onComplete(response);
        }

        @Override
        public void onError(Throwable error) {
            if (settled.compareAndSet(false, true)) {
                try {
                    String promptText = FallbackTokenEstimator.extractPromptText(messages);
                    TokenUsage fallback = FallbackTokenEstimator.estimate(promptText, outputBuffer.toString());
                    int inTokens = fallback.inputTokenCount() != null ? fallback.inputTokenCount() : 0;
                    int outTokens = fallback.outputTokenCount() != null ? fallback.outputTokenCount() : 0;
                    quotaChecker.recordUsage(tenantId, userId, modelName, inTokens, outTokens, inTokens + outTokens, true);
                } catch (Throwable t) {
                    log.warn("流式智能体中断后记录配额结算失败: {}", t.getMessage());
                }
            }
            delegate.onError(error);
        }
    }
}
