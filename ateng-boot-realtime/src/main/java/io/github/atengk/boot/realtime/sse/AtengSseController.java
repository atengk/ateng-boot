package io.github.atengk.boot.realtime.sse;

import io.github.atengk.boot.realtime.auth.RealtimeAuthHandshakeProvider;
import io.github.atengk.boot.realtime.auth.RealtimeAuthPayload;
import io.github.atengk.boot.realtime.auth.RealtimeAuthRejectedException;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeAuthChain;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeContext;
import io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor;
import io.github.atengk.boot.realtime.auth.RealtimeTokenFingerprintUtil;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.CloseStatus;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 实时通信原生 SSE 长连接管理端点控制器
 * <p>
 * 对外暴露 {@code GET /sse/realtime}（{@code text/event-stream;charset=UTF-8} + 反代防缓冲头）统一端点，
 * 实施严格的匿名模式 Fail-Closed（绝不采信 URL {@code ?userId}/{@code ?tenantId} 冒充他人，且匿名连接跳过离线重放）、
 * 实例级 CAS 注销防重连误删、配额超限返回 HTTP 429、停机排空返回 HTTP 503 与会话级串行 SSE 写出。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
@RestController
public class AtengSseController {

    private static final String SSE_UTF8_MEDIA_TYPE = MediaType.TEXT_EVENT_STREAM_VALUE + ";charset=UTF-8";

