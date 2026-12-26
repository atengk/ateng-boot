package io.github.atengk.boot.realtime.session;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.model.PreparedRealtimeMessage;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.ratelimit.SessionRateLimiter;
import io.github.atengk.boot.realtime.sse.SseStreamHelper;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketSessionDecorator;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.io.Serial;
import java.io.Serializable;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 实时通信受管统一会话实体
 * <p>
 * 抽象并封装底层物理连接（WebSocketSession 或 SseEmitter），
 * 统一承载 {@link SessionKey} 多端路由坐标、租户 ID、原始归属租户 ID、账号体系 {@code loginType}、
 * 不可逆 {@code tokenFingerprint}、建连时间（{@code createdTime}）、最近活跃时间（{@code lastActiveTime}）
 * 与最近客户端上行活跃时间（{@code lastInboundActiveTime}）；
 * SSE 通道内置每会话独立 {@link ReentrantLock} 串行写与完成保护，杜绝多线程并发写 {@code SseEmitter} 竞态与虚拟线程 Pinning。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
@Getter
public class RealtimeSession implements Serializable {

    @Serial
    private static final long serialVersionUID = 2L;

    private final SessionKey sessionKey;
    private final ChannelType channelType;
    private final Long tenantId;
    private final Long originTenantId;
    private final String endpointId;
    private final String authType;
    private final String loginType;
    private final String tokenFingerprint;
    private final boolean readOnly;
    private final Set<String> scopes;
    private final Set<String> roles;
    private final Set<String> permissions;
    private final Map<String, Object> attributes;
    private final transient Object rawSession;
    private final transient ReentrantLock sseWriteLock = new ReentrantLock();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final long createdTime;
    private volatile long lastActiveTime;
    private volatile long lastInboundActiveTime;
    @Setter
    private transient volatile SessionRateLimiter rateLimiter;

