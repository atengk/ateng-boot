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
 * 微信小程序 code2Session 自定义 SPI 扩展样例
 * <p>
 * 演示通过实现 {@link io.github.atengk.boot.social.provider.SocialOAuthProvider} 扩展非内置小程序直传换码，
 * 并联动底座 {@code rejectSnapshotUser}（7009）安全防卫机制。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Component
public class SampleWechatMiniProgramProvider extends AbstractOAuth2Provider {

    public static final String PROVIDER_TYPE = "WECHAT_MINI_PROGRAM";
    private static final String CODE2SESSION_URL = "https://api.weixin.qq.com/sns/jscode2session";

    public SampleWechatMiniProgramProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return PROVIDER_TYPE;
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        return CODE2SESSION_URL;
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        return directExchangeUser(config, callback);
    }

    @Override
    public SocialUser directExchangeUser(SocialAppConfig config, SocialCallback callback) {
        String code = validateCallbackAndExtractCode(config, callback);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appid", config.getClientId());
        params.put("secret", config.getClientSecret());
        params.put("js_code", code);
        params.put("grant_type", "authorization_code");

        SocialHttpResponse response = httpClient.get(config.getAppKey(), CODE2SESSION_URL, params, null);
        Map<String, Object> data = parseJsonObjectOrThrow(response, config, "微信小程序 code2Session");

        long errcode = getLong(data, "errcode", 0L);
        if (errcode != 0L) {
            throw new SocialAuthException("微信小程序 code2Session 失败: errcode=" + errcode
                    + ", errmsg=" + getString(data, "errmsg"));
        }
        String openId = getString(data, "openid");
        if (openId == null) {
            throw new SocialAuthException("微信小程序响应缺少 openid");
        }
        String unionId = getString(data, "unionid");
        boolean snapshot = "1".equals(getString(data, "is_snapshotuser"))
                || Boolean.TRUE.equals(getBoolean(data, "is_snapshotuser"));

        SocialToken token = SocialToken.builder()
                .accessToken(firstNonBlank(getString(data, "session_key"), getString(data, "access_token")))
                .openId(openId)
                .unionId(unionId)
                .rawAttributes(data)
                .build();

        return SocialUser.builder()
                .provider(PROVIDER_TYPE)
                .appKey(config.getAppKey())
                .providerUserId(openId)
                .openId(openId)
                .unionId(unionId)
                .snapshotUser(snapshot)
                .token(token)
                .rawAttributes(data)
                .build();
    }
}
