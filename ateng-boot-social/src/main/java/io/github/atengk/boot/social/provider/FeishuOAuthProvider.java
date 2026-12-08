package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpResponse;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialProviderType;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.support.SocialRandomUtil;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 飞书网页应用 OAuth2 (v2 令牌 + v1 用户信息) 纯 Spring 6 RestClient 适配器
 * <p>
 * 默认启用 OAuth 2.1 PKCE ({@code S256})；精准提取组织作用域 {@code tenant_key} 至 {@code tenantScopeId}，
 * 优先以跨应用 {@code union_id}（回退 {@code open_id}）作为 {@code providerUserId}，并支持 {@code refreshToken} 续期。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class FeishuOAuthProvider extends AbstractOAuth2Provider {

    private static final String AUTHORIZE_URL = "https://accounts.feishu.cn/open-apis/authen/v1/authorize";
    private static final String TOKEN_URL = "https://open.feishu.cn/open-apis/authen/v2/oauth/token";
    private static final String USER_INFO_URL = "https://open.feishu.cn/open-apis/authen/v1/user_info";

    public FeishuOAuthProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return SocialProviderType.FEISHU.getCode();
    }

    @Override
    public boolean supportsPkce() {
        return true;
    }

    @Override
    public boolean isPkceEnabled(SocialAppConfig config) {
        return config == null || !Boolean.FALSE.equals(config.getPkce());
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        String clientId = requireClientId(config, "clientId");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", clientId);
        params.put("redirect_uri", resolveCallbackRedirectUri(config, context));
        params.put("response_type", "code");
        String scopeStr = resolveScopes(config, " ", null);
        if (!scopeStr.isBlank()) {
            params.put("scope", scopeStr);
        }
        if (context != null && context.getState() != null && !context.getState().isBlank()) {
            params.put("state", context.getState());
        }
        appendPkceIfEnabled(params, config, context);
        return buildUrl(AUTHORIZE_URL, params);
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        String code = validateCallbackAndExtractCode(config, callback);
        requireClientCredentials(config);

        // 1. 对接飞书 v2 令牌端点换取 access_token 与 refresh_token（启用 PKCE 时透传 code_verifier）
        Map<String, Object> tokenBody = new LinkedHashMap<>();
        tokenBody.put("grant_type", "authorization_code");
        tokenBody.put("client_id", config.getClientId());
        tokenBody.put("client_secret", config.getClientSecret());
        tokenBody.put("code", code);
        String callbackRedirectUri = resolveCallbackRedirectUri(config, context);
        if (callbackRedirectUri != null && !callbackRedirectUri.isBlank()) {
            tokenBody.put("redirect_uri", callbackRedirectUri);
        }
        if (isPkceEnabled(config) && context != null) {
            String codeVerifier = context.resolveCodeVerifier();
            if (codeVerifier != null && !codeVerifier.isBlank()) {
                tokenBody.put("code_verifier", codeVerifier);
            }
        }

        SocialToken token = requestToken(config, tokenBody, "换取飞书 v2 访问令牌", null);

        // 2. 拉取飞书当前授权用户信息并映射 tenant_key / union_id / open_id
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + token.getAccessToken());
        headers.put("Accept", "application/json");

        SocialHttpResponse userResp = httpClient.get(config.getAppKey(), USER_INFO_URL, null, headers);
        Map<String, Object> userMap = parseJsonObjectOrThrow(
                userResp, config, "获取飞书用户信息", token.getAccessToken());

        if (userMap.containsKey("code") && getLong(userMap, "code", 0L) != 0L) {
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "获取飞书用户信息失败: code=" + getLong(userMap, "code", -1L)
                            + ", msg=" + getString(userMap, "msg"),
                    config.getClientSecret(), token.getAccessToken()));
        }

        Map<String, Object> nestedData = getNestedMap(userMap, "data");
        Map<String, Object> dataMap = nestedData != null ? nestedData : userMap;

        String tenantKey = getString(dataMap, "tenant_key");
        String unionId = getString(dataMap, "union_id");
        String openId = getString(dataMap, "open_id");
        String providerUserId = firstNonBlank(unionId, openId);
        if (providerUserId == null) {
            throw new SocialAuthException("飞书用户信息响应缺少 union_id / open_id");
        }

        token.setOpenId(openId);
        token.setUnionId(unionId);
        token.setTenantScopeId(tenantKey);

        String name = getString(dataMap, "name");
        String enName = getString(dataMap, "en_name");
        String avatar = firstNonBlank(
                getString(dataMap, "avatar_url"),
                getString(dataMap, "avatar_big"),
                getString(dataMap, "avatar_middle"),
                getString(dataMap, "avatar_thumb")
        );

        return SocialUser.builder()
                .provider(providerType())
                .appKey(config.getAppKey())
                .tenantScopeId(tenantKey)
                .providerUserId(providerUserId)
                .unionId(unionId)
                .openId(openId)
                .nickname(firstNonBlank(name, enName))
                .username(firstNonBlank(enName, getString(dataMap, "user_id"), name))
                .avatar(avatar)
                .email(firstNonBlank(getString(dataMap, "email"), getString(dataMap, "enterprise_email")))
                .emailVerified(null)
                .phone(getString(dataMap, "mobile"))
                .phoneVerified(null)
                .token(token)
                .rawAttributes(userMap)
                .build();
    }

    @Override
    public SocialToken refreshToken(SocialAppConfig config, String refreshToken) {
        requireClientCredentials(config);
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalArgumentException("刷新令牌 [refreshToken] 不能为空");
        }
        Map<String, Object> tokenBody = new LinkedHashMap<>();
        tokenBody.put("grant_type", "refresh_token");
        tokenBody.put("client_id", config.getClientId());
        tokenBody.put("client_secret", config.getClientSecret());
        tokenBody.put("refresh_token", refreshToken);
        return requestToken(config, tokenBody, "刷新飞书 v2 访问令牌", refreshToken);
    }

    private SocialToken requestToken(SocialAppConfig config,
                                     Map<String, Object> tokenBody,
                                     String sceneDesc,
                                     String extraSecret) {
        Map<String, String> headers = Map.of("Accept", "application/json");
        SocialHttpResponse response = httpClient.postJson(
                config.getAppKey(), TOKEN_URL, JsonUtil.toJsonString(tokenBody), headers);
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(response, config, sceneDesc, extraSecret);

        long code = tokenMap.containsKey("code") ? getLong(tokenMap, "code", 0L) : 0L;
        String error = getString(tokenMap, "error");
        if (code != 0L || error != null) {
            String desc = firstNonBlank(
                    getString(tokenMap, "error_description"),
                    getString(tokenMap, "msg"),
                    error);
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "飞书授权令牌请求失败: code=" + code + ", detail=" + desc,
                    config.getClientSecret(), extraSecret));
        }

        String accessToken = getString(tokenMap, "access_token");
        if (accessToken == null) {
            throw new SocialAuthException("飞书 v2 令牌响应缺少 access_token");
        }

        return SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(firstNonBlank(getString(tokenMap, "refresh_token"), extraSecret))
                .expireIn(getLong(tokenMap, "expires_in", 0L))
                .tokenType(firstNonBlank(getString(tokenMap, "token_type"), "Bearer"))
                .scope(getString(tokenMap, "scope"))
                .rawAttributes(tokenMap)
                .build();
    }
}
