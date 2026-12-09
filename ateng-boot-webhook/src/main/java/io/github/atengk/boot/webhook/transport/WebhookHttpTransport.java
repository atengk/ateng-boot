package io.github.atengk.boot.webhook.transport;

import io.github.atengk.boot.core.util.VersionUtil;
import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.exception.WebhookBlockedHostException;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.security.WebhookSafeApacheDnsResolver;
import io.github.atengk.boot.webhook.security.WebhookSecurityPolicy;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import io.github.atengk.boot.webhook.spi.WebhookHttpClientCustomizer;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.DefaultProxyRoutePlanner;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.protocol.HttpContext;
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
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 物理隔离的 Apache HttpClient 5 Webhook 安全传输内核
 * <p>
 * 独立构建专属 {@link PoolingHttpClientConnectionManager} 与 {@link CloseableHttpClient}，
 * 绑定 {@link WebhookSafeApacheDnsResolver} 实现原子 DNS 安全核验与连接期 IP Pinning，
 * 显式禁用 3xx 自动重定向与底层隐式重试，强制严格 TLS 校验证书与主机名，并在响应体触达字节上限时立即 abort 底层连接。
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
    private final WebhookSafeApacheDnsResolver safeDnsResolver;
    private final CloseableHttpClient httpClient;
    private final String userAgent;

    /**
     * 基于配置属性构建默认安全传输内核
     *
     * @param properties Webhook 强类型配置属性
     */
    public WebhookHttpTransport(WebhookProperties properties) {
        this(
                properties,
                new WebhookSafeApacheDnsResolver(
                        WebhookDnsResolver.systemDefault(),
                        WebhookHostAddressValidator.publicOnly(),
                        new WebhookSecurityPolicy(properties)
                ),
                Collections.emptyList()
        );
    }

    /**
     * 基于配置属性、安全 DNS 解析器与自定义扩展定制器构建传输内核
     *
     * @param properties      Webhook 强类型配置属性
     * @param safeDnsResolver 安全 Apache HttpClient 5 DNS 解析器
     * @param customizers     客户端构建定制器列表（可为空）
     */
    public WebhookHttpTransport(WebhookProperties properties,
                                WebhookSafeApacheDnsResolver safeDnsResolver,
                                List<WebhookHttpClientCustomizer> customizers) {
        this.properties = properties;
        this.safeDnsResolver = safeDnsResolver != null
                ? safeDnsResolver
                : new WebhookSafeApacheDnsResolver(
                WebhookDnsResolver.systemDefault(),
                WebhookHostAddressValidator.publicOnly(),
                new WebhookSecurityPolicy(properties));
        this.userAgent = resolveUserAgent(properties);
        this.httpClient = buildHttpClient(properties, this.userAgent, this.safeDnsResolver, customizers);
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

        safeDnsResolver.clearLastResolvedIp();
        TransportOutcome outcome;
        try {
            outcome = httpClient.execute(httpPost, response -> readResponse(httpPost, response));
        } catch (WebhookBlockedHostException ex) {
            outcome = TransportOutcome.failure(WebhookFailureCategory.SECURITY_BLOCKED, ex.getMessage(), ex);
        } catch (SocketTimeoutException ex) {
            outcome = TransportOutcome.failure(WebhookFailureCategory.TIMEOUT,
                    "Webhook 投递超时: " + ex.getMessage(), ex);
        } catch (SSLException ex) {
            outcome = TransportOutcome.failure(WebhookFailureCategory.TLS_ERROR,
                    "Webhook TLS 握手或证书校验失败: " + ex.getMessage(), ex);
        } catch (IOException ex) {
            WebhookBlockedHostException blockedCause = findCause(ex, WebhookBlockedHostException.class);
            if (blockedCause != null) {
                outcome = TransportOutcome.failure(
                        WebhookFailureCategory.SECURITY_BLOCKED, blockedCause.getMessage(), blockedCause);
            } else {
                outcome = TransportOutcome.failure(WebhookFailureCategory.NETWORK_ERROR,
                        "Webhook 网络通信失败: " + ex.getMessage(), ex);
            }
        } catch (RuntimeException ex) {
            WebhookBlockedHostException blockedCause = findCause(ex, WebhookBlockedHostException.class);
            if (blockedCause != null) {
                outcome = TransportOutcome.failure(
                        WebhookFailureCategory.SECURITY_BLOCKED, blockedCause.getMessage(), blockedCause);
            } else {
                outcome = TransportOutcome.failure(WebhookFailureCategory.NETWORK_ERROR,
                        "Webhook 传输执行异常: " + ex.getMessage(), ex);
            }
        } finally {
            safeDnsResolver.clearLastResolvedIp();
        }
        return outcome;
    }

    private TransportOutcome readResponse(HttpPost httpPost, ClassicHttpResponse response) throws IOException {
        String resolvedIp = safeDnsResolver.pollLastResolvedIp();
        int statusCode = response.getCode();
        Header retryAfterHeader = response.getFirstHeader(RETRY_AFTER_HEADER);
        String retryAfter = retryAfterHeader != null ? retryAfterHeader.getValue() : null;

        HttpEntity entity = response.getEntity();
        if (entity == null) {
            return TransportOutcome.http(statusCode, retryAfter, null, false, resolvedIp);
        }

        ContentType contentType = parseContentTypeLenient(entity.getContentType());
        if (isBinaryContent(contentType)) {
            abortQuietly(httpPost, response);
            return TransportOutcome.http(statusCode, retryAfter, BINARY_CONTENT_PLACEHOLDER, false, resolvedIp);
        }

        int maxResponseBytes = (int) Math.min(properties.getSecurity().getMaxResponseBytes().toBytes(), Integer.MAX_VALUE);
        InputStream content = entity.getContent();
        if (content == null) {
            return TransportOutcome.http(statusCode, retryAfter, null, false, resolvedIp);
        }

        ByteArrayOutputStream bufferOut = new ByteArrayOutputStream(Math.min(maxResponseBytes, STREAM_BUFFER_SIZE));
        byte[] buffer = new byte[Math.min(STREAM_BUFFER_SIZE, maxResponseBytes)];
        boolean truncated = false;
        try {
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
                // 触达读取上限后立即 abort 请求并关闭底层响应，彻底杜绝恶意大响应流拖垮内存与带宽
                abortQuietly(httpPost, response);
            }
        } finally {
            if (!truncated) {
                try {
                    content.close();
                } catch (IOException ignored) {
                }
            }
        }

        if (bufferOut.size() == 0) {
            return TransportOutcome.http(statusCode, retryAfter, null, false, resolvedIp);
        }
        Charset charset = (contentType != null && contentType.getCharset() != null)
                ? contentType.getCharset()
                : StandardCharsets.UTF_8;
        String bodySnippet = bufferOut.toString(charset);
        if (truncated) {
            bodySnippet = bodySnippet + TRUNCATED_SUFFIX;
        }
        return TransportOutcome.http(statusCode, retryAfter, bodySnippet, truncated, resolvedIp);
    }

    private static void abortQuietly(HttpPost httpPost, ClassicHttpResponse response) {
        try {
            httpPost.abort();
        } catch (RuntimeException ignored) {
        }
        try {
            response.close();
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static CloseableHttpClient buildHttpClient(WebhookProperties properties,
                                                       String userAgent,
                                                       WebhookSafeApacheDnsResolver safeDnsResolver,
                                                       List<WebhookHttpClientCustomizer> customizers) {
        WebhookProperties.PoolProperties pool = properties.getPool();
        ConnectionConfig connectionConfig = ConnectionConfig.custom()
                .setConnectTimeout(Timeout.of(pool.getConnectTimeout()))
                .setValidateAfterInactivity(TimeValue.of(pool.getValidateAfterInactivity()))
                .build();

        PoolingHttpClientConnectionManagerBuilder connectionManagerBuilder = PoolingHttpClientConnectionManagerBuilder.create()
                .setMaxConnTotal(pool.getMaxConnections())
                .setMaxConnPerRoute(pool.getMaxPerRoute())
                .setDefaultConnectionConfig(connectionConfig)
                .setDnsResolver(safeDnsResolver);

        RequestConfig defaultRequestConfig = RequestConfig.custom()
                .setConnectionRequestTimeout(Timeout.of(pool.getConnectionRequestTimeout()))
                .setResponseTimeout(Timeout.of(pool.getReadTimeout()))
                .setRedirectsEnabled(false)
                .build();

        HttpClientBuilder clientBuilder = HttpClients.custom()
                .setDefaultRequestConfig(defaultRequestConfig)
                .setUserAgent(userAgent)
                .disableAutomaticRetries()
                .disableRedirectHandling()
                .evictIdleConnections(TimeValue.of(pool.getIdleTimeout()))
                .evictExpiredConnections();

        WebhookProperties.ProxyProperties proxy = properties.getProxy();
        if (proxy != null && proxy.isEnabled()) {
            String normalizedProxyHost = WebhookSecurityPolicy.normalizeHost(proxy.getHost());
            HttpHost proxyHost = new HttpHost(normalizedProxyHost, proxy.getPort());
            if (proxy.getNonProxyHosts() != null && !proxy.getNonProxyHosts().isEmpty()) {
                clientBuilder.setRoutePlanner(new DefaultProxyRoutePlanner(proxyHost) {
                    @Override
                    protected HttpHost determineProxy(HttpHost target, HttpContext context) throws HttpException {
                        if (target != null && proxy.isNonProxyHost(target.getHostName())) {
                            return null;
                        }
                        return super.determineProxy(target, context);
                    }
                });
            } else {
                clientBuilder.setProxy(proxyHost);
            }
            if (proxy.getUsername() != null && !proxy.getUsername().isBlank()) {
                BasicCredentialsProvider credentialsProvider = new BasicCredentialsProvider();
                credentialsProvider.setCredentials(
                        new AuthScope(proxyHost),
                        new UsernamePasswordCredentials(
                                proxy.getUsername(),
                                proxy.getPassword() != null ? proxy.getPassword().toCharArray() : new char[0]
                        )
                );
                clientBuilder.setDefaultCredentialsProvider(credentialsProvider);
            }
            log.warn("Webhook 已启用出口正向代理 [{}:{}, nonProxyHosts={}]；注意：代理模式下面向目标端点的域名解析由代理网关承担，请务必在代理侧同步配置内网与云元数据 ACL 阻断策略。",
                    proxy.getHost(), proxy.getPort(), proxy.getNonProxyHosts());
        }

        if (customizers != null) {
            for (WebhookHttpClientCustomizer customizer : customizers) {
                if (customizer != null) {
                    customizer.customize(clientBuilder, connectionManagerBuilder);
                }
            }
        }

        PoolingHttpClientConnectionManager connectionManager = connectionManagerBuilder.build();
        clientBuilder.setConnectionManager(connectionManager);
        CloseableHttpClient client = clientBuilder.build();

        log.info("Webhook 物理隔离 HttpClient 5 内核初始化完成 [maxTotal={}, maxPerRoute={}, connectTimeout={}, readTimeout={}, maxReadTimeout={}, userAgent={}, proxyEnabled={}]",
                pool.getMaxConnections(), pool.getMaxPerRoute(), pool.getConnectTimeout(),
                pool.getReadTimeout(), pool.getMaxReadTimeout(), userAgent,
                proxy != null && proxy.isEnabled());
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

    private static <T extends Throwable> T findCause(Throwable ex, Class<T> targetType) {
        Throwable current = ex;
        int depth = 0;
        while (current != null && depth < 16) {
            if (targetType.isInstance(current)) {
                return targetType.cast(current);
            }
            current = current.getCause();
            depth++;
        }
        return null;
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
            String resolvedIp,
            WebhookFailureCategory errorCategory,
            String errorMessage,
            Throwable cause
    ) {

        public static TransportOutcome http(int httpStatus,
                                            String retryAfterHeader,
                                            String responseBodySnippet,
                                            boolean responseTruncated,
                                            String resolvedIp) {
            return new TransportOutcome(true, httpStatus, retryAfterHeader, responseBodySnippet, responseTruncated,
                    resolvedIp, null, null, null);
        }

        public static TransportOutcome failure(WebhookFailureCategory errorCategory,
                                               String errorMessage,
                                               Throwable cause) {
            return new TransportOutcome(false, null, null, null, false,
                    null, errorCategory, errorMessage, cause);
        }
    }
}
