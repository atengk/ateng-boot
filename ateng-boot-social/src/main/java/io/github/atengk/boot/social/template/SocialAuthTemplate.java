package io.github.atengk.boot.social.template;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.DesensitizeUtil;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.event.SocialAuthenticatedEvent;
import io.github.atengk.boot.social.event.SocialBindTicketIssuedEvent;
import io.github.atengk.boot.social.event.SocialBoundEvent;
import io.github.atengk.boot.social.event.SocialUnboundEvent;
import io.github.atengk.boot.social.exception.SocialAlreadyBoundException;
import io.github.atengk.boot.social.exception.SocialException;
import io.github.atengk.boot.social.exception.SocialSnapshotUserException;
import io.github.atengk.boot.social.exception.SocialStateExpiredException;
import io.github.atengk.boot.social.exception.SocialUnbindRejectedException;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.code.SocialResultCode;
import io.github.atengk.boot.social.factory.SocialAppFactory;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialBoundAccount;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialProviderType;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.provider.SocialAuthorizeContext;
import io.github.atengk.boot.social.provider.SocialExchangeContext;
import io.github.atengk.boot.social.provider.SocialOAuthProvider;
import io.github.atengk.boot.social.provider.SocialProviderRegistry;
import io.github.atengk.boot.social.session.NoopSocialSessionManager;
import io.github.atengk.boot.social.session.SocialSessionManager;
import io.github.atengk.boot.social.spi.SocialUserDetailsService;
import io.github.atengk.boot.social.state.SocialStateStore;
import io.github.atengk.boot.social.support.SocialRandomUtil;
import io.github.atengk.boot.social.support.SocialRedirectUriValidator;
import io.github.atengk.boot.social.ticket.BindTicketStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.util.ClassUtils;

