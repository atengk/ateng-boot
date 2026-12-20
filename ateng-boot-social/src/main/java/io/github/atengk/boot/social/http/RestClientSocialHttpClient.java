package io.github.atengk.boot.social.http;

import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.support.SocialRandomUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.ClassUtils;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 基于 Spring 6 {@link RestClient} 的社交登录原生 HTTP 客户端实现
 * <p>
 * 显式按 {@code appKey} 路由应用级专有代理与超时客户端，当类路径存在 Apache HttpClient 5 且非 SOCKS 代理时
 * 自动装配池化连接工厂，否则回退 JDK 原生工厂；自动注入 MDC {@code X-Trace-Id} 标头并对异常消息执行凭据脱敏。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Slf4j
public class RestClientSocialHttpClient implements SocialHttpClient {

    /**
     * 默认出站请求 User-Agent 标头值
     */
    public static final String USER_AGENT_DATA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36 AtengSocialClient";

    private static final boolean HTTP_CLIENT_5_PRESENT = ClassUtils.isPresent(
            "org.apache.hc.client5.http.impl.classic.HttpClients",
            RestClientSocialHttpClient.class.getClassLoader()
    );

    private final RestClient defaultRestClient;
    private final Map<String, RestClient> appClientMap = new ConcurrentHashMap<>();
    private volatile Function<String, String> urlRewriter;

    public RestClientSocialHttpClient() {
        this(Duration.ofSeconds(10), Duration.ofSeconds(15), null, null);
    }

    public RestClientSocialHttpClient(Duration connectTimeout, Duration readTimeout, Proxy proxy) {
        this(connectTimeout, readTimeout, proxy, null);
    }

    public RestClientSocialHttpClient(Duration connectTimeout,
                                      Duration readTimeout,
                                      Proxy proxy,
                                      Function<String, String> urlRewriter) {
        this.defaultRestClient = createRestClient(connectTimeout, readTimeout, proxy);
        this.urlRewriter = urlRewriter;
    }

    public RestClientSocialHttpClient(RestClient restClient) {
        this.defaultRestClient = restClient != null ? restClient : RestClient.create();
    }

    @Override
    public void setUrlRewriter(Function<String, String> urlRewriter) {
        this.urlRewriter = urlRewriter;
    }

    @Override
    public void registerAppRestClient(String appKey, Duration connectTimeout, Duration readTimeout, Proxy proxy) {
        if (appKey == null || appKey.isBlank()) {
            return;
        }
        appClientMap.put(appKey, createRestClient(connectTimeout, readTimeout, proxy));
    }

