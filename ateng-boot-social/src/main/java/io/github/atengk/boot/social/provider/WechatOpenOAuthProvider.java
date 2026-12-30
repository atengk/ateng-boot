package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpResponse;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialProviderType;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.support.SocialRandomUtil;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 微信开放平台网站应用扫码（{@code snsapi_login}）与移动 App 原生直传换码纯 Spring 6 RestClient 适配器
 * <p>
 * 完整覆写网站扫码授权地址生成、授权码换取令牌、App 原生 {@link #directExchangeUser} 直传换码、
 * 拉取用户信息（支持 {@code extra.fetchUserInfo=false} 跳过）及 {@code refreshToken} 续期，
 * 同时提取跨应用 {@code unionid} 与应用内 {@code openid}（{@code providerUserId=openid}），
 * 并识别 {@code is_snapshotuser} 标记以联动 {@code SocialAuthTemplate} 触发 {@code 7009} 快照虚拟账号拦截。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class WechatOpenOAuthProvider extends AbstractOAuth2Provider {

    private static final String AUTHORIZE_URL = "https://open.weixin.qq.com/connect/qrconnect";
    private static final String ACCESS_TOKEN_URL = "https://api.weixin.qq.com/sns/oauth2/access_token";
    private static final String REFRESH_TOKEN_URL = "https://api.weixin.qq.com/sns/oauth2/refresh_token";
    private static final String USER_INFO_URL = "https://api.weixin.qq.com/sns/userinfo";
    private static final List<String> DEFAULT_SCOPES = List.of("snsapi_login");

    public WechatOpenOAuthProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return SocialProviderType.WECHAT_OPEN.getCode();
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        String appId = requireClientId(config, "appid");
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appid", appId);
        params.put("redirect_uri", resolveCallbackRedirectUri(config, context));
        params.put("response_type", "code");
        params.put("scope", resolveScopes(config, ",", DEFAULT_SCOPES));
        if (context != null && context.getState() != null && !context.getState().isBlank()) {
            params.put("state", context.getState());
        }
        return buildUrl(AUTHORIZE_URL, params) + "#wechat_redirect";
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        String code = validateCallbackAndExtractCode(config, callback);
        return exchangeByCode(config, code);
    }

    @Override
    public SocialUser directExchangeUser(SocialAppConfig config, SocialCallback callback) {
        // 原生移动 App 通过微信 SDK 获取 code 后直传服务端，跳过 state 与 redirect_uri 阶段
        String code = validateCallbackAndExtractCode(config, callback);
        return exchangeByCode(config, code);
    }

    private SocialUser exchangeByCode(SocialAppConfig config, String code) {
        String appId = requireClientId(config, "appid");
        String secret = requireClientSecret(config, "secret");

        // 1. 授权码换取 access_token、openid 与可选 unionid/is_snapshotuser
        Map<String, String> tokenParams = new LinkedHashMap<>();
        tokenParams.put("appid", appId);
        tokenParams.put("secret", secret);
        tokenParams.put("code", code);
        tokenParams.put("grant_type", "authorization_code");

        SocialHttpResponse tokenResp = httpClient.get(config.getAppKey(), ACCESS_TOKEN_URL, tokenParams, null);
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(tokenResp, config, "换取微信开放平台访问令牌", secret);

        long tokenErrcode = getLong(tokenMap, "errcode", 0L);
        if (tokenErrcode != 0L) {
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "微信开放平台授权换码失败: errcode=" + tokenErrcode + ", errmsg=" + getString(tokenMap, "errmsg"),
                    secret));
        }

        String accessToken = getString(tokenMap, "access_token");
        String tokenOpenId = getString(tokenMap, "openid");
        if (accessToken == null || tokenOpenId == null) {
            throw new SocialAuthException("微信开放平台令牌响应缺少 access_token 或 openid");
        }
        String tokenUnionId = getString(tokenMap, "unionid");
        boolean tokenSnapshot = isTruthyFlag(tokenMap, "is_snapshotuser");

        // 2. 默认拉取微信开放平台用户基础资料与跨端 unionid；仅显式配置 extra.fetchUserInfo=false 时跳过以兼容 snsapi_base
        Map<String, String> extra = config.getExtra();
        boolean fetchUserInfo = extra == null || !"false".equalsIgnoreCase(extra.get("fetchUserInfo"));
        Map<String, Object> userMap = Collections.emptyMap();
        if (fetchUserInfo) {
            String lang = extra != null ? extra.get("lang") : null;
            Map<String, String> userParams = new LinkedHashMap<>();
            userParams.put("access_token", accessToken);
            userParams.put("openid", tokenOpenId);
            userParams.put("lang", firstNonBlank(lang, "zh_CN"));

            SocialHttpResponse userResp = httpClient.get(config.getAppKey(), USER_INFO_URL, userParams, null);
            userMap = parseJsonObjectOrThrow(
                    userResp, config, "获取微信开放平台用户信息", secret, accessToken);

            long userErrcode = getLong(userMap, "errcode", 0L);
            if (userErrcode != 0L) {
                throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                        "获取微信开放平台用户信息失败: errcode=" + userErrcode + ", errmsg=" + getString(userMap, "errmsg"),
                        secret, accessToken));
            }
        }

        String openId = firstNonBlank(getString(userMap, "openid"), tokenOpenId);
        String unionId = firstNonBlank(getString(userMap, "unionid"), tokenUnionId);
        boolean snapshotUser = tokenSnapshot || isTruthyFlag(userMap, "is_snapshotuser");

        Map<String, Object> mergedRaw = new LinkedHashMap<>(userMap.isEmpty() ? tokenMap : userMap);
        if (tokenMap.containsKey("is_snapshotuser") && !mergedRaw.containsKey("is_snapshotuser")) {
            mergedRaw.put("is_snapshotuser", tokenMap.get("is_snapshotuser"));
        }

        SocialToken token = SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(getString(tokenMap, "refresh_token"))
                .expireIn(getLong(tokenMap, "expires_in", 0L))
                .tokenType("Bearer")
                .scope(getString(tokenMap, "scope"))
                .openId(openId)
                .unionId(unionId)
                .rawAttributes(tokenMap)
                .build();

        String nickname = getString(userMap, "nickname");
        return SocialUser.builder()
                .provider(providerType())
                .appKey(config.getAppKey())
                .providerUserId(openId)
                .openId(openId)
                .unionId(unionId)
                .nickname(nickname)
                .username(firstNonBlank(nickname, openId))
                .avatar(getString(userMap, "headimgurl"))
                .snapshotUser(snapshotUser)
                .token(token)
                .rawAttributes(Collections.unmodifiableMap(mergedRaw))
                .build();
    }

    @Override
    public SocialToken refreshToken(SocialAppConfig config, String refreshToken) {
        String appId = requireClientId(config, "appid");
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalArgumentException("刷新令牌 [refreshToken] 不能为空");
        }

        Map<String, String> params = new LinkedHashMap<>();
        params.put("appid", appId);
        params.put("grant_type", "refresh_token");
        params.put("refresh_token", refreshToken);

        SocialHttpResponse response = httpClient.get(config.getAppKey(), REFRESH_TOKEN_URL, params, null);
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(
                response, config, "刷新微信开放平台访问令牌", refreshToken);

        long errcode = getLong(tokenMap, "errcode", 0L);
        if (errcode != 0L) {
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "刷新微信开放平台访问令牌失败: errcode=" + errcode + ", errmsg=" + getString(tokenMap, "errmsg"),
                    config.getClientSecret(), refreshToken));
        }

        String accessToken = getString(tokenMap, "access_token");
        if (accessToken == null) {
            throw new SocialAuthException("微信开放平台续期响应缺少 access_token");
        }

        return SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(firstNonBlank(getString(tokenMap, "refresh_token"), refreshToken))
                .expireIn(getLong(tokenMap, "expires_in", 0L))
                .tokenType("Bearer")
                .scope(getString(tokenMap, "scope"))
                .openId(getString(tokenMap, "openid"))
                .unionId(getString(tokenMap, "unionid"))
                .rawAttributes(tokenMap)
                .build();
    }
}
