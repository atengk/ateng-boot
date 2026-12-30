package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.realtime.enums.BufferOverflowPolicy;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 并发安全 WebSocketHandler 装饰器
 * <p>
 * 自动为底层物理 WebSocketSession 统装 {@link AtengWebSocketSessionDecorator}（ReentrantLock 虚拟线程友好），
 * 内置排队缓冲队列限制与发送超时保护，彻底杜绝并发写入时因底层容器抛出 TEXT_PARTIAL_WRITING 导致连接意外掐断。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class ConcurrentWebSocketHandlerDecorator extends WebSocketHandlerDecorator {

    /**
     * 会话属性中绑定的并发安全装饰器 Session 键名
     */
    public static final String CONCURRENT_SESSION_ATTR = "ATENG_CONCURRENT_SESSION";

    private final int sendTimeLimit;
    private final int bufferSizeLimit;
    private final BufferOverflowPolicy overflowPolicy;
    private final RealtimeMetricsRecorder metricsRecorder;
    private final Map<String, WebSocketSession> sessionRegistry = new ConcurrentHashMap<>();

    public ConcurrentWebSocketHandlerDecorator(WebSocketHandler delegate, int sendTimeLimit, int bufferSizeLimit) {
        this(delegate, sendTimeLimit, bufferSizeLimit, BufferOverflowPolicy.CLOSE, RealtimeMetricsRecorder.NOOP);
    }

    public ConcurrentWebSocketHandlerDecorator(WebSocketHandler delegate,
                                               int sendTimeLimit,
                                               int bufferSizeLimit,
                                               BufferOverflowPolicy overflowPolicy) {
        this(delegate, sendTimeLimit, bufferSizeLimit, overflowPolicy, RealtimeMetricsRecorder.NOOP);
    }

    public ConcurrentWebSocketHandlerDecorator(WebSocketHandler delegate,
                                               int sendTimeLimit,
                                               int bufferSizeLimit,
                                               BufferOverflowPolicy overflowPolicy,
                                               RealtimeMetricsRecorder metricsRecorder) {
        super(delegate);
        this.sendTimeLimit = sendTimeLimit;
        this.bufferSizeLimit = bufferSizeLimit;
        this.overflowPolicy = overflowPolicy != null ? overflowPolicy : BufferOverflowPolicy.CLOSE;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        WebSocketSession concurrentSession = new AtengWebSocketSessionDecorator(
                session, sendTimeLimit, bufferSizeLimit, overflowPolicy, metricsRecorder);
        if (session.getAttributes() != null) {
            session.getAttributes().put(CONCURRENT_SESSION_ATTR, concurrentSession);
        }
        sessionRegistry.put(session.getId(), concurrentSession);
        log.trace("[Realtime] 装配并发安全装饰器 Session: sessionId={}, sendTimeLimit={}ms, bufferSizeLimit={}B, overflowPolicy={}",
                session.getId(), sendTimeLimit, bufferSizeLimit, overflowPolicy);
        super.afterConnectionEstablished(concurrentSession);
    }

    @Override
    public void handleMessage(WebSocketSession session, WebSocketMessage<?> message) throws Exception {
        WebSocketSession concurrentSession = getConcurrentSession(session);
        super.handleMessage(concurrentSession, message);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
        WebSocketSession concurrentSession = getConcurrentSession(session);
        super.handleTransportError(concurrentSession, exception);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
        WebSocketSession concurrentSession = sessionRegistry.remove(session.getId());
        if (concurrentSession == null) {
            concurrentSession = getConcurrentSession(session);
        }
        if (session.getAttributes() != null) {
            session.getAttributes().remove(CONCURRENT_SESSION_ATTR);
        }
        super.afterConnectionClosed(concurrentSession, closeStatus);
    }

    /**
     * 从会话属性或本地注册表中检索已装饰的并发安全 Session
     */
    public WebSocketSession getConcurrentSession(WebSocketSession session) {
        if (session instanceof AtengWebSocketSessionDecorator || session instanceof ConcurrentWebSocketSessionDecorator) {
            return session;
        }
        if (session.getAttributes() != null) {
            WebSocketSession concurrentSession = (WebSocketSession) session.getAttributes().get(CONCURRENT_SESSION_ATTR);
            if (concurrentSession != null) {
                return concurrentSession;
            }
        }
        WebSocketSession concurrentSession = sessionRegistry.get(session.getId());
        return concurrentSession != null ? concurrentSession : session;
    }
}
