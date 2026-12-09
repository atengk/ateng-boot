package io.github.atengk.boot.webhook.transport;

import io.github.atengk.boot.core.util.VersionUtil;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.DisposableBean;

import javax.net.ssl.SSLException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * 物理隔离的 Apache HttpClient 5 Webhook 安全传输内核
 * <p>
 * 独立构建专属 {@link PoolingHttpClientConnectionManager} 与 {@link CloseableHttpClient}，
 * 显式禁用 3xx 自动重定向与底层隐式重试，强制严格 TLS 校验证书与主机名，并在响应体读取触达字节上限时即时中止连接防 OOM。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class WebhookHttpTransport implements AutoCloseable, DisposableBean {

    private static final String GROUP_ID = "io.github.atengk";
    private static final String ARTIFACT_ID = "ateng-boot-webhook";
    private static final String RETRY_AFTER_HEADER = "Retry-After";
    private static final String TRUNCATED_SUFFIX = "... [truncated]";
    private static final String BINARY_CONTENT_PLACEHOLDER = "[binary content omitted]";
    private static final int STREAM_BUFFER_SIZE = 4096;

    private final WebhookProperties properties;
    private final CloseableHttpClient httpClient;
    private final String userAgent;

    /**
     * 基于配置属性构建独立隔离的 HttpClient 5 传输引擎
     *
     * @param properties Webhook 强类型配置属性
     */
    public WebhookHttpTransport(WebhookProperties properties) {
        this.properties = properties;
        this.userAgent = resolveUserAgent(properties);
        this.httpClient = buildHttpClient(properties, this.userAgent);
    }

    /**
     * 向指定目标 URI 发送单次 POST JSON 物理请求
     *
     * @param targetUri           目标端点 URI
     * @param payloadBytes        已固化的 UTF-8 JSON 字节数组
     * @param outboundHeaders     待注入的出站请求头（含协议头与已校验自定义头）
     * @param readTimeoutOverride 可选单次读取超时覆盖（受全局 maxReadTimeout 硬封顶）
     * @return 单次传输执行结果 {@link TransportOutcome}
     */
    public TransportOutcome execute(URI targetUri,
                                    byte[] payloadBytes,
                                    Map<String, String> outboundHeaders,
                                    Duration readTimeoutOverride) {
        WebhookProperties.PoolProperties pool = properties.getPool();
        Duration effectiveReadTimeout = resolveEffectiveReadTimeout(pool, readTimeoutOverride);

        HttpPost httpPost = new HttpPost(targetUri);
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.of(pool.getConnectionRequestTimeout()))
                .setResponseTimeout(Timeout.of(effectiveReadTimeout))
                .setRedirectsEnabled(false)
                .build();
        httpPost.setConfig(requestConfig);

        if (outboundHeaders != null) {
            outboundHeaders.forEach(httpPost::setHeader);
        }
        httpPost.setEntity(new ByteArrayEntity(payloadBytes, ContentType.APPLICATION_JSON));

        try {
            return httpClient.execute(httpPost, this::readResponse);
        } catch (SocketTimeoutException ex) {
            return TransportOutcome.failure(WebhookFailureCategory.TIMEOUT,
                    "Webhook 投递超时: " + ex.getMessage(), ex);
        } catch (SSLException ex) {
            return TransportOutcome.failure(WebhookFailureCategory.TLS_ERROR,
                    "Webhook TLS 握手或证书校验失败: " + ex.getMessage(), ex);
        } catch (IOException ex) {
            return TransportOutcome.failure(WebhookFailureCategory.NETWORK_ERROR,
                    "Webhook 网络通信失败: " + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            return TransportOutcome.failure(WebhookFailureCategory.NETWORK_ERROR,
                    "Webhook 传输执行异常: " + ex.getMessage(), ex);
        }
    }

    private TransportOutcome readResponse(ClassicHttpResponse response) throws IOException {
        int statusCode = response.getCode();
        Header retryAfterHeader = response.getFirstHeader(RETRY_AFTER_HEADER);
        String retryAfter = retryAfterHeader != null ? retryAfterHeader.getValue() : null;

        HttpEntity entity = response.getEntity();
        if (entity == null) {
            return TransportOutcome.http(statusCode, retryAfter, null, false);
        }

        ContentType contentType = parseContentTypeLenient(entity.getContentType());
        if (isBinaryContent(contentType)) {
            response.close();
            return TransportOutcome.http(statusCode, retryAfter, BINARY_CONTENT_PLACEHOLDER, false);
        }

        int maxResponseBytes = (int) Math.min(properties.getSecurity().getMaxResponseBytes().toBytes(), Integer.MAX_VALUE);
        try (InputStream content = entity.getContent()) {
            if (content == null) {
                return TransportOutcome.http(statusCode, retryAfter, null, false);
            }
            ByteArrayOutputStream bufferOut = new ByteArrayOutputStream(Math.min(maxResponseBytes, STREAM_BUFFER_SIZE));
            byte[] buffer = new byte[Math.min(STREAM_BUFFER_SIZE, maxResponseBytes)];
            boolean truncated = false;

            while (bufferOut.size() < maxResponseBytes) {
                int remaining = maxResponseBytes - bufferOut.size();
                int read = content.read(buffer, 0, Math.min(buffer.length, remaining));
                if (read == -1) {
                    break;
                }
                bufferOut.write(buffer, 0, read);
            }
            if (bufferOut.size() >= maxResponseBytes && content.read() != -1) {
                truncated = true;
                // 触达读取上限后立即关闭底层响应，避免消耗额外流量与缓冲排空大响应流
                response.close();
            }

            if (bufferOut.size() == 0) {
                return TransportOutcome.http(statusCode, retryAfter, null, false);
            }
            Charset charset = (contentType != null && contentType.getCharset() != null)
                    ? contentType.getCharset()
                    : StandardCharsets.UTF_8;
            String bodySnippet = bufferOut.toString(charset);
            if (truncated) {
                bodySnippet = bodySnippet + TRUNCATED_SUFFIX;
            }
            return TransportOutcome.http(statusCode, retryAfter, bodySnippet, truncated);
        }
    }

    private static CloseableHttpClient buildHttpClient(WebhookProperties properties, String userAgent) {
        WebhookProperties.PoolProperties pool = properties.getPool();
        ConnectionConfig connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(pool.getConnectTimeout()))
                .build();

        PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(pool.getMaxConnections())
                .setMaxConnPerRoute(pool.getMaxPerRoute())
                .setValidateAfterInactivity(TimeValue.of(pool.getValidateAfterInactivity()))
                .setDefaultConnectionConfig(connectionConfig)
                .build();

        RequestConfig defaultRequestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.of(pool.getConnectionRequestTimeout()))
                .setResponseTimeout(Timeout.of(pool.getReadTimeout()))
                .setRedirectsEnabled(false)
                .build();

        CloseableHttpClient client = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setDefaultRequestConfig(defaultRequestConfig)
                .setUserAgent(userAgent)
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .evictIdleConnections(TimeValue.of(pool.getIdleTimeout()))
                .evictExpiredConnections()
                .build();

        log.info("Webhook 物理隔离 HttpClient 5 内核初始化完成 [maxTotal={}, maxPerRoute={}, connectTimeout={}, readTimeout={}, maxReadTimeout={}, userAgent={}]",
                pool.getMaxConnections(), pool.getMaxPerRoute(), pool.getConnectTimeout(),
                pool.getReadTimeout(), pool.getMaxReadTimeout(), userAgent);
        return client;
    }

    private static String resolveUserAgent(WebhookProperties properties) {
        if (properties.getUserAgent() != null && !properties.getUserAgent().isBlank()) {
            return properties.getUserAgent().trim();
        }
        String version = VersionUtil.getVersionOrDefault(
                WebhookHttpTransport.class, GROUP_ID, ARTIFACT_ID, VersionUtil.UNKNOWN_VERSION);
        return WebhookHeaderConstants.DEFAULT_USER_AGENT_PREFIX + version;
    }

    private static Duration resolveEffectiveReadTimeout(WebhookProperties.PoolProperties pool, Duration override) {
        if (override == null) {
            return pool.getReadTimeout();
        }
        return override.compareTo(pool.getMaxReadTimeout()) > 0 ? pool.getMaxReadTimeout() : override;
    }

    private static ContentType parseContentTypeLenient(String rawContentType) {
        if (rawContentType == null || rawContentType.isBlank()) {
            return null;
        }
        try {
            return ContentType.parse(rawContentType);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isBinaryContent(ContentType contentType) {
        if (contentType == null || contentType.getMimeType() == null) {
            return false;
        }
        String mimeType = contentType.getMimeType().toLowerCase(Locale.ROOT);
        return mimeType.startsWith("image/")
                || mimeType.startsWith("audio/")
                || mimeType.startsWith("video/")
                || mimeType.contains("octet-stream")
                || mimeType.contains("zip")
                || mimeType.contains("pdf")
                || mimeType.contains("gzip")
                || mimeType.contains("tar");
    }

    /**
     * 获取当前生效的 User-Agent 字符串
     *
     * @return User-Agent 值
     */
    public String getUserAgent() {
        return userAgent;
    }

    @Override
    public void destroy() throws Exception {
        close();
    }

    @Override
    public void close() throws IOException {
        httpClient.close();
    }

    /**
     * 传输层单次执行结果内部载体
     */
    public record TransportOutcome(
            boolean responseReceived,
            Integer httpStatus,
            String retryAfterHeader,
            String responseBodySnippet,
            boolean responseTruncated,
            WebhookFailureCategory errorCategory,
            String errorMessage,
            Throwable cause
    ) {

        static TransportOutcome http(int httpStatus,
                                     String retryAfterHeader,
                                     String responseBodySnippet,
                                     boolean responseTruncated) {
            return new TransportOutcome(true, httpStatus, retryAfterHeader, responseBodySnippet, responseTruncated,
                    null, null, null);
        }

        static TransportOutcome failure(WebhookFailureCategory errorCategory,
                                        String errorMessage,
                                        Throwable cause) {
            return new TransportOutcome(false, null, null, null, false,
                    errorCategory, errorMessage, cause);
        }
    }
}
