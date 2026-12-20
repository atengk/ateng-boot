package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.config.WecomAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpResponse;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialProviderType;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.support.SocialRandomUtil;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 企业微信扫码登录（企业内部自建应用）纯 Spring 6 RestClient 适配器
 * <p>
 * 默认对接企业微信新版 Web 登录入口（{@code wwlogin/sso/login}），支持配置回退旧版扫码入口（{@code wwopen/sso/qrConnect}）；
 * 内置按 {@code (appKey, corpid, agentId)} 隔离、64 分片 {@link ReentrantLock} 防击穿与提前 300 秒过期刷新的
 * {@code access_token} 双模缓存，并支持通过 {@code user_ticket} 自动换取成员敏感资料（头像、手机、邮箱）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Slf4j
public class WecomOAuthProvider extends AbstractOAuth2Provider {

    private static final String WWLOGIN_URL = "https://login.work.weixin.qq.com/wwlogin/sso/login";
    private static final String QRCONNECT_URL = "https://open.work.weixin.qq.com/wwopen/sso/qrConnect";
    private static final String GET_TOKEN_URL = "https://qyapi.weixin.qq.com/cgi-bin/gettoken";
    private static final String GET_USER_INFO_URL = "https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo";
    private static final String GET_USER_DETAIL_URL = "https://qyapi.weixin.qq.com/cgi-bin/auth/getuserdetail";
    private static final long REFRESH_AHEAD_SECONDS = 300L;
    private static final int LOCK_STRIPE_COUNT = 64;
    private static final long ERRCODE_INVALID_TOKEN = 40014L;
    private static final long ERRCODE_EXPIRED_TOKEN = 42001L;

    private final WecomAccessTokenStore accessTokenStore;
    private final ReentrantLock[] lockStripes;

    public WecomOAuthProvider(SocialHttpClient httpClient) {
        this(httpClient, new InMemoryWecomAccessTokenStore());
    }

    public WecomOAuthProvider(SocialHttpClient httpClient, Clock clock) {
        this(httpClient, new InMemoryWecomAccessTokenStore(10_000L, clock));
    }

    public WecomOAuthProvider(SocialHttpClient httpClient, WecomAccessTokenStore accessTokenStore) {
        super(httpClient);
        if (accessTokenStore == null) {
            throw new IllegalArgumentException("WecomAccessTokenStore 不能为空");
        }
        this.accessTokenStore = accessTokenStore;
        this.lockStripes = new ReentrantLock[LOCK_STRIPE_COUNT];
        for (int i = 0; i < LOCK_STRIPE_COUNT; i++) {
            this.lockStripes[i] = new ReentrantLock();
        }
    }