import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/**
 * 社交登录与 OAuth2 / OIDC 双层核心操作门面
 * <p>
 * 1. <b>纯协议换码层（默认非直签首选）</b>：提供 {@link #getAuthorizeUrl}、{@link #exchangeUser}、{@link #directExchangeUser}、
 * {@link #refreshToken} 与 {@link #revokeToken}，零依赖持久化与会话 SPI 并完整保留消费还原后的 {@link StateContext}；<br>
 * 2. <b>可选编排登录绑定层</b>：提供 {@link #login}、{@link #directLogin}、{@link #bind}、{@link #bindDirect}、{@link #unbind}
 * 与 {@link #listBoundAccounts}，在默认 {@code session.auto-issue=false} 时绝不主动签发会话并返回 {@code AUTHENTICATED}。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
public class SocialAuthTemplate implements ApplicationEventPublisherAware {

    private final SocialAppFactory socialAppFactory;
    private final SocialProviderRegistry providerRegistry;
    private final SocialStateStore stateStore;
    private final BindTicketStore bindTicketStore;
    private final ObjectProvider<SocialUserDetailsService> userDetailsServiceObjectProvider;
    private final SocialSessionManager sessionManager;
    private final AtengSocialProperties properties;
    private ApplicationEventPublisher eventPublisher;

    public SocialAuthTemplate(
            SocialAppFactory socialAppFactory,
            SocialProviderRegistry providerRegistry,
            SocialStateStore stateStore,
            BindTicketStore bindTicketStore,
            ObjectProvider<SocialUserDetailsService> userDetailsServiceObjectProvider,
            SocialSessionManager sessionManager) {
        this(socialAppFactory, providerRegistry, stateStore, bindTicketStore,
                userDetailsServiceObjectProvider, sessionManager, null, null);
    }

    public SocialAuthTemplate(
            SocialAppFactory socialAppFactory,
            SocialProviderRegistry providerRegistry,
            SocialStateStore stateStore,
            BindTicketStore bindTicketStore,
            ObjectProvider<SocialUserDetailsService> userDetailsServiceObjectProvider,
            SocialSessionManager sessionManager,
            ApplicationEventPublisher eventPublisher) {
        this(socialAppFactory, providerRegistry, stateStore, bindTicketStore,
                userDetailsServiceObjectProvider, sessionManager, null, eventPublisher);
    }

    public SocialAuthTemplate(
            SocialAppFactory socialAppFactory,
            SocialProviderRegistry providerRegistry,
            SocialStateStore stateStore,
            BindTicketStore bindTicketStore,
            ObjectProvider<SocialUserDetailsService> userDetailsServiceObjectProvider,
            SocialSessionManager sessionManager,
            AtengSocialProperties properties,
            ApplicationEventPublisher eventPublisher) {
        this.socialAppFactory = socialAppFactory;
        this.providerRegistry = providerRegistry;
        this.stateStore = stateStore;
        this.bindTicketStore = bindTicketStore;
        this.userDetailsServiceObjectProvider = userDetailsServiceObjectProvider;
        this.sessionManager = sessionManager != null ? sessionManager : new NoopSocialSessionManager();
        this.properties = properties != null ? properties : new AtengSocialProperties();
        this.eventPublisher = eventPublisher;
    }

    public AtengSocialProperties getProperties() {
        return properties;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    // ==================== 1. 纯协议换码层（推荐宿主认证中心首选） ====================

    /**
     * 生成第三方 OAuth2 / OIDC 平台授权跳转 URL（使用空上下文与默认超时）
     *
     * @param appKey 社交应用唯一标识
     * @return 携带 256-bit 防伪 State 的授权跳转 URL
     */
    public String getAuthorizeUrl(String appKey) {
        return getAuthorizeUrl(appKey, null, null);
    }

    /**
     * 生成第三方 OAuth2 / OIDC 平台授权跳转 URL（附带结构化深链与多租户上下文）
     *
     * @param appKey  社交应用唯一标识
     * @param context 业务上下文
     * @return 携带 256-bit 防伪 State 的授权跳转 URL
     */
    public String getAuthorizeUrl(String appKey, StateContext context) {
        return getAuthorizeUrl(appKey, context, null);
    }

    /**
     * 生成第三方 OAuth2 / OIDC 平台授权跳转 URL（附带自定义 State 过期时间）
     *
     * @param appKey       社交应用唯一标识
     * @param context      业务上下文
     * @param stateTimeout State 有效时长
     * @return 携带 256-bit 防伪 State 的授权跳转 URL
     */
    public String getAuthorizeUrl(String appKey, StateContext context, Duration stateTimeout) {
        if (!hasText(appKey)) {
            throw new IllegalArgumentException("应用标识 [appKey] 不能为空");
        }

        SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
        socialAppFactory.ensureAppClientConfigured(appKey, appConfig);
        SocialOAuthProvider provider = providerRegistry.getProvider(appConfig.getProvider());

        String redirectUrl = context != null ? context.getRedirectUrl() : null;
        if (hasText(redirectUrl)) {
            SocialRedirectUriValidator.validate(redirectUrl, properties.getAllowedRedirectDomains());
        }

        String rawCallbackRedirectUri = context != null ? context.getCallbackRedirectUri() : null;
        String callbackRedirectUri = null;
        if (hasText(rawCallbackRedirectUri)) {
            callbackRedirectUri = rawCallbackRedirectUri.trim();
            SocialRedirectUriValidator.validateAbsoluteCallbackUri(
                    callbackRedirectUri, properties.getAllowedRedirectDomains());
        }

        String tenantId = context != null && hasText(context.getTenantId())
                ? context.getTenantId()
                : (hasText(TenantContextHolder.getTenantId()) ? TenantContextHolder.getTenantId() : null);

        String codeVerifier = null;
        String codeChallenge = null;
        if (provider.isPkceEnabled(appConfig)) {
            codeVerifier = SocialRandomUtil.generateSecureToken();
            codeChallenge = SocialRandomUtil.generatePkceCodeChallenge(codeVerifier);
        }

        String nonce = provider.supportsNonce() ? SocialRandomUtil.generateSecureToken() : null;

        StateContext effectiveContext = StateContext.builder()
                .appKey(appKey)
                .tenantId(tenantId)
                .redirectUrl(redirectUrl)
                .callbackRedirectUri(callbackRedirectUri)
                .codeVerifier(codeVerifier)
                .nonce(nonce)
                .extraParams(context != null && context.getExtraParams() != null
                        ? new LinkedHashMap<>(context.getExtraParams()) : new LinkedHashMap<>())
                .build();

        Duration timeout = stateTimeout != null
                ? stateTimeout
                : (properties.getStateTimeout() != null ? properties.getStateTimeout() : SocialStateStore.DEFAULT_STATE_TIMEOUT);
        String state = stateStore.generateState(effectiveContext, timeout);

        SocialAuthorizeContext authorizeContext = SocialAuthorizeContext.builder()
                .appKey(appKey)
                .state(state)
                .codeVerifier(codeVerifier)
                .codeChallenge(codeChallenge)
                .nonce(nonce)
                .callbackRedirectUri(callbackRedirectUri)
                .extraParams(effectiveContext.getExtraParams())
                .build();

        String authorizeUrl = provider.buildAuthorizeUrl(appConfig, authorizeContext);
        log.info("Rendered authorize URL for appKey: [{}], provider: [{}], pkce: [{}]",
                appKey, provider.providerType(), codeChallenge != null);
        return authorizeUrl;
    }

    /**
     * 纯协议 Web 回调换码（不查询本地用户且不签发会话，完整返回 {@link SocialUser} 与 {@link StateContext}）
     * <p>
     * 在执行任何上游 HTTP 换码前先一次性原子消费防伪 State 并强制校对 {@code appKey} 归属，彻底消除并发重放与跨应用串用。
     * </p>
     *
     * @param appKey   社交应用唯一标识
     * @param callback 平台回调参数
     * @return 纯换码结果模型（含 appKey、socialUser 与消费还原后的 stateContext）
     */
    public SocialExchangeResult exchangeUser(String appKey, SocialCallback callback) {
        if (!hasText(appKey)) {
            throw new IllegalArgumentException("应用标识 [appKey] 不能为空");
        }
        if (callback == null) {
            throw new IllegalArgumentException("第三方回调参数 [callback] 不能为空");
        }

        SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
        socialAppFactory.ensureAppClientConfigured(appKey, appConfig);
        SocialOAuthProvider provider = providerRegistry.getProvider(appConfig.getProvider());

        StateContext consumedContext = consumeAndVerifyState(appKey, appConfig, callback.getState());
        SocialExchangeContext exchangeContext = SocialExchangeContext.builder()
                .appKey(appKey)
                .stateContext(consumedContext)
                .callbackRedirectUri(consumedContext != null ? consumedContext.getCallbackRedirectUri() : null)
                .build();

        SocialUser socialUser = provider.exchangeUser(appConfig, callback, exchangeContext);
        normalizeAndValidateUser(appKey, appConfig, socialUser);

        return SocialExchangeResult.builder()
                .appKey(appKey)
                .socialUser(socialUser)
                .stateContext(consumedContext)
                .build();
    }

    /**
     * 纯协议直传凭证换码（适用于自定义 SPI 接入小程序或 App 原生 SDK 直传场景，不查询本地用户且不签发会话）
     *
     * @param appKey 社交应用唯一标识
     * @param code   授权凭证 code
     * @return 纯换码结果模型
     */
    public SocialExchangeResult directExchangeUser(String appKey, String code) {
        if (!hasText(code)) {
            throw new IllegalArgumentException("授权凭证 [code] 不能为空");
        }
        return directExchangeUser(appKey, SocialCallback.builder().code(code).build());
    }

    /**
     * 纯协议直传凭证回调载体换码（不查询本地用户且不签发会话）
     *
     * @param appKey   社交应用唯一标识
     * @param callback 凭据回调载体
     * @return 纯换码结果模型
     */
    public SocialExchangeResult directExchangeUser(String appKey, SocialCallback callback) {
        if (!hasText(appKey)) {
            throw new IllegalArgumentException("应用标识 [appKey] 不能为空");
        }
        if (callback == null) {
            throw new IllegalArgumentException("凭据回调参数 [callback] 不能为空");
        }

        SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
        socialAppFactory.ensureAppClientConfigured(appKey, appConfig);
        SocialOAuthProvider provider = providerRegistry.getProvider(appConfig.getProvider());

        SocialUser socialUser = provider.directExchangeUser(appConfig, callback);
        normalizeAndValidateUser(appKey, appConfig, socialUser);

        return SocialExchangeResult.builder()
                .appKey(appKey)
                .socialUser(socialUser)
                .build();
    }

    // ==================== 2. 可选编排登录与绑定门面 ====================

    /**
     * 处理标准 Web OAuth2 / OIDC 回调换码编排登录（使用默认登录选项）
     *
     * @param appKey   社交应用唯一标识
     * @param callback 回调参数
     * @return 编排认证结果（LOGGED_IN / AUTHENTICATED / REQUIRE_BIND）
     */
    public SocialAuthResult login(String appKey, SocialCallback callback) {
        return login(appKey, callback, null);
    }

    /**
     * 处理标准 Web OAuth2 / OIDC 回调换码编排登录（支持多端与多 loginType 控制参数）
     *
     * @param appKey   社交应用唯一标识
     * @param callback 回调参数
     * @param options  登录控制参数
     * @return 编排认证结果（LOGGED_IN / AUTHENTICATED / REQUIRE_BIND）
     */
    public SocialAuthResult login(String appKey, SocialCallback callback, SocialLoginOptions options) {
        SocialExchangeResult exchangeResult = exchangeUser(appKey, callback);
        return resolveAuthResult(appKey, exchangeResult.getSocialUser(), options, exchangeResult.getStateContext());
    }

    /**
     * 凭据直传编排登录（适用于自定义 SPI 接入小程序或 App 原生授权码直传）
     *
     * @param appKey 社交应用唯一标识
     * @param code   授权凭证 code
     * @return 编排认证结果
     */
    public SocialAuthResult directLogin(String appKey, String code) {
        return directLogin(appKey, code, null);
    }

    /**
     * 凭据直传编排登录（支持多端选项）
     *
     * @param appKey  社交应用唯一标识
     * @param code    授权凭证 code
     * @param options 登录控制参数
     * @return 编排认证结果
     */
    public SocialAuthResult directLogin(String appKey, String code, SocialLoginOptions options) {
        if (!hasText(code)) {
            throw new IllegalArgumentException("授权凭证 [code] 不能为空");
        }
        return directLogin(appKey, SocialCallback.builder().code(code).build(), options);
    }

    /**
     * 凭据回调载体直传编排登录
     *
     * @param appKey   社交应用唯一标识
     * @param callback 凭据回调载体
     * @param options  登录控制参数
     * @return 编排认证结果
     */
    public SocialAuthResult directLogin(String appKey, SocialCallback callback, SocialLoginOptions options) {
        SocialExchangeResult exchangeResult = directExchangeUser(appKey, callback);
        return resolveAuthResult(appKey, exchangeResult.getSocialUser(), options, null);
    }

    /**
     * 消费两阶段绑定票据 BindTicket 完成本地用户与第三方账号绑定
     *
     * @param bindTicket 两阶段绑定票据
     * @param userId     本地系统用户唯一标识
     * @return 编排认证结果
     */
    public SocialAuthResult bind(String bindTicket, String userId) {
        return bind(null, bindTicket, userId, null);
    }

    /**
     * 消费两阶段绑定票据 BindTicket 完成绑定（支持多端选项）
     *
     * @param bindTicket 两阶段绑定票据
     * @param userId     本地系统用户唯一标识
     * @param options    登录控制参数
     * @return 编排认证结果
     */
    public SocialAuthResult bind(String bindTicket, String userId, SocialLoginOptions options) {
        return bind(null, bindTicket, userId, options);
    }

    /**
     * 消费两阶段绑定票据 BindTicket 完成绑定（指定 appKey）
     *
     * @param appKey     社交应用唯一标识
     * @param bindTicket 两阶段绑定票据
     * @param userId     本地系统用户唯一标识
     * @return 编排认证结果
     */
    public SocialAuthResult bind(String appKey, String bindTicket, String userId) {
        return bind(appKey, bindTicket, userId, null);
    }

    /**
     * 消费两阶段绑定票据 BindTicket 完成本地用户与第三方账号绑定（按 auto-issue 决定是否签发会话）
     *
     * @param appKey     社交应用唯一标识（可选，为空时取画像内关联的 appKey）
     * @param bindTicket 两阶段绑定票据
     * @param userId     本地系统用户唯一标识
     * @param options    登录控制参数
     * @return 编排认证结果（LOGGED_IN 或 AUTHENTICATED）
     */
    public SocialAuthResult bind(String appKey, String bindTicket, String userId, SocialLoginOptions options) {
        if (!hasText(bindTicket)) {
            throw new IllegalArgumentException("两阶段绑定票据 [bindTicket] 不能为空");
        }
        if (!hasText(userId)) {
            throw new IllegalArgumentException("本地用户标识 [userId] 不能为空");
        }

        SocialUser socialUser = bindTicketStore.remove(bindTicket);
        if (socialUser == null) {
            log.warn("BindTicket invalid, expired or already consumed");
            throw new SocialException(SocialResultCode.SOCIAL_BIND_TICKET_INVALID,
                    "绑定凭证 BindTicket 非法、已过期或已被重复消费");
        }

        if (hasText(appKey) && hasText(socialUser.getAppKey()) && !appKey.equals(socialUser.getAppKey())) {
            log.warn("BindTicket appKey mismatch: ticketAppKey=[{}], paramAppKey=[{}]",
                    socialUser.getAppKey(), appKey);
            throw new SocialException(SocialResultCode.SOCIAL_BIND_TICKET_INVALID,
                    "绑定凭据关联的应用标识与当前参数不匹配");
        }
        String effectiveAppKey = firstNonBlank(appKey, socialUser.getAppKey(), socialUser.getProvider());

        checkConflictAndBind(userId, effectiveAppKey, socialUser);
        publishEvent(new SocialBoundEvent(this, userId, effectiveAppKey, socialUser));

        SocialLoginOptions effectiveOptions = applyResolvedLoginType(effectiveAppKey, options);
        Object tokenInfo = issueSessionIfEnabled(userId, effectiveOptions, socialUser);
        boolean sessionIssued = tokenInfo != null;

        log.info("Social account bound: userId=[{}], appKey=[{}], sessionIssued=[{}]",
                userId, effectiveAppKey, sessionIssued);
        publishEvent(new SocialAuthenticatedEvent(this, userId, effectiveAppKey, socialUser, effectiveOptions, null, sessionIssued));

        return sessionIssued
                ? SocialAuthResult.loggedIn(userId, tokenInfo, socialUser, null)
                : SocialAuthResult.authenticated(userId, socialUser, null);
    }

    /**
     * 个人中心已登录态直接绑定第三方社交账号（无 State 凭证模式）
     *
     * @param userId 本地系统用户唯一标识
     * @param appKey 社交应用唯一标识
     * @param code   授权凭证 code
     * @return 绑定的第三方标准化用户画像
     */
    public SocialUser bindDirect(String userId, String appKey, String code) {
        if (!hasText(code)) {
            throw new IllegalArgumentException("授权凭证 [code] 不能为空");
        }
        return doBindDirect(userId, appKey, SocialCallback.builder().code(code).build(), false);
    }

    /**
     * 个人中心已登录态直接绑定第三方社交账号（Web 回调含 State 模式）
     *
     * @param userId   本地系统用户唯一标识
     * @param appKey   社交应用唯一标识
     * @param callback 第三方回调参数
     * @return 绑定的第三方标准化用户画像
     */
    public SocialUser bindDirect(String userId, String appKey, SocialCallback callback) {
        return doBindDirect(userId, appKey, callback, true);
    }

    /**
     * 个人中心已登录态直接绑定第三方社交账号（支持显式控制是否核验防伪 State）
     *
     * @param userId     本地系统用户唯一标识
     * @param appKey     社交应用唯一标识
     * @param callback   第三方回调参数
     * @param checkState 是否核验防伪 State
     * @return 绑定的第三方标准化用户画像
     */
    public SocialUser bindDirect(String userId, String appKey, SocialCallback callback, boolean checkState) {
        return doBindDirect(userId, appKey, callback, checkState);
    }

    private SocialUser doBindDirect(String userId, String appKey, SocialCallback callback, boolean checkState) {
        if (!hasText(userId)) {
            throw new IllegalArgumentException("本地用户标识 [userId] 不能为空");
        }
        if (!hasText(appKey)) {
            throw new IllegalArgumentException("应用标识 [appKey] 不能为空");
        }
        if (callback == null) {
            throw new IllegalArgumentException("回调参数 [callback] 不能为空");
        }

        SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
        socialAppFactory.ensureAppClientConfigured(appKey, appConfig);
        SocialOAuthProvider provider = providerRegistry.getProvider(appConfig.getProvider());

        StateContext consumedContext = checkState
                ? consumeAndVerifyState(appKey, appConfig, callback.getState())
                : null;

        SocialUser socialUser;
        if (checkState) {
            SocialExchangeContext exchangeContext = SocialExchangeContext.builder()
                    .appKey(appKey)
                    .stateContext(consumedContext)
                    .callbackRedirectUri(consumedContext != null ? consumedContext.getCallbackRedirectUri() : null)
                    .build();
            socialUser = provider.exchangeUser(appConfig, callback, exchangeContext);
        } else {
            try {
                socialUser = provider.exchangeUser(appConfig, callback,
                        SocialExchangeContext.builder().appKey(appKey).build());
            } catch (SocialUnsupportedOperationException ex) {
                socialUser = provider.directExchangeUser(appConfig, callback);
            }
        }
        normalizeAndValidateUser(appKey, appConfig, socialUser);

        String tenantId = consumedContext != null && hasText(consumedContext.getTenantId())
                ? consumedContext.getTenantId() : null;
        final SocialUser targetUser = socialUser;
        if (tenantId != null) {
            return TenantContextHolder.runWithTenant(tenantId,
                    () -> executeDirectBindPersistence(userId, appKey, targetUser));
        }
        return executeDirectBindPersistence(userId, appKey, targetUser);
    }

    private SocialUser executeDirectBindPersistence(String userId, String appKey, SocialUser socialUser) {
        checkConflictAndBind(userId, appKey, socialUser);
        log.info("Social account directly bound: userId=[{}], appKey=[{}], providerUserId=[{}]",
                userId, appKey, socialUser.getProviderUserId());
        publishEvent(new SocialBoundEvent(this, userId, appKey, socialUser));
        return socialUser;
    }

    private void checkConflictAndBind(String userId, String appKey, SocialUser socialUser) {
        SocialUserDetailsService detailsService = userDetailsServiceObjectProvider != null
                ? userDetailsServiceObjectProvider.getIfAvailable()
                : null;
        if (detailsService != null) {
            String existingUserId = detailsService.loadUserIdBySocialUser(appKey, socialUser);
            if (hasText(existingUserId) && !existingUserId.equals(userId)) {
                log.warn("Social account conflict: appKey=[{}], existingUserId=[{}], currentUserId=[{}]",
                        appKey, existingUserId, userId);
                throw new SocialAlreadyBoundException("该第三方社交账号已被其他本地用户绑定: existingUserId="
                        + existingUserId + ", appKey=" + appKey);
            }
            detailsService.bindSocialUser(userId, appKey, socialUser);
        } else {
            log.warn("SocialUserDetailsService is not provided, skipping binding persistence: userId=[{}], appKey=[{}]",
                    userId, appKey);
        }
    }

    /**
     * 查询指定本地用户已绑定的第三方社交账号列表
     *
     * @param userId 本地系统用户唯一标识
     * @return 已绑定账号列表（保底返回空集合）
     */
    public List<SocialBoundAccount> listBoundAccounts(String userId) {
        if (!hasText(userId)) {
            throw new IllegalArgumentException("本地用户标识 [userId] 不能为空");
        }
        SocialUserDetailsService detailsService = userDetailsServiceObjectProvider != null
                ? userDetailsServiceObjectProvider.getIfAvailable()
                : null;
        if (detailsService == null) {
            return Collections.emptyList();
        }
        List<SocialBoundAccount> accounts = detailsService.listBoundAccounts(userId);
        return accounts != null ? accounts : Collections.emptyList();
    }

    /**
     * 解除本地用户与第三方社交平台的绑定关系（执行 canUnbind 孤儿账号防卫）
     *
     * @param userId 本地用户唯一标识
     * @param appKey 社交应用唯一标识
     */
    public void unbind(String userId, String appKey) {
        if (!hasText(userId)) {
            throw new IllegalArgumentException("本地用户标识 [userId] 不能为空");
        }
        if (!hasText(appKey)) {
            throw new IllegalArgumentException("应用标识 [appKey] 不能为空");
        }

        SocialUserDetailsService detailsService = userDetailsServiceObjectProvider != null
                ? userDetailsServiceObjectProvider.getIfAvailable()
                : null;
        if (detailsService == null) {
            throw new SocialException("未配置 SocialUserDetailsService 业务持久化扩展点，无法执行账号解绑与孤儿防卫");
        }

        boolean canUnbind;
        try {
            canUnbind = detailsService.canUnbind(userId, appKey);
        } catch (Exception ex) {
            throw new SocialException("孤儿账号解绑核验执行异常: " + ex.getMessage(), ex);
        }
        if (!canUnbind) {
            throw new SocialUnbindRejectedException(userId, appKey);
        }

        try {
            detailsService.unbind(userId, appKey);
        } catch (SocialException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SocialException("解除第三方账号绑定异常: " + ex.getMessage(), ex);
        }

        log.info("Social user unbound: userId=[{}], appKey=[{}]", userId, appKey);
        publishEvent(new SocialUnboundEvent(this, userId, appKey));
    }

    // ==================== 3. 令牌续期、授权吊销与注册中心管理 ====================

    /**
     * 刷新第三方 OAuth2 / OIDC 访问令牌
     *
     * @param appKey       社交应用唯一标识
     * @param refreshToken 刷新令牌
     * @return 续期后的标准化令牌模型
     */
    public SocialToken refreshToken(String appKey, String refreshToken) {
        if (!hasText(appKey)) {
            throw new IllegalArgumentException("应用标识 [appKey] 不能为空");
        }
        if (!hasText(refreshToken)) {
            throw new IllegalArgumentException("刷新令牌 [refreshToken] 不能为空");
        }
        SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
        socialAppFactory.ensureAppClientConfigured(appKey, appConfig);
        SocialOAuthProvider provider = providerRegistry.getProvider(appConfig.getProvider());
        return provider.refreshToken(appConfig, refreshToken);
    }

    /**
     * 吊销第三方 OAuth2 / OIDC 授权凭据
     *
     * @param appKey 社交应用唯一标识
     * @param token  访问令牌或刷新令牌
     */
    public void revokeToken(String appKey, String token) {
        if (!hasText(appKey)) {
            throw new IllegalArgumentException("应用标识 [appKey] 不能为空");
        }
        if (!hasText(token)) {
            throw new IllegalArgumentException("访问令牌 [token] 不能为空");
        }
        SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
        socialAppFactory.ensureAppClientConfigured(appKey, appConfig);
        SocialOAuthProvider provider = providerRegistry.getProvider(appConfig.getProvider());
        provider.revokeToken(appConfig, token);
    }

    /**
     * 获取指定社交应用的标准化配置
     *
     * @param appKey 社交应用唯一标识
     * @return 标准化应用配置
     */
    public SocialAppConfig getAppConfig(String appKey) {
        return socialAppFactory.getAppConfig(appKey);
    }

    /**
     * 获取当前所有已注册的静态应用标识列表
     *
     * @return 应用标识集合
     */
    public Collection<String> getRegisteredAppKeys() {
        return socialAppFactory.getRegisteredAppKeys();
    }

    /**
     * 动态注册自定义第三方平台适配器
     *
     * @param providers 自定义平台适配器数组
     */
    public void registerProvider(SocialOAuthProvider... providers) {
        providerRegistry.registerProvider(providers);
    }

    /**
     * 对称注销第三方平台适配器
     *
     * @param providerType 平台类型标识
     * @return true 表示存在并已注销
     */
    public boolean unregisterProvider(String providerType) {
        return providerRegistry.unregisterProvider(providerType);
    }

    /**
     * 获取当前全部已注册的平台类型集合
     *
     * @return 不可变平台类型集合
     */
    public Set<String> getRegisteredProviderTypes() {
        return providerRegistry.getRegisteredProviderTypes();
    }

    /**
     * 按四级优先级解析实际生效的 Sa-Token 多账号体系 {@code loginType}
     * <p>
     * 优先级：请求显式传入 > 应用配置 {@code apps.<key>.login-type} > 全局 {@code session.default-login-type} > {@code LoginHelper.getPrimaryLoginType()}
     * </p>
     *
     * @param appKey  社交应用标识（可选）
     * @param options 登录控制参数（可选）
     * @return 解析后的账号体系标识；若未安装 Sa-Token 且无显式配置则返回 null
     */
    public String resolveEffectiveLoginType(String appKey, SocialLoginOptions options) {
        if (options != null && hasText(options.getLoginType())) {
            return options.getLoginType().trim();
        }
        if (hasText(appKey)) {
            try {
                SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
                if (appConfig != null && hasText(appConfig.getLoginType())) {
                    return appConfig.getLoginType().trim();
                }
            } catch (Exception ex) {
                log.debug("读取应用 loginType 跳过: appKey=[{}], cause=[{}]", appKey, ex.getMessage());
            }
        }
        if (properties.getSession() != null && hasText(properties.getSession().getDefaultLoginType())) {
            return properties.getSession().getDefaultLoginType().trim();
        }
        return LoginHelperPrimaryBridge.getPrimaryLoginType();
    }

    /**
     * 当前是否开启自动签发 Sa-Token 会话模式
     *
     * @return true 表示启用自动直签
     */
    public boolean isAutoIssueEnabled() {
        return properties.getSession() != null && properties.getSession().isAutoIssue();
    }

    protected void publishEvent(ApplicationEvent event) {
        if (this.eventPublisher != null && event != null) {
            this.eventPublisher.publishEvent(event);
        }
    }

    // ==================== 4. 内部安全校验与状态编排辅助 ====================

    private StateContext consumeAndVerifyState(String appKey, SocialAppConfig appConfig, String state) {
        if (appConfig.isIgnoreCheckState()) {
            return hasText(state) ? stateStore.consume(state) : null;
        }
        if (!hasText(state)) {
            throw new SocialStateExpiredException("第三方回调参数中未携带防伪状态码 [state]");
        }
        StateContext consumed = stateStore.consume(state);
        if (consumed == null) {
            log.warn("OAuth2 state invalid, expired or already consumed: appKey=[{}]", appKey);
            throw new SocialStateExpiredException(state);
        }
        if (!appKey.equals(consumed.getAppKey())) {
            log.warn("OAuth2 state appKey mismatch: expected=[{}], actual=[{}]", consumed.getAppKey(), appKey);
            throw new SocialStateExpiredException("OAuth2 状态码 State 与当前应用 [" + appKey + "] 不匹配");
        }
        return consumed;
    }

    private void normalizeAndValidateUser(String appKey, SocialAppConfig appConfig, SocialUser socialUser) {
        if (socialUser == null) {
            throw new SocialException("第三方平台 [" + appConfig.getProvider() + "] 未返回有效的用户画像");
        }
        if (!hasText(socialUser.getAppKey())) {
            socialUser.setAppKey(appKey);
        }
        if (!hasText(socialUser.getProvider())) {
            socialUser.setProvider(SocialProviderType.normalize(appConfig.getProvider()));
        }
        if (socialUser.isSnapshotUser() && isRejectSnapshotUserEnabled(appConfig)) {
            log.warn("Rejected social snapshot virtual user: appKey=[{}], provider=[{}], openId=[{}]",
                    appKey, socialUser.getProvider(), socialUser.getOpenId());
            throw new SocialSnapshotUserException(appKey, socialUser.getOpenId());
        }
    }

    private SocialAuthResult resolveAuthResult(String appKey,
                                               SocialUser socialUser,
                                               SocialLoginOptions options,
                                               StateContext stateContext) {
        String tenantId = stateContext != null && hasText(stateContext.getTenantId()) ? stateContext.getTenantId() : null;
        if (tenantId != null) {
            return TenantContextHolder.runWithTenant(tenantId,
                    () -> doResolveAuthResult(appKey, socialUser, options, stateContext));
        }
        return doResolveAuthResult(appKey, socialUser, options, stateContext);
    }

    private SocialAuthResult doResolveAuthResult(String appKey,
                                                 SocialUser socialUser,
                                                 SocialLoginOptions options,
                                                 StateContext stateContext) {
        SocialUserDetailsService detailsService = userDetailsServiceObjectProvider != null
                ? userDetailsServiceObjectProvider.getIfAvailable()
                : null;
        String userId = detailsService != null ? detailsService.loadUserIdBySocialUser(appKey, socialUser) : null;
        SocialLoginOptions effectiveOptions = applyResolvedLoginType(appKey, options);

        if (hasText(userId)) {
            Object tokenInfo = issueSessionIfEnabled(userId, effectiveOptions, socialUser);
            boolean sessionIssued = tokenInfo != null;
            publishEvent(new SocialAuthenticatedEvent(
                    this, userId, appKey, socialUser, effectiveOptions, stateContext, sessionIssued));
            return sessionIssued
                    ? SocialAuthResult.loggedIn(userId, tokenInfo, socialUser, stateContext)
                    : SocialAuthResult.authenticated(userId, socialUser, stateContext);
        }

        if (isAutoSignUpEnabled(appKey) && detailsService != null) {
            String autoUserId = detailsService.autoRegisterUser(appKey, socialUser);
            if (hasText(autoUserId)) {
                publishEvent(new SocialBoundEvent(this, autoUserId, appKey, socialUser));
                Object tokenInfo = issueSessionIfEnabled(autoUserId, effectiveOptions, socialUser);
                boolean sessionIssued = tokenInfo != null;
                publishEvent(new SocialAuthenticatedEvent(
                        this, autoUserId, appKey, socialUser, effectiveOptions, stateContext, sessionIssued));
                return sessionIssued
                        ? SocialAuthResult.loggedIn(autoUserId, tokenInfo, socialUser, stateContext)
                        : SocialAuthResult.authenticated(autoUserId, socialUser, stateContext);
            }
        }

        Duration ticketTimeout = properties.getBindTicketTimeout() != null
                ? properties.getBindTicketTimeout()
                : BindTicketStore.DEFAULT_TICKET_TIMEOUT;
        String bindTicket = bindTicketStore.createTicket(socialUser, ticketTimeout);
        publishEvent(new SocialBindTicketIssuedEvent(this, maskTicket(bindTicket), appKey, socialUser));
        return SocialAuthResult.requireBind(bindTicket, socialUser, stateContext);
    }

    private Object issueSessionIfEnabled(String userId, SocialLoginOptions effectiveOptions, SocialUser socialUser) {
        if (!isAutoIssueEnabled() || sessionManager == null) {
            return null;
        }
        return sessionManager.createSession(userId, effectiveOptions, socialUser);
    }

    private SocialLoginOptions applyResolvedLoginType(String appKey, SocialLoginOptions options) {
        String resolvedLoginType = resolveEffectiveLoginType(appKey, options);
        if (options == null && resolvedLoginType == null) {
            return null;
        }
        SocialLoginOptions.SocialLoginOptionsBuilder builder = SocialLoginOptions.builder();
        if (options != null) {
            builder.deviceType(options.getDeviceType())
                    .timeout(options.getTimeout())
                    .isLastingCookie(options.getIsLastingCookie())
                    .extraData(options.getExtraData() != null
                            ? new LinkedHashMap<>(options.getExtraData()) : new LinkedHashMap<>());
        }
        builder.loginType(resolvedLoginType);
        return builder.build();
    }

    private boolean isAutoSignUpEnabled(String appKey) {
        if (!hasText(appKey)) {
            return properties.isAutoSignUp();
        }
        try {
            SocialAppConfig appConfig = socialAppFactory.getAppConfig(appKey);
            if (appConfig != null && appConfig.getAutoSignUp() != null) {
                return appConfig.getAutoSignUp();
            }
        } catch (Exception ex) {
            log.debug("读取应用 autoSignUp 失败，回退全局配置: appKey=[{}], cause=[{}]", appKey, ex.getMessage());
        }
        return properties.isAutoSignUp();
    }

    private boolean isRejectSnapshotUserEnabled(SocialAppConfig appConfig) {
        if (appConfig != null && appConfig.getRejectSnapshotUser() != null) {
            return appConfig.getRejectSnapshotUser();
        }
        return properties.isRejectSnapshotUser();
    }

    private static String maskTicket(String ticket) {
        if (!hasText(ticket)) {
            return ticket;
        }
        int len = ticket.length();
        if (len <= 8) {
            return DesensitizeUtil.mask(ticket, 1, len - 1);
        }
        return DesensitizeUtil.mask(ticket, 4, len - 4);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String val : values) {
            if (hasText(val)) {
                return val;
            }
        }
        return null;
    }

    private static boolean hasText(String str) {
        return str != null && !str.isBlank();
    }

    private static final class LoginHelperPrimaryBridge {

        private static final boolean PRESENT = ClassUtils.isPresent(
                "io.github.atengk.boot.satoken.util.LoginHelper",
                SocialAuthTemplate.class.getClassLoader()
        );

        static String getPrimaryLoginType() {
            if (!PRESENT) {
                return null;
            }
            return Accessor.getPrimaryLoginType();
        }

        private static final class Accessor {
            static String getPrimaryLoginType() {
                try {
                    return io.github.atengk.boot.satoken.util.LoginHelper.getPrimaryLoginType();
                } catch (Throwable ex) {
                    return null;
                }
            }
        }
    }
}
