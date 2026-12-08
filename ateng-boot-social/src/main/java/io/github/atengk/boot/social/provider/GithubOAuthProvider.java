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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GitHub OAuth Apps 纯 Spring 6 RestClient 适配器
 * <p>
 * 默认开启 OAuth 2.1 PKCE ({@code S256})；以 GitHub 不可变数字 {@code id} 作为 {@code providerUserId}，
 * 并通过 {@code /user/emails} 严格筛选 {@code primary && verified} 主邮箱（次选任一 {@code verified} 邮箱）设置 {@code emailVerified=true}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Slf4j
public class GithubOAuthProvider extends AbstractOAuth2Provider {

    private static final String AUTHORIZE_URL = "https://github.com/login/oauth/authorize";
    private static final String ACCESS_TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String USER_INFO_URL = "https://api.github.com/user";
    private static final String USER_EMAILS_URL = "https://api.github.com/user/emails";
    private static final List<String> DEFAULT_SCOPES = List.of("read:user", "user:email");

    public GithubOAuthProvider(SocialHttpClient httpClient) {
        super(httpClient);
    }

    @Override
    public String providerType() {
        return SocialProviderType.GITHUB.getCode();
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
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", config.getClientId());
        params.put("redirect_uri", resolveCallbackRedirectUri(config, context));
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

        Map<String, String> apiHeaders = buildGitHubApiHeaders(token.getAccessToken());
        SocialHttpResponse userResp = httpClient.get(config.getAppKey(), USER_INFO_URL, null, apiHeaders);
        Map<String, Object> userMap = parseJsonObjectOrThrow(userResp, config, "获取 GitHub 用户信息");

        String error = getString(userMap, "error");
        if (error != null) {
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "获取 GitHub 用户信息失败: " + firstNonBlank(getString(userMap, "message"), error),
                    config.getClientSecret(), token.getAccessToken()));
        }

        String numericId = getString(userMap, "id");
        if (numericId == null) {
            throw new SocialAuthException("GitHub 用户响应缺少不可变数字标识 [id]");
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

    private SocialToken exchangeAccessToken(SocialAppConfig config, String code, SocialExchangeContext context) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", config.getClientId());
        form.put("client_secret", config.getClientSecret());
        form.put("code", code);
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

        Map<String, String> headers = Map.of("Accept", "application/json");
        SocialHttpResponse response = httpClient.postForm(config.getAppKey(), ACCESS_TOKEN_URL, form, headers);
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(response, config, "换取 GitHub 访问令牌");

        String error = getString(tokenMap, "error");
        if (error != null) {
            String desc = firstNonBlank(getString(tokenMap, "error_description"), error);
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "GitHub 授权换码失败: " + desc, config.getClientSecret()));
        }

        String accessToken = getString(tokenMap, "access_token");
        if (accessToken == null) {
            throw new SocialAuthException("GitHub 令牌响应缺少 access_token");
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
        boolean fetchEmails = config.getGithub() == null || config.getGithub().isFetchEmails();
        if (!fetchEmails) {
            return new EmailResolution(fallbackEmail, null);
        }
        try {
            SocialHttpResponse resp = httpClient.get(config.getAppKey(), USER_EMAILS_URL, null, buildGitHubApiHeaders(accessToken));
            if (resp == null || !resp.isSuccess() || resp.getBody() == null || resp.getBody().isBlank()) {
                return new EmailResolution(fallbackEmail, null);
            }
            List<Map<String, Object>> emails = JsonUtil.parseObject(
                    resp.getBody(), new TypeReference<List<Map<String, Object>>>() {});
            if (emails == null || emails.isEmpty()) {
                return new EmailResolution(fallbackEmail, null);
            }
            String verifiedSecondary = null;
            Boolean fallbackVerifiedFlag = null;
            for (Map<String, Object> item : emails) {
                String itemEmail = getString(item, "email");
                boolean primary = Boolean.TRUE.equals(getBoolean(item, "primary"));
                boolean verified = Boolean.TRUE.equals(getBoolean(item, "verified"));
                if (itemEmail != null && primary && verified) {
                    return new EmailResolution(itemEmail, Boolean.TRUE);
                }
                if (itemEmail != null && verified && verifiedSecondary == null) {
                    verifiedSecondary = itemEmail;
                }
                if (itemEmail != null && fallbackEmail != null && itemEmail.equalsIgnoreCase(fallbackEmail)) {
                    fallbackVerifiedFlag = verified ? Boolean.TRUE : Boolean.FALSE;
                }
            }
            if (verifiedSecondary != null) {
                return new EmailResolution(verifiedSecondary, Boolean.TRUE);
            }
            return new EmailResolution(fallbackEmail, fallbackVerifiedFlag);
        } catch (Exception ex) {
            log.debug("查询 GitHub /user/emails 失败，平滑回退基础用户邮箱: appKey=[{}], cause=[{}]",
                    config.getAppKey(), ex.getMessage());
            return new EmailResolution(fallbackEmail, null);
        }
    }

    private static Map<String, String> buildGitHubApiHeaders(String accessToken) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + accessToken);
        headers.put("Accept", "application/vnd.github+json");
        headers.put("X-GitHub-Api-Version", "2022-11-28");
        return headers;
    }

    private record EmailResolution(String email, Boolean verified) {
    }
}
