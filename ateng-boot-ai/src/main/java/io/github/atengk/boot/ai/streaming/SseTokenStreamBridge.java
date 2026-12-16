package io.github.atengk.boot.ai.streaming;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.StreamingResponseHandler;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.tool.ToolExecution;
import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiExceptionTranslator;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.guardrail.AiGuardrail;
import io.github.atengk.boot.ai.guardrail.StreamingGuardrailSession;
import io.github.atengk.boot.ai.properties.AtengAiStreamingProperties;
import io.github.atengk.boot.ai.rag.citation.Citation;
import io.github.atengk.boot.ai.rag.citation.CitationExtractor;
import io.github.atengk.boot.ai.streaming.event.AgentStreamEvent;
import io.github.atengk.boot.ai.streaming.event.AgentStreamEventType;
import io.github.atengk.boot.ai.streaming.event.AgentStreamListener;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Spring MVC SseEmitter 与 LangChain4j 流式响应桥接器
 * <p>
 * 支持多通道推流（reasoning/agent_thought 思考链、text 正文打字机、tool_call 工具调用、tool_result 工具结果、rag_retrieved 知识切片、citation 证据溯源与 done 结束信号）。
 * 同时挂载 {@link AgentStreamListener} SPI，支持全链路四维上下文透传与物理网络连接安全取消治理。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
public class SseTokenStreamBridge implements StreamingResponseHandler<AiMessage> {

    private static final Logger log = LoggerFactory.getLogger(SseTokenStreamBridge.class);

    public static final String HEADER_ANTI_BUFFERING = "X-Accel-Buffering";
    public static final String HEADER_ANTI_BUFFERING_NO = "no";
    public static final String HEADER_CACHE_CONTROL_NO_BUFFER = "no-cache, no-transform";
    public static final long DEFAULT_EMITTER_TIMEOUT_MILLIS = 300_000L;

    private final SseEmitter emitter;
    private final String streamId;
    private final ActiveStreamRegistry streamRegistry;
    private final ReasonerTokenExtractor extractor;
    private final AtomicBoolean completed = new AtomicBoolean(false);
    private final AtomicBoolean normalCompleted = new AtomicBoolean(false);
    private final AtomicBoolean guardrailTerminated = new AtomicBoolean(false);
    private final AtomicBoolean cancelNotified = new AtomicBoolean(false);
    private final AsyncContext.ContextSnapshot contextSnapshot;
    private final StringBuilder textAccumulator = new StringBuilder();
    private final List<AgentStreamListener> listeners = new CopyOnWriteArrayList<>();
    private final ReentrantLock sendLock = new ReentrantLock();
    private volatile StreamingGuardrailSession guardrailSession;
    private volatile Runnable onCancelCallback;
    private List<TextSegment> citationCandidates;
    private Function<String, List<Citation>> citationExtractor;

    public SseTokenStreamBridge(SseEmitter emitter) {
        this(emitter, null, null);
    }

    /**
     * 创建支持自动注入防反向代理缓冲 HTTP 响应头的 SseEmitter 实例（默认超时 5 分钟）
     *
     * @return SseEmitter 实例
     */
    public static SseEmitter createEmitter() {
        return createEmitter(DEFAULT_EMITTER_TIMEOUT_MILLIS, new AtengAiStreamingProperties());
    }

    /**
     * 创建支持自动注入防反向代理缓冲 HTTP 响应头的 SseEmitter 实例
     *
     * @param timeout 超时时长
     * @return SseEmitter 实例
     */
    public static SseEmitter createEmitter(Duration timeout) {
        AtengAiStreamingProperties props = new AtengAiStreamingProperties();
        if (timeout != null) {
            props.setDefaultTimeout(timeout);
        }
        return createEmitter(props);
    }

    /**
     * 创建支持自动注入防反向代理缓冲 HTTP 响应头的 SseEmitter 实例
     *
     * @param timeoutMillis 超时毫秒数
     * @return SseEmitter 实例
     */
    public static SseEmitter createEmitter(long timeoutMillis) {
        return createEmitter(timeoutMillis, new AtengAiStreamingProperties());
    }

