package io.github.atengk.boot.realtime.sse;

import io.github.atengk.boot.realtime.auth.RealtimeAuthHandshakeProvider;
import io.github.atengk.boot.realtime.auth.RealtimeAuthPayload;
import io.github.atengk.boot.realtime.auth.RealtimeAuthRejectedException;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeAuthChain;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeContext;
import io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 实时通信原生 SSE 长连接管理端点控制器
 * <p>
 * 对外暴露 GET /sse/realtime 统一端点，托管 SseEmitter 生命周期，
 * 自动绑定三维坐标 SessionKey 并注册到 RealtimeSessionManager 会话中心。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
@RestController
public class AtengSseController {

    private final RealtimeProperties properties;
    private final RealtimeSessionManager sessionManager;
    private final ObjectProvider<RealtimeAuthHandshakeProvider> authProvider;
    private final ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider;
    private final ObjectProvider<io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider> offlineMessageProvider;
    private final ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider;
    private final RealtimeTokenExtractor fallbackTokenExtractor;

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager) {
        this(properties, sessionManager, null, null, null, null);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider) {
        this(properties, sessionManager, authProvider, null, null, null);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                              ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider) {
        this(properties, sessionManager, authProvider, shutdownHandlerProvider, null, null);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                              ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                              ObjectProvider<io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider> offlineMessageProvider) {
        this(properties, sessionManager, authProvider, shutdownHandlerProvider, offlineMessageProvider, null);
    }

    public AtengSseController(RealtimeProperties properties,
                              RealtimeSessionManager sessionManager,
                              ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                              ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                              ObjectProvider<io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider> offlineMessageProvider,
                              ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider) {
        this.properties = properties;
        this.sessionManager = sessionManager;
        this.authProvider = authProvider;
        this.shutdownHandlerProvider = shutdownHandlerProvider;
        this.offlineMessageProvider = offlineMessageProvider;
        this.tokenExtractorProvider = tokenExtractorProvider;
        this.fallbackTokenExtractor = new RealtimeTokenExtractor(properties);
    }

    /**
     * 建立 SSE 长连接流式事件通道
     *
     * @param clientId   客户端会话标识（可空，为空时自动生成 UUID）
     * @param userId     用户标识（可空；非匿名且存在鉴权提供者时禁止绕过或覆盖 Token 身份，冲突时返回 403）
     * @param deviceType 设备类型（可空，默认: default）
     * @param tenantId   多租户标识（可空；经 Token 鉴权时禁止覆盖令牌解析出的租户，冲突时返回 403）
     * @param request    HTTP 请求上下文
     * @return SseEmitter 响应体
     */
    @GetMapping("${ateng.boot.realtime.sse.path:/sse/realtime}")
    public SseEmitter connect(@RequestParam(name = "clientId", required = false) String clientId,
                              @RequestParam(name = "userId", required = false) String userId,
                              @RequestParam(name = "deviceType", required = false) String deviceType,
                              @RequestParam(name = "tenantId", required = false) Long tenantId,
                              HttpServletRequest request) {

        // 0. 优雅停机排空防御：正在停机时拒绝新连接，返回 HTTP 503
        if (isDraining()) {
            log.warn("[Realtime] 服务端正在执行优雅停机排空，拒绝 SSE 连接请求");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Server is draining for restart");
        }

        // 1. 规范化客户端标识与设备类型
        String actualClientId = (clientId != null && !clientId.isBlank())
                ? clientId.trim()
                : UUID.randomUUID().toString().replace("-", "");

        String actualDeviceType = (deviceType != null && !deviceType.isBlank())
                ? deviceType.trim()
                : SessionKey.DEFAULT_DEVICE_TYPE;

        // 2. 身份解析与非匿名防越权裁决
        String requestedUserId = (userId != null && !userId.isBlank()) ? userId.trim() : null;
        ResolvedIdentity identity = resolveIdentity(requestedUserId, tenantId, actualDeviceType, actualClientId, request);

        // 3. 构建 SessionKey 与受管 SseEmitter
        SessionKey sessionKey = SessionKey.of(identity.userId(), identity.deviceType(), actualClientId);
        Duration defaultTimeout = properties.getSse().getDefaultTimeout();
        SseEmitter emitter = SseStreamHelper.create(defaultTimeout);

        // 4. 注册生命周期托管到 RealtimeSessionManager
        RealtimeSession session = RealtimeSession.ofSse(sessionKey, emitter, identity.tenantId(), identity.sessionAttributes());

        emitter.onCompletion(() -> {
            log.debug("[Realtime] SSE 连接自然关闭: sessionKey={}", sessionKey);
            session.markClosed();
            sessionManager.removeSession(sessionKey);
        });

        emitter.onTimeout(() -> {
            log.debug("[Realtime] SSE 连接空闲超时: sessionKey={}", sessionKey);
            session.markClosed();
            sessionManager.removeAndClose(sessionKey, RealtimeCloseStatus.IDLE_TIMEOUT);
        });

        emitter.onError(t -> {
            if (SseStreamHelper.isClientAbortException(t)) {
                log.debug("[Realtime] SSE 客户端主动关闭连接: sessionKey={}", sessionKey);
            } else {
                log.warn("[Realtime] SSE 传输异常中止: sessionKey={}, error={}", sessionKey, t.getMessage());
            }
            session.markClosed();
            sessionManager.removeSession(sessionKey);
        });

        boolean registered = sessionManager.registerSession(session);
        if (!registered) {
            SseStreamHelper.completeWithError(emitter, new IllegalStateException("Max connections exceeded"));
            return emitter;
        }

        // 9. 下发连接建立保底确认注释帧，防止代理网关超时掐断
        SseStreamHelper.sendComment(emitter, "connected:" + sessionKey.format());

        // 6. W3C SSE Last-Event-ID 断点只读重放（只读窥探，多端多 Tab 安全）
        replayMissedEventsIfNecessary(emitter, identity.userId(), request);

        return emitter;
    }

    private ResolvedIdentity resolveIdentity(String requestedUserId,
                                             Long requestedTenantId,
                                             String actualDeviceType,
                                             String actualClientId,
                                             HttpServletRequest request) {
        boolean hasProvider = RealtimeHandshakeAuthChain.hasAnyProvider(authProvider);
        String token = request != null ? extractToken(request) : null;

        if (hasProvider && token != null && !token.isBlank()) {
            return authenticateToken(token, requestedUserId, requestedTenantId, actualDeviceType, actualClientId, request);
        }
        if (!properties.getAuth().isAllowAnonymous()) {
            if (hasProvider) {
                log.warn("[Realtime] SSE 拒绝未携带有效凭据的连接请求: clientId={}", actualClientId);
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required for SSE connection");
            }
            // 无 AuthProvider 的非匿名模式仅信任服务端内部注入的 request attribute，严禁采信 URL 参数
            String attrUserId = extractAttributeString(request, "userId");
            if (attrUserId == null) {
                log.warn("[Realtime] SSE 拒绝未经身份验证的连接请求: clientId={}", actualClientId);
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required for SSE connection");
            }
            return new ResolvedIdentity(attrUserId, extractAttributeLong(request, "tenantId"), actualDeviceType,
                    Collections.singletonMap(AtengWebSocketHandler.ENDPOINT_ID_ATTR, RealtimeHandshakeContext.DEFAULT_SSE_ENDPOINT_ID));
        }
        // 匿名模式且未携带凭据（或未配置 AuthProvider）：兼容参数/属性兜底，缺省生成匿名坐标
        String anonUserId = requestedUserId != null ? requestedUserId : extractAttributeString(request, "userId");
        if (anonUserId == null) {
            anonUserId = SessionKey.ANONYMOUS_USER_PREFIX + actualClientId;
        }
        Long anonTenantId = requestedTenantId != null ? requestedTenantId : extractAttributeLong(request, "tenantId");
        Map<String, Object> anonAttrs = new LinkedHashMap<>();
        anonAttrs.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, RealtimeHandshakeContext.DEFAULT_SSE_ENDPOINT_ID);
        anonAttrs.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "anonymous");
        return new ResolvedIdentity(anonUserId, anonTenantId, actualDeviceType, anonAttrs);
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
                Collections.emptySet(),
                sessionAttrs
        );
        RealtimeAuthPayload payload;
        try {
            payload = RealtimeHandshakeAuthChain.authenticate(authProvider, context, token);
        } catch (RealtimeAuthRejectedException ex) {
            log.warn("[Realtime] SSE 握手鉴权被拒绝: clientId={}, status={}, reason={}",
                    actualClientId, ex.getStatus(), ex.getMessage());
            throw new ResponseStatusException(ex.getStatus(), ex.getMessage(), ex);
        }
        if (payload == null || payload.getUserId() == null || payload.getUserId().isBlank()) {
            log.warn("[Realtime] SSE 握手鉴权失败: 无效或已过期的 Token, clientId={}", actualClientId);
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid or expired token");
        }
        if (requestedUserId != null && !requestedUserId.equals(payload.getUserId())) {
            log.warn("[Realtime] SSE 查询参数 userId 与认证令牌身份冲突: requestedUserId={}, authenticatedUserId={}",
                    requestedUserId, payload.getUserId());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Query parameter userId conflicts with authenticated token");
        }
        if (requestedTenantId != null && !Objects.equals(requestedTenantId, payload.getTenantId())) {
            log.warn("[Realtime] SSE 查询参数 tenantId 与认证令牌租户冲突: requestedTenantId={}, authenticatedTenantId={}",
                    requestedTenantId, payload.getTenantId());
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Query parameter tenantId conflicts with authenticated token");
        }
        RealtimeHandshakeAuthChain.applyPayloadAttributes(payload, false, false, sessionAttrs);
        String resolvedDevice = (actualDeviceType.equals(SessionKey.DEFAULT_DEVICE_TYPE) && payload.getDeviceType() != null)
                ? payload.getDeviceType()
                : actualDeviceType;
        return new ResolvedIdentity(payload.getUserId(), payload.getTenantId(), resolvedDevice, sessionAttrs);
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
            log.debug("[Realtime] 提取 SSE Query 参数失败，回落为空映射: reason={}", ex.getMessage());
            return Collections.emptyMap();
        }
    }

    private record ResolvedIdentity(String userId, Long tenantId, String deviceType, Map<String, Object> sessionAttributes) {
    }

    private void replayMissedEventsIfNecessary(SseEmitter emitter, String userId, HttpServletRequest request) {
        if (request == null || offlineMessageProvider == null || userId == null || userId.isBlank()) {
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

        io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider provider = offlineMessageProvider.getIfAvailable();
        if (provider == null) {
            return;
        }

        try {
            List<io.github.atengk.boot.realtime.model.RealtimeMessage<?>> missed = provider.getOfflineMessagesSince(userId, lastEventId);
            if (!missed.isEmpty()) {
                log.info("[Realtime] 检测到 SSE 客户端携带 Last-Event-ID 重连，触发只读窥探重放: userId={}, lastEventId={}, count={}",
                        userId, lastEventId, missed.size());
                for (io.github.atengk.boot.realtime.model.RealtimeMessage<?> msg : missed) {
                    SseStreamHelper.sendEvent(emitter, msg);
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

    private String extractToken(HttpServletRequest request) {
        RealtimeTokenExtractor extractor = tokenExtractorProvider != null
                ? tokenExtractorProvider.getIfAvailable(() -> fallbackTokenExtractor)
                : fallbackTokenExtractor;
        return extractor.extract(request);
    }

    private boolean isDraining() {
        if (shutdownHandlerProvider != null) {
            RealtimeGracefulShutdownHandler shutdownHandler = shutdownHandlerProvider.getIfAvailable();
            return shutdownHandler != null && shutdownHandler.isDraining();
        }
        return false;
    }
}
