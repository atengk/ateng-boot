package io.github.atengk.boot.wechat.mp.http;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.code.IResultCode;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.support.WechatMpBaseUrlValidator;
import io.github.atengk.boot.wechat.mp.support.WechatMpSanitizer;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * 基于纯 JDK 17 {@link HttpClient}（强制 {@code Redirect.NEVER}）与 Spring 6 {@link RestClient} 的微信安全传输执行器
 * 物理禁止 {@code 3xx} 重定向（不输出 {@code Location} 响应头），支持企业 HTTP 正向代理 Basic 鉴权，
 * 并在网络故障时执行消息脱敏且优先挂载不含敏感 URL 的真实底层根因异常
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Slf4j
public class WechatMpHttpClient {

    /**
     * 微信接口频率限制原生错误码集合
     */
    private static final int ERRCODE_SYSTEM_API_LIMIT = 45009;
    private static final int ERRCODE_API_MINUTE_LIMIT = 45011;
    private static final int ERRCODE_API_QUOTA_LIMIT = 40243;

    /**
     * 微信访问令牌失效/过期原生错误码集合
     */
    private static final int ERRCODE_INVALID_CREDENTIAL = 40001;
    private static final int ERRCODE_INVALID_ACCESS_TOKEN = 40014;
    private static final int ERRCODE_EXPIRED_ACCESS_TOKEN = 42001;

    private static final int STREAM_BUFFER_SIZE = 8192;

    @Getter
    private final String apiBaseUrl;
    private final RestClient restClient;
    private final String proxyPassword;