    private final RealtimeProperties properties;
    private final RealtimeSessionManager sessionManager;
    private final ObjectProvider<RealtimeAuthHandshakeProvider> authProvider;
    private final ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider;
    private final ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider;
    private final ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider;
    private final RealtimeTokenExtractor fallbackTokenExtractor;
    private final RealtimeMetricsRecorder metricsRecorder;

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager) {
        this(properties, sessionManager, null, null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider) {
        this(properties, sessionManager, authProvider, null, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                              ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider) {
        this(properties, sessionManager, authProvider, shutdownHandlerProvider, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                              ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                              ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider) {
        this(properties, sessionManager, authProvider, shutdownHandlerProvider, offlineMessageProvider, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                              ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                              ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
                              ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider) {
        this(properties, sessionManager, authProvider, shutdownHandlerProvider, offlineMessageProvider, tokenExtractorProvider, RealtimeMetricsRecorder.NOOP);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                              ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                              ObjectProvider<RealtimeOfflineMessageProvider> offlineMessageProvider,
                              ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider,
                              RealtimeMetricsRecorder metricsRecorder) {
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.sessionManager = sessionManager;
        this.authProvider = authProvider;
        this.shutdownHandlerProvider = shutdownHandlerProvider;
        this.offlineMessageProvider = offlineMessageProvider;
        this.tokenExtractorProvider = tokenExtractorProvider;
        this.fallbackTokenExtractor = new RealtimeTokenExtractor(this.properties);
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    /**
     * 建立 SSE 长连接流式事件通道
     *
     * @param clientId   客户端会话标识（可空，为空时自动生成 UUID）
     * @param userId     用户标识（可空；认证模式下仅作一致性校验防篡改；匿名模式下强制忽略防越权窃听）
     * @param deviceType 设备类型（可空，默认: default）
     * @param tenantId   多租户标识（可空；认证模式下仅作一致性校验；匿名模式下强制忽略置空）
     * @param request    HTTP 请求上下文
     * @return 注入反代防缓冲响应头的 {@link SseEmitter} 响应体
     */
    @GetMapping(value = "${ateng.boot.realtime.sse.path:/sse/realtime}", produces = SSE_UTF8_MEDIA_TYPE)
    public SseEmitter connect(@RequestParam(name = "clientId", required = false) String clientId,
                              @RequestParam(name = "userId", required = false) String userId,
                              @RequestParam(name = "deviceType", required = false) String deviceType,
                              @RequestParam(name = "tenantId", required = false) Long tenantId,
                              HttpServletRequest request) {

        // 0. 优雅停机排空防御：正在停机时拒绝新连接，返回 HTTP 503
        if (isDraining()) {
            log.warn("[Realtime] 服务端正在执行优雅停机排空，拒绝 SSE 连接请求");
            metricsRecorder.recordHandshake("sse", "rejected", "draining");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Server is draining for restart");
        }

        // 1. 规范化客户端标识与设备类型
        String actualClientId = (clientId != null && !clientId.isBlank())
                ? clientId.trim()
                : UUID.randomUUID().toString().replace("-", "");

        String actualDeviceType = (deviceType != null && !deviceType.isBlank())
                ? deviceType.trim()
                : SessionKey.DEFAULT_DEVICE_TYPE;

        // 2. 身份解析与 Fail-Closed 裁决
        String requestedUserId = (userId != null && !userId.isBlank()) ? userId.trim() : null;
        ResolvedIdentity identity = resolveIdentity(requestedUserId, tenantId, actualDeviceType, actualClientId, request);

        // 3. 构建 SessionKey 与受管 AtengSseEmitter
        SessionKey sessionKey;
        try {
            sessionKey = SessionKey.of(identity.userId(), identity.deviceType(), actualClientId);
        } catch (IllegalArgumentException ex) {
            metricsRecorder.recordHandshake("sse", "rejected", "bad_request");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        Duration defaultTimeout = properties.getSse().getDefaultTimeout();
        SseEmitter emitter = SseStreamHelper.create(defaultTimeout);

        // 4. 注册生命周期托管到 RealtimeSessionManager（使用实例级 CAS 注销防重连顶替误删）
        RealtimeSession session = RealtimeSession.ofSse(sessionKey, emitter, identity.tenantId(), identity.sessionAttributes());

        emitter.onCompletion(() -> {
            log.debug("[Realtime] SSE 连接自然关闭: sessionKey={}", sessionKey);
            session.markClosed();
            sessionManager.removeSession(sessionKey, session, RealtimeCloseStatus.NORMAL);
        });

        emitter.onTimeout(() -> {
            log.debug("[Realtime] SSE 连接空闲超时: sessionKey={}", sessionKey);
            // 先执行 removeAndClose（内部触发 session.close -> emitter.complete），再补保底 complete 防已提前摘除的悬挂连接
            RealtimeSession removed = sessionManager.removeAndClose(sessionKey, session, RealtimeCloseStatus.IDLE_TIMEOUT);
            if (removed == null) {
                session.close(RealtimeCloseStatus.IDLE_TIMEOUT);
            }
        });

        emitter.onError(t -> {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            if (SseStreamHelper.isClientAbortException(t)) {
                log.debug("[Realtime] SSE 客户端主动关闭连接: sessionKey={}", sessionKey);
            } else {
                log.warn("[Realtime] SSE 传输异常中止: sessionKey={}, error={}", sessionKey, t.getMessage());
            }
            session.markClosed();
            sessionManager.removeSession(sessionKey, session, CloseStatus.SERVER_ERROR);
        });

        boolean registered = sessionManager.registerSession(session);
        if (!registered) {
            metricsRecorder.recordHandshake("sse", "rejected", "quota_exceeded");
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Max connections exceeded");
        }

        // 5. 经会话串行锁下发连接建立确认注释帧，防止代理网关首包超时掐断
        if (!session.sendSseComment("connected:" + sessionKey.format())) {
            sessionManager.removeAndClose(sessionKey, session, CloseStatus.SERVER_ERROR);
            return emitter;
        }

        // 6. W3C SSE Last-Event-ID 断点只读重放（严格跳过匿名会话，多端多 Tab 安全）
        replayMissedEventsIfNecessary(session, request);

        metricsRecorder.recordHandshake("sse", "success", "ok");
        return emitter;
    }

    private ResolvedIdentity resolveIdentity(String requestedUserId,
                                             Long requestedTenantId,
                                             String actualDeviceType,
                                             String actualClientId,
                                             HttpServletRequest request) {
        boolean hasProvider = RealtimeHandshakeAuthChain.hasAnyProvider(authProvider);
        RealtimeTokenExtractor extractor = resolveExtractor();
        String token = request != null ? extractor.extract(request) : null;

        if ((token == null || token.isBlank()) && request != null
                && extractor.hasRejectedNonTicketQueryToken(request::getParameter, null, null, null)) {
            log.warn("[Realtime-Security] 已开启 query-ticket-only=true，拒绝通过 URL Query 传递长效 SSE 凭据: clientId={}", actualClientId);
            metricsRecorder.recordHandshake("sse", "rejected", "unauthorized");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Query token must be a short handshake ticket");
        }

        if (hasProvider && token != null && !token.isBlank()) {
            return authenticateToken(token, requestedUserId, requestedTenantId, actualDeviceType, actualClientId, request);
        }
        if (!properties.getAuth().isAllowAnonymous()) {
            if (hasProvider) {
                log.warn("[Realtime] SSE 拒绝未携带有效凭据的连接请求: clientId={}", actualClientId);
                metricsRecorder.recordHandshake("sse", "rejected", "unauthorized");
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required for SSE connection");
            }
            // 无 AuthProvider 的非匿名模式仅信任服务端内部过滤器注入的 request attribute，严禁采信 URL 参数
            String attrUserId = extractAttributeString(request, "userId");
            if (attrUserId == null) {
                log.warn("[Realtime] SSE 拒绝未经身份验证的连接请求: clientId={}", actualClientId);
                metricsRecorder.recordHandshake("sse", "rejected", "unauthorized");
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required for SSE connection");
            }
            return new ResolvedIdentity(attrUserId, extractAttributeLong(request, "tenantId"), actualDeviceType,
                    Collections.singletonMap(AtengWebSocketHandler.ENDPOINT_ID_ATTR, RealtimeHandshakeContext.DEFAULT_SSE_ENDPOINT_ID));
        }

        // 匿名模式 Fail-Closed：校验 SSE allowedAuthTypes 白名单，严禁采信 URL ?userId / ?tenantId 冒充任何实名用户
        Set<String> sseAllowedAuthTypes = resolveSseAllowedAuthTypes();
        if (!sseAllowedAuthTypes.isEmpty() && !containsIgnoreCase(sseAllowedAuthTypes, "anonymous")) {
            log.warn("[Realtime-Security] SSE 端点策略禁止匿名接入: allowedAuthTypes={}", sseAllowedAuthTypes);
            metricsRecorder.recordHandshake("sse", "rejected", "forbidden");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Anonymous access is not allowed for SSE endpoint");
        }
        String anonUserId = SessionKey.ANONYMOUS_USER_PREFIX + actualClientId;
        Map<String, Object> anonAttrs = new LinkedHashMap<>();
        anonAttrs.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, RealtimeHandshakeContext.DEFAULT_SSE_ENDPOINT_ID);
        anonAttrs.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "anonymous");
        return new ResolvedIdentity(anonUserId, null, actualDeviceType, anonAttrs);
    }

    private ResolvedIdentity authenticateToken(String token,
                                               String requestedUserId,
                                               Long requestedTenantId,
                                               String actualDeviceType,
                                               String actualClientId,
                                               HttpServletRequest request) {
        Map<String, Object> sessionAttrs = new LinkedHashMap<>();
        sessionAttrs.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, RealtimeHandshakeContext.DEFAULT_SSE_ENDPOINT_ID);
        String ssePath = (properties != null && properties.getSse() != null) ? properties.getSse().getPath() : "/sse/realtime";
        RealtimeHandshakeContext context = RealtimeHandshakeContext.ofSse(
                request,
                ssePath,
                extractQueryParams(request),
                resolveSseAllowedAuthTypes(),
                sessionAttrs
        );
        RealtimeAuthPayload payload;
        try {
            payload = RealtimeHandshakeAuthChain.authenticate(authProvider, context, token);
        } catch (RealtimeAuthRejectedException ex) {
            log.warn("[Realtime] SSE 握手鉴权被拒绝: clientId={}, status={}, reason={}",
                    actualClientId, ex.getStatus(), ex.getMessage());
            if (ex.getStatus() == HttpStatus.SERVICE_UNAVAILABLE) {
                metricsRecorder.recordHandshake("sse", "error", "service_unavailable");
            } else {
                metricsRecorder.recordHandshake("sse", "rejected",
                        ex.getStatus() == HttpStatus.FORBIDDEN ? "forbidden" : "unauthorized");
            }
            throw new ResponseStatusException(ex.getStatus(), ex.getMessage(), ex);
        }
        if (payload == null || payload.getUserId() == null || payload.getUserId().isBlank()) {
            log.warn("[Realtime] SSE 握手鉴权失败: 无效或已过期的 Token, clientId={}", actualClientId);
            metricsRecorder.recordHandshake("sse", "rejected", "unauthorized");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired token");
        }
        if (requestedUserId != null && !requestedUserId.equals(payload.getUserId())) {
            log.warn("[Realtime] SSE 查询参数 userId 与认证令牌身份冲突: requestedUserId={}, authenticatedUserId={}",
                    requestedUserId, payload.getUserId());
            metricsRecorder.recordHandshake("sse", "rejected", "forbidden");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Query parameter userId conflicts with authenticated token");
        }
        if (requestedTenantId != null && !Objects.equals(requestedTenantId, payload.getTenantId())) {
            log.warn("[Realtime] SSE 查询参数 tenantId 与认证令牌租户冲突: requestedTenantId={}, authenticatedTenantId={}",
                    requestedTenantId, payload.getTenantId());
            metricsRecorder.recordHandshake("sse", "rejected", "forbidden");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Query parameter tenantId conflicts with authenticated token");
        }
        RealtimeHandshakeAuthChain.applyPayloadAttributes(payload, false, false, sessionAttrs);
        if (!sessionAttrs.containsKey(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR)) {
            String fingerprint = RealtimeTokenFingerprintUtil.fingerprint(token);
            if (fingerprint != null) {
                sessionAttrs.put(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR, fingerprint);
            }
        }
        String resolvedDevice = (actualDeviceType.equals(SessionKey.DEFAULT_DEVICE_TYPE) && payload.getDeviceType() != null)
                ? payload.getDeviceType()
                : actualDeviceType;
        return new ResolvedIdentity(payload.getUserId(), payload.getTenantId(), resolvedDevice, sessionAttrs);
    }

    private Set<String> resolveSseAllowedAuthTypes() {
        if (properties != null && properties.getSse() != null
                && properties.getSse().getAllowedAuthTypes() != null
                && !properties.getSse().getAllowedAuthTypes().isEmpty()) {
            return properties.getSse().getAllowedAuthTypes();
        }
        return Collections.emptySet();
    }

    private static boolean containsIgnoreCase(Set<String> set, String target) {
        for (String item : set) {
            if (item != null && item.trim().equalsIgnoreCase(target)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, String> extractQueryParams(HttpServletRequest request) {
        if (request == null) {
            return Collections.emptyMap();
        }
        try {
            Map<String, String[]> paramMap = request.getParameterMap();
            if (paramMap == null || paramMap.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, String> result = new LinkedHashMap<>(paramMap.size());
            for (Map.Entry<String, String[]> entry : paramMap.entrySet()) {
                String[] values = entry.getValue();
                if (entry.getKey() != null && values != null && values.length > 0 && values[0] != null) {
                    result.put(entry.getKey(), values[0]);
                }
            }
            return result;
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime] 提取 SSE Query 参数失败，回落为空映射: reason={}", ex.getMessage());
            return Collections.emptyMap();
        }
    }

    private record ResolvedIdentity(String userId, Long tenantId, String deviceType, Map<String, Object> sessionAttributes) {
    }

    private void replayMissedEventsIfNecessary(RealtimeSession session, HttpServletRequest request) {
        if (session == null || request == null || offlineMessageProvider == null) {
            return;
        }
        // 安全红线：匿名访客会话严禁执行任何离线消息重放
        if (session.getSessionKey() == null || session.getSessionKey().isAnonymous()) {
            return;
        }
        String userId = session.getUserId();
        if (userId == null || userId.isBlank()) {
            return;
        }
        String lastEventId = request.getHeader("Last-Event-ID");
        if (lastEventId == null || lastEventId.isBlank()) {
            lastEventId = request.getParameter("Last-Event-ID");
        }
        if (lastEventId == null || lastEventId.isBlank()) {
            lastEventId = request.getParameter("lastEventId");
        }
        if (lastEventId == null || lastEventId.isBlank()) {
            return;
        }

        RealtimeOfflineMessageProvider provider = offlineMessageProvider.getIfAvailable();
        if (provider == null) {
            return;
        }

        try {
            boolean useTenantOffline = session.getTenantId() != null
                    && properties.getOffline() != null
                    && properties.getOffline().isTenantIsolated();
            List<RealtimeMessage<?>> missed = useTenantOffline
                    ? provider.getOfflineMessagesSince(userId, session.getTenantId(), lastEventId)
                    : provider.getOfflineMessagesSince(userId, lastEventId);
            if (!missed.isEmpty()) {
                log.info("[Realtime] 检测到 SSE 客户端携带 Last-Event-ID 重连，触发只读窥探重放: userId={}, lastEventId={}, count={}",
                        userId, lastEventId, missed.size());
                for (RealtimeMessage<?> msg : missed) {
                    try {
                        session.sendMessage(msg);
                    } catch (Exception sendEx) {
                        log.debug("[Realtime] SSE 断点重放期间客户端断开，立即中止重放并回收会话: sessionKey={}, error={}",
                                session.getSessionKey(), sendEx.getMessage());
                        sessionManager.removeAndClose(session.getSessionKey(), session, CloseStatus.SERVER_ERROR);
                        break;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("[Realtime] SSE 断点重放离线消息异常: userId={}, lastEventId={}, error={}",
                    userId, lastEventId, e.getMessage());
        }
    }

    private String extractAttributeString(HttpServletRequest request, String name) {
        Object attr = request != null ? request.getAttribute(name) : null;
        if (attr == null) {
            return null;
        }
        String val = String.valueOf(attr).trim();
        return val.isBlank() ? null : val;
    }

    private Long extractAttributeLong(HttpServletRequest request, String name) {
        Object attr = request != null ? request.getAttribute(name) : null;
        if (attr instanceof Number num) {
            return num.longValue();
        }
        String raw = extractAttributeString(request, name);
        if (raw == null) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            log.warn("[Realtime] 无法将请求属性 {} 解析为 Long: value={}", name, raw);
            return null;
        }
    }

    private RealtimeTokenExtractor resolveExtractor() {
        return tokenExtractorProvider != null
                ? tokenExtractorProvider.getIfAvailable(() -> fallbackTokenExtractor)
                : fallbackTokenExtractor;
    }

    private boolean isDraining() {
        if (shutdownHandlerProvider != null) {
            RealtimeGracefulShutdownHandler shutdownHandler = shutdownHandlerProvider.getIfAvailable();
            return shutdownHandler != null && shutdownHandler.isDraining();
        }
        return false;
    }
}
