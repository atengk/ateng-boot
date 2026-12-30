package io.github.atengk.boot.realtime.sse;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.EOFException;
import java.nio.channels.ClosedChannelException;
import java.time.Duration;
import java.util.Locale;

/**
 * 实时流式事件（SSE）专职命令式流助手
 * <p>
 * 面向大模型 Token-by-Token 打字机输出、异步长任务进度推流与广播场景，
 * 统一签发注入反代防缓冲响应头的 {@link AtengSseEmitter}，对 {@code id}/{@code event}/{@code comment}
 * 执行 CRLF 协议帧注入清洗，内置静默识别客户端断开异常（含 Spring 6.1 {@code AsyncRequestNotUsableException}、
 * {@code ClientAbortException}、{@code EOFException} 与 {@code ClosedChannelException}）并穿透致命 {@link VirtualMachineError}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public final class SseStreamHelper {

    /**
     * 默认 SSE 生产级超时时间 (30 分钟)
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(30);

    private SseStreamHelper() {
    }

    /**
     * 快速创建带有默认 30 分钟超时的 {@link AtengSseEmitter} 实例
     */
    public static SseEmitter create() {
        return create(DEFAULT_TIMEOUT);
    }

    /**
     * 创建指定超时时长的 {@link AtengSseEmitter} 实例
     *
     * @param timeout 超时时长（若为 null、0 或负数则表示不超时）
     */
    public static SseEmitter create(Duration timeout) {
        long timeoutMillis = (timeout != null && !timeout.isZero() && !timeout.isNegative())
                ? timeout.toMillis()
                : 0L;
        return create(timeoutMillis);
    }

    /**
     * 创建指定毫秒超时的 {@link AtengSseEmitter} 实例（自动注入反代防缓冲响应头）
     *
     * @param timeoutMillis 超时毫秒数（0 表示不超时）
     */
    public static SseEmitter create(long timeoutMillis) {
        SseEmitter emitter = new AtengSseEmitter(timeoutMillis);
        initDefaultCallbacks(emitter);
        return emitter;
    }

    private static void initDefaultCallbacks(SseEmitter emitter) {
        emitter.onCompletion(() -> log.debug("[Realtime] SSE 传输连接自然完成"));
        emitter.onTimeout(() -> {
            log.debug("[Realtime] SSE 传输连接超时");
            try {
                emitter.complete();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
            }
        });
        emitter.onError(t -> {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            if (isClientAbortException(t)) {
                log.debug("[Realtime] SSE 客户端主动关闭连接: {}", t.getMessage());
            } else {
                log.warn("[Realtime] SSE 发生传输异常: {}", t.getMessage());
            }
        });
    }

    /**
     * 向客户端发送纯文本分块（面向大模型打字机流式 Token 推送）
     */
    public static boolean sendChunk(SseEmitter emitter, String chunk) {
        if (emitter == null || chunk == null) {
            return false;
        }
        try {
            emitter.send(chunk);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            handleSseError(emitter, t);
            return false;
        }
    }

    /**
     * 向客户端发送具名事件与结构化数据
     */
    public static boolean sendEvent(SseEmitter emitter, String eventName, Object data) {
        if (emitter == null) {
            return false;
        }
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event();
            String safeEvent = sanitizeControlField(eventName);
            if (!safeEvent.isEmpty()) {
                builder.name(safeEvent);
            }
            builder.data(formatDataPayload(data));
            emitter.send(builder);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            handleSseError(emitter, t);
            return false;
        }
    }

    /**
     * 向客户端发送标准化 RealtimeMessage 载荷事件
     */
    public static boolean sendEvent(SseEmitter emitter, RealtimeMessage<?> message) {
        if (emitter == null || message == null) {
            return false;
        }
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event();
            String safeId = sanitizeControlField(message.getId());
            if (!safeId.isEmpty()) {
                builder.id(safeId);
            }
            String safeEvent = sanitizeControlField(message.getEvent());
            if (!safeEvent.isEmpty()) {
                builder.name(safeEvent);
            }
            builder.data(formatDataPayload(message.getData()));
            emitter.send(builder);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            handleSseError(emitter, t);
            return false;
        }
    }

    /**
     * 使用预序列化字符串直接推送 SSE 事件（避免多会话广播时重复 JSON 序列化）
     */
    public static boolean sendPreparedEvent(SseEmitter emitter,
                                            String id,
                                            String eventName,
                                            String preSerializedData) {
        if (emitter == null) {
            return false;
        }
        try {
            SseEmitter.SseEventBuilder builder = SseEmitter.event();
            String safeId = sanitizeControlField(id);
            if (!safeId.isEmpty()) {
                builder.id(safeId);
            }
            String safeEvent = sanitizeControlField(eventName);
            if (!safeEvent.isEmpty()) {
                builder.name(safeEvent);
            }
            builder.data(preSerializedData != null ? preSerializedData : "");
            emitter.send(builder);
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            handleSseError(emitter, t);
            return false;
        }
    }

    /**
     * 向客户端下发协议注释（如保活探针注释帧 :keepalive\n\n，自动清洗 CRLF 防帧注入）
     */
    public static boolean sendComment(SseEmitter emitter, String comment) {
        if (emitter == null) {
            return false;
        }
        try {
            String safeComment = sanitizeControlField(comment);
            emitter.send(SseEmitter.event().comment(!safeComment.isEmpty() ? safeComment : "keepalive"));
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            handleSseError(emitter, t);
            return false;
        }
    }

    /**
     * 优雅正常结束流
     */
    public static void complete(SseEmitter emitter) {
        if (emitter == null) {
            return;
        }
        try {
            emitter.complete();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            if (isClientAbortException(t)) {
                log.debug("[Realtime] SSE 客户端已提前断开，完成静默关闭: {}", t.getMessage());
            } else {
                log.trace("[Realtime] SSE 完成关闭异常: {}", t.getMessage());
            }
        }
    }

    /**
     * 异常结束流（若异常为客户端主动中止，则降级为正常静默关闭，避免触发全局异常拦截与日志风暴）
     */
    public static void completeWithError(SseEmitter emitter, Throwable error) {
        if (emitter == null) {
            return;
        }
        try {
            if (isClientAbortException(error)) {
                log.debug("[Realtime] SSE 客户端已中止，跳过错误派发并静默关闭: {}", error != null ? error.getMessage() : "null");
                emitter.complete();
            } else {
                emitter.completeWithError(error != null ? error : new RuntimeException("Unknown SSE error"));
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
        }
    }

    /**
     * 深度判定异常是否归因于客户端主动断开连接（如浏览器关闭标签页、取消 Fetch、Spring 6.1 AsyncRequestNotUsableException 等）
     */
    public static boolean isClientAbortException(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth++ < 16) {
            if (current instanceof EOFException || current instanceof ClosedChannelException) {
                return true;
            }
            String className = current.getClass().getName();
            if (className.contains("ClientAbortException")
                    || className.contains("AsyncRequestNotUsableException")
                    || className.contains("EofException")) {
                return true;
            }
            String msg = current.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("broken pipe")
                        || lower.contains("connection reset")
                        || lower.contains("connection was aborted")
                        || lower.contains("established connection was aborted")
                        || lower.contains("stream closed")
                        || lower.contains("responsebodyemitter has already completed")
                        || lower.contains("async request timed out")
                        || lower.contains("远程主机强迫关闭了一个现有的连接")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 清洗 SSE 协议控制字段（id / event / comment）中的 {@code \r}、{@code \n} 与 {@code \0}，彻底杜绝协议帧注入攻击
     */
    public static String sanitizeControlField(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder sb = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') {
                if (sb == null) {
                    sb = new StringBuilder(value.length());
                    sb.append(value, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        String cleaned = sb != null ? sb.toString() : value;
        return cleaned.trim();
    }

    private static void handleSseError(SseEmitter emitter, Throwable t) {
        if (isClientAbortException(t)) {
            log.debug("[Realtime] SSE 客户端主动断开，静默完成: {}", t.getMessage());
            try {
                emitter.complete();
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError err) {
                    throw err;
                }
            }
        } else {
            log.warn("[Realtime] SSE 发送异常: {}", t.getMessage());
        }
    }

    /**
     * 格式化数据载荷（字符串原样直出，POJO 自动序列化为 JSON，null 转换为空串）
     */
    public static String formatDataPayload(Object data) {
        if (data == null) {
            return "";
        }
        if (data instanceof CharSequence) {
            return data.toString();
        }
        return JsonUtil.toJsonString(data);
    }
}
