package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.DingtalkAppConfig;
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
import java.util.List;
import java.util.Map;

/**
 * 钉钉新版 OAuth2 (v1.0) 纯 Spring 6 RestClient 适配器
 * <p>
 * 对接钉钉新版个人与组织授权入口及 v1.0 用户访问令牌/联系人接口，正确处理可选组织参数与 {@code refreshToken} 续期，
 * 提取跨应用 {@code unionId} 与应用内 {@code openId} 并优先以 {@code unionId}（回退 {@code openId}）作为 {@code providerUserId}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class DingtalkOAuthProvider extends AbstractOAuth2Provider {

    private static final String AUTHORIZE_URL = "https://login.dingtalk.com/oauth2/auth";
    private static final String USER_ACCESS_TOKEN_URL = "https://api.dingtalk.com/v1.0/oauth2/userAccessToken";
    private static final String CONTACT_USER_INFO_URL = "https://api.dingtalk.com/v1.0/contact/users/me";
    private static final List<String> DEFAULT_SCOPES = List.of("openid");
    private static final List<String> DEFAULT_CORP_SCOPES = List.of("openid", "corpid");

    public DingtalkOAuthProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return SocialProviderType.DINGTALK.getCode();
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        String clientId = requireClientId(config, "clientId");
        DingtalkAppConfig dingtalk = config.getDingtalk();
        List<String> defaultScopes = (dingtalk != null && hasText(dingtalk.getCorpId()))
                ? DEFAULT_CORP_SCOPES : DEFAULT_SCOPES;

        Map<String, String> params = new LinkedHashMap<>();
        params.put("redirect_uri", resolveCallbackRedirectUri(config, context));
        params.put("response_type", "code");
        params.put("client_id", clientId);
        params.put("scope", resolveScopes(config, " ", defaultScopes));
        if (context != null && hasText(context.getState())) {
            params.put("state", context.getState());
        }
        String extraPrompt = config.getExtra() != null ? config.getExtra().get("prompt") : null;
        params.put("prompt", firstNonBlank(extraPrompt, "consent"));

        if (dingtalk != null) {
            if (hasText(dingtalk.getCorpId())) {
                params.put("corpId", dingtalk.getCorpId().trim());
            }
            if (dingtalk.isExclusiveLogin()) {
                params.put("exclusiveLogin", "true");
            }
            if (hasText(dingtalk.getExclusiveCorpId())) {
                params.put("exclusiveCorpId", dingtalk.getExclusiveCorpId().trim());
            }
            if (hasText(dingtalk.getOrgType())) {
                params.put("org_type", dingtalk.getOrgType().trim());
            }
        }
        return buildUrl(AUTHORIZE_URL, params);
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        String code = validateCallbackAndExtractCode(config, callback);
        requireClientCredentials(config);

        // 1. 以授权码向钉钉 v1.0 令牌端点换取用户访问令牌
        Map<String, Object> tokenBody = new LinkedHashMap<>();
        tokenBody.put("clientId", config.getClientId());
        tokenBody.put("clientSecret", config.getClientSecret());
        tokenBody.put("code", code);
        tokenBody.put("grantType", "authorization_code");

        SocialToken token = requestToken(config, tokenBody, "换取钉钉用户访问令牌", null);

        // 2. 携带 x-acs-dingtalk-access-token 请求头拉取当前授权用户资料
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-acs-dingtalk-access-token", token.getAccessToken());
        headers.put("Accept", "application/json");

        SocialHttpResponse userResp = httpClient.get(config.getAppKey(), CONTACT_USER_INFO_URL, null, headers);
        Map<String, Object> userMap = parseJsonObjectOrThrow(
                userResp, config, "获取钉钉联系人用户信息", token.getAccessToken());

        String unionId = getString(userMap, "unionId");
        String openId = getString(userMap, "openId");
        String providerUserId = firstNonBlank(unionId, openId);
        if (providerUserId == null) {
            throw new SocialAuthException("钉钉用户信息响应缺少 unionId / openId");
        }

        String configuredCorpId = config.getDingtalk() != null ? config.getDingtalk().getCorpId() : null;
        String tenantScopeId = firstNonBlank(token.getTenantScopeId(), getString(userMap, "corpId"), configuredCorpId);
        token.setOpenId(openId);
        token.setUnionId(unionId);
        token.setTenantScopeId(tenantScopeId);

        String nickname = getString(userMap, "nick");
        return SocialUser.builder()
                .provider(providerType())
                .appKey(config.getAppKey())
                .tenantScopeId(tenantScopeId)
                .providerUserId(providerUserId)
                .unionId(unionId)
                .openId(openId)
                .nickname(nickname)
                .username(firstNonBlank(nickname, providerUserId))
                .avatar(getString(userMap, "avatarUrl"))
                .email(getString(userMap, "email"))
                .emailVerified(null)
                .phone(getString(userMap, "mobile"))
                .phoneVerified(null)
                .snapshotUser(isTruthyFlag(userMap, "visitor"))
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
        tokenBody.put("clientId", config.getClientId());
        tokenBody.put("clientSecret", config.getClientSecret());
        tokenBody.put("refreshToken", refreshToken);
        tokenBody.put("grantType", "refresh_token");
        return requestToken(config, tokenBody, "刷新钉钉用户访问令牌", refreshToken);
    }

    private SocialToken requestToken(SocialAppConfig config,
                                     Map<String, Object> tokenBody,
                                     String sceneDesc,
                                     String extraSecret) {
        Map<String, String> headers = Map.of("Accept", "application/json");
        SocialHttpResponse response = httpClient.postJson(
                config.getAppKey(), USER_ACCESS_TOKEN_URL, JsonUtil.toJsonString(tokenBody), headers);
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(
                response, config, sceneDesc, extraSecret);

        String accessToken = getString(tokenMap, "accessToken");
        if (accessToken == null) {
            String errorDetail = firstNonBlank(
                    getString(tokenMap, "message"),
                    getString(tokenMap, "errmsg"),
                    getString(tokenMap, "code"));
            if (errorDetail != null) {
                throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                        "钉钉授权令牌请求失败: " + errorDetail, config.getClientSecret(), extraSecret));
            }
            throw new SocialAuthException("钉钉令牌响应缺少 accessToken");
        }

        return SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(firstNonBlank(getString(tokenMap, "refreshToken"), extraSecret))
                .expireIn(getLong(tokenMap, "expireIn", 0L))
                .tokenType("Bearer")
                .tenantScopeId(getString(tokenMap, "corpId"))
                .rawAttributes(tokenMap)
                .build();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