    /**
     * 受保护构造函数
     *
     * @param sessionKey  会话三维唯一坐标
     * @param channelType 通道协议类型
     * @param rawSession  底层物理连接对象
     * @param tenantId    多租户标识（可空）
     * @param attributes  扩展会话属性映射（可空）
     */
    protected RealtimeSession(SessionKey sessionKey,
                              ChannelType channelType,
                              Object rawSession,
                              Long tenantId,
                              Map<String, Object> attributes) {
        this.sessionKey = Objects.requireNonNull(sessionKey, "sessionKey must not be null");
        this.channelType = Objects.requireNonNull(channelType, "channelType must not be null");
        this.rawSession = Objects.requireNonNull(rawSession, "rawSession must not be null");
        this.tenantId = tenantId;
        this.attributes = new ConcurrentHashMap<>();
        if (attributes != null && !attributes.isEmpty()) {
            for (Map.Entry<String, Object> entry : attributes.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    this.attributes.put(entry.getKey(), entry.getValue());
                }
            }
        }
        this.originTenantId = extractLongAttr(this.attributes.get(AtengWebSocketHandler.ORIGIN_TENANT_ID_ATTR));
        this.endpointId = extractStringAttr(this.attributes.get(AtengWebSocketHandler.ENDPOINT_ID_ATTR),
                channelType == ChannelType.SSE ? "sse" : "default");
        this.authType = extractStringAttr(this.attributes.get(AtengWebSocketHandler.AUTH_TYPE_ATTR), null);
        this.loginType = extractStringAttr(this.attributes.get(AtengWebSocketHandler.LOGIN_TYPE_ATTR), null);
        this.tokenFingerprint = extractStringAttr(this.attributes.get(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR), null);
        this.readOnly = Boolean.TRUE.equals(this.attributes.get(AtengWebSocketHandler.READ_ONLY_ATTR));
        this.scopes = extractStringSetAttr(this.attributes.get(AtengWebSocketHandler.SCOPES_ATTR));
        this.roles = extractStringSetAttr(this.attributes.get(AtengWebSocketHandler.ROLES_ATTR));
        this.permissions = extractStringSetAttr(this.attributes.get(AtengWebSocketHandler.PERMISSIONS_ATTR));
        long now = System.currentTimeMillis();
        this.createdTime = now;
        this.lastActiveTime = now;
        this.lastInboundActiveTime = now;
    }

    private static Long extractLongAttr(Object raw) {
        if (raw instanceof Long l) {
            return l;
        }
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String extractStringAttr(Object raw, String fallback) {
        if (raw instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        return fallback;
    }

    private static Set<String> extractStringSetAttr(Object raw) {
        if (raw instanceof Collection<?> col && !col.isEmpty()) {
            Set<String> set = new LinkedHashSet<>(col.size());
            for (Object item : col) {
                if (item != null) {
                    String s = String.valueOf(item).trim();
                    if (!s.isEmpty()) {
                        set.add(s);
                    }
                }
            }
            return set.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(set);
        }
        return Collections.emptySet();
    }

    /**
     * 包装 WebSocket 物理连接为受管会话
     */
    public static RealtimeSession ofWebSocket(SessionKey sessionKey, WebSocketSession session) {
        return ofWebSocket(sessionKey, session, null, null);
    }

    /**
     * 包装 WebSocket 物理连接为受管会话（完整属性）
     */
    public static RealtimeSession ofWebSocket(SessionKey sessionKey,
                                              WebSocketSession session,
                                              Long tenantId,
                                              Map<String, Object> attributes) {
        return new RealtimeSession(sessionKey, ChannelType.WEBSOCKET, session, tenantId, attributes);
    }

    /**
     * 包装 SSE 物理连接为受管会话
     */
    public static RealtimeSession ofSse(SessionKey sessionKey, SseEmitter emitter) {
        return ofSse(sessionKey, emitter, null, null);
    }

    /**
     * 包装 SSE 物理连接为受管会话（完整属性）
     */
    public static RealtimeSession ofSse(SessionKey sessionKey,
                                        SseEmitter emitter,
                                        Long tenantId,
                                        Map<String, Object> attributes) {
        return new RealtimeSession(sessionKey, ChannelType.SSE, emitter, tenantId, attributes);
    }

    /**
     * 获取只读扩展属性视图（禁止外部直接篡改内部容器；写入请使用 {@link #setAttribute} / {@link #removeAttribute}）
     */
    public Map<String, Object> getAttributes() {
        return Collections.unmodifiableMap(attributes);
    }

    /**
     * 获取归属用户标识
     */
    public String getUserId() {
        return sessionKey.getUserId();
    }

    /**
     * 获取端点客户端会话标识
     */
    public String getClientId() {
        return sessionKey.getClientId();
    }

    /**
     * 获取设备类型
     */
    public String getDeviceType() {
        return sessionKey.getDeviceType();
    }

    /**
     * 刷新会话综合活跃时间戳（用于 LRU 配额驱逐参考；不干扰幽灵死链检测的 {@code lastInboundActiveTime}）
     */
    public void updateActiveTime() {
        this.lastActiveTime = System.currentTimeMillis();
    }

    /**
     * 刷新客户端上行活跃时间戳（仅在收到客户端真实文本/二进制/心跳 Ping/Pong 帧时调用，用于精准探测半开死链）
     */
    public void updateInboundActiveTime() {
        long now = System.currentTimeMillis();
        this.lastInboundActiveTime = now;
        this.lastActiveTime = now;
    }

    /**
     * 获取当前物理写装饰器尚待排空的缓冲字节数（无缓冲装饰器或 SSE 返回 0）
     */
    public int getPendingBufferSize() {
        if (channelType == ChannelType.WEBSOCKET && rawSession instanceof AtengWebSocketSessionDecorator decorator) {
            return decorator.getBufferSize();
        }
        return 0;
    }

    /**
     * 判断当前会话是否处于开启活跃状态
     */
    public boolean isOpen() {
        if (closed.get()) {
            return false;
        }
        if (channelType == ChannelType.WEBSOCKET && rawSession instanceof WebSocketSession ws) {
            return ws.isOpen();
        }
        return true;
    }

    /**
     * 统一同步向当前会话下发强类型实时消息
     *
     * @param message 实时业务消息载荷
     * @throws IOException 当底层通道关闭或发送失败时抛出
     */
    public void sendMessage(RealtimeMessage<?> message) throws IOException {
        Objects.requireNonNull(message, "message must not be null");
        if (!isOpen()) {
            throw new IOException("Session is closed: " + sessionKey);
        }
        updateActiveTime();
        if (channelType == ChannelType.WEBSOCKET && rawSession instanceof WebSocketSession ws) {
            String json = JsonUtil.toJsonString(message);
            TextMessage frame = new TextMessage(json);
            if (ws instanceof AtengWebSocketSessionDecorator decorator) {
                decorator.sendMessage(frame, message.isDroppableFlag());
            } else {
                ws.sendMessage(frame);
            }
        } else if (channelType == ChannelType.SSE && rawSession instanceof SseEmitter emitter) {
            sseWriteLock.lock();
            try {
                if (closed.get()) {
                    throw new IOException("SSE session is closed: " + sessionKey);
                }
                boolean success = SseStreamHelper.sendEvent(emitter, message);
                if (!success) {
                    markClosed();
                    throw new IOException("Failed to send message via SSE session: " + sessionKey);
                }
            } finally {
                if (sseWriteLock.isHeldByCurrentThread()) {
                    sseWriteLock.unlock();
                }
            }
        }
    }

    /**
     * 向当前物理会话下发预序列化消息（零重复序列化）
     *
     * @param prepared 预序列化消息载体
     * @throws IOException 当底层通道关闭或发送失败时抛出
     */
    public void sendPrepared(PreparedRealtimeMessage prepared) throws IOException {
        Objects.requireNonNull(prepared, "prepared must not be null");
        if (!isOpen()) {
            throw new IOException("Session is closed: " + sessionKey);
        }
        updateActiveTime();
        if (channelType == ChannelType.WEBSOCKET && rawSession instanceof WebSocketSession ws) {
            TextMessage frame = new TextMessage(prepared.getWsJson());
            if (ws instanceof AtengWebSocketSessionDecorator decorator) {
                decorator.sendMessage(frame, prepared.isDroppable());
            } else {
                ws.sendMessage(frame);
            }
        } else if (channelType == ChannelType.SSE && rawSession instanceof SseEmitter emitter) {
            sseWriteLock.lock();
            try {
                if (closed.get()) {
                    throw new IOException("SSE session is closed: " + sessionKey);
                }
                boolean success = SseStreamHelper.sendPreparedEvent(
                        emitter, prepared.getId(), prepared.getEvent(), prepared.getSseDataPayload());
                if (!success) {
                    markClosed();
                    throw new IOException("Failed to send prepared message via SSE session: " + sessionKey);
                }
            } finally {
                if (sseWriteLock.isHeldByCurrentThread()) {
                    sseWriteLock.unlock();
                }
            }
        }
    }

    /**
     * 串行安全地向当前 SSE 会话下发协议注释帧（如保活探针或建连确认，防止与业务推送并发冲突）
     *
     * @param comment 注释内容
     * @return 是否发送成功
     */
    public boolean sendSseComment(String comment) {
        if (channelType != ChannelType.SSE || !(rawSession instanceof SseEmitter emitter) || !isOpen()) {
            return false;
        }
        sseWriteLock.lock();
        try {
            if (closed.get()) {
                return false;
            }
            boolean sent = SseStreamHelper.sendComment(emitter, comment);
            if (!sent) {
                markClosed();
            }
            return sent;
        } finally {
            if (sseWriteLock.isHeldByCurrentThread()) {
                sseWriteLock.unlock();
            }
        }
    }

    /**
     * 向当前物理会话下发原始文本/JSON 字符串（零反序列化与再序列化开销）
     */
    public void sendRawText(String rawJson) throws IOException {
        sendPrepared(PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    /**
     * 向当前物理会话下发原生二进制数据帧（仅 WebSocket 通道支持）
     */
    public void sendBinary(byte[] payload) throws IOException {
        Objects.requireNonNull(payload, "payload must not be null");
        if (!isOpen()) {
            throw new IOException("Session is closed: " + sessionKey);
        }
        updateActiveTime();
        if (channelType == ChannelType.WEBSOCKET && rawSession instanceof WebSocketSession ws) {
            ws.sendMessage(new org.springframework.web.socket.BinaryMessage(payload));
        } else {
            throw new UnsupportedOperationException("Channel type [" + channelType + "] does not support binary messages: " + sessionKey);
        }
    }

    /**
     * 以默认正常状态码关闭会话
     */
    public void close() {
        close(RealtimeCloseStatus.NORMAL);
    }

    /**
     * 以指定状态码优雅关闭会话
     *
     * @param status 关闭状态码
     */
    public void close(CloseStatus status) {
        if (closed.compareAndSet(false, true)) {
            CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.NORMAL;
            if (channelType == ChannelType.WEBSOCKET && rawSession instanceof WebSocketSession ws) {
                try {
                    if (ws.isOpen()) {
                        ws.close(closeStatus);
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.debug("[Realtime] 关闭 WebSocket 会话异常: sessionKey={}, error={}", sessionKey, t.getMessage());
                }
            } else if (channelType == ChannelType.SSE && rawSession instanceof SseEmitter emitter) {
                sseWriteLock.lock();
                try {
                    emitter.complete();
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    if (SseStreamHelper.isClientAbortException(t)) {
                        log.debug("[Realtime] SSE 客户端主动断开: sessionKey={}", sessionKey);
                    } else {
                        log.debug("[Realtime] 关闭 SSE 会话异常: sessionKey={}, error={}", sessionKey, t.getMessage());
                    }
                } finally {
                    if (sseWriteLock.isHeldByCurrentThread()) {
                        sseWriteLock.unlock();
                    }
                }
            }
        }
    }

    /**
     * 标记会话已关闭
     */
    public void markClosed() {
        closed.set(true);
    }

    /**
     * 判断当前会话是否拥有指定授权范围
     */
    public boolean hasScope(String scope) {
        return scope != null && !scope.isBlank() && scopes.contains(scope.trim());
    }

    /**
     * 判断当前会话是否拥有任意一个指定授权范围
     */
    public boolean hasAnyScope(String... requiredScopes) {
        if (requiredScopes == null || requiredScopes.length == 0 || scopes.isEmpty()) {
            return false;
        }
        for (String scope : requiredScopes) {
            if (hasScope(scope)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断当前会话是否具备指定操作权限码（零 Servlet 上下文依赖）
     */
    public boolean hasPermission(String permission) {
        return permission != null && !permission.isBlank() && permissions.contains(permission.trim());
    }

    /**
     * 判断当前会话是否具备指定角色编码（零 Servlet 上下文依赖）
     */
    public boolean hasRole(String role) {
        return role != null && !role.isBlank() && roles.contains(role.trim());
    }

    /**
     * 读取扩展属性
     */
    public Object getAttribute(String name) {
        return name != null ? attributes.get(name) : null;
    }

    /**
     * 设置扩展属性
     */
    public void setAttribute(String name, Object value) {
        if (name != null) {
            if (value != null) {
                attributes.put(name, value);
            } else {
                attributes.remove(name);
            }
        }
    }

    /**
     * 移除扩展属性
     */
    public Object removeAttribute(String name) {
        return name != null ? attributes.remove(name) : null;
    }
}