    @Override
    public String providerType() {
        return SocialProviderType.WECOM.getCode();
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        String corpId = requireClientId(config, "corpid");
        WecomAppConfig wecom = resolveWecomConfig(config);
        String agentId = resolveAgentId(config, wecom);
        String loginMode = firstNonBlank(wecom.getLoginMode(), "WWLOGIN");
        String wecomLoginType = firstNonBlank(wecom.getWecomLoginType(), "CorpApp");
        String lang = firstNonBlank(wecom.getLang(), "zh");
        String state = context != null ? context.getState() : null;
        String callbackRedirectUri = resolveCallbackRedirectUri(config, context);

        Map<String, String> params = new LinkedHashMap<>();
        if ("WWLOGIN".equalsIgnoreCase(loginMode)) {
            if ("CorpApp".equalsIgnoreCase(wecomLoginType) && (agentId == null || agentId.isBlank())) {
                throw new SocialAuthException("社交应用 [" + config.getAppKey()
                        + "] 平台 [WECOM] 企业自建应用模式缺少必要配置 [wecom.agentId]");
            }
            params.put("login_type", wecomLoginType);
            params.put("appid", corpId);
            if (agentId != null && !agentId.isBlank()) {
                params.put("agentid", agentId);
            }
            params.put("redirect_uri", callbackRedirectUri);
            params.put("state", state);
            params.put("lang", lang);
            return buildUrl(WWLOGIN_URL, params);
        }

        if ("QRCONNECT".equalsIgnoreCase(loginMode)) {
            if (agentId == null || agentId.isBlank()) {
                throw new SocialAuthException("社交应用 [" + config.getAppKey()
                        + "] 平台 [WECOM] 旧版扫码模式缺少必要配置 [wecom.agentId]");
            }
            params.put("appid", corpId);
            params.put("agentid", agentId);
            params.put("redirect_uri", callbackRedirectUri);
            params.put("state", state);
            params.put("lang", lang);
            return buildUrl(QRCONNECT_URL, params);
        }

        throw new SocialAuthException("企业微信不支持的扫码入口模式 [loginMode]: " + loginMode);
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        // 1. 前置校验回调授权码与企业自建应用关键凭据
        String code = validateCallbackAndExtractCode(config, callback);
        String corpId = requireClientId(config, "corpid");
        String corpSecret = requireClientSecret(config, "corpsecret");
        WecomAppConfig wecom = resolveWecomConfig(config);
        String agentId = resolveAgentId(config, wecom);
        if (agentId == null || agentId.isBlank()) {
            throw new SocialAuthException("社交应用 [" + config.getAppKey()
                    + "] 平台 [WECOM] 缺少必要配置 [wecom.agentId]");
        }

        // 2. 获取企业 access_token 并查询访问用户身份，遇到令牌过期错误码时驱逐缓存并重试 1 次
        String cacheKey = WecomAccessTokenStore.buildCacheKey(config.getAppKey(), corpId, agentId);
        String corpAccessToken = obtainCorpAccessToken(config, agentId);
        Map<String, Object> userInfoMap = fetchUserInfo(config, corpAccessToken, code, corpSecret);
        long userInfoErrcode = getLong(userInfoMap, "errcode", 0L);
        if (userInfoErrcode == ERRCODE_INVALID_TOKEN || userInfoErrcode == ERRCODE_EXPIRED_TOKEN) {
            log.debug("企业微信 access_token 已失效，驱逐缓存并重试 1 次: appKey=[{}], errcode=[{}]",
                    config.getAppKey(), userInfoErrcode);
            accessTokenStore.evict(cacheKey);
            corpAccessToken = obtainCorpAccessToken(config, agentId);
            userInfoMap = fetchUserInfo(config, corpAccessToken, code, corpSecret);
            userInfoErrcode = getLong(userInfoMap, "errcode", 0L);
        }
        if (userInfoErrcode != 0L) {
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "获取企业微信用户身份失败: errcode=" + userInfoErrcode + ", errmsg=" + getString(userInfoMap, "errmsg"),
                    corpSecret, corpAccessToken));
        }

        String userId = firstNonBlank(getString(userInfoMap, "userid"), getString(userInfoMap, "UserId"));
        String openUserId = getString(userInfoMap, "open_userid");
        String openId = firstNonBlank(getString(userInfoMap, "openid"), getString(userInfoMap, "OpenId"));
        String userTicket = getString(userInfoMap, "user_ticket");
        String providerUserId = firstNonBlank(userId, openUserId, openId);
        if (providerUserId == null) {
            throw new SocialAuthException("企业微信用户身份响应缺少 userid / open_userid / openid");
        }

        // 3. 当返回 user_ticket 且开启 fetchUserDetail 时，换取成员敏感头像/手机/邮箱（失败时平滑降级）
        Map<String, Object> mergedRaw = new LinkedHashMap<>(userInfoMap);
        String detailAvatar = null;
        String detailMobile = null;
        String detailEmail = null;
        String detailName = null;
        String detailAlias = null;

        if (userTicket != null && !userTicket.isBlank() && wecom.isFetchUserDetail()) {
            Map<String, Object> detailMap = fetchUserDetailSafely(config, corpAccessToken, userTicket, corpSecret);
            if (detailMap != null) {
                mergedRaw.put("userDetail", detailMap);
                detailAvatar = getString(detailMap, "avatar");
                detailMobile = getString(detailMap, "mobile");
                detailEmail = firstNonBlank(getString(detailMap, "email"), getString(detailMap, "biz_mail"));
                detailName = getString(detailMap, "name");
                detailAlias = getString(detailMap, "alias");
            }
        }

        String effectiveOpenId = firstNonBlank(openId, openUserId, userId);
        Map<String, Object> tokenMeta = new LinkedHashMap<>();
        tokenMeta.put("corpid", corpId);
        tokenMeta.put("agentId", agentId);
        tokenMeta.put("tokenType", "corp_access_token");

        SocialToken token = SocialToken.builder()
                .accessToken(corpAccessToken)
                .tokenType("Bearer")
                .openId(effectiveOpenId)
                .tenantScopeId(corpId)
                .rawAttributes(Collections.unmodifiableMap(tokenMeta))
                .build();

        return SocialUser.builder()
                .provider(providerType())
                .appKey(config.getAppKey())
                .tenantScopeId(corpId)
                .providerUserId(providerUserId)
                .openId(effectiveOpenId)
                .username(firstNonBlank(userId, openUserId))
                .nickname(firstNonBlank(detailName, detailAlias, userId, openUserId, providerUserId))
                .avatar(detailAvatar)
                .email(detailEmail)
                .emailVerified(null)
                .phone(detailMobile)
                .phoneVerified(null)
                .token(token)
                .rawAttributes(Collections.unmodifiableMap(mergedRaw))
                .build();
    }

    /**
     * 按 {@code (appKey, corpid, agentId)} 隔离获取或并发防击穿刷新企业微信 {@code access_token}
     *
     * @param config  应用配置
     * @param agentId 企业内部自建应用 AgentId
     * @return 可用的企业 {@code access_token}
     */
    public String obtainCorpAccessToken(SocialAppConfig config, String agentId) {
        String corpId = requireClientId(config, "corpid");
        String corpSecret = requireClientSecret(config, "corpsecret");
        String effectiveAgentId = agentId != null ? agentId.trim() : "";
        String cacheKey = WecomAccessTokenStore.buildCacheKey(config.getAppKey(), corpId, effectiveAgentId);

        String cachedToken = accessTokenStore.get(cacheKey);
        if (cachedToken != null && !cachedToken.isBlank()) {
            return cachedToken;
        }

        ReentrantLock lock = lockStripes[Math.floorMod(cacheKey.hashCode(), LOCK_STRIPE_COUNT)];
        lock.lock();
        try {
            String secondCheck = accessTokenStore.get(cacheKey);
            if (secondCheck != null && !secondCheck.isBlank()) {
                return secondCheck;
            }

            Map<String, String> params = new LinkedHashMap<>();
            params.put("corpid", corpId);
            params.put("corpsecret", corpSecret);

            SocialHttpResponse response = httpClient.get(config.getAppKey(), GET_TOKEN_URL, params, null);
            Map<String, Object> tokenMap = parseJsonObjectOrThrow(response, config, "获取企业微信 access_token", corpSecret);

            long errcode = getLong(tokenMap, "errcode", 0L);
            if (errcode != 0L) {
                throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                        "获取企业微信 access_token 失败: errcode=" + errcode + ", errmsg=" + getString(tokenMap, "errmsg"),
                        corpSecret));
            }

            String accessToken = getString(tokenMap, "access_token");
            if (accessToken == null) {
                throw new SocialAuthException("企业微信 gettoken 响应缺少 access_token");
            }

            long expiresIn = getLong(tokenMap, "expires_in", 7200L);
            if (expiresIn > REFRESH_AHEAD_SECONDS) {
                accessTokenStore.put(cacheKey, accessToken, Duration.ofSeconds(expiresIn - REFRESH_AHEAD_SECONDS));
            }
            return accessToken;
        } finally {
            lock.unlock();
        }
    }

    private Map<String, Object> fetchUserInfo(SocialAppConfig config,
                                              String corpAccessToken,
                                              String code,
                                              String corpSecret) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("access_token", corpAccessToken);
        params.put("code", code);
        SocialHttpResponse response = httpClient.get(config.getAppKey(), GET_USER_INFO_URL, params, null);
        return parseJsonObjectOrThrow(response, config, "获取企业微信用户身份", corpSecret, corpAccessToken);
    }

    private Map<String, Object> fetchUserDetailSafely(SocialAppConfig config,
                                                      String corpAccessToken,
                                                      String userTicket,
                                                      String corpSecret) {
        try {
            String url = buildUrl(GET_USER_DETAIL_URL, Map.of("access_token", corpAccessToken));
            String jsonBody = JsonUtil.toJsonString(Map.of("user_ticket", userTicket));
            SocialHttpResponse response = httpClient.postJson(config.getAppKey(), url, jsonBody, null);
            Map<String, Object> detailMap = parseJsonObjectOrThrow(
                    response, config, "获取企业微信用户敏感详情", corpSecret, corpAccessToken, userTicket);
            long errcode = getLong(detailMap, "errcode", 0L);
            if (errcode != 0L) {
                log.warn("获取企业微信 user_ticket 敏感详情返回业务异常，平滑降级: appKey=[{}], errcode=[{}], errmsg=[{}]",
                        config.getAppKey(), errcode, getString(detailMap, "errmsg"));
                return null;
            }
            return detailMap;
        } catch (Exception ex) {
            log.warn("获取企业微信 user_ticket 敏感详情异常，平滑降级保留基础成员标识: appKey=[{}], cause=[{}]",
                    config.getAppKey(), SocialRandomUtil.maskSensitive(ex.getMessage(), corpSecret, corpAccessToken, userTicket));
            return null;
        }
    }

    private static WecomAppConfig resolveWecomConfig(SocialAppConfig config) {
        return config != null && config.getWecom() != null ? config.getWecom() : new WecomAppConfig();
    }

    private static String resolveAgentId(SocialAppConfig config, WecomAppConfig wecom) {
        String fromExtra = config != null && config.getExtra() != null ? config.getExtra().get("agentId") : null;
        return firstNonBlank(wecom != null ? wecom.getAgentId() : null, fromExtra);
    }
}
