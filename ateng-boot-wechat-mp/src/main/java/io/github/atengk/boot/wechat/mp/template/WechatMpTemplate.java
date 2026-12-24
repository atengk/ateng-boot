package io.github.atengk.boot.wechat.mp.template;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpResponse;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.model.WechatMpPhoneInfo;
import io.github.atengk.boot.wechat.mp.model.WechatMpQrCodeRequest;
import io.github.atengk.boot.wechat.mp.model.WechatMpQrCodeResult;
import io.github.atengk.boot.wechat.mp.model.WechatMpSessionResult;
import io.github.atengk.boot.wechat.mp.model.WechatMpSubscribeMessageRequest;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.token.DefaultWechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.InMemoryWechatMpAccessTokenStore;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.util.unit.DataSize;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * 微信小程序服务端编程式对称主门面
 * 封装多应用防串号路由、{@code stable_token} CAS 防风暴自动重试、登录换码、手机号换取、
 * 无限制小程序码生成、订阅消息发送及受管通用调用逃生舱，严格解耦业务持久化与控制器
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class WechatMpTemplate {

    private static final String PATH_CODE2SESSION = "/sns/jscode2session";
    private static final String PATH_GET_PHONE_NUMBER = "/wxa/business/getuserphonenumber";
    private static final String PATH_GET_UNLIMITED_QR_CODE = "/wxa/getwxacodeunlimit";
    private static final String PATH_SUBSCRIBE_SEND = "/cgi-bin/message/subscribe/send";
    private static final long DEFAULT_MAX_QR_CODE_BYTES = 2L * 1024L * 1024L;

    private final WechatMpConfigRegistry configRegistry;
    private final WechatMpHttpClient httpClient;
    private final WechatMpAccessTokenProvider accessTokenProvider;
    private final WechatMpProperties properties;

    public WechatMpTemplate(WechatMpConfigRegistry configRegistry, WechatMpHttpClient httpClient) {
        this(
                configRegistry,
                httpClient,
                createDefaultTokenProvider(httpClient),
                new WechatMpProperties()
        );
    }

    public WechatMpTemplate(WechatMpConfigRegistry configRegistry,
                            WechatMpHttpClient httpClient,
                            WechatMpAccessTokenProvider accessTokenProvider,
                            WechatMpProperties properties) {
        if (configRegistry == null || httpClient == null || accessTokenProvider == null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "WechatMpConfigRegistry、WechatMpHttpClient 与 WechatMpAccessTokenProvider 不能为空");
        }
        this.configRegistry = configRegistry;
        this.httpClient = httpClient;
        this.accessTokenProvider = accessTokenProvider;
        this.properties = properties != null ? properties : new WechatMpProperties();
    }

    // ==================== 访问令牌管理 ====================

    /**
     * 获取默认小程序应用的有效访问令牌
     */
    public String getAccessToken() {
        return accessTokenProvider.getAccessToken(configRegistry.resolveDefault());
    }

    /**
     * 获取指定小程序应用的有效访问令牌
     */
    public String getAccessToken(String appKey) {
        return accessTokenProvider.getAccessToken(configRegistry.resolveRequired(appKey));
    }

    /**
     * 强制刷新默认小程序应用的访问令牌（受冷却窗口保护）
     */
    public String forceRefreshAccessToken() {
        return accessTokenProvider.forceRefreshAccessToken(configRegistry.resolveDefault());
    }

    /**
     * 强制刷新指定小程序应用的访问令牌（受冷却窗口保护）
     */
    public String forceRefreshAccessToken(String appKey) {
        return accessTokenProvider.forceRefreshAccessToken(configRegistry.resolveRequired(appKey));
    }

    // ==================== 核心强类型协议 ====================

    /**
     * 使用默认小程序应用执行 {@code jscode2session} 登录换码
     */
    public WechatMpSessionResult code2Session(String jsCode) {
        validateJsCode(jsCode);
        return executeCode2Session(configRegistry.resolveDefault(), jsCode);
    }

    /**
     * 使用指定小程序应用执行 {@code jscode2session} 登录换码
     */
    public WechatMpSessionResult code2Session(String appKey, String jsCode) {
        validateJsCode(jsCode);
        return executeCode2Session(configRegistry.resolveRequired(appKey), jsCode);
    }

    /**
     * 使用默认小程序应用执行新版 {@code getPhoneNumber} 手机号换取
     */
    public WechatMpPhoneInfo getPhoneNumber(String phoneCode) {
        validatePhoneCode(phoneCode);
        return executeGetPhoneNumber(configRegistry.resolveDefault(), phoneCode);
    }

    /**
     * 使用指定小程序应用执行新版 {@code getPhoneNumber} 手机号换取
     */
    public WechatMpPhoneInfo getPhoneNumber(String appKey, String phoneCode) {
        validatePhoneCode(phoneCode);
        return executeGetPhoneNumber(configRegistry.resolveRequired(appKey), phoneCode);
    }

    /**
     * 使用默认小程序应用生成无限制小程序码
     */
    public WechatMpQrCodeResult getUnlimitedQrCode(WechatMpQrCodeRequest request) {
        requireQrCodeRequest(request);
        return executeGetUnlimitedQrCode(configRegistry.resolveDefault(), request);
    }

    /**
     * 使用指定小程序应用生成无限制小程序码
     */
    public WechatMpQrCodeResult getUnlimitedQrCode(String appKey, WechatMpQrCodeRequest request) {
        requireQrCodeRequest(request);
        return executeGetUnlimitedQrCode(configRegistry.resolveRequired(appKey), request);
    }

    /**
     * 使用默认小程序应用发送订阅消息
     */
    public void sendSubscribeMessage(WechatMpSubscribeMessageRequest request) {
        requireSubscribeRequest(request);
        executeSendSubscribeMessage(configRegistry.resolveDefault(), request);
    }

    /**
     * 使用指定小程序应用发送订阅消息
     */
    public void sendSubscribeMessage(String appKey, WechatMpSubscribeMessageRequest request) {
        requireSubscribeRequest(request);
        executeSendSubscribeMessage(configRegistry.resolveRequired(appKey), request);
    }

    // ==================== 受管通用调用逃生舱 ====================

    /**
     * 使用默认小程序应用向指定相对路径发起受管 POST JSON 调用（自动注入令牌与单次 CAS 重试）
     */
    public String postJsonWithAccessToken(String path, Object body) {
        validateEscapeHatchPath(path);
        return executeEscapePost(configRegistry.resolveDefault(), path, body);
    }

    /**
     * 使用指定小程序应用向指定相对路径发起受管 POST JSON 调用（自动注入令牌与单次 CAS 重试）
     */
    public String postJsonWithAccessToken(String appKey, String path, Object body) {
        validateEscapeHatchPath(path);
        return executeEscapePost(configRegistry.resolveRequired(appKey), path, body);
    }

    /**
     * 使用默认小程序应用向指定相对路径发起受管 GET 调用（自动注入令牌与单次 CAS 重试）
     */
    public String getWithAccessToken(String path, Map<String, String> queryParams) {
        validateEscapeHatchPath(path);
        validateEscapeHatchQuery(queryParams);
        return executeEscapeGet(configRegistry.resolveDefault(), path, queryParams);
    }

    /**
     * 使用指定小程序应用向指定相对路径发起受管 GET 调用（自动注入令牌与单次 CAS 重试）
     */
    public String getWithAccessToken(String appKey, String path, Map<String, String> queryParams) {
        validateEscapeHatchPath(path);
        validateEscapeHatchQuery(queryParams);
        return executeEscapeGet(configRegistry.resolveRequired(appKey), path, queryParams);
    }

    // ==================== 配置查询 ====================

    /**
     * 按微信平台 AppId 反向解析可用应用配置
     */
    public WechatMpAppConfig resolveAppConfigByAppId(String appId) {
        return configRegistry.resolveByAppId(appId);
    }

    /**
     * 判断指定逻辑应用键是否存在于注册表中
     */
    public boolean hasApp(String appKey) {
        return configRegistry.hasApp(appKey);
    }

    // ==================== 内部执行逻辑 ====================

    private WechatMpSessionResult executeCode2Session(WechatMpAppConfig config, String jsCode) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("appid", config.getAppId());
        query.put("secret", config.getAppSecret());
        query.put("js_code", jsCode.trim());
        query.put("grant_type", "authorization_code");

        JsonNode root = httpClient.getJson(
                config.getAppKey(),
                PATH_CODE2SESSION,
                query,
                WechatMpResultCode.CODE2SESSION_FAILED,
                config.getAppSecret()
        );

        String openId = root.path("openid").asText(null);
        String sessionKey = root.path("session_key").asText(null);
        String unionId = root.path("unionid").asText(null);
        if (openId == null || openId.isBlank() || sessionKey == null || sessionKey.isBlank()) {
            throw new WechatMpException(
                    WechatMpResultCode.CODE2SESSION_FAILED,
                    "微信 jscode2session 响应缺少 openid 或 session_key",
                    config.getAppKey(),
                    null,
                    null
            );
        }
        return new WechatMpSessionResult(openId, unionId, sessionKey);
    }

    private WechatMpPhoneInfo executeGetPhoneNumber(WechatMpAppConfig config, String phoneCode) {
        boolean verifyWatermark = properties.getPhone() == null || properties.getPhone().isVerifyWatermarkAppId();
        return executeWithAccessTokenRetry(config, token -> {
            Map<String, String> query = Collections.singletonMap("access_token", token);
            Map<String, String> body = Collections.singletonMap("code", phoneCode.trim());
            JsonNode root = httpClient.postJson(
                    config.getAppKey(),
                    PATH_GET_PHONE_NUMBER,
                    query,
                    body,
                    WechatMpResultCode.PHONE_NUMBER_FETCH_FAILED,
                    config.getAppSecret(),
                    token
            );
            JsonNode phoneNode = root.path("phone_info");
            if (phoneNode == null || phoneNode.isMissingNode() || !phoneNode.isObject()) {
                throw new WechatMpException(
                        WechatMpResultCode.PHONE_NUMBER_FETCH_FAILED,
                        "微信 getPhoneNumber 响应缺少 phone_info 节点",
                        config.getAppKey(),
                        null,
                        null
                );
            }
            String phoneNumber = phoneNode.path("phoneNumber").asText(null);
            String purePhoneNumber = phoneNode.path("purePhoneNumber").asText(null);
            String countryCode = phoneNode.path("countryCode").asText(null);
            JsonNode watermarkNode = phoneNode.path("watermark");
            String watermarkAppId = (watermarkNode != null && watermarkNode.isObject())
                    ? watermarkNode.path("appid").asText(null) : null;
            Long watermarkTimestamp = (watermarkNode != null && watermarkNode.isObject() && watermarkNode.has("timestamp"))
                    ? watermarkNode.path("timestamp").asLong() : null;

            if (verifyWatermark) {
                if (watermarkAppId == null || watermarkAppId.isBlank()
                        || !config.getAppId().equals(watermarkAppId)) {
                    throw new WechatMpException(
                            WechatMpResultCode.PHONE_NUMBER_FETCH_FAILED,
                            "微信手机号响应 watermark.appid 缺失或与当前应用 AppId 不一致",
                            config.getAppKey(),
                            null,
                            null
                    );
                }
            }
            if ((phoneNumber == null || phoneNumber.isBlank())
                    && (purePhoneNumber == null || purePhoneNumber.isBlank())) {
                throw new WechatMpException(
                        WechatMpResultCode.PHONE_NUMBER_FETCH_FAILED,
                        "微信 getPhoneNumber 响应缺少有效手机号",
                        config.getAppKey(),
                        null,
                        null
                );
            }
            return new WechatMpPhoneInfo(phoneNumber, purePhoneNumber, countryCode, watermarkAppId, watermarkTimestamp);
        });
    }

    private WechatMpQrCodeResult executeGetUnlimitedQrCode(WechatMpAppConfig config, WechatMpQrCodeRequest request) {
        long maxBytes = resolveMaxQrCodeBytes();
        Map<String, Object> payload = request.toWechatPayloadMap();
        return executeWithAccessTokenRetry(config, token -> {
            Map<String, String> query = Collections.singletonMap("access_token", token);
            WechatMpHttpResponse response = httpClient.postForBinary(
                    config.getAppKey(),
                    PATH_GET_UNLIMITED_QR_CODE,
                    query,
                    payload,
                    maxBytes,
                    WechatMpResultCode.QRCODE_GENERATE_FAILED,
                    config.getAppSecret(),
                    token
            );
            String contentType = response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE);
            return new WechatMpQrCodeResult(response.getBody(), contentType);
        });
    }

    private void executeSendSubscribeMessage(WechatMpAppConfig config, WechatMpSubscribeMessageRequest request) {
        Map<String, Object> payload = request.toWechatPayloadMap();
        executeWithAccessTokenRetry(config, token -> {
            Map<String, String> query = Collections.singletonMap("access_token", token);
            httpClient.postJson(
                    config.getAppKey(),
                    PATH_SUBSCRIBE_SEND,
                    query,
                    payload,
                    WechatMpResultCode.SUBSCRIBE_MESSAGE_SEND_FAILED,
                    config.getAppSecret(),
                    token
            );
            return null;
        });
    }

    private String executeEscapePost(WechatMpAppConfig config, String path, Object body) {
        return executeWithAccessTokenRetry(config, token -> {
            Map<String, String> query = Collections.singletonMap("access_token", token);
            return httpClient.postJsonForRawString(
                    config.getAppKey(),
                    path,
                    query,
                    body,
                    WechatMpResultCode.WECHAT_API_ERROR,
                    config.getAppSecret(),
                    token
            );
        });
    }

    private String executeEscapeGet(WechatMpAppConfig config, String path, Map<String, String> queryParams) {
        return executeWithAccessTokenRetry(config, token -> {
            Map<String, String> merged = new LinkedHashMap<>();
            merged.put("access_token", token);
            if (queryParams != null && !queryParams.isEmpty()) {
                merged.putAll(queryParams);
            }
            return httpClient.getJsonForRawString(
                    config.getAppKey(),
                    path,
                    merged,
                    WechatMpResultCode.WECHAT_API_ERROR,
                    config.getAppSecret(),
                    token
            );
        });
    }

    private <T> T executeWithAccessTokenRetry(WechatMpAppConfig config, Function<String, T> action) {
        boolean retryEnabled = properties.getToken() == null || properties.getToken().isRetryOnInvalidToken();
        String currentToken = accessTokenProvider.getAccessToken(config);
        try {
            return action.apply(currentToken);
        } catch (WechatMpException ex) {
            if (!retryEnabled || ex.getWechatErrCode() == null
                    || !WechatMpHttpClient.isInvalidTokenErrCode(ex.getWechatErrCode())) {
                throw ex;
            }
            // 严格上限重试 1 次，并携带 failedToken 执行 CAS 代际比对防止并发强刷风暴
            String refreshedToken = accessTokenProvider.refreshIfMatches(config, currentToken);
            return action.apply(refreshedToken);
        }
    }

    private long resolveMaxQrCodeBytes() {
        if (properties.getQrcode() == null) {
            return DEFAULT_MAX_QR_CODE_BYTES;
        }
        DataSize size = properties.getQrcode().getMaxResponseSize();
        return (size != null && size.toBytes() > 0L) ? size.toBytes() : DEFAULT_MAX_QR_CODE_BYTES;
    }

    private static WechatMpAccessTokenProvider createDefaultTokenProvider(WechatMpHttpClient httpClient) {
        WechatMpProperties defaults = new WechatMpProperties();
        return new DefaultWechatMpAccessTokenProvider(
                httpClient,
                new InMemoryWechatMpAccessTokenStore(defaults.getToken().getMaxInMemorySize()),
                defaults
        );
    }

    private static void validateJsCode(String jsCode) {
        if (jsCode == null || jsCode.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "微信小程序登录凭证 jsCode 不能为空");
        }
    }

    private static void validatePhoneCode(String phoneCode) {
        if (phoneCode == null || phoneCode.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "微信小程序手机号凭证 phoneCode 不能为空");
        }
    }

    private static void requireQrCodeRequest(WechatMpQrCodeRequest request) {
        if (request == null) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "小程序码请求参数不能为空");
        }
        request.validate();
    }

    private static void requireSubscribeRequest(WechatMpSubscribeMessageRequest request) {
        if (request == null) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "订阅消息请求参数不能为空");
        }
        request.validate();
    }

    private static void validateEscapeHatchPath(String path) {
        if (path == null || path.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "受管逃生舱路径 path 不能为空");
        }
        if (!path.startsWith("/") || path.startsWith("//")) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                    "受管逃生舱路径 path 必须以单个 '/' 开头");
        }
        if (path.contains("://") || path.contains("..") || path.contains("\\") || path.contains("#")) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                    "受管逃生舱路径 path 禁止包含绝对协议、路径穿越、反斜杠或 Fragment");
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                        "受管逃生舱路径 path 禁止包含空白或控制字符");
            }
        }
        int qIdx = path.indexOf('?');
        if (qIdx >= 0) {
            String rawQuery = path.substring(qIdx + 1).toLowerCase(Locale.ROOT);
            for (String pair : rawQuery.split("&")) {
                int eq = pair.indexOf('=');
                String key = eq >= 0 ? pair.substring(0, eq) : pair;
                if ("access_token".equals(key)) {
                    throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                            "受管逃生舱禁止手动传入 access_token 查询参数");
                }
            }
        }
    }

    private static void validateEscapeHatchQuery(Map<String, String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) {
            return;
        }
        for (String key : queryParams.keySet()) {
            if (key != null && "access_token".equalsIgnoreCase(key.trim())) {
                throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER,
                        "受管逃生舱禁止手动传入 access_token 查询参数");
            }
        }
    }
}
