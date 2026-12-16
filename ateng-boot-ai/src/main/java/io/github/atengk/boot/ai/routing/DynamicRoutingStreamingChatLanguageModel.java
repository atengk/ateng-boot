package io.github.atengk.boot.ai.routing;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.output.TokenUsage;
import io.github.atengk.boot.ai.cache.AiCacheLookupResult;
import io.github.atengk.boot.ai.cache.AiSemanticCache;
import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.guardrail.AiGuardrail;
import io.github.atengk.boot.ai.guardrail.GuardrailAction;
import io.github.atengk.boot.ai.guardrail.GuardrailResult;
import io.github.atengk.boot.ai.guardrail.StreamingGuardrailSession;
import io.github.atengk.boot.ai.observability.FallbackTokenEstimator;
import io.github.atengk.boot.ai.properties.AiModelConfig;
import io.github.atengk.boot.ai.properties.AtengAiProperties;
import io.github.atengk.boot.ai.quota.AiQuotaChecker;
import io.github.atengk.boot.ai.ratelimit.AiRateLimiter;
import io.github.atengk.boot.ai.registry.AiModelRegistry;
import io.github.atengk.boot.ai.streaming.ActiveStreamRegistry;
import io.github.atengk.boot.ai.streaming.SseTokenStreamBridge;
import io.github.atengk.boot.ai.streaming.StreamContextHolder;
import io.github.atengk.boot.ai.tenant.AiTenantModelResolver;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
    private final AiSemanticCache semanticCache;
    private final AtengAiProperties aiProperties;
    private final AiGuardrail preGuardrail;
    private final AiGuardrail postGuardrail;
    private final ActiveStreamRegistry activeStreamRegistry;

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName) {
        this(registry, configuredModelName, null, null, null, null, null, null, null, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName, AiTenantModelResolver tenantModelResolver) {
        this(registry, configuredModelName, tenantModelResolver, null, null, null, null, null, null, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName,
                                                   AiTenantModelResolver tenantModelResolver, AiQuotaChecker quotaChecker) {
        this(registry, configuredModelName, tenantModelResolver, quotaChecker, null, null, null, null, null, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName,
                                                   AiTenantModelResolver tenantModelResolver, AiQuotaChecker quotaChecker,
                                                   AiRateLimiter rateLimiter) {
        this(registry, configuredModelName, tenantModelResolver, quotaChecker, rateLimiter, null, null, null, null, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName,
                                                   AiTenantModelResolver tenantModelResolver, AiQuotaChecker quotaChecker,
                                                   AiRateLimiter rateLimiter, AiSemanticCache semanticCache,
                                                   AtengAiProperties aiProperties, AiGuardrail guardrail) {
        this(registry, configuredModelName, tenantModelResolver, quotaChecker, rateLimiter,
                semanticCache, aiProperties, guardrail, guardrail, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName,
                                                   AiTenantModelResolver tenantModelResolver, AiQuotaChecker quotaChecker,
                                                   AiRateLimiter rateLimiter, AiSemanticCache semanticCache,
                                                   AtengAiProperties aiProperties, AiGuardrail preGuardrail,
                                                   AiGuardrail postGuardrail) {
        this(registry, configuredModelName, tenantModelResolver, quotaChecker, rateLimiter,
                semanticCache, aiProperties, preGuardrail, postGuardrail, null);
    }

    public DynamicRoutingStreamingChatLanguageModel(AiModelRegistry registry, String configuredModelName,
                                                   AiTenantModelResolver tenantModelResolver, AiQuotaChecker quotaChecker,
                                                   AiRateLimiter rateLimiter, AiSemanticCache semanticCache,
                                                   AtengAiProperties aiProperties, AiGuardrail preGuardrail,
                                                   AiGuardrail postGuardrail, ActiveStreamRegistry activeStreamRegistry) {
        this.registry = Objects.requireNonNull(registry, "AiModelRegistry 不能为空");
        this.configuredModelName = StringUtils.hasText(configuredModelName) ? configuredModelName.trim() : "";
        this.tenantModelResolver = tenantModelResolver;
        this.quotaChecker = quotaChecker;
        this.rateLimiter = rateLimiter;
        this.semanticCache = semanticCache;
        this.aiProperties = aiProperties;
        this.preGuardrail = preGuardrail;
        this.postGuardrail = postGuardrail;
        this.activeStreamRegistry = activeStreamRegistry;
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
        executeWithRouting(messages, false, handler, (model, preprocessed, wrappedHandler) -> model.generate(preprocessed, wrappedHandler));
    }

    @Override
    public void generate(List<ChatMessage> messages, List<ToolSpecification> toolSpecifications, StreamingResponseHandler<AiMessage> handler) {
        boolean hasTools = toolSpecifications != null && !toolSpecifications.isEmpty();
        executeWithRouting(messages, hasTools, handler, (model, preprocessed, wrappedHandler) -> model.generate(preprocessed, toolSpecifications, wrappedHandler));
    }

    @Override
    public void generate(List<ChatMessage> messages, ToolSpecification toolSpecification, StreamingResponseHandler<AiMessage> handler) {
        executeWithRouting(messages, toolSpecification != null, handler, (model, preprocessed, wrappedHandler) -> model.generate(preprocessed, toolSpecification, wrappedHandler));
    }

    @FunctionalInterface
    private interface StreamingExecutor {
        void execute(StreamingChatLanguageModel model, List<ChatMessage> messages, StreamingResponseHandler<AiMessage> handler);
    }

    private void executeWithRouting(List<ChatMessage> messages,
                                    boolean hasTools,
                                    StreamingResponseHandler<AiMessage> handler,
                                    StreamingExecutor executor) {
        Objects.requireNonNull(handler, "StreamingResponseHandler 不能为空");
        SseTokenStreamBridge activeBridge = (handler instanceof SseTokenStreamBridge bridge)
                ? bridge
                : StreamContextHolder.getBridge();
        List<ChatMessage> preprocessed = preprocessMessages(messages);

        // 1. 前置内容安全护栏检查（过滤 SystemMessage 防止误伤系统 Prompt 规则）
        if (preGuardrail != null && preprocessed != null && !preprocessed.isEmpty()) {
            List<ChatMessage> userMessages = preprocessed.stream()
                    .filter(msg -> !(msg instanceof SystemMessage))
                    .toList();
            if (!userMessages.isEmpty()) {
                GuardrailResult preResult = preGuardrail.inspectMessages(userMessages);
                if (preResult.getAction() == GuardrailAction.BLOCK) {
                    throw new AiException(AiResultCode.AI_CONTENT_RISK_DETECTED, preResult.getReason());
                }
                if (preResult.getAction() == GuardrailAction.REPLACE) {
                    String safeText = preResult.getSafeContent() != null ? preResult.getSafeContent() : "";
                    if (activeBridge != null) {
                        activeBridge.onGuardrailReplaced(safeText, preResult.getReason());
                    } else {
                        if (StringUtils.hasLength(safeText)) {
                            handler.onNext(safeText);
                        }
                        handler.onComplete(Response.from(AiMessage.from(safeText)));
                    }
                    return;
                }
            }
        }

        String modelName = resolveModelName();
        AiModelConfig modelConfig = aiProperties != null ? aiProperties.resolveConfig(modelName) : null;

        // 2. 可选双级语义缓存短路检索（仅非工具链普通对话生效，命中后零配额模拟流式输出）
        if (semanticCache != null && !hasTools) {
            Optional<AiCacheLookupResult> cached = semanticCache.get(modelName, preprocessed, modelConfig, false, false);
            if (cached.isPresent()) {
                String cachedText = cached.get().getResponseText() != null ? cached.get().getResponseText() : "";
                if (StringUtils.hasLength(cachedText)) {
                    handler.onNext(cachedText);
                }
                handler.onComplete(Response.from(AiMessage.from(cachedText)));
                return;
            }
        }

        StreamingChatLanguageModel model = resolveModel(modelName);

        // 3. 用户+租户限流与三层配额守卫
        String tenantId = !TenantContextHolder.isIgnoreTenant() ? TenantContextHolder.getTenantId() : null;
        String normalizedTenantId = StringUtils.hasText(tenantId) ? tenantId.trim() : null;
        String userId = UserContextHolder.getUserId();
        boolean quotaActive = quotaChecker != null && (normalizedTenantId != null || StringUtils.hasText(userId));
        int promptTokens = (rateLimiter != null || quotaActive)
                ? FallbackTokenEstimator.estimatePromptTokens(preprocessed)
                : 0;
        AiRateLimiter.acquireCompat(rateLimiter, normalizedTenantId, userId, modelName, promptTokens);
        if (quotaActive) {
            AiQuotaChecker.checkQuotaCompat(quotaChecker, normalizedTenantId, userId, modelName, promptTokens);
        }

        String streamId = StreamContextHolder.getStreamId();
        if (streamId == null && handler instanceof SseTokenStreamBridge bridge) {
            streamId = bridge.getStreamId();
        }

        boolean needWrap = quotaActive || postGuardrail != null || (semanticCache != null && !hasTools);
        StreamingResponseHandler<AiMessage> wrappedHandler;
        if (needWrap) {
            RoutingStreamingGovernanceHandler governanceHandler = new RoutingStreamingGovernanceHandler(
                    handler,
                    activeBridge,
                    quotaActive ? quotaChecker : null,
                    normalizedTenantId,
                    userId,
                    modelName,
                    preprocessed,
                    postGuardrail,
                    semanticCache,
                    modelConfig,
                    hasTools,
                    streamId,
                    activeStreamRegistry
            );
            if (quotaActive && handler instanceof SseTokenStreamBridge bridge) {
                bridge.withOnCancel(governanceHandler::settleCancelled);
            }
            wrappedHandler = governanceHandler;
        } else {
            wrappedHandler = handler;
        }

        executor.execute(model, preprocessed, wrappedHandler);
    }

    private List<ChatMessage> preprocessMessages(List<ChatMessage> messages) {
        return DynamicRoutingSupport.preprocessMessages(messages);
    }

    /**
     * 协调流式后置内容安全护栏、精确配额/中断结算与双级语义缓存回写的一体化响应处理器
     */
    private static class RoutingStreamingGovernanceHandler implements StreamingResponseHandler<AiMessage> {

        private final StreamingResponseHandler<AiMessage> delegate;
        private final SseTokenStreamBridge sseBridge;
        private final AiQuotaChecker quotaChecker;
        private final String tenantId;
        private final String userId;
        private final String modelName;
        private final List<ChatMessage> messages;
        private final StreamingGuardrailSession guardrailSession;
        private final AiSemanticCache semanticCache;
        private final AiModelConfig modelConfig;
        private final boolean hasTools;
        private final String streamId;
        private final ActiveStreamRegistry activeStreamRegistry;
        private final StringBuilder outputBuffer = new StringBuilder();
        private final AtomicBoolean settled = new AtomicBoolean(false);

        RoutingStreamingGovernanceHandler(StreamingResponseHandler<AiMessage> delegate,
                                          SseTokenStreamBridge sseBridge,
                                          AiQuotaChecker quotaChecker,
                                          String tenantId,
                                          String userId,
                                          String modelName,
                                          List<ChatMessage> messages,
                                          AiGuardrail postGuardrail,
                                          AiSemanticCache semanticCache,
                                          AiModelConfig modelConfig,
                                          boolean hasTools,
                                          String streamId,
                                          ActiveStreamRegistry activeStreamRegistry) {
            this.delegate = delegate;
            this.sseBridge = sseBridge;
            this.quotaChecker = quotaChecker;
            this.tenantId = tenantId;
            this.userId = userId;
            this.modelName = modelName;
            this.messages = messages;
            this.guardrailSession = postGuardrail != null ? new StreamingGuardrailSession(postGuardrail) : null;
            this.semanticCache = semanticCache;
            this.modelConfig = modelConfig;
            this.hasTools = hasTools;
            this.streamId = streamId;
            this.activeStreamRegistry = activeStreamRegistry;
        }

        @Override
        public void onNext(String token) {
            if (guardrailSession != null) {
                if (guardrailSession.isTerminated()) {
                    return;
                }
                StreamingGuardrailSession.Decision decision = guardrailSession.evaluateNext(token, this::cancelStreamPhysically);
                if (handleGuardrailViolation(decision, null)) {
                    return;
                }
            }
            if (token != null) {
                outputBuffer.append(token);
            }
            delegate.onNext(token);
        }

        @Override
        public void onComplete(Response<AiMessage> response) {
            if (guardrailSession != null) {
                if (guardrailSession.isTerminated()) {
                    return;
                }
                StreamingGuardrailSession.Decision decision = guardrailSession.evaluateComplete(this::cancelStreamPhysically);
                if (handleGuardrailViolation(decision, response)) {
                    return;
                }
            }

            settleQuota(response, false);

            if (semanticCache != null && !hasTools && response != null && response.content() != null
                    && !response.content().hasToolExecutionRequests()) {
                String finalText = response.content().text() != null
                        ? response.content().text()
                        : outputBuffer.toString();
                if (StringUtils.hasText(finalText)) {
                    semanticCache.put(modelName, messages, finalText, modelConfig, false, false);
                }
            }

            delegate.onComplete(response);
        }

        @Override
        public void onError(Throwable error) {
            if (guardrailSession != null && guardrailSession.isTerminated()) {
                return;
            }
            settleCancelled();
            delegate.onError(error);
        }

        void settleCancelled() {
            settleQuota(null, true);
        }

        private boolean handleGuardrailViolation(StreamingGuardrailSession.Decision decision, Response<AiMessage> response) {
            if (decision == null || decision.status() == StreamingGuardrailSession.DecisionStatus.ALLOW) {
                return false;
            }
            if (decision.status() == StreamingGuardrailSession.DecisionStatus.TERMINATED) {
                return true;
            }
            if (decision.status() == StreamingGuardrailSession.DecisionStatus.BLOCK) {
                settleCancelled();
                delegate.onError(new AiException(AiResultCode.AI_CONTENT_RISK_DETECTED, decision.reason()));
                return true;
            }
            if (decision.status() == StreamingGuardrailSession.DecisionStatus.REPLACE) {
                settleQuota(response, false);
                String safeText = decision.safeContent() != null ? decision.safeContent() : "";
                if (sseBridge != null) {
                    sseBridge.onGuardrailReplaced(safeText, decision.reason());
                } else {
                    if (StringUtils.hasLength(safeText)) {
                        delegate.onNext(safeText);
                    }
                    delegate.onComplete(Response.from(AiMessage.from(safeText)));
                }
                return true;
            }
            return false;
        }

        private void cancelStreamPhysically() {
            if (activeStreamRegistry != null && StringUtils.hasText(streamId)) {
                activeStreamRegistry.cancel(streamId);
            }
        }

        private void settleQuota(Response<AiMessage> response, boolean cancelled) {
            if (quotaChecker == null || !settled.compareAndSet(false, true)) {
                return;
            }
            try {
                String promptText = FallbackTokenEstimator.extractPromptText(messages);
                String replyText = (!cancelled && response != null && response.content() != null && response.content().text() != null)
                        ? response.content().text()
                        : outputBuffer.toString();
                TokenUsage fallback = FallbackTokenEstimator.estimate(promptText, replyText);
                TokenUsage usage = (!cancelled && response != null) ? response.tokenUsage() : null;
                int inTokens = (usage != null && usage.inputTokenCount() != null) ? usage.inputTokenCount()
                        : (fallback.inputTokenCount() != null ? fallback.inputTokenCount() : 0);
                int outTokens = (usage != null && usage.outputTokenCount() != null) ? usage.outputTokenCount()
                        : (fallback.outputTokenCount() != null ? fallback.outputTokenCount() : 0);
                int totalTokens = (usage != null && usage.totalTokenCount() != null && usage.totalTokenCount() > 0)
                        ? usage.totalTokenCount()
                        : (inTokens + outTokens);
                AiQuotaChecker.recordUsageCompat(quotaChecker, tenantId, userId, modelName,
                        inTokens, outTokens, totalTokens, cancelled);
            } catch (Throwable t) {
                log.warn("流式动态路由记录配额消耗失败: {}", t.getMessage());
            }
        }
    }
}