    /**
     * 基于流式配置属性创建可选自动注入防缓冲响应头的 SseEmitter 实例
     *
     * @param streamingProperties 流式配置属性（为 null 时按默认启用防缓冲构建）
     * @return SseEmitter 实例
     */
    public static SseEmitter createEmitter(AtengAiStreamingProperties streamingProperties) {
        AtengAiStreamingProperties effective = streamingProperties != null ? streamingProperties : new AtengAiStreamingProperties();
        long timeoutMillis = effective.getDefaultTimeout() != null && effective.getDefaultTimeout().toMillis() > 0
                ? effective.getDefaultTimeout().toMillis()
                : DEFAULT_EMITTER_TIMEOUT_MILLIS;
        return createEmitter(timeoutMillis, effective);
    }

    /**
     * 基于指定超时与流式配置属性创建可选自动注入防缓冲响应头的 SseEmitter 实例
     *
     * @param timeoutMillis       超时毫秒数
     * @param streamingProperties 流式配置属性
     * @return SseEmitter 实例
     */
    public static SseEmitter createEmitter(long timeoutMillis, AtengAiStreamingProperties streamingProperties) {
        AtengAiStreamingProperties effective = streamingProperties != null ? streamingProperties : new AtengAiStreamingProperties();
        return new AntiBufferingSseEmitter(timeoutMillis > 0 ? timeoutMillis : DEFAULT_EMITTER_TIMEOUT_MILLIS, effective);
    }

    /**
     * 将 SseEmitter 包装为附带防缓冲 SSE 响应头的 ResponseEntity
     *
     * @param emitter 目标 SseEmitter 实例
     * @return ResponseEntity 包装对象
     */
    public static ResponseEntity<SseEmitter> toResponseEntity(SseEmitter emitter) {
        return toResponseEntity(emitter, new AtengAiStreamingProperties());
    }

