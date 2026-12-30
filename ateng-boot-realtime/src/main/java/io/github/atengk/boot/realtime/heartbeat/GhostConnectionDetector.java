package io.github.atengk.boot.realtime.heartbeat;

import io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.WebSocketSession;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 幽灵连接与死链安全排空心跳探针
 * <p>
 * 周期性扫描受管会话活跃状态：
 * <ol>
 *     <li>WebSocket 通道严格基于客户端上行活跃时间 {@code lastInboundActiveTime} 判定幽灵死链
 *         （彻底消除服务端高频下行推送掩盖半开 TCP 死链的盲区），超时即以 4004 状态码实例级 CAS 排空，否则下发协议 Ping 帧；</li>
 *     <li>SSE 通道经由会话级串行写锁下发 {@code :keepalive} 保活注释帧（豁免上行静默误杀），写失败时立即回收死链；</li>
 *     <li>调度资源优先复用 Spring {@link TaskScheduler}，缺省收敛至 Core 受管 {@link AsyncExecutorFactory#createScheduledExecutor}。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class GhostConnectionDetector implements SmartLifecycle {

    private final RealtimeProperties properties;
    private final RealtimeSessionManager sessionManager;
    private final ObjectProvider<TaskScheduler> taskSchedulerProvider;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile ScheduledFuture<?> externalScheduledFuture;
    private volatile ThreadPoolTaskScheduler ownedScheduler;

    public GhostConnectionDetector(RealtimeProperties properties, RealtimeSessionManager sessionManager) {
        this(properties, sessionManager, null);
    }

    public GhostConnectionDetector(RealtimeProperties properties,
                                   RealtimeSessionManager sessionManager,
                                   ObjectProvider<TaskScheduler> taskSchedulerProvider) {
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.sessionManager = sessionManager;
        this.taskSchedulerProvider = taskSchedulerProvider;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Duration interval = properties.getHeartbeat().getInterval();
        long intervalMillis = (interval != null && !interval.isZero() && !interval.isNegative())
                ? interval.toMillis()
                : 25_000L;
        Duration effectiveInterval = Duration.ofMillis(intervalMillis);

        TaskScheduler external = resolveExternalScheduler();
        if (external != null) {
            this.externalScheduledFuture = external.scheduleAtFixedRate(
                    this::detectAndHeartbeat, Instant.now().plus(effectiveInterval), effectiveInterval);
            log.info("[Realtime] 幽灵死链心跳探测器启动成功（复用 Spring TaskScheduler）: interval={}ms, idleTimeout={}ms",
                    intervalMillis, properties.getHeartbeat().getIdleTimeout().toMillis());
            return;
        }

        ThreadPoolTaskScheduler scheduler = AsyncExecutorFactory.createScheduledExecutor(
                "realtime-ghost-detector", 1, Duration.ofSeconds(3));
        scheduler.initialize();
        this.ownedScheduler = scheduler;
        scheduler.scheduleAtFixedRate(this::detectAndHeartbeat, Instant.now().plus(effectiveInterval), effectiveInterval);
        log.info("[Realtime] 幽灵死链心跳探测器启动成功（Core 受管调度器）: interval={}ms, idleTimeout={}ms",
                intervalMillis, properties.getHeartbeat().getIdleTimeout().toMillis());
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ScheduledFuture<?> future = this.externalScheduledFuture;
        this.externalScheduledFuture = null;
        if (future != null) {
            future.cancel(false);
        }
        ThreadPoolTaskScheduler scheduler = this.ownedScheduler;
        this.ownedScheduler = null;
        if (scheduler != null) {
            scheduler.shutdown();
        }
        log.info("[Realtime] 幽灵死链心跳探测器已安全停止");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        // 晚于优雅停机处理器停机（停机处理器也会主动提前调用 stop() 中止心跳探测）
        return Integer.MAX_VALUE - 1100;
    }

    /**
     * 执行单次死链探测与心跳保活下发
     */
    public void detectAndHeartbeat() {
        if (sessionManager == null) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            long idleTimeoutMillis = properties.getHeartbeat().getIdleTimeout().toMillis();
            List<RealtimeSession> allSessions = sessionManager.getAllSessions();

            for (RealtimeSession session : allSessions) {
                if (session.getChannelType() == ChannelType.SSE) {
                    sendSseHeartbeatProbe(session);
                } else {
                    handleWebSocketSession(session, now, idleTimeoutMillis);
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.error("[Realtime] 幽灵死链探测调度执行异常: {}", t.getMessage(), t);
        }
    }

    private void handleWebSocketSession(RealtimeSession session, long now, long idleTimeoutMillis) {
        // 严格依据客户端上行活跃时间判定空闲超时，杜绝服务端高频推送掩盖半开幽灵连接
        long idleMillis = now - session.getLastInboundActiveTime();
        if (idleMillis > idleTimeoutMillis) {
            log.warn("[Realtime] 探测到幽灵死链，强制安全排空: sessionKey={}, idleMillis={}ms, channel={}",
                    session.getSessionKey(), idleMillis, session.getChannelType());
            sessionManager.removeAndClose(session.getSessionKey(), session, RealtimeCloseStatus.IDLE_TIMEOUT);
            return;
        }
        if (session.getRawSession() instanceof WebSocketSession ws) {
            try {
                if (ws.isOpen()) {
                    ws.sendMessage(new PingMessage(ByteBuffer.wrap(new byte[]{0})));
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime] WebSocket 协议 Ping 发送失败: sessionKey={}", session.getSessionKey());
            }
        }
    }

    private void sendSseHeartbeatProbe(RealtimeSession session) {
        if (!session.isOpen()) {
            sessionManager.removeAndClose(session.getSessionKey(), session, RealtimeCloseStatus.IDLE_TIMEOUT);
            return;
        }
        boolean sent = session.sendSseComment("keepalive");
        if (!sent) {
            log.debug("[Realtime] SSE 保活注释发送失败，立即回收死链会话: sessionKey={}", session.getSessionKey());
            sessionManager.removeAndClose(session.getSessionKey(), session, RealtimeCloseStatus.IDLE_TIMEOUT);
        }
    }

    private TaskScheduler resolveExternalScheduler() {
        if (taskSchedulerProvider != null) {
            return taskSchedulerProvider.orderedStream().findFirst().orElse(null);
        }
        return null;
    }
}