    public WechatMpHttpClient(WechatMpProperties properties, boolean prodProfile) {
        if (properties == null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID, "WechatMpProperties 不能为空");
        }
        this.apiBaseUrl = WechatMpBaseUrlValidator.normalizeAndValidate(
                properties.getApiBaseUrl(),
                prodProfile,
                properties.isAllowInsecureBaseUrlInProd()
        );
        Duration connectTimeout = requirePositiveDuration("connectTimeout", properties.getConnectTimeout());
        Duration readTimeout = requirePositiveDuration("readTimeout", properties.getReadTimeout());
        WechatMpProperties.ProxyProperties proxy = properties.getProxy();
        this.proxyPassword = (proxy != null && proxy.isEnabled()) ? proxy.getPassword() : null;
        this.restClient = buildRestClient(connectTimeout, readTimeout, proxy);
    }

    /**
     * 判断微信原生错误码是否属于频率限制错误
     *
     * @param errCode 微信原生 errcode
     * @return 命中 45009/45011/40243 时返回 true
     */
    public static boolean isRateLimitedErrCode(int errCode) {
        return errCode == ERRCODE_SYSTEM_API_LIMIT
                || errCode == ERRCODE_API_MINUTE_LIMIT
                || errCode == ERRCODE_API_QUOTA_LIMIT;
    }

    /**
     * 判断微信原生错误码是否属于访问令牌失效或过期错误
     *
     * @param errCode 微信原生 errcode
     * @return 命中 40001/40014/42001 时返回 true
     */
    public static boolean isInvalidTokenErrCode(int errCode) {
        return errCode == ERRCODE_INVALID_CREDENTIAL
                || errCode == ERRCODE_INVALID_ACCESS_TOKEN
                || errCode == ERRCODE_EXPIRED_ACCESS_TOKEN;
    }

    /**
     * 发起 GET 请求并解析微信 JSON 响应，自动拦截非零 {@code errcode}
     *
     * @param appKey            逻辑应用路由键
     * @param path              以 '/' 开头的接口相对路径
     * @param queryParams       查询参数
     * @param businessErrorCode 业务错误默认映射状态码
     * @param literalSecrets    需要严格脱敏的明文敏感串
     * @return 解析后的 JSON 根节点
     */
    public JsonNode getJson(String appKey,
                            String path,
                            Map<String, String> queryParams,
                            IResultCode businessErrorCode,
                            String... literalSecrets) {
        WechatMpHttpResponse response = executeRaw(appKey, HttpMethod.GET, path, queryParams, null, literalSecrets);
        return parseAndVerifyWechatJson(appKey, path, response, businessErrorCode, literalSecrets);
    }

    /**
     * 发起 POST JSON 请求并解析微信 JSON 响应，自动拦截非零 {@code errcode}
     *
     * @param appKey            逻辑应用路由键
     * @param path              以 '/' 开头的接口相对路径
     * @param queryParams       查询参数（可为 null）
     * @param requestBody       请求体对象（序列化为 JSON）
     * @param businessErrorCode 业务错误默认映射状态码
     * @param literalSecrets    需要严格脱敏的明文敏感串
     * @return 解析后的 JSON 根节点
     */
    public JsonNode postJson(String appKey,
                             String path,
                             Map<String, String> queryParams,
                             Object requestBody,
                             IResultCode businessErrorCode,
                             String... literalSecrets) {
        String jsonBody = requestBody == null ? "{}"
                : (requestBody instanceof String raw ? raw : JsonUtil.toJsonString(requestBody));
        WechatMpHttpResponse response = executeRaw(appKey, HttpMethod.POST, path, queryParams, jsonBody, literalSecrets);
        return parseAndVerifyWechatJson(appKey, path, response, businessErrorCode, literalSecrets);
    }

    /**
     * 发起 GET 请求并校验证明 {@code errcode == 0} 后返回原始 UTF-8 响应文本
     */
    public String getJsonForRawString(String appKey,
                                      String path,
                                      Map<String, String> queryParams,
                                      IResultCode businessErrorCode,
                                      String... literalSecrets) {
        WechatMpHttpResponse response = executeRaw(appKey, HttpMethod.GET, path, queryParams, null, literalSecrets);
        parseAndVerifyWechatJson(appKey, path, response, businessErrorCode, literalSecrets);
        return response.bodyAsUtf8();
    }

    /**
     * 发起 POST JSON 请求并校验 {@code errcode == 0} 后返回原始 UTF-8 响应文本
     */
    public String postJsonForRawString(String appKey,
                                       String path,
                                       Map<String, String> queryParams,
                                       Object requestBody,
                                       IResultCode businessErrorCode,
                                       String... literalSecrets) {
        String jsonBody = requestBody == null ? "{}"
                : (requestBody instanceof String raw ? raw : JsonUtil.toJsonString(requestBody));
        WechatMpHttpResponse response = executeRaw(appKey, HttpMethod.POST, path, queryParams, jsonBody, literalSecrets);
        parseAndVerifyWechatJson(appKey, path, response, businessErrorCode, literalSecrets);
        return response.bodyAsUtf8();
    }

    /**
     * 发起 POST JSON 请求并按最大字节上限有界流式读取二进制响应，同时执行 JSON/Text 与首非空白字节 '{' 双嗅探错误转译
     *
     * @param appKey            逻辑应用路由键
     * @param path              相对路径
     * @param queryParams       查询参数
     * @param requestBody       JSON 请求体对象
     * @param maxResponseBytes  允许读取的最大响应字节上限（超限立即中止读取）
     * @param businessErrorCode 业务错误默认映射状态码
     * @param literalSecrets    需要严格脱敏的明文敏感串
     * @return 有界响应封装
     */
    public WechatMpHttpResponse postForBinary(String appKey,
                                              String path,
                                              Map<String, String> queryParams,
                                              Object requestBody,
                                              long maxResponseBytes,
                                              IResultCode businessErrorCode,
                                              String... literalSecrets) {
        if (maxResponseBytes <= 0L) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "maxResponseBytes 必须大于 0");
        }
        String jsonBody = requestBody == null ? "{}"
                : (requestBody instanceof String raw ? raw : JsonUtil.toJsonString(requestBody));
        WechatMpHttpResponse response = executeRaw(
                appKey, HttpMethod.POST, path, queryParams, jsonBody, maxResponseBytes, literalSecrets);
        sniffBinaryErrorResponse(appKey, path, response, businessErrorCode, literalSecrets);
        return response;
    }

    /**
     * 执行底层 HTTP 请求并返回原始响应（阻断 3xx 重定向且不泄露 Location）
     *
     * @param appKey         逻辑应用路由键
     * @param method         HTTP 方法
     * @param path           相对路径
     * @param queryParams    查询参数
     * @param jsonBody       可选 JSON 请求体
     * @param literalSecrets 已知明文敏感串
     * @return 原始响应封装
     */
    public WechatMpHttpResponse executeRaw(String appKey,
                                           HttpMethod method,
                                           String path,
                                           Map<String, String> queryParams,
                                           String jsonBody,
                                           String... literalSecrets) {
        return executeRaw(appKey, method, path, queryParams, jsonBody, -1L, literalSecrets);
    }

    private WechatMpHttpResponse executeRaw(String appKey,
                                            HttpMethod method,
                                            String path,
                                            Map<String, String> queryParams,
                                            String jsonBody,
                                            long maxResponseBytes,
                                            String... literalSecrets) {
        String targetUrl = buildTargetUrl(path, queryParams);
        String[] combinedSecrets = combineSecrets(literalSecrets, this.proxyPassword);
        try {
            URI uri = URI.create(targetUrl);
            RestClient.RequestBodySpec requestSpec = restClient.method(method).uri(uri);
            if (jsonBody != null) {
                requestSpec.contentType(MediaType.APPLICATION_JSON);
                requestSpec.body(jsonBody);
            }
            return requestSpec.exchange((clientRequest, clientResponse) -> {
                int statusCode = clientResponse.getStatusCode().value();
                if (statusCode >= 300 && statusCode < 400) {
                    // 物理阻断 3xx 并严禁读取或打印 Location 响应头
                    throw new WechatMpException(
                            WechatMpResultCode.HTTP_INVOCATION_FAILED,
                            "调用微信接口遭遇非法重定向 [" + method + " " + path + "], status=" + statusCode,
                            appKey,
                            null,
                            null
                    );
                }
                if (statusCode < 200 || statusCode >= 300) {
                    throw new WechatMpException(
                            WechatMpResultCode.HTTP_INVOCATION_FAILED,
                            "调用微信接口返回非成功状态码 [" + method + " " + path + "], status=" + statusCode,
                            appKey,
                            null,
                            null
                    );
                }
                HttpHeaders headers = clientResponse.getHeaders();
                byte[] bodyBytes = maxResponseBytes > 0L
                        ? readBoundedBytes(appKey, path, clientResponse.getBody(), maxResponseBytes)
                        : clientResponse.getBody().readAllBytes();
                return new WechatMpHttpResponse(statusCode, headers, bodyBytes);
            });
        } catch (WechatMpException ex) {
            throw ex;
        } catch (Exception ex) {
            String safeDetail = WechatMpSanitizer.sanitizeMessage(ex.getMessage(), combinedSecrets);
            Throwable safeCause = WechatMpSanitizer.extractSafeNetworkCause(ex, combinedSecrets);
            log.warn("微信 HTTP 调用异常: appKey={}, method={}, path={}, detail={}",
                    appKey, method, path, safeDetail);
            throw new WechatMpException(
                    WechatMpResultCode.HTTP_INVOCATION_FAILED,
                    "调用微信接口网络异常 [" + method + " " + path + "]: " + safeDetail,
                    safeCause,
                    appKey,
                    null,
                    null
            );
        }
    }

    private byte[] readBoundedBytes(String appKey, String path, InputStream inputStream, long maxResponseBytes)
            throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[STREAM_BUFFER_SIZE];
        long total = 0L;
        int read;
        while ((read = inputStream.read(chunk)) != -1) {
            total += read;
            if (total > maxResponseBytes) {
                throw new WechatMpException(
                        WechatMpResultCode.QRCODE_GENERATE_FAILED,
                        "微信二进制响应体超过安全上限 [" + path + "]: maxBytes=" + maxResponseBytes,
                        appKey,
                        null,
                        null
                );
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.toByteArray();
    }

    private void sniffBinaryErrorResponse(String appKey,
                                          String path,
                                          WechatMpHttpResponse response,
                                          IResultCode businessErrorCode,
                                          String... literalSecrets) {
        String contentType = response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE);
        String lowerType = contentType != null ? contentType.toLowerCase(Locale.ROOT) : "";
        boolean textOrJsonType = lowerType.contains("application/json") || lowerType.contains("text/");
        byte[] body = response.getBody();
        boolean startsWithBrace = firstNonWhitespaceByte(body) == '{';
        if (!textOrJsonType && !startsWithBrace) {
            if (body.length == 0) {
                throw new WechatMpException(businessErrorCode,
                        "微信二进制接口返回空响应体 [" + path + "]", appKey, null, null);
            }
            return;
        }
        String text = response.bodyAsUtf8();
        String[] combinedSecrets = combineSecrets(literalSecrets, this.proxyPassword);
        try {
            JsonNode root = JsonUtil.readTree(text);
            if (root != null && root.isObject() && root.has("errcode")) {
                int errCode = root.path("errcode").asInt(0);
                if (errCode != 0) {
                    throwMappedWechatError(appKey, path, root, errCode, businessErrorCode, combinedSecrets);
                }
            }
            if (textOrJsonType) {
                throw new WechatMpException(
                        businessErrorCode,
                        "微信二进制接口返回非图片载荷 [" + path + "], contentType=" + contentType,
                        appKey,
                        null,
                        null
                );
            }
        } catch (WechatMpException ex) {
            throw ex;
        } catch (Exception ex) {
            if (textOrJsonType) {
                String safeErr = WechatMpSanitizer.sanitizeMessage(ex.getMessage(), combinedSecrets);
                throw new WechatMpException(
                        businessErrorCode,
                        "微信二进制接口返回异常文本体 [" + path + "]: " + safeErr,
                        appKey,
                        null,
                        null
                );
            }
        }
    }

    private static int firstNonWhitespaceByte(byte[] data) {
        if (data == null) {
            return -1;
        }
        for (byte b : data) {
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                return b & 0xFF;
            }
        }
        return -1;
    }

    private JsonNode parseAndVerifyWechatJson(String appKey,
                                              String path,
                                              WechatMpHttpResponse response,
                                              IResultCode businessErrorCode,
                                              String... literalSecrets) {
        String bodyText = response.bodyAsUtf8();
        if (bodyText == null || bodyText.isBlank()) {
            throw new WechatMpException(
                    businessErrorCode,
                    "微信接口返回空响应体 [" + path + "]",
                    appKey,
                    null,
                    null
            );
        }
        String[] combinedSecrets = combineSecrets(literalSecrets, this.proxyPassword);
        JsonNode root;
        try {
            root = JsonUtil.readTree(bodyText);
        } catch (Exception ex) {
            String safeErr = WechatMpSanitizer.sanitizeMessage(ex.getMessage(), combinedSecrets);
            throw new WechatMpException(
                    businessErrorCode,
                    "解析微信接口 JSON 响应失败 [" + path + "]: " + safeErr,
                    WechatMpSanitizer.extractSafeNetworkCause(ex, combinedSecrets),
                    appKey,
                    null,
                    null
            );
        }
        if (root == null || !root.isObject()) {
            throw new WechatMpException(
                    businessErrorCode,
                    "微信接口返回非法 JSON 结构 [" + path + "]",
                    appKey,
                    null,
                    null
            );
        }
        if (root.has("errcode")) {
            int errCode = root.path("errcode").asInt(0);
            if (errCode != 0) {
                throwMappedWechatError(appKey, path, root, errCode, businessErrorCode, combinedSecrets);
            }
        }
        return root;
    }

    private void throwMappedWechatError(String appKey,
                                        String path,
                                        JsonNode root,
                                        int errCode,
                                        IResultCode businessErrorCode,
                                        String[] combinedSecrets) {
        String safeErrMsg = WechatMpSanitizer.sanitizeMessage(
                root.path("errmsg").asText(""), combinedSecrets);
        IResultCode mappedCode = isRateLimitedErrCode(errCode)
                ? WechatMpResultCode.RATE_LIMITED
                : businessErrorCode;
        throw new WechatMpException(
                mappedCode,
                "微信接口返回错误 [" + path + "]: errcode=" + errCode + ", errmsg=" + safeErrMsg,
                appKey,
                errCode,
                safeErrMsg
        );
    }

    private RestClient buildRestClient(Duration connectTimeout,
                                       Duration readTimeout,
                                       WechatMpProperties.ProxyProperties proxy) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER);

        if (proxy != null && proxy.isEnabled()) {
            if (!StringUtils.hasText(proxy.getHost())) {
                throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                        "已启用微信出站 HTTP 代理，但 proxy.host 不能为空");
            }
            if (proxy.getPort() < 1 || proxy.getPort() > 65535) {
                throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                        "微信出站 HTTP 代理端口必须在 1 ~ 65535 之间，当前值: " + proxy.getPort());
            }
            builder.proxy(ProxySelector.of(new InetSocketAddress(proxy.getHost().trim(), proxy.getPort())));
            if (StringUtils.hasText(proxy.getUsername())) {
                String username = proxy.getUsername();
                char[] passwordChars = proxy.getPassword() != null ? proxy.getPassword().toCharArray() : new char[0];
                builder.authenticator(new Authenticator() {
                    @Override
                    protected PasswordAuthentication getPasswordAuthentication() {
                        // 严格限定仅向正向代理服务器回应 Basic 凭据，杜绝源站 401 窃取代理密码
                        if (getRequestorType() == RequestorType.PROXY) {
                            return new PasswordAuthentication(username, passwordChars.clone());
                        }
                        return null;
                    }
                });
            }
        }

        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(builder.build());
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    private String buildTargetUrl(String path, Map<String, String> queryParams) {
        StringBuilder sb = new StringBuilder(apiBaseUrl).append(path);
        if (queryParams != null && !queryParams.isEmpty()) {
            boolean first = !path.contains("?");
            for (Map.Entry<String, String> entry : queryParams.entrySet()) {
                String key = entry.getKey();
                String value = entry.getValue();
                if (key == null || value == null) {
                    continue;
                }
                sb.append(first ? '?' : '&');
                first = false;
                sb.append(URLEncoder.encode(key, StandardCharsets.UTF_8));
                sb.append('=');
                sb.append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            }
        }
        return sb.toString();
    }

    private static Duration requirePositiveDuration(String fieldName, Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置字段 [" + fieldName + "] 必须为正时长");
        }
        return duration;
    }

    private static String[] combineSecrets(String[] secrets, String extra) {
        boolean hasExtra = extra != null && !extra.isEmpty();
        if (secrets == null || secrets.length == 0) {
            return hasExtra ? new String[]{extra} : new String[0];
        }
        if (!hasExtra) {
            return secrets;
        }
        String[] merged = new String[secrets.length + 1];
        System.arraycopy(secrets, 0, merged, 0, secrets.length);
        merged[secrets.length] = extra;
        return merged;
    }
}
