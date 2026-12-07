package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpResponse;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.support.SocialRandomUtil;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯原生 OAuth2 / OIDC 平台适配器通用抽象基类
 * <p>
 * 沉淀授权地址安全拼接、标准回调错误前置拦截、PKCE 参数组装、JSON 安全解析以及脱敏异常转译等公共原语，
 * 避免各平台适配器重复施工。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public abstract class AbstractOAuth2Provider implements SocialOAuthProvider {

    protected final SocialHttpClient httpClient;

    protected AbstractOAuth2Provider(SocialHttpClient httpClient) {
        if (httpClient == null) {
            throw new IllegalArgumentException("SocialHttpClient 不能为空");
        }
        this.httpClient = httpClient;
    }

    /**
     * 前置校验基础应用配置与回调参数有效性
     *
     * @param config   应用配置
     * @param callback 平台回调载体
     * @return 提取出的有效授权码 code
     */
    protected String validateCallbackAndExtractCode(SocialAppConfig config, SocialCallback callback) {
        if (config == null) {
            throw new IllegalArgumentException("社交应用配置 [SocialAppConfig] 不能为空");
        }
        if (callback == null) {
            throw new IllegalArgumentException("第三方回调参数 [SocialCallback] 不能为空");
        }
        if (callback.getError() != null && !callback.getError().isBlank()) {
            String desc = callback.getErrorDescription() != null ? callback.getErrorDescription() : callback.getError();
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "第三方授权拒绝或回调异常 [" + providerType() + "]: " + callback.getError() + " - " + desc,
                    config.getClientSecret()
            ));
        }
        String code = callback.resolveEffectiveCode();
        if (code == null || code.isBlank()) {
            throw new SocialAuthException("第三方回调参数中未携带有效授权码 [code]");
        }
        return code;
    }

    /**
     * 拼接完整 URL 与查询参数（统一使用 UTF-8 标准编码）
     *
     * @param baseUrl     基础地址
     * @param queryParams 查询参数字典
     * @return 编码后的完整 URL
     */
    protected String buildUrl(String baseUrl, Map<String, String> queryParams) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(baseUrl);
        if (queryParams != null) {
            queryParams.forEach((key, value) -> {
                if (key != null && value != null && !value.isBlank()) {
                    builder.queryParam(key, value);
                }
            });
        }
        return builder.encode(StandardCharsets.UTF_8).toUriString();
    }

    /**
     * 解析应用作用域字符串，若未配置则使用平台默认作用域
     *
     * @param config        应用配置
     * @param delimiter     分隔符（如空格或逗号）
     * @param defaultScopes 平台默认作用域列表
     * @return 拼接后的 scope 字符串
     */
    protected String resolveScopes(SocialAppConfig config, String delimiter, List<String> defaultScopes) {
        List<String> target = (config != null && config.getScopes() != null && !config.getScopes().isEmpty())
                ? config.getScopes() : defaultScopes;
        if (target == null || target.isEmpty()) {
            return "";
        }
        return String.join(delimiter, target);
    }

    /**
     * 当开启 PKCE 且上下文携带挑战码时追加 S256 参数
     *
     * @param params  授权参数字典
     * @param config  应用配置
     * @param context 授权上下文
     */
    protected void appendPkceIfEnabled(Map<String, String> params, SocialAppConfig config, SocialAuthorizeContext context) {
        if (isPkceEnabled(config) && context != null && context.getCodeChallenge() != null && !context.getCodeChallenge().isBlank()) {
            params.put("code_challenge", context.getCodeChallenge());
            params.put("code_challenge_method", "S256");
        }
    }

    /**
     * 校验 HTTP 响应状态码并将 JSON 响应体解析为不可变属性字典
     *
     * @param response  HTTP 响应
     * @param config    应用配置（用于凭据脱敏）
     * @param sceneDesc 业务阶段说明
     * @return 不可变 JSON 对象字典
     */
    protected Map<String, Object> parseJsonObjectOrThrow(SocialHttpResponse response, SocialAppConfig config, String sceneDesc) {
        String secret = config != null ? config.getClientSecret() : null;
        if (response == null) {
            throw new SocialHttpException("第三方 [" + providerType() + "] " + sceneDesc + " 未返回响应");
        }
        if (!response.isSuccess()) {
            String safeBody = SocialRandomUtil.maskSensitive(response.getBody(), secret);
            throw new SocialHttpException("第三方 [" + providerType() + "] " + sceneDesc
                    + " HTTP 状态异常: status=" + response.getStatusCode()
                    + (safeBody != null && !safeBody.isBlank() ? ", body=" + safeBody : ""));
        }
        String body = response.getBody();
        if (body == null || body.isBlank()) {
            throw new SocialAuthException("第三方 [" + providerType() + "] " + sceneDesc + " 响应体为空");
        }
        try {
            Map<String, Object> parsed = JsonUtil.parseMap(body);
            return parsed != null ? Collections.unmodifiableMap(new LinkedHashMap<>(parsed)) : Collections.emptyMap();
        } catch (Exception ex) {
            throw new SocialHttpException("第三方 [" + providerType() + "] " + sceneDesc + " 响应 JSON 解析失败", ex);
        }
    }

    protected static String getString(Map<String, Object> map, String key) {
        if (map == null || key == null) {
            return null;
        }
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        String str = String.valueOf(val);
        return str.isBlank() ? null : str;
    }

    protected static long getLong(Map<String, Object> map, String key, long defaultValue) {
        if (map == null || key == null) {
            return defaultValue;
        }
        Object val = map.get(key);
        if (val instanceof Number num) {
            return num.longValue();
        }
        if (val instanceof String str && !str.isBlank()) {
            try {
                return Long.parseLong(str.trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    protected static Boolean getBoolean(Map<String, Object> map, String key) {
        if (map == null || key == null) {
            return null;
        }
        Object val = map.get(key);
        if (val instanceof Boolean b) {
            return b;
        }
        if (val instanceof String str && !str.isBlank()) {
            if ("true".equalsIgnoreCase(str.trim())) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(str.trim())) {
                return Boolean.FALSE;
            }
        }
        return null;
    }

    protected static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String val : values) {
            if (val != null && !val.isBlank()) {
                return val;
            }
        }
        return null;
    }
}
