package io.github.atengk.boot.web.filter;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * 长耗时慢请求告警 Spring 领域事件
 * 当单次 HTTP 请求（含非流式异步请求）耗时达到或超过配置阈值时由 {@link SlowRequestFilter} 发布，
 * 便于业务侧统一对接告警通知或自定义度量指标
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Getter
public class SlowRequestEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * HTTP 请求方法（如 GET、POST）
     */
    private final String method;

    /**
     * 请求 URI（已剥离控制字符防注入）
     */
    private final String uri;

    /**
     * HTTP 响应状态码
     */
    private final int status;

    /**
     * 实际耗时（毫秒）
     */
    private final long costMillis;

    /**
     * 慢请求判定阈值（毫秒）
     */
    private final long thresholdMillis;

    /**
     * 客户端真实 IP
     */
    private final String clientIp;

    /**
     * 全链路追踪标识
     */
    private final String traceId;

    public SlowRequestEvent(Object source,
                            String method,
                            String uri,
                            int status,
                            long costMillis,
                            long thresholdMillis,
                            String clientIp,
                            String traceId) {
        super(source);
        this.method = method;
        this.uri = uri;
        this.status = status;
        this.costMillis = costMillis;
        this.thresholdMillis = thresholdMillis;
        this.clientIp = clientIp;
        this.traceId = traceId;
    }
}
