package io.github.atengk.boot.realtime.sse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;

/**
 * 工业级增强 SSE 发射器
 * <p>
 * 继承 Spring 原生 {@link SseEmitter} 并在响应头提交阶段自动注入生产级反向代理防缓冲响应头：
 * <ul>
 *     <li>{@code Content-Type: text/event-stream;charset=UTF-8}（显式指定 UTF-8 防中文乱码）；</li>
 *     <li>{@code X-Accel-Buffering: no}（彻底关闭 Nginx / APISIX / Ingress-Nginx 响应缓冲，保障实时首包直达）；</li>
 *     <li>{@code Cache-Control: no-cache, no-transform}（禁止 CDN / 中间代理缓存或 gzip 二次压缩破坏流式分块）；</li>
 *     <li>{@code Connection: keep-alive}。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class AtengSseEmitter extends SseEmitter {

    private static final MediaType TEXT_EVENT_STREAM_UTF8 = new MediaType("text", "event-stream", StandardCharsets.UTF_8);

    public AtengSseEmitter() {
        super();
    }

    public AtengSseEmitter(Long timeout) {
        super(timeout);
    }

    @Override
    protected void extendResponse(ServerHttpResponse outputMessage) {
        super.extendResponse(outputMessage);
        HttpHeaders headers = outputMessage.getHeaders();
        headers.setContentType(TEXT_EVENT_STREAM_UTF8);
        headers.set("X-Accel-Buffering", "no");
        headers.set(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform");
        headers.set(HttpHeaders.CONNECTION, "keep-alive");
    }
}
