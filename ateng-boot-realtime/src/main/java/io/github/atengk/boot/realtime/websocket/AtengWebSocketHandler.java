package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.dispatcher.RealtimeBinaryMessageListener;
import io.github.atengk.boot.realtime.dispatcher.RealtimeMessageDispatcher;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.ratelimit.RateLimitDecision;
import io.github.atengk.boot.realtime.ratelimit.SessionRateLimiter;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionContextHolder;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 实时通信核心原生 WebSocket 消息处理器
 * <p>
 * 接收文本帧、二进制帧与心跳 Pong 帧，托管连接建立与断开的实例级 CAS 生命周期；
 * 严格执行全帧前置频控（心跳独立宽松限流、业务帧在 JSON 解析前限流防 CPU DoS、只读二进制帧先限流再拦截），
 * 仅在收到客户端真实上行帧时刷新 {@code lastInboundActiveTime}，
 * 建连离线补发默认跳过只读/匿名会话并在受管线程池异步执行，失败时即时关闭损坏连接并批量回存未达消息。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class AtengWebSocketHandler extends TextWebSocketHandler {

    /**
     * WebSocketSession 属性中存储 SessionKey 的属性键
     */
    public static final String SESSION_KEY_ATTR = "ateng.boot.realtime.sessionKey";

    /**
     * WebSocketSession 属性中存储当前受管 RealtimeSession 实例的属性键（用于实例级 CAS 注销防误删新连接）
     */
    public static final String REALTIME_SESSION_ATTR = "ateng.boot.realtime.session";

    /**
     * WebSocketSession 属性中存储多租户 ID 的属性键
     */
    public static final String TENANT_ID_ATTR = "ateng.boot.realtime.tenantId";

    /**
     * WebSocketSession 属性中存储原始归属租户 ID 的属性键
     */
    public static final String ORIGIN_TENANT_ID_ATTR = "ateng.boot.realtime.originTenantId";

    /**
     * WebSocketSession 属性中存储逻辑端点 ID 的属性键
     */
    public static final String ENDPOINT_ID_ATTR = "ateng.boot.realtime.endpointId";

    /**
     * WebSocketSession 属性中存储认证方式标识的属性键
     */
    public static final String AUTH_TYPE_ATTR = "ateng.boot.realtime.authType";

    /**
     * WebSocketSession 属性中存储 Sa-Token 多账号体系 loginType 的属性键
     */
    public static final String LOGIN_TYPE_ATTR = "ateng.boot.realtime.loginType";

    /**
     * WebSocketSession 属性中存储不可逆 SHA-256 令牌指纹的属性键
     */
    public static final String TOKEN_FINGERPRINT_ATTR = "ateng.boot.realtime.tokenFingerprint";

    /**
     * WebSocketSession 属性中存储只读会话标记的属性键
     */
    public static final String READ_ONLY_ATTR = "ateng.boot.realtime.readOnly";

    /**
     * WebSocketSession 属性中存储授权范围集合的属性键
     */
    public static final String SCOPES_ATTR = "ateng.boot.realtime.scopes";

    /**
     * WebSocketSession 属性中存储角色编码快照集合的属性键
     */
    public static final String ROLES_ATTR = "ateng.boot.realtime.roles";

    /**
     * WebSocketSession 属性中存储权限码快照集合的属性键
     */
    public static final String PERMISSIONS_ATTR = "ateng.boot.realtime.permissions";

    /**
     * WebSocketSession 属性中存储端点单用户最大连接数覆盖值的属性键
     */
    public static final String MAX_CONNECTIONS_OVERRIDE_ATTR = "ateng.boot.realtime.maxConnectionsOverride";

    private static final int MAX_JSON_PING_CANDIDATE_LENGTH = 256;

    private final RealtimeSessionManager sessionManager;
    private final RealtimeMessageDispatcher dispatcher;
    private final RealtimeProperties properties;
    private final ObjectProvider<RealtimeBinaryMessageListener> binaryListeners;
    private final ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider;
    private final Executor asyncExecutor;
    private final RealtimeMetricsRecorder metricsRecorder;

    public AtengWebSocketHandler() {
        this(null, null, null, null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketHandler(RealtimeSessionManager sessionManager) {
        this(sessionManager, null, null, null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketHandler(RealtimeSessionManager sessionManager, RealtimeMessageDispatcher dispatcher) {
        this(sessionManager, dispatcher, null, null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketHandler(RealtimeSessionManager sessionManager,
                                 RealtimeMessageDispatcher dispatcher,
                                 RealtimeProperties properties) {
        this(sessionManager, dispatcher, properties, null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketHandler(RealtimeSessionManager sessionManager,
                                 RealtimeMessageDispatcher dispatcher,
                                 RealtimeProperties properties,
                                 ObjectProvider<RealtimeBinaryMessageListener> binaryListeners) {
        this(sessionManager, dispatcher, properties, binaryListeners, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketHandler(RealtimeSessionManager sessionManager,
                                 RealtimeMessageDispatcher dispatcher,
                                 RealtimeProperties properties,
                                 ObjectProvider<RealtimeBinaryMessageListener> binaryListeners,
                                 ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider) {
        this(sessionManager, dispatcher, properties, binaryListeners, offlineMessageProvider, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketHandler(RealtimeSessionManager sessionManager,
                                 RealtimeMessageDispatcher dispatcher,
                                 RealtimeProperties properties,
                                 ObjectProvider<RealtimeBinaryMessageListener> binaryListeners,
                                 ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
                                 Executor asyncExecutor,
                                 RealtimeMetricsRecorder metricsRecorder) {
        this.sessionManager = sessionManager;
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.binaryListeners = binaryListeners;
        this.offlineMessageProvider = offlineMessageProvider;
        this.asyncExecutor = asyncExecutor;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        log.debug("[Realtime] WebSocket 连接建立成功: sessionId={}, remoteAddress={}", session.getId(), session.getRemoteAddress());
        if (sessionManager != null) {
            Map<String, Object> attributes = session.getAttributes();
            SessionKey sessionKey = null;
            Long tenantId = null;
            if (attributes != null) {
                Object attrKey = attributes.get(SESSION_KEY_ATTR);
                if (attrKey instanceof SessionKey sk) {
                    sessionKey = sk;
                }
                Object attrTenant = attributes.get(TENANT_ID_ATTR);
                if (attrTenant instanceof Long tid) {
                    tenantId = tid;
                } else if (attrTenant instanceof Number num) {
                    tenantId = num.longValue();
                }
            }
            if (sessionKey == null) {
                // 当显式注入配置且未开启匿名模式时执行 Fail-Closed，防止绕过握手拦截器产生孤立匿名会话
                if (properties != null && properties.getAuth() != null && !properties.getAuth().isAllowAnonymous()) {
                    log.warn("[Realtime-Security] WebSocket 建连缺少握手 SESSION_KEY_ATTR 且未开启匿名模式，拒绝建立会话: sessionId={}",
                            session.getId());
                    if (session.isOpen()) {
                        session.close(RealtimeCloseStatus.AUTH_FAILED);
                    }
                    return;
                }
                sessionKey = SessionKey.anonymous(session.getId());
                if (attributes != null) {
                    attributes.put(SESSION_KEY_ATTR, sessionKey);
                }
            }
            RealtimeSession realtimeSession = RealtimeSession.ofWebSocket(sessionKey, session, tenantId, attributes);
            if (attributes != null) {
                attributes.put(REALTIME_SESSION_ATTR, realtimeSession);
            }
            boolean registered = sessionManager.registerSession(realtimeSession);
            if (registered) {
                scheduleOfflinePushOnConnect(realtimeSession);
            }
        }
    }

    private void scheduleOfflinePushOnConnect(RealtimeSession realtimeSession) {
        if (!shouldAutoPushOffline(realtimeSession)) {
            return;
        }
        if (asyncExecutor != null) {
            try {
                asyncExecutor.execute(() -> pushOfflineMessagesOnConnect(realtimeSession));
                return;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime] 异步投递建连离线补发任务受拒，降级同步执行: sessionKey={}, error={}",
                        realtimeSession.getSessionKey(), t.getMessage());
            }
        }
        pushOfflineMessagesOnConnect(realtimeSession);
    }

    private boolean shouldAutoPushOffline(RealtimeSession realtimeSession) {
        if (realtimeSession == null || offlineMessageProvider == null
                || properties == null || properties.getOffline() == null) {
            return false;
        }
        if (!properties.getOffline().isEnabled() || !properties.getOffline().isAutoPushOnConnect()) {
            return false;
        }
        // 只读端点（如投屏/大屏）与匿名会话绝不消费用户私信离线收件箱
        if (realtimeSession.isReadOnly()) {
            return false;
        }
        SessionKey sessionKey = realtimeSession.getSessionKey();
        return sessionKey != null && !sessionKey.isAnonymous()
                && sessionKey.getUserId() != null && !sessionKey.getUserId().isBlank();
    }

    private void pushOfflineMessagesOnConnect(RealtimeSession realtimeSession) {
        if (!realtimeSession.isOpen()) {
            return;
        }
        RealtimeOfflineMessageProvider provider = offlineMessageProvider.getIfAvailable();
        if (provider == null) {
            return;
        }
        String userId = realtimeSession.getUserId();
        Long tenantId = realtimeSession.getTenantId();
        boolean useTenantOffline = tenantId != null
                && properties != null
                && properties.getOffline() != null
                && properties.getOffline().isTenantIsolated();
        List<RealtimeMessage<?>> offlineMessages;
        try {
            offlineMessages = useTenantOffline
                    ? provider.pullAndClearOfflineMessages(userId, tenantId)
                    : provider.pullAndClearOfflineMessages(userId);
        } catch (Exception ex) {
            log.warn("[Realtime] WebSocket 建连拉取离线消息失败: userId={}, sessionId={}, error={}",
                    userId, realtimeSession.getClientId(), ex.getMessage());
            return;
        }
        if (offlineMessages == null || offlineMessages.isEmpty()) {
            return;
        }
        for (int i = 0; i < offlineMessages.size(); i++) {
            RealtimeMessage<?> offlineMessage = offlineMessages.get(i);
            if (offlineMessage == null) {
                continue;
            }
            try {
                realtimeSession.sendMessage(offlineMessage);
            } catch (Exception ex) {
                List<RealtimeMessage<?>> remaining = offlineMessages.subList(i, offlineMessages.size());
                log.warn("[Realtime] WebSocket 建连自动补发离线消息失败，关闭损坏会话并批量回存剩余消息: userId={}, sessionId={}, remaining={}, error={}",
                        userId, realtimeSession.getClientId(), remaining.size(), ex.getMessage());
                if (sessionManager != null) {
                    sessionManager.removeAndClose(
                            realtimeSession.getSessionKey(), realtimeSession, CloseStatus.SERVER_ERROR);
                } else {
                    realtimeSession.close(CloseStatus.SERVER_ERROR);
                }
                try {
                    if (useTenantOffline) {
                        provider.restoreOfflineMessages(userId, tenantId, remaining);
                    } else {
                        for (RealtimeMessage<?> rem : remaining) {
                            if (rem != null) {
                                provider.saveOfflineMessage(userId, rem);
                            }
                        }
                    }
                } catch (Exception restoreEx) {
                    log.warn("[Realtime] 批量回存未投递离线消息失败: userId={}, remaining={}, error={}",
                            userId, remaining.size(), restoreEx.getMessage());
                }
                break;
            }
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        String payload = message.getPayload();
        log.trace("[Realtime] 收到 WebSocket 文本消息: sessionId={}, payload={}", session.getId(), payload);

        // 刷新客户端上行活跃时间戳
        RealtimeSession realtimeSession = resolveSession(session);
        if (realtimeSession != null) {
            realtimeSession.updateInboundActiveTime();
        }

        // 1. 快速判定字符串字面量心跳 "ping"（独立宽松心跳限流，不消耗业务 RPS，位于 JSON 解析之前防 CPU DoS）
        String trimmedPayload = payload != null ? payload.trim() : "";
        if ("ping".equalsIgnoreCase(trimmedPayload)) {
            if (!checkPingRateLimit(session, realtimeSession)) {
                return;
            }
            metricsRecorder.recordInboundMessage("websocket", "ping");
            session.sendMessage(new TextMessage("pong"));
            return;
        }

        // 2. 轻量特征预判 JSON 心跳 {"event":"ping"}（避免在限流前对巨型/畸形非心跳 JSON 执行反序列化）
        RealtimeMessage<?> realtimeMessage = null;
        boolean parsedAlready = false;
        if (isJsonPingCandidate(trimmedPayload)) {
            try {
                realtimeMessage = JsonUtil.parseObject(trimmedPayload, RealtimeMessage.class);
                parsedAlready = true;
                if (realtimeMessage != null && RealtimeMessage.EVENT_PING.equalsIgnoreCase(realtimeMessage.getEvent())) {
                    if (!checkPingRateLimit(session, realtimeSession)) {
                        return;
                    }
                    metricsRecorder.recordInboundMessage("websocket", "ping");
                    RealtimeMessage<String> pong = RealtimeMessage.pong();
                    session.sendMessage(new TextMessage(JsonUtil.toJsonString(pong)));
                    return;
                }
            } catch (Exception ignored) {
                parsedAlready = true;
                log.trace("[Realtime] 收到非标准 JSON 上行帧，跳过结构化解析: sessionId={}, reason={}",
                        session.getId(), ignored.getMessage());
            }
        }

        // 3. 会话级业务上行流量限制检查与阶梯防御（在常规 JSON 反序列化之前拦截，彻底杜绝畸形 JSON CPU DoS）
        if (!checkBusinessRateLimit(session, realtimeSession, true)) {
            return;
        }

        // 4. 反序列化标准 JSON 业务消息帧
        if (!parsedAlready && !trimmedPayload.isEmpty()) {
            try {
                realtimeMessage = JsonUtil.parseObject(trimmedPayload, RealtimeMessage.class);
            } catch (Exception ignored) {
                log.trace("[Realtime] 收到非标准 JSON 上行帧，跳过结构化解析: sessionId={}, reason={}",
                        session.getId(), ignored.getMessage());
            }
        }

        // 5. 只读端点兜底安全防御：当无 dispatcher 或收到非标准 JSON 上行文本时在此直接拦截；标准消息交由 dispatcher 统一鉴权回执
        if (realtimeSession != null && realtimeSession.isReadOnly()
                && (dispatcher == null || realtimeMessage == null)) {
            String eventName = realtimeMessage != null && realtimeMessage.getEvent() != null
                    ? realtimeMessage.getEvent().trim()
                    : null;
            if (!RealtimeMessageDispatcher.isAllowedOnReadOnly(eventName, properties)) {
                log.warn("[Realtime] 只读连接端点拦截上行文本请求: event={}, sessionKey={}, endpointId={}",
                        eventName, realtimeSession.getSessionKey(), realtimeSession.getEndpointId());
                metricsRecorder.recordInboundMessage("websocket", "rejected");
                String replyEvent = (eventName != null && !eventName.isBlank())
                        ? eventName + ":reply"
                        : RealtimeMessage.EVENT_ERROR;
                RealtimeMessage<Result<Void>> denyMsg = RealtimeMessage.of(
                        realtimeMessage != null ? realtimeMessage.getId() : IdUtil.nextIdStr(),
                        replyEvent,
                        Result.failure(CommonResultCode.FORBIDDEN.getCode(), "当前只读连接端点禁止发送上行业务指令"));
                session.sendMessage(new TextMessage(JsonUtil.toJsonString(denyMsg)));
                return;
            }
        }

        // 6. 上行业务事件通过 RealtimeMessageDispatcher 统一路由调度
        if (dispatcher != null && realtimeSession != null && realtimeMessage != null) {
            String evt = realtimeMessage.getEvent() != null ? realtimeMessage.getEvent().trim() : "";
            boolean isSubscribe = RealtimeMessage.EVENT_SUBSCRIBE.equalsIgnoreCase(evt)
                    || RealtimeMessage.EVENT_UNSUBSCRIBE.equalsIgnoreCase(evt);
            metricsRecorder.recordInboundMessage("websocket", isSubscribe ? "subscribe" : "action");
            dispatcher.dispatch(realtimeSession, realtimeMessage);
        }
    }

    private boolean isJsonPingCandidate(String trimmedPayload) {
        if (trimmedPayload.length() < 10 || trimmedPayload.length() > MAX_JSON_PING_CANDIDATE_LENGTH
                || trimmedPayload.charAt(0) != '{') {
            return false;
        }
        String lower = trimmedPayload.toLowerCase(Locale.ROOT);
        return lower.contains("\"ping\"") && lower.contains("\"event\"");
    }

    private boolean checkPingRateLimit(WebSocketSession session, RealtimeSession realtimeSession) {
        if (realtimeSession == null || realtimeSession.getRateLimiter() == null) {
            return true;
        }
        SessionRateLimiter limiter = realtimeSession.getRateLimiter();
        RateLimitDecision decision = limiter.tryAcquirePing();
        if (decision == RateLimitDecision.CLOSE) {
            log.warn("[Realtime-Security] 会话心跳洪泛触发熔断切断: sessionKey={}, sessionId={}",
                    realtimeSession.getSessionKey(), session.getId());
            metricsRecorder.recordInboundMessage("websocket", "rejected");
            realtimeSession.close(RealtimeCloseStatus.RATE_LIMIT_EXCEEDED);
            return false;
        }
        if (decision == RateLimitDecision.WARNING) {
            log.debug("[Realtime] 会话心跳频率超限，静默丢弃冗余 ping: sessionKey={}, sessionId={}",
                    realtimeSession.getSessionKey(), session.getId());
            metricsRecorder.recordInboundMessage("websocket", "rejected");
            return false;
        }
        return true;
    }

    private boolean checkBusinessRateLimit(WebSocketSession session, RealtimeSession realtimeSession, boolean sendErrorFrame) {
        if (realtimeSession == null || realtimeSession.getRateLimiter() == null) {
            return true;
        }
        RateLimitDecision decision = realtimeSession.getRateLimiter().tryAcquire();
        if (decision == RateLimitDecision.CLOSE) {
            log.warn("[Realtime] 会话持续超限触发熔断切断: sessionKey={}, sessionId={}",
                    realtimeSession.getSessionKey(), session.getId());
            metricsRecorder.recordInboundMessage("websocket", "rejected");
            if (sendErrorFrame) {
                try {
                    RealtimeMessage<Map<String, Object>> errorMsg = RealtimeMessage.of(RealtimeMessage.EVENT_ERROR,
                            Map.of("code", 429, "message", "Rate limit exceeded. Connection terminated."));
                    session.sendMessage(new TextMessage(JsonUtil.toJsonString(errorMsg)));
                } catch (Throwable e) {
                    if (e instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.debug("[Realtime] 发送限流熔断告警帧失败: sessionId={}, error={}", session.getId(), e.getMessage());
                }
            }
            realtimeSession.close(RealtimeCloseStatus.RATE_LIMIT_EXCEEDED);
            return false;
        }
        if (decision == RateLimitDecision.WARNING) {
            log.warn("[Realtime] 会话上行流量超限丢弃请求帧: sessionKey={}, sessionId={}",
                    realtimeSession.getSessionKey(), session.getId());
            metricsRecorder.recordInboundMessage("websocket", "rejected");
            if (sendErrorFrame) {
                try {
                    RealtimeMessage<Map<String, Object>> errorMsg = RealtimeMessage.of(RealtimeMessage.EVENT_ERROR,
                            Map.of("code", 429, "message", "Rate limit exceeded. Please slow down."));
                    session.sendMessage(new TextMessage(JsonUtil.toJsonString(errorMsg)));
                } catch (Throwable e) {
                    if (e instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.debug("[Realtime] 发送限流告警帧失败: sessionId={}, error={}", session.getId(), e.getMessage());
                }
            }
            return false;
        }
        return true;
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        log.debug("[Realtime] 收到 WebSocket 二进制帧: sessionId={}, payloadLength={}", session.getId(), message.getPayloadLength());
        RealtimeSession realtimeSession = resolveSession(session);
        if (realtimeSession != null) {
            realtimeSession.updateInboundActiveTime();
        }

        // 1. 先执行会话级上行流量限制检查与阶梯防御（防止对只读端点恶意发送海量二进制帧逃逸限流）
        if (!checkBusinessRateLimit(session, realtimeSession, false)) {
            return;
        }

        // 2. 只读端点安全拦截
        if (realtimeSession != null && realtimeSession.isReadOnly()) {
            log.warn("[Realtime] 只读连接端点拦截上行二进制帧: sessionKey={}, endpointId={}",
                    realtimeSession.getSessionKey(), realtimeSession.getEndpointId());
            metricsRecorder.recordInboundMessage("websocket", "rejected");
            return;
        }

        metricsRecorder.recordInboundMessage("websocket", "binary");

        // 3. 强制执行防御拷贝，避免共享或泄露底层容器复用 ByteBuffer 字节数组
        ByteBuffer byteBuffer = message.getPayload();
        byte[] payloadBytes = new byte[byteBuffer.remaining()];
        byteBuffer.duplicate().get(payloadBytes);

        // 4. 正交派发给已注册的 RealtimeBinaryMessageListener SPI 监听器（贯通五维快照与全链路追踪）
        if (binaryListeners != null && realtimeSession != null) {
            String traceId = IdUtil.fastSimpleUUID();
            MDC.put("traceId", traceId);
            if (realtimeSession.getSessionKey() != null && realtimeSession.getSessionKey().getUserId() != null) {
                UserContextHolder.set(realtimeSession.getSessionKey().getUserId());
            }
            if (realtimeSession.getTenantId() != null) {
                TenantContextHolder.setTenantId(realtimeSession.getTenantId());
            }
            RealtimeSessionContextHolder.setSession(realtimeSession);
            try {
                binaryListeners.orderedStream().forEach(listener -> {
                    try {
                        listener.onBinaryMessage(realtimeSession, payloadBytes);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError err) {
                            throw err;
                        }
                        log.warn("[Realtime] RealtimeBinaryMessageListener 执行异常: listener={}, sessionKey={}, error={}",
                                listener.getClass().getName(), realtimeSession.getSessionKey(), t.getMessage(), t);
                    }
                });
            } finally {
                RealtimeSessionContextHolder.clear();
                MDC.remove("traceId");
                UserContextHolder.clear();
                TenantContextHolder.clear();
            }
        }
    }

    @Override
    protected void handlePongMessage(WebSocketSession session, PongMessage message) throws Exception {
        log.trace("[Realtime] 收到 WebSocket 协议 Pong 帧: sessionId={}", session.getId());
        RealtimeSession realtimeSession = resolveSession(session);
        if (realtimeSession != null) {
            realtimeSession.updateInboundActiveTime();
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
        log.warn("[Realtime] WebSocket 传输层异常: sessionId={}, error={}", session.getId(), exception.getMessage());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        log.debug("[Realtime] WebSocket 连接已关闭: sessionId={}, status={}", session.getId(), status);
        if (sessionManager != null) {
            Map<String, Object> attributes = session.getAttributes();
            if (attributes != null) {
                Object attrKey = attributes.get(SESSION_KEY_ATTR);
                Object attrSession = attributes.get(REALTIME_SESSION_ATTR);
                if (attrKey instanceof SessionKey sessionKey) {
                    if (attrSession instanceof RealtimeSession expectedSession) {
                        // 实例级 CAS 注销：确保同 Key 重连顶替后旧连接的关闭回调绝不误删新注册的活跃会话
                        sessionManager.removeSession(sessionKey, expectedSession, status);
                    } else {
                        sessionManager.removeSession(sessionKey, status);
                    }
                    return;
                }
            }
            sessionManager.removeSession(SessionKey.anonymous(session.getId()), status);
        }
    }

    @Override
    public boolean supportsPartialMessages() {
        return false;
    }

    private RealtimeSession resolveSession(WebSocketSession session) {
        if (session != null && session.getAttributes() != null) {
            Object attrSession = session.getAttributes().get(REALTIME_SESSION_ATTR);
            if (attrSession instanceof RealtimeSession rs && rs.isOpen()) {
                return rs;
            }
            if (sessionManager != null) {
                Object attrKey = session.getAttributes().get(SESSION_KEY_ATTR);
                if (attrKey instanceof SessionKey sessionKey) {
                    return sessionManager.getSession(sessionKey);
                }
            }
        }
        return null;
    }
}