    /**
     * 基于配置属性将 SseEmitter 包装为附带防缓冲 SSE 响应头的 ResponseEntity
     *
     * @param emitter             目标 SseEmitter 实例
     * @param streamingProperties 流式配置属性
     * @return ResponseEntity 包装对象
     */
    public static ResponseEntity<SseEmitter> toResponseEntity(SseEmitter emitter,
                                                            AtengAiStreamingProperties streamingProperties) {
        Objects.requireNonNull(emitter, "SseEmitter 不能为空");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_EVENT_STREAM);
        applyAntiBufferingHeaders(headers, streamingProperties);
        return ResponseEntity.ok().headers(headers).body(emitter);
    }

    /**
     * 向 Spring ServerHttpResponse 注入防反向代理缓冲与禁缓存头（默认启用）
     *
     * @param response            HTTP 响应对象
     * @param streamingProperties 流式配置属性
     */
    public static void applyAntiBufferingHeaders(ServerHttpResponse response,
                                                 AtengAiStreamingProperties streamingProperties) {
        if (response != null) {
            applyAntiBufferingHeaders(response.getHeaders(), streamingProperties);
        }
    }

    /**
     * 向 HttpHeaders 注入默认 SSE 防反向代理缓冲响应头
     *
     * @param headers 目标 HTTP 响应头容器
     */
    public static void applyAntiBufferingHeaders(HttpHeaders headers) {
        applyAntiBufferingHeaders(headers, new AtengAiStreamingProperties());
    }

    /**
     * 基于配置属性按需向 HttpHeaders 注入 SSE 防反向代理缓冲响应头（例如 {@code X-Accel-Buffering: no}）
     *
     * @param headers             目标 HTTP 响应头容器
     * @param streamingProperties 流式配置属性（为 null 时按默认启用防缓冲处理）
     */
    public static void applyAntiBufferingHeaders(HttpHeaders headers, AtengAiStreamingProperties streamingProperties) {
        if (headers == null) {
            return;
        }
        AtengAiStreamingProperties effective = streamingProperties != null ? streamingProperties : new AtengAiStreamingProperties();
        if (!effective.isAntiBufferingEnabled()) {
            return;
        }
        String headerName = StringUtils.hasText(effective.getAntiBufferingHeader())
                ? effective.getAntiBufferingHeader().trim()
                : HEADER_ANTI_BUFFERING;
        String headerValue = StringUtils.hasText(effective.getAntiBufferingValue())
                ? effective.getAntiBufferingValue().trim()
                : HEADER_ANTI_BUFFERING_NO;
        headers.set(headerName, headerValue);
        if (effective.isDisableProxyCache()) {
            headers.set(HttpHeaders.CACHE_CONTROL, HEADER_CACHE_CONTROL_NO_BUFFER);
        }
    }

    public SseTokenStreamBridge(SseEmitter emitter, String streamId, ActiveStreamRegistry streamRegistry) {
        this.emitter = Objects.requireNonNull(emitter, "SseEmitter 不能为空");
        this.streamId = streamId;
        this.streamRegistry = streamRegistry;
        this.extractor = new ReasonerTokenExtractor();
        this.contextSnapshot = AsyncContext.ContextSnapshot.capture();

        // 注册连接回调，防止客户端主动断连时出现句柄泄漏并立即物理切断底层 OkHttp 物理连接
        this.emitter.onCompletion(() -> {
            completed.set(true);
            if (normalCompleted.get()) {
                cleanupStreamSafely();
            } else {
                cancelStreamPhysically();
            }
        });
        this.emitter.onTimeout(() -> {
            log.warn("SSE 连接响应超时，主动关闭推流管道并切断物理连接 [streamId={}]", this.streamId);
            closeSafely();
            cancelStreamPhysically();
        });
        this.emitter.onError(err -> {
            log.debug("SSE 管道发生异常中止: {}", err.getMessage());
            completed.set(true);
            cancelStreamPhysically();
        });
    }

    public String getStreamId() {
        return streamId;
    }

    public ActiveStreamRegistry getStreamRegistry() {
        return streamRegistry;
    }

    /**
     * 添加过程流式事件监听器
     *
     * @param listener 监听器实例
     * @return 当前桥接器实例
     */
    public SseTokenStreamBridge addListener(AgentStreamListener listener) {
        if (listener != null) {
            this.listeners.add(listener);
        }
        return this;
    }

    /**
     * 移除过程流式事件监听器
     *
     * @param listener 监听器实例
     * @return 当前桥接器实例
     */
    public SseTokenStreamBridge removeListener(AgentStreamListener listener) {
        if (listener != null) {
            this.listeners.remove(listener);
        }
        return this;
    }

    /**
     * 获取所有已注册的流式事件监听器
     *
     * @return 监听器只读列表
     */
    public List<AgentStreamListener> getListeners() {
        return Collections.unmodifiableList(this.listeners);
    }

    /**
     * 配置可信 RAG 证据溯源候选切片，流式推流结束时将自动提取引用并增量推送 event: citation 专属数据包
     *
     * @param candidates 知识库候选切片列表
     * @return 当前 SseTokenStreamBridge 实例
     */
    public SseTokenStreamBridge withCitationCandidates(List<TextSegment> candidates) {
        this.citationCandidates = candidates != null ? new ArrayList<>(candidates) : Collections.emptyList();
        return this;
    }

    /**
     * 配置自定义引用提取器，流式推流结束时将自动提取引用并增量推送 event: citation 专属数据包
     *
     * @param extractor 自定义引用提取逻辑
     * @return 当前 SseTokenStreamBridge 实例
     */
    public SseTokenStreamBridge withCitationExtractor(Function<String, List<Citation>> extractor) {
        this.citationExtractor = extractor;
        return this;
    }

    /**
     * 挂载内容安全护栏，在流式推流 onNext 阶段实时执行累计文本增量检测与即刻物理断流
     *
     * @param guardrail 内容安全护栏实例
     * @return 当前 SseTokenStreamBridge 实例
     */
    public SseTokenStreamBridge withGuardrail(AiGuardrail guardrail) {
        this.guardrailSession = guardrail != null ? new StreamingGuardrailSession(guardrail) : null;
        return this;
    }

    /**
     * 挂载流式连接被取消、超时或异常断流时的回调钩子（仅在非正常完成时触发至多一次）
     *
     * @param onCancelCallback 中断回调逻辑
     * @return 当前 SseTokenStreamBridge 实例
     */
    public SseTokenStreamBridge withOnCancel(Runnable onCancelCallback) {
        this.onCancelCallback = onCancelCallback;
        return this;
    }

    /**
     * 获取当前已累积的正文文本快照（用于中断或兜底统计 Token 估算）
     *
     * @return 已输出的文本拼接结果
     */
    public String getAccumulatedText() {
        return textAccumulator.toString();
    }

    /**
     * 当外部流式护栏在 REPLACE 模式下命中违规时，向前端下发安全替换控制事件并物理切断上游连接
     *
     * @param safeContent 安全替代文案
     * @param reason      拦截原因描述
     */
    public void onGuardrailReplaced(String safeContent, String reason) {
        if (completed.get()) {
            return;
        }
        runWithContext(() -> onGuardrailReplacedInternal(safeContent, reason));
    }

    /**
     * 将 LangChain4j 的声明式智能体 TokenStream 流式管道自动绑定并桥接到 Spring SseEmitter
     *
     * @param tokenStream 智能体 TokenStream 流
     * @param emitter     目标 SseEmitter 实例
     * @return 绑定的 SseTokenStreamBridge 实例
     */
    public static SseTokenStreamBridge pipe(TokenStream tokenStream, SseEmitter emitter) {
        return pipe(tokenStream, emitter, null, null);
    }

    /**
     * 将 LangChain4j 的声明式智能体 TokenStream 流式管道自动绑定并桥接到 Spring SseEmitter (支持物理中断注册)
     *
     * @param tokenStream    智能体 TokenStream 流
     * @param emitter        目标 SseEmitter 实例
     * @param streamId       可选的流式标识
     * @param streamRegistry 可选的活跃连接注册中心
     * @param listeners      可选的过程事件监听器
     * @return 绑定的 SseTokenStreamBridge 实例
     */
    public static SseTokenStreamBridge pipe(
            TokenStream tokenStream,
            SseEmitter emitter,
            String streamId,
            ActiveStreamRegistry streamRegistry,
            AgentStreamListener... listeners) {
        Objects.requireNonNull(tokenStream, "TokenStream 不能为空");
        if (tokenStream instanceof GuardrailedTokenStream guarded && guarded.isPreReplaced()) {
            String fallbackStreamId = StringUtils.hasText(streamId) ? streamId : StreamContextHolder.getStreamId();
            SseTokenStreamBridge bridge = new SseTokenStreamBridge(emitter, fallbackStreamId, streamRegistry);
            if (listeners != null) {
                for (AgentStreamListener listener : listeners) {
                    if (listener != null) {
                        bridge.addListener(listener);
                    }
                }
            }
            bridge.onGuardrailReplaced(guarded.getPreReplacedContent(), guarded.getPreReplacedReason());
            return bridge;
        }
        TokenStream effectiveStream = tokenStream;
        AiGuardrail unwrappedGuardrail = null;
        String effectiveStreamId = streamId;
        ActiveStreamRegistry effectiveRegistry = streamRegistry;
        if (tokenStream instanceof GuardrailedTokenStream guarded) {
            unwrappedGuardrail = guarded.getGuardrail();
            if (!StringUtils.hasText(effectiveStreamId)) {
                effectiveStreamId = guarded.getStreamId();
            }
            if (effectiveRegistry == null) {
                effectiveRegistry = guarded.getStreamRegistry();
            }
            effectiveStream = guarded.unwrap();
        }
        if (!StringUtils.hasText(effectiveStreamId)) {
            String contextStreamId = StreamContextHolder.getStreamId();
            if (StringUtils.hasText(contextStreamId)) {
                effectiveStreamId = contextStreamId;
            } else if (StringUtils.hasText(MDC.get("traceId"))) {
                effectiveStreamId = MDC.get("traceId");
            } else if (effectiveRegistry != null || unwrappedGuardrail != null) {
                effectiveStreamId = IdUtil.fastSimpleUUID();
            }
        }
        SseTokenStreamBridge bridge = new SseTokenStreamBridge(emitter, effectiveStreamId, effectiveRegistry);
        if (unwrappedGuardrail != null) {
            bridge.withGuardrail(unwrappedGuardrail);
        }
        if (listeners != null) {
            for (AgentStreamListener listener : listeners) {
                if (listener != null) {
                    bridge.addListener(listener);
                }
            }
        }
        String previousStreamId = StreamContextHolder.getStreamId();
        SseTokenStreamBridge previousBridge = StreamContextHolder.getBridge();
        boolean boundStreamId = false;
        if (StringUtils.hasText(effectiveStreamId) && !effectiveStreamId.equals(previousStreamId)) {
            StreamContextHolder.setStreamId(effectiveStreamId);
            boundStreamId = true;
        }
        StreamContextHolder.setBridge(bridge);
        try {
            effectiveStream
                    .onNext(bridge::onNext)
                    .onRetrieved(bridge::onRetrieved)
                    .onToolExecuted(bridge::onToolExecuted)
                    .onComplete(bridge::onComplete)
                    .onError(bridge::onError)
                    .start();
        } finally {
            StreamContextHolder.setBridge(previousBridge);
            if (boundStreamId) {
                StreamContextHolder.setStreamId(StringUtils.hasText(previousStreamId) ? previousStreamId : null);
            }
        }
        return bridge;
    }

    /**
     * 直接推送结构化思考链增量片段（如来自 {@code delta.reasoning_content}），避免被视作正文文本。
     *
     * @param reasoningToken 思考内容增量
     */
    public void onReasoning(String reasoningToken) {
        if (completed.get() || guardrailTerminated.get() || !StringUtils.hasLength(reasoningToken)) {
            return;
        }
        onNext(reasoningToken, null);
    }

    /**
     * 协同推送结构化思考增量与正文内容增量（同步支持 {@code delta.reasoning_content} 与 {@code <think>} 标签混排）
     *
     * @param reasoningToken 结构化思考内容增量（可为 null）
     * @param contentToken   正文文本增量（可为 null）
     */
    public void onNext(String reasoningToken, String contentToken) {
        if (completed.get() || guardrailTerminated.get()) {
            return;
        }
        boolean hasReasoning = StringUtils.hasLength(reasoningToken);
        boolean hasContent = StringUtils.hasLength(contentToken);
        if (!hasReasoning && !hasContent) {
            return;
        }

        runWithContext(() -> {
            if (guardrailTerminated.get() || completed.get()) {
                return;
            }
            if (hasContent) {
                StreamingGuardrailSession session = this.guardrailSession;
                if (session != null) {
                    StreamingGuardrailSession.Decision decision = session.evaluateNext(contentToken, this::cancelStreamPhysically);
                    if (decision.status() == StreamingGuardrailSession.DecisionStatus.BLOCK) {
                        guardrailTerminated.set(true);
                        onErrorInternal(new AiException(AiResultCode.AI_CONTENT_RISK_DETECTED, decision.reason()));
                        return;
                    }
                    if (decision.status() == StreamingGuardrailSession.DecisionStatus.REPLACE) {
                        guardrailTerminated.set(true);
                        onGuardrailReplacedInternal(decision.safeContent(), decision.reason());
                        return;
                    }
                    if (decision.status() == StreamingGuardrailSession.DecisionStatus.TERMINATED) {
                        return;
                    }
                }
            }
            sendLock.lock();
            try {
                if (guardrailTerminated.get() || completed.get()) {
                    return;
                }
                List<StreamToken> tokens = extractor.feed(reasoningToken, contentToken);
                emitExtractedTokens(tokens);
            } finally {
                if (sendLock.isHeldByCurrentThread()) {
                    sendLock.unlock();
                }
            }
        });
    }

    private void emitExtractedTokens(List<StreamToken> tokens) {
        for (StreamToken streamToken : tokens) {
            if (streamToken.channel() == TokenChannel.TEXT) {
                textAccumulator.append(streamToken.text());
                notifyListenersText(streamToken.text());
            } else if (streamToken.channel() == TokenChannel.REASONING) {
                notifyListenersReasoning(streamToken.text());
            }
            sendEvent(streamToken.channel().getEventName(), streamToken.text());
        }
    }

    @Override
    public void onNext(String token) {
        if (completed.get() || guardrailTerminated.get() || token == null) {
            return;
        }
        onNext(null, token);
    }

    /**
     * 响应外部 RAG 检索候选切片内容事件
     *
     * @param contents 检索到的切片列表
     */
    public void onRetrieved(List<Content> contents) {
        if (completed.get() || contents == null || contents.isEmpty()) {
            return;
        }
        runWithContext(() -> {
            for (AgentStreamListener listener : listeners) {
                try {
                    listener.onRetrieved(contents);
                } catch (Throwable t) {
                    log.warn("AgentStreamListener onRetrieved 回调异常: {}", t.getMessage());
                }
            }

            List<Map<String, Object>> payload = new ArrayList<>(contents.size());
            for (Content content : contents) {
                if (content != null && content.textSegment() != null) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("text", content.textSegment().text());
                    if (content.textSegment().metadata() != null) {
                        item.put("metadata", content.textSegment().metadata().toMap());
                    }
                    payload.add(item);
                }
            }
            sendEvent("rag_retrieved", JsonUtil.toJsonString(payload));
        });
    }

    /**
     * 响应受管工具执行生命周期事件
     *
     * @param toolExecution 工具执行请求与返回结果快照
     */
    public void onToolExecuted(ToolExecution toolExecution) {
        if (completed.get() || toolExecution == null) {
            return;
        }
        runWithContext(() -> {
            for (AgentStreamListener listener : listeners) {
                try {
                    listener.onToolExecuted(toolExecution);
                } catch (Throwable t) {
                    log.warn("AgentStreamListener onToolExecuted 回调异常: {}", t.getMessage());
                }
            }

            if (toolExecution.request() != null) {
                // 1. 发送工具调用触发事件 tool_call
                AgentStreamEvent.ToolCallPayload callPayload = new AgentStreamEvent.ToolCallPayload(
                        toolExecution.request().id(),
                        toolExecution.request().name(),
                        toolExecution.request().arguments()
                );
                sendEvent(AgentStreamEventType.TOOL_CALL.getEventName(), JsonUtil.toJsonString(callPayload));

                // 2. 发送工具执行返回事件 tool_result
                AgentStreamEvent.ToolResultPayload resultPayload = new AgentStreamEvent.ToolResultPayload(
                        toolExecution.request().id(),
                        toolExecution.request().name(),
                        toolExecution.result() != null ? toolExecution.result() : ""
                );
                sendEvent(AgentStreamEventType.TOOL_RESULT.getEventName(), JsonUtil.toJsonString(resultPayload));
            }
        });
    }

    @Override
    public void onComplete(Response<AiMessage> response) {
        if (completed.get() || guardrailTerminated.get()) {
            return;
        }

        runWithContext(() -> {
            sendLock.lock();
            try {
                // 1. 排空思考链状态机中残留的最后一个 Token
                List<StreamToken> remaining = extractor.finish();
                for (StreamToken streamToken : remaining) {
                    if (streamToken.channel() == TokenChannel.TEXT) {
                        textAccumulator.append(streamToken.text());
                        notifyListenersText(streamToken.text());
                    } else if (streamToken.channel() == TokenChannel.REASONING) {
                        notifyListenersReasoning(streamToken.text());
                    }
                    sendEvent(streamToken.channel().getEventName(), streamToken.text());
                }

                // 1.5 如果配置了引用提取，在正文打字机推流完成后增量下发专属 event: citation 数据包
                sendCitationEventIfConfigured(response);

                // 1.8 通知监听器完成
                for (AgentStreamListener listener : listeners) {
                    try {
                        listener.onComplete(response);
                    } catch (Throwable t) {
                        log.warn("AgentStreamListener onComplete 回调异常: {}", t.getMessage());
                    }
                }

                // 2. 推送标准结束事件
                sendEvent("done", "[DONE]");

                // 3. 闭合 HTTP SSE 连接管道并清理注册表
                normalCompleted.set(true);
                closeSafely();
                cleanupStreamSafely();
            } finally {
                if (sendLock.isHeldByCurrentThread()) {
                    sendLock.unlock();
                }
            }
        });
    }

    private void sendCitationEventIfConfigured(Response<AiMessage> response) {
        if (citationExtractor != null || citationCandidates != null) {
            try {
                String fullText = (response != null && response.content() != null && StringUtils.hasText(response.content().text()))
                        ? response.content().text()
                        : textAccumulator.toString();
                List<Citation> citations;
                if (citationExtractor != null) {
                    citations = citationExtractor.apply(fullText);
                } else {
                    citations = CitationExtractor.extractCitations(fullText, citationCandidates);
                }
                sendEvent("citation", JsonUtil.toJsonString(citations != null ? citations : Collections.emptyList()));
            } catch (Throwable t) {
                log.warn("提取并推送 SSE citation 增量数据包异常: {}", t.getMessage());
            }
        }
    }

    @Override
    public void onError(Throwable error) {
        if (completed.get() || guardrailTerminated.get()) {
            return;
        }

        runWithContext(() -> onErrorInternal(error));
    }

    private void onErrorInternal(Throwable error) {
        for (AgentStreamListener listener : listeners) {
            try {
                listener.onError(error);
            } catch (Throwable t) {
                log.warn("AgentStreamListener onError 回调异常: {}", t.getMessage());
            }
        }

        AiException aiEx = AiExceptionTranslator.translate(error);
        log.error("大模型流式输出发生未决异常: {}", aiEx.getMessage());

        sendEvent("error", aiEx.getMessage());

        try {
            emitter.completeWithError(aiEx);
        } catch (Throwable ignored) {
        } finally {
            completed.set(true);
            cancelStreamPhysically();
        }
    }

    private void onGuardrailReplacedInternal(String safeContent, String reason) {
        guardrailTerminated.set(true);
        cancelStreamPhysically();
        String safe = safeContent != null ? safeContent : "";
        log.warn("AI 流式响应触发内容安全护栏替换 [streamId={}]: {}", streamId, reason);
        for (AgentStreamListener listener : listeners) {
            try {
                listener.onEvent(AgentStreamEvent.guardrailReplaced(safe));
            } catch (Throwable t) {
                log.warn("AgentStreamListener guardrail_replaced 回调异常: {}", t.getMessage());
            }
        }
        sendEvent(AgentStreamEventType.GUARDRAIL_REPLACED.getEventName(), safe);
        sendEvent("done", "[DONE]");
        normalCompleted.set(true);
        closeSafely();
        cleanupStreamSafely();
    }

    private void notifyListenersText(String text) {
        for (AgentStreamListener listener : listeners) {
            try {
                listener.onText(text);
            } catch (Throwable t) {
                log.warn("AgentStreamListener onText 回调异常: {}", t.getMessage());
            }
        }
    }

    private void notifyListenersReasoning(String reasoning) {
        for (AgentStreamListener listener : listeners) {
            try {
                listener.onReasoning(reasoning);
            } catch (Throwable t) {
                log.warn("AgentStreamListener onReasoning 回调异常: {}", t.getMessage());
            }
        }
    }

    private void runWithContext(Runnable task) {
        AsyncContext.ContextSnapshot previous = AsyncContext.ContextSnapshot.capturePrevious();
        try {
            contextSnapshot.apply();
            task.run();
        } finally {
            previous.restore();
        }
    }

    /**
     * 发送 SSE 事件，针对网络套接字中断安全捕获并迅速触发底层物理切断
     *
     * @param eventName 事件名称 (reasoning / text / tool_call / tool_result / rag_retrieved / citation / done / error)
     * @param data      事件数据
     */
    private void sendEvent(String eventName, Object data) {
        sendLock.lock();
        try {
            if (completed.get()) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(eventName).data(data));
            } catch (IOException | IllegalStateException ex) {
                log.debug("客户端已断开 SSE 连接: {}", ex.getMessage());
                closeSafely();
                cancelStreamPhysically();
            } catch (Throwable t) {
                log.warn("发送 SSE 分片异常: {}", t.getMessage());
                closeSafely();
                cancelStreamPhysically();
            }
        } finally {
            if (sendLock.isHeldByCurrentThread()) {
                sendLock.unlock();
            }
        }
    }

    private void closeSafely() {
        if (completed.compareAndSet(false, true)) {
            try {
                emitter.complete();
            } catch (Throwable ignored) {
            }
        }
    }

    private void cancelStreamPhysically() {
        if (streamRegistry != null && streamId != null) {
            streamRegistry.cancel(streamId);
        }
        Runnable callback = this.onCancelCallback;
        if (callback != null && !normalCompleted.get() && cancelNotified.compareAndSet(false, true)) {
            try {
                callback.run();
            } catch (Throwable t) {
                log.warn("流式中断回调执行异常: {}", t.getMessage());
            }
        }
    }

    private void cleanupStreamSafely() {
        if (streamRegistry != null && streamId != null) {
            streamRegistry.unregister(streamId);
        }
    }

    /**
     * 内置防反向代理缓冲 HTTP 响应头扩展的 SseEmitter 子类
     */
    private static final class AntiBufferingSseEmitter extends SseEmitter {

        private final AtengAiStreamingProperties streamingProperties;

        private AntiBufferingSseEmitter(long timeout, AtengAiStreamingProperties streamingProperties) {
            super(timeout);
            this.streamingProperties = streamingProperties;
        }

        @Override
        protected void extendResponse(ServerHttpResponse outputMessage) {
            super.extendResponse(outputMessage);
            applyAntiBufferingHeaders(outputMessage, streamingProperties);
        }
    }
}
