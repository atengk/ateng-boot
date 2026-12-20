package io.github.atengk.boot.http.constant;

/**
 * HTTP 模块内部系统常量与私有控制头契约
 *
 * @author Ateng
 * @since 2026-10-21
 */
public final class HttpConstants {

    private HttpConstants() {
    }

    /**
     * 单次请求上下文透传控制内部标记头（用于在拦截器链路中传递并在出站前严格剥离）
     */
    public static final String HEADER_PROPAGATE_CONTEXT_OVERRIDE = "X-Ateng-Internal-Propagate-Context";

    /**
     * 单次请求 TraceId 透传控制内部标记头（用于在拦截器链路中传递并在出站前严格剥离）
     */
    public static final String HEADER_PROPAGATE_TRACE_ID_OVERRIDE = "X-Ateng-Internal-Propagate-Trace-Id";

    /**
     * 单次请求目标客户端名称内部标记头（用于在拦截器链路中传递并在出站前严格剥离）
     */
    public static final String HEADER_CLIENT_NAME_OVERRIDE = "X-Ateng-Internal-Client-Name";

    /**
     * 单次大文件流式传输通道内部标记头（用于告知日志拦截器旁路 Body 缓冲，守护零内存缓冲不变量并在出站前严格剥离）
     */
    public static final String HEADER_STREAM_TRANSFER = "X-Ateng-Internal-Stream-Transfer";
}
