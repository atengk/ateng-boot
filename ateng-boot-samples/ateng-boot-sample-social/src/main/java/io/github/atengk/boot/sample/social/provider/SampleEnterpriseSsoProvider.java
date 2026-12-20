package io.github.atengk.boot.sample.social.provider;

import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpResponse;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.provider.AbstractOAuth2Provider;
import io.github.atengk.boot.social.provider.SocialAuthorizeContext;
import io.github.atengk.boot.social.provider.SocialExchangeContext;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 企业自建 SSO / IAM 自定义第三方平台适配器样例
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Component
public class SampleEnterpriseSsoProvider extends AbstractOAuth2Provider {

    public static final String PROVIDER_TYPE = "ENTERPRISE_SSO";
    private static final String AUTHORIZE_URL = "https://sso.ateng.example.com/oauth2/authorize";
    private static final String TOKEN_URL = "https://sso.ateng.example.com/oauth2/token";
    private static final String USER_INFO_URL = "https://sso.ateng.example.com/oauth2/userinfo";

    public SampleEnterpriseSsoProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return PROVIDER_TYPE;
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", config.getClientId());
        params.put("redirect_uri", resolveCallbackRedirectUri(config, context));
        params.put("response_type", "code");
        params.put("scope", "openid profile email");
        if (context != null && context.getState() != null) {
            params.put("state", context.getState());
        }
        return buildUrl(AUTHORIZE_URL, params);
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        String code = validateCallbackAndExtractCode(config, callback);

        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("client_id", config.getClientId());
        form.put("client_secret", config.getClientSecret());
        String callbackRedirectUri = resolveCallbackRedirectUri(config, context);
        if (callbackRedirectUri != null && !callbackRedirectUri.isBlank()) {
            form.put("redirect_uri", callbackRedirectUri);
        }

        SocialHttpResponse tokenResp = httpClient.postForm(config.getAppKey(), TOKEN_URL, form, null);
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(tokenResp, config, "换取企业 SSO 令牌");
        String accessToken = getString(tokenMap, "access_token");
        if (accessToken == null) {
            throw new SocialAuthException("企业 SSO 令牌响应缺少 access_token");
        }

        SocialToken token = SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(getString(tokenMap, "refresh_token"))
                .expireIn(getLong(tokenMap, "expires_in", 0L))
                .idToken(getString(tokenMap, "id_token"))
                .openId(getString(tokenMap, "sub"))
                .rawAttributes(tokenMap)
                .build();

        SocialHttpResponse userResp = httpClient.get(config.getAppKey(), USER_INFO_URL, null,
                Map.of("Authorization", "Bearer " + accessToken));
        Map<String, Object> userMap = parseJsonObjectOrThrow(userResp, config, "获取企业 SSO 用户信息");

        String sub = firstNonBlank(getString(userMap, "sub"), token.getOpenId());
        return SocialUser.builder()
                .provider(PROVIDER_TYPE)
                .appKey(config.getAppKey())
                .providerUserId(sub)
                .openId(sub)
                .username(getString(userMap, "username"))
                .nickname(getString(userMap, "nickname"))
                .email(getString(userMap, "email"))
                .avatar(getString(userMap, "avatar"))
                .token(token)
                .rawAttributes(userMap)
                .build();
    }
}
