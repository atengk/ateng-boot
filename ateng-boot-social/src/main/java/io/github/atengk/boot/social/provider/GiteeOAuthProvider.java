package io.github.atengk.boot.social.provider;

import com.fasterxml.jackson.core.type.TypeReference;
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
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gitee OAuth2 (v5) 纯 Spring 6 RestClient 适配器
 * <p>
 * 取 Gitee 不可变数字 {@code id} 作为 {@code providerUserId}，通过 {@code /api/v5/emails} 筛选
 * {@code state=confirmed} 邮箱标记 {@code emailVerified=true}，并支持 {@code refreshToken} 续期。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Slf4j
public class GiteeOAuthProvider extends AbstractOAuth2Provider {

    private static final String AUTHORIZE_URL = "https://gitee.com/oauth/authorize";
    private static final String TOKEN_URL = "https://gitee.com/oauth/token";
    private static final String USER_INFO_URL = "https://gitee.com/api/v5/user";
    private static final String USER_EMAILS_URL = "https://gitee.com/api/v5/emails";
    private static final List<String> DEFAULT_SCOPES = List.of("user_info", "emails");

    public GiteeOAuthProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return SocialProviderType.GITEE.getCode();
    }

    @Override
    public boolean supportsPkce() {
        return true;
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", config.getClientId());
        params.put("redirect_uri", resolveCallbackRedirectUri(config, context));
        params.put("response_type", "code");
        params.put("scope", resolveScopes(config, " ", DEFAULT_SCOPES));
        if (context != null && context.getState() != null) {
            params.put("state", context.getState());
        }
        appendPkceIfEnabled(params, config, context);
        return buildUrl(AUTHORIZE_URL, params);
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        String code = validateCallbackAndExtractCode(config, callback);
        SocialToken token = exchangeAccessToken(config, code, context);

        Map<String, String> headers = Map.of(
                "Authorization", "Bearer " + token.getAccessToken(),
                "Accept", "application/json"
        );
        SocialHttpResponse userResp = httpClient.get(config.getAppKey(), USER_INFO_URL, null, headers);
        Map<String, Object> userMap = parseJsonObjectOrThrow(userResp, config, "获取 Gitee 用户信息");

        String error = firstNonBlank(getString(userMap, "error"), getString(userMap, "message"));
        if (getString(userMap, "id") == null && error != null) {
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "获取 Gitee 用户信息失败: " + error, config.getClientSecret(), token.getAccessToken()));
        }

        String numericId = getString(userMap, "id");
        if (numericId == null) {
            throw new SocialAuthException("Gitee 用户响应缺少不可变数字标识 [id]");
        }

        String login = getString(userMap, "login");
        String nickname = firstNonBlank(getString(userMap, "name"), login);
        String avatar = getString(userMap, "avatar_url");
        EmailResolution emailResolution = resolveEmail(config, token.getAccessToken(), getString(userMap, "email"));

        return SocialUser.builder()
                .provider(providerType())
                .appKey(config.getAppKey())
                .providerUserId(numericId)
                .openId(numericId)
                .username(login)
                .nickname(nickname)
                .avatar(avatar)
                .email(emailResolution.email())
                .emailVerified(emailResolution.verified())
                .token(token)
                .rawAttributes(userMap)
                .build();
    }

    @Override
    public SocialToken refreshToken(SocialAppConfig config, String refreshToken) {
        if (config == null) {
            throw new IllegalArgumentException("社交应用配置 [SocialAppConfig] 不能为空");
        }
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalArgumentException("刷新令牌 [refreshToken] 不能为空");
        }
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refreshToken);
        if (config.getClientId() != null && !config.getClientId().isBlank()) {
            form.put("client_id", config.getClientId());
        }
        if (config.getClientSecret() != null && !config.getClientSecret().isBlank()) {
            form.put("client_secret", config.getClientSecret());
        }
        return requestToken(config, form, "刷新 Gitee 访问令牌");
    }

    private SocialToken exchangeAccessToken(SocialAppConfig config, String code, SocialExchangeContext context) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("client_id", config.getClientId());
        form.put("client_secret", config.getClientSecret());
        String callbackRedirectUri = resolveCallbackRedirectUri(config, context);
        if (callbackRedirectUri != null && !callbackRedirectUri.isBlank()) {
            form.put("redirect_uri", callbackRedirectUri);
        }
        if (isPkceEnabled(config) && context != null) {
            String codeVerifier = context.resolveCodeVerifier();
            if (codeVerifier != null && !codeVerifier.isBlank()) {
                form.put("code_verifier", codeVerifier);
            }
        }
        return requestToken(config, form, "换取 Gitee 访问令牌");
    }

    private SocialToken requestToken(SocialAppConfig config, Map<String, String> form, String sceneDesc) {
        Map<String, String> headers = Map.of("Accept", "application/json");
        SocialHttpResponse response = httpClient.postForm(config.getAppKey(), TOKEN_URL, form, headers);
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(response, config, sceneDesc);

        String error = getString(tokenMap, "error");
        if (error != null) {
            String desc = firstNonBlank(getString(tokenMap, "error_description"), error);
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "Gitee 授权令牌请求失败: " + desc, config.getClientSecret()));
        }
        String accessToken = getString(tokenMap, "access_token");
        if (accessToken == null) {
            throw new SocialAuthException("Gitee 令牌响应缺少 access_token");
        }
        return SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(getString(tokenMap, "refresh_token"))
                .expireIn(getLong(tokenMap, "expires_in", 0L))
                .tokenType(firstNonBlank(getString(tokenMap, "token_type"), "bearer"))
                .scope(getString(tokenMap, "scope"))
                .rawAttributes(tokenMap)
                .build();
    }

    private EmailResolution resolveEmail(SocialAppConfig config, String accessToken, String fallbackEmail) {
        boolean fetchEmails = config.getGitee() == null || config.getGitee().isFetchEmails();
        if (!fetchEmails) {
            return new EmailResolution(fallbackEmail, null);
        }
        try {
            Map<String, String> headers = Map.of(
                    "Authorization", "Bearer " + accessToken,
                    "Accept", "application/json"
            );
            SocialHttpResponse resp = httpClient.get(config.getAppKey(), USER_EMAILS_URL, null, headers);
            if (resp == null || !resp.isSuccess() || resp.getBody() == null || resp.getBody().isBlank()) {
                return new EmailResolution(fallbackEmail, null);
            }
            List<Map<String, Object>> emails = JsonUtil.parseObject(
                    resp.getBody(), new TypeReference<List<Map<String, Object>>>() {});
            if (emails == null || emails.isEmpty()) {
                return new EmailResolution(fallbackEmail, null);
            }
            String confirmedSecondary = null;
            Boolean fallbackVerifiedFlag = null;
            for (Map<String, Object> item : emails) {
                String itemEmail = getString(item, "email");
                String state = getString(item, "state");
                boolean confirmed = "confirmed".equalsIgnoreCase(state);
                boolean primary = hasPrimaryScope(item.get("scope"));
                if (itemEmail != null && primary && confirmed) {
                    return new EmailResolution(itemEmail, Boolean.TRUE);
                }
                if (itemEmail != null && confirmed && confirmedSecondary == null) {
                    confirmedSecondary = itemEmail;
                }
                if (itemEmail != null && fallbackEmail != null && itemEmail.equalsIgnoreCase(fallbackEmail)) {
                    fallbackVerifiedFlag = confirmed ? Boolean.TRUE : Boolean.FALSE;
                }
            }
            if (confirmedSecondary != null) {
                return new EmailResolution(confirmedSecondary, Boolean.TRUE);
            }
            return new EmailResolution(fallbackEmail, fallbackVerifiedFlag);
        } catch (Exception ex) {
            log.debug("查询 Gitee /api/v5/emails 失败，平滑回退基础用户邮箱: appKey=[{}], cause=[{}]",
                    config.getAppKey(), ex.getMessage());
            return new EmailResolution(fallbackEmail, null);
        }
    }

    private static boolean hasPrimaryScope(Object scopeObj) {
        if (scopeObj instanceof Collection<?> col) {
            for (Object item : col) {
                if ("primary".equalsIgnoreCase(String.valueOf(item))) {
                    return true;
                }
            }
        } else if (scopeObj instanceof String str) {
            return str.toLowerCase().contains("primary");
        }
        return false;
    }

    private record EmailResolution(String email, Boolean verified) {
    }
}
