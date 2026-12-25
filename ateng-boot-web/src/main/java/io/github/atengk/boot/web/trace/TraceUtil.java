package io.github.atengk.boot.web.trace;

import io.github.atengk.boot.core.util.IdUtil;
import org.slf4j.MDC;

/**
 * 全链路追踪门面工具类
 * 提供 MDC traceId 的安全校验读取、写入、自动生成、作用域自动还原及确定性清理门面
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class TraceUtil {

    private static final int DEFAULT_MAX_LENGTH = 128;

    private TraceUtil() {
    }

    /**
     * 获取当前线程绑定的链路追踪标识 traceId
     *
     * @return 当前链路追踪标识，未绑定时返回 null
     */
    public static String getTraceId() {
        return MDC.get(TraceFilter.MDC_TRACE_ID_KEY);
    }

    /**
     * 获取当前线程的 traceId；若当前未绑定则自动生成 32 位安全 UUID 并写入 MDC 后返回
     *
     * @return 非空链路追踪标识
     */
    public static String getOrGenerateTraceId() {
        String current = getTraceId();
        if (current != null && !current.isBlank()) {
            return current;
        }
        String generated = IdUtil.fastSimpleUUID();
        MDC.put(TraceFilter.MDC_TRACE_ID_KEY, generated);
        return generated;
    }

    /**
     * 为当前线程安全绑定指定的 traceId（自动校验拒绝 CRLF/控制字符防日志注入，空串时清理）
     *
     * @param traceId 链路追踪标识
     * @throws IllegalArgumentException 当 traceId 包含控制字符或长度超出安全上限时抛出
     */
    public static void setTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            clear();
            return;
        }
        String trimmed = traceId.trim();
        if (!TraceFilter.isValidTraceId(trimmed, DEFAULT_MAX_LENGTH)) {
            throw new IllegalArgumentException("非法 traceId（仅允许 [a-zA-Z0-9._:-] 且长度不超过 " + DEFAULT_MAX_LENGTH + "）");
        }
        MDC.put(TraceFilter.MDC_TRACE_ID_KEY, trimmed);
    }

    /**
     * 开启受管链路追踪作用域，退出 try-with-resources 时自动无损还原此前外层线程的 traceId
     *
     * @param traceId 本作用域内生效的 traceId（为空时自动生成 32 位 UUID）
     * @return 可自动关闭的作用域句柄
     */
    public static TraceScope openScope(String traceId) {
        String previous = MDC.get(TraceFilter.MDC_TRACE_ID_KEY);
        String effective = (traceId != null && !traceId.isBlank()) ? traceId.trim() : IdUtil.fastSimpleUUID();
        if (!TraceFilter.isValidTraceId(effective, DEFAULT_MAX_LENGTH)) {
            throw new IllegalArgumentException("非法 traceId（仅允许 [a-zA-Z0-9._:-] 且长度不超过 " + DEFAULT_MAX_LENGTH + "）");
        }
        MDC.put(TraceFilter.MDC_TRACE_ID_KEY, effective);
        return new TraceScope(previous);
    }

    /**
     * 清理当前线程绑定的 traceId
     */
    public static void clear() {
        MDC.remove(TraceFilter.MDC_TRACE_ID_KEY);
    }

    /**
     * 链路追踪自动还原作用域句柄
     */
    public static final class TraceScope implements AutoCloseable {

        private final String previousTraceId;
        private boolean closed;

        private TraceScope(String previousTraceId) {
            this.previousTraceId = previousTraceId;
        }

        @Override
        public void close() {
            if (this.closed) {
                return;
            }
            this.closed = true;
            if (this.previousTraceId != null) {
                MDC.put(TraceFilter.MDC_TRACE_ID_KEY, this.previousTraceId);
            } else {
                MDC.remove(TraceFilter.MDC_TRACE_ID_KEY);
            }
        }
    }
}