    @Override
    public void unregisterAppRestClient(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return;
        }
        appClientMap.remove(appKey);
    }

    @Override
    public void clearAppRestClients() {
        appClientMap.clear();
    }

    /**
     * 根据显式 {@code appKey} 获取匹配的 {@link RestClient}（未注册专有客户端时回退全局默认客户端）
     *
     * @param appKey 应用唯一标识
     * @return 生效的 RestClient
     */
    public RestClient obtainClient(String appKey) {
        if (appKey != null && !appKey.isBlank()) {
            RestClient appClient = appClientMap.get(appKey);
            if (appClient != null) {
                return appClient;
            }
        }
        return defaultRestClient;
    }

    /**
     * 当前是否成功启用 Apache HttpClient 5 池化支持
     *
     * @return true 表示运行时类路径存在 HttpClient 5
     */
    public boolean isHttpClient5Present() {
        return HTTP_CLIENT_5_PRESENT;
    }

    @Override
    public SocialHttpResponse get(String appKey, String url, Map<String, String> queryParams, Map<String, String> headers) {
        String reqUrl = appendQueryParams(url, queryParams);
        return execute(appKey, HttpMethod.GET, reqUrl, null, headers, null);
    }

    @Override
    public SocialHttpResponse postForm(String appKey, String url, Map<String, String> formParams, Map<String, String> headers) {
        String body = encodeParams(formParams);
        return execute(appKey, HttpMethod.POST, url, body, headers, MediaType.APPLICATION_FORM_URLENCODED_VALUE);
    }

    @Override
    public SocialHttpResponse postJson(String appKey, String url, String jsonBody, Map<String, String> headers) {
        return execute(appKey, HttpMethod.POST, url, jsonBody, headers, MediaType.APPLICATION_JSON_VALUE);
    }

    private SocialHttpResponse execute(String appKey,
                                       HttpMethod method,
                                       String url,
                                       String body,
                                       Map<String, String> customHeaders,
                                       String defaultContentType) {
        String targetUrl = urlRewriter != null ? urlRewriter.apply(url) : url;
        try {
            URI uri = URI.create(targetUrl);
            RestClient.RequestBodySpec requestSpec = obtainClient(appKey).method(method).uri(uri);
            requestSpec.header(HttpHeaders.USER_AGENT, USER_AGENT_DATA);

            boolean hasContentType = false;
            if (customHeaders != null && !customHeaders.isEmpty()) {
                for (Map.Entry<String, String> entry : customHeaders.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        requestSpec.header(entry.getKey(), entry.getValue());
                        if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(entry.getKey())) {
                            hasContentType = true;
                        }
                    }
                }
            }

            if (defaultContentType != null && !hasContentType) {
                requestSpec.header(HttpHeaders.CONTENT_TYPE, defaultContentType);
            }

            if (body != null) {
                requestSpec.body(body);
            }

            return requestSpec.exchange((clientRequest, clientResponse) -> {
                int statusCode = clientResponse.getStatusCode().value();
                boolean success = clientResponse.getStatusCode().is2xxSuccessful();
                HttpHeaders responseHeaders = clientResponse.getHeaders();
                Map<String, List<String>> headerMap = Collections.unmodifiableMap(new HashMap<>(responseHeaders));
                byte[] responseBytes = clientResponse.getBody().readAllBytes();
                String responseBody = new String(responseBytes, StandardCharsets.UTF_8);
                return SocialHttpResponse.builder()
                        .success(success)
                        .statusCode(statusCode)
                        .headers(headerMap)
                        .body(responseBody)
                        .build();
            });
        } catch (Exception ex) {
            String safeUrl = SocialRandomUtil.maskSensitive(targetUrl);
            String safeMsg = SocialRandomUtil.maskSensitive(ex.getMessage());
            log.warn("Social HTTP request execution failed: {} {} -> {}", method, safeUrl, safeMsg);
            throw new SocialHttpException("第三方社交 HTTP 请求异常 [" + method + " " + safeUrl + "]: " + safeMsg, ex);
        }
    }

    private static RestClient createRestClient(Duration connectTimeout, Duration readTimeout, Proxy proxy) {
        ClientHttpRequestFactory requestFactory = createRequestFactory(connectTimeout, readTimeout, proxy);
        return RestClient.builder()
                .requestFactory(requestFactory)
                .requestInterceptor(new SocialTraceInterceptor())
                .build();
    }

    private static ClientHttpRequestFactory createRequestFactory(Duration connectTimeout, Duration readTimeout, Proxy proxy) {
        boolean isSocksProxy = proxy != null && proxy.type() == Proxy.Type.SOCKS;
        if (HTTP_CLIENT_5_PRESENT && !isSocksProxy) {
            return HttpClient5FactorySupport.create(connectTimeout, readTimeout, proxy);
        }
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        if (connectTimeout != null) {
            requestFactory.setConnectTimeout((int) connectTimeout.toMillis());
        }
        if (readTimeout != null) {
            requestFactory.setReadTimeout((int) readTimeout.toMillis());
        }
        if (proxy != null) {
            requestFactory.setProxy(proxy);
        }
        return requestFactory;
    }

    private static String appendQueryParams(String url, Map<String, String> queryParams) {
        String encoded = encodeParams(queryParams);
        if (encoded.isEmpty()) {
            return url;
        }
        String separator = url.contains("?") ? "&" : "?";
        return url + separator + encoded;
    }

    private static String encodeParams(Map<String, String> params) {
        if (params == null || params.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || value == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(key, StandardCharsets.UTF_8));
            sb.append('=');
            sb.append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    /**
     * 独立内部类隔离 Apache HttpClient 5 类型引用，保障类路径缺省该可选依赖时零 NoClassDefFoundError
     */
    private static final class HttpClient5FactorySupport {

        private static ClientHttpRequestFactory create(Duration connectTimeout, Duration readTimeout, Proxy proxy) {
            ConnectionConfig.Builder connBuilder = ConnectionConfig.custom();
            if (connectTimeout != null) {
                connBuilder.setConnectTimeout(Timeout.of(connectTimeout));
            }
            PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                    .setMaxConnTotal(100)
                    .setMaxConnPerRoute(20)
                    .setDefaultConnectionConfig(connBuilder.build())
                    .build();

            RequestConfig.Builder reqBuilder = RequestConfig.custom();
            if (connectTimeout != null) {
                reqBuilder.setConnectionRequestTimeout(Timeout.of(connectTimeout));
            }
            if (readTimeout != null) {
                reqBuilder.setResponseTimeout(Timeout.of(readTimeout));
            }

            HttpClientBuilder clientBuilder = HttpClients.custom()
                    .setConnectionManager(connectionManager)
                    .setDefaultRequestConfig(reqBuilder.build())
                    .disableAutomaticRetries();

            if (proxy != null && proxy.type() == Proxy.Type.HTTP
                    && proxy.address() instanceof InetSocketAddress inet) {
                clientBuilder.setProxy(new HttpHost(inet.getHostString(), inet.getPort()));
            }

            CloseableHttpClient httpClient = clientBuilder.build();
            return new HttpComponentsClientHttpRequestFactory(httpClient);
        }
    }
}
