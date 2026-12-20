package io.github.atengk.boot.sample.webhook.config;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.atengk.boot.core.util.AsyncUtil;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 离线回环模式嵌入式本地 Webhook 模拟接收服务端（{@code !local} 生效）
 * <p>
 * 基于 JDK 原生 {@link HttpServer} 在回环网卡随机端口启动，复用 Core 受管执行器处理并发请求，
 * 模拟合作方 200 正常接收、302 恶意内网跳转、429 限流 {@code Retry-After}、503 维护不可用、400 协议错、
 * 64KB 超大恶意响应流与二进制响应体，支撑全部 4 大控制器 100% 离线自洽演示与集成测试。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
@Component
@Profile("!local")
public class EmbeddedWebhookReceiverServer implements InitializingBean, DisposableBean {

    private static final int MAX_RECORDED_CALLBACKS = 100;
    private static final byte[] OVERSIZED_BYTES = buildOversizedBytes();
    private static final byte[] BINARY_BYTES = new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00, 0x01, 0x02, 0x03};

    private final ReentrantLock lock = new ReentrantLock();
    private final Deque<RecordedCallback> recordedCallbacks = new ArrayDeque<>(MAX_RECORDED_CALLBACKS);
    private final AtomicInteger receivedCount = new AtomicInteger(0);

    private HttpServer httpServer;
    private int port;

    @Override
    public void afterPropertiesSet() throws Exception {
        this.httpServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        this.httpServer.setExecutor(AsyncUtil.getExecutor());
        this.httpServer.createContext("/receiver/ok", exchange ->
                handleJson(exchange, 200, null, "{\"accepted\":true,\"channel\":\"partner-order-gateway\"}"));
        this.httpServer.createContext("/receiver/slow-ok", exchange -> {
            try {
                Thread.sleep(60L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            handleJson(exchange, 200, null, "{\"accepted\":true,\"channel\":\"slow-erp-gateway\"}");
        });
        this.httpServer.createContext("/receiver/redirect-302", exchange ->
                handleJson(exchange, 302,
                        Map.of("Location", "http://169.254.169.254/latest/meta-data/"),
                        "redirect blocked demo"));
        this.httpServer.createContext("/receiver/rate-limit-429", exchange ->
                handleJson(exchange, 429,
                        Map.of("Retry-After", "45"),
                        "{\"error\":\"rate_limited\",\"retryAfterSeconds\":45}"));
        this.httpServer.createContext("/receiver/unavailable-503", exchange ->
                handleJson(exchange, 503,
                        Map.of("Retry-After", "30"),
                        "{\"error\":\"service_unavailable\"}"));
        this.httpServer.createContext("/receiver/bad-request-400", exchange ->
                handleJson(exchange, 400, null, "{\"error\":\"invalid_order_schema\"}"));
        this.httpServer.createContext("/receiver/oversized", this::handleOversized);
        this.httpServer.createContext("/receiver/binary", this::handleBinary);
        this.httpServer.start();
        this.port = this.httpServer.getAddress().getPort();
        log.info("Sample 嵌入式离线 Webhook 接收服务端已启动: http://127.0.0.1:{}", this.port);
    }

    @Override
    public void destroy() {
        if (this.httpServer != null) {
            this.httpServer.stop(0);
            log.info("Sample 嵌入式离线 Webhook 接收服务端已关闭");
        }
    }

    /**
     * 获取指定接收路由路径的本地回环完整 URL
     *
     * @param path 接收路径（如 {@code /receiver/ok}）
     * @return 完整回环 HTTP URL
     */
    public String getUrl(String path) {
        String normalizedPath = path.startsWith("/") ? path : "/" + path;
        return "http://127.0.0.1:" + port + normalizedPath;
    }

    /**
     * 获取当前累计接收到的出站 Webhook 请求总数
     *
     * @return 接收请求总次数
     */
    public int getReceivedCount() {
        return receivedCount.get();
    }

    /**
     * 获取最近一条收到的回调请求快照（无记录返回 null）
     *
     * @return 最近一条回调请求快照
     */
    public RecordedCallback getLatestCallback() {
        lock.lock();
        try {
            return recordedCallbacks.peekFirst();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 获取按最新倒序排列的有界接收记录列表
     *
     * @return 只读回调记录列表
     */
    public List<RecordedCallback> getCallbacks() {
        lock.lock();
        try {
            return Collections.unmodifiableList(new ArrayList<>(recordedCallbacks));
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 清空内存接收日志与计数器（供集成测试隔离现场使用）
     */
    public void clearCallbacks() {
        receivedCount.set(0);
        lock.lock();
        try {
            recordedCallbacks.clear();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void handleJson(HttpExchange exchange,
                            int statusCode,
                            Map<String, String> extraHeaders,
                            String body) throws IOException {
        recordExchange(exchange);
        if (extraHeaders != null) {
            Headers respHeaders = exchange.getResponseHeaders();
            extraHeaders.forEach(respHeaders::set);
        }
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void handleOversized(HttpExchange exchange) throws IOException {
        recordExchange(exchange);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
        exchange.sendResponseHeaders(200, OVERSIZED_BYTES.length);
        try (OutputStream os = exchange.getResponseBody()) {
            // 分块写出，便于客户端读满 16KB 后调用 abort() 时立即中断响应流
            int offset = 0;
            while (offset < OVERSIZED_BYTES.length) {
                int len = Math.min(4096, OVERSIZED_BYTES.length - offset);
                os.write(OVERSIZED_BYTES, offset, len);
                os.flush();
                offset += len;
            }
        } catch (IOException ignored) {
            // 客户端流式上限截断主动 abort 属于预期行为
        }
    }

    private void handleBinary(HttpExchange exchange) throws IOException {
        recordExchange(exchange);
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(200, BINARY_BYTES.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(BINARY_BYTES);
        }
    }

    private void recordExchange(HttpExchange exchange) throws IOException {
        String rawBody;
        try (InputStream is = exchange.getRequestBody()) {
            rawBody = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        exchange.getRequestHeaders().forEach((k, v) -> {
            if (v != null && !v.isEmpty()) {
                headers.put(k, String.join(",", v));
            }
        });
        RecordedCallback callback = new RecordedCallback(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                Collections.unmodifiableMap(headers),
                rawBody,
                Instant.now()
        );
        receivedCount.incrementAndGet();
        lock.lock();
        try {
            while (recordedCallbacks.size() >= MAX_RECORDED_CALLBACKS) {
                recordedCallbacks.removeLast();
            }
            recordedCallbacks.addFirst(callback);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private static byte[] buildOversizedBytes() {
        String chunk = "OVERFLOW_PAYLOAD_LINE_FOR_16KB_TRUNCATION_VERIFICATION_0123456789ABCDEF\n";
        byte[] chunkBytes = chunk.getBytes(StandardCharsets.US_ASCII);
        byte[] out = new byte[64 * 1024];
        for (int pos = 0; pos < out.length; pos += chunkBytes.length) {
            int copyLen = Math.min(chunkBytes.length, out.length - pos);
            System.arraycopy(chunkBytes, 0, out, pos, copyLen);
        }
        return out;
    }

    /**
     * 嵌入式接收端捕获的只读回调快照
     */
    @Getter
    public static final class RecordedCallback {
        private final String method;
        private final String path;
        private final Map<String, String> headers;
        private final String rawBody;
        private final Instant receivedAt;

        private RecordedCallback(String method,
                                 String path,
                                 Map<String, String> headers,
                                 String rawBody,
                                 Instant receivedAt) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.rawBody = rawBody;
            this.receivedAt = receivedAt;
        }
    }
}
