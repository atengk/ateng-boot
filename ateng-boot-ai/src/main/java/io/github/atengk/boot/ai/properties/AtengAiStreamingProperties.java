package io.github.atengk.boot.ai.properties;

import lombok.Data;

import java.time.Duration;

/**
 * AI 流式推流（SSE）响应防缓冲与传输超时强类型配置属性
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
public class AtengAiStreamingProperties {

    /**
     * 是否自动为 SSE 响应注入防反向代理缓冲头（默认 true，输出 X-Accel-Buffering: no 与禁止代理缓存头）
     */
    private boolean antiBufferingEnabled = true;

    /**
     * 反向代理防缓冲 HTTP 响应头名称
     */
    private String antiBufferingHeader = "X-Accel-Buffering";

    /**
     * 反向代理防缓冲 HTTP 响应头取值
     */
    private String antiBufferingValue = "no";

    /**
     * 是否同时注入 Cache-Control: no-cache, no-transform 防止 CDN/网关合包缓存（默认 true）
     */
    private boolean disableProxyCache = true;

    /**
     * 默认创建 SseEmitter 时的连接超时时长（默认 5 分钟）
     */
    private Duration defaultTimeout = Duration.ofMinutes(5);
}
