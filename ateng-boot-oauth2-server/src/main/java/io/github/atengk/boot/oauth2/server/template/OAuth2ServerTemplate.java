package io.github.atengk.boot.oauth2.server.template;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2LogoutRevocationScope;
import io.github.atengk.boot.oauth2.server.event.OAuth2AuthorizationDeniedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2LogoutEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenIssuedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenRefreshedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenReuseDetectedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenRevokedEvent;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthenticatedSubject;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.model.OAuth2ClientAuthentication;
import io.github.atengk.boot.oauth2.server.model.OAuth2CodeConsumeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2ConsentRecord;
import io.github.atengk.boot.oauth2.server.model.OAuth2DiscoveryMetadata;
import io.github.atengk.boot.oauth2.server.model.OAuth2JwkSetResponse;
import io.github.atengk.boot.oauth2.server.model.OAuth2LogoutResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshRotateResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2RefreshToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenResponse;
import io.github.atengk.boot.oauth2.server.model.OAuth2UserClaims;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwkSetProvider;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwsSigner;
import io.github.atengk.boot.oauth2.server.spi.OAuth2SubjectResolver;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.spi.OAuth2UserClaimsProvider;
import io.github.atengk.boot.oauth2.server.store.InMemoryOAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2ClaimsFilter;
import io.github.atengk.boot.oauth2.server.support.OAuth2IdTokenBuilder;
import io.github.atengk.boot.oauth2.server.support.OAuth2IdTokenVerifier;
import io.github.atengk.boot.oauth2.server.support.OAuth2PkceVerifier;
import io.github.atengk.boot.oauth2.server.support.OAuth2RedirectUriValidator;
import io.github.atengk.boot.oauth2.server.support.OAuth2ScopeUtil;
import io.github.atengk.boot.oauth2.server.support.OAuth2TokenGenerator;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OAuth 2.0 / OIDC 1.0 Core 授权服务器对外唯一编程式核心编排门面
 * <p>
 * 对称承接 Discovery/JWKS 元数据生成、{@code authorization_code + PKCE S256} 授权码全流、
 * 前后端分离登录/SPA 同意页桥接、{@code RS256 id_token} 签发、UserInfo Scope 裁剪、
 * {@code client_credentials} 签发以及访问令牌核验，严格执行零秘钥/零明文存储契约。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class OAuth2ServerTemplate {

    private static final List<String> SUPPORTED_CLAIMS = List.of(
            "sub", "iss", "aud", "exp", "iat", "auth_time", "nonce", "azp", "at_hash",
            "name", "given_name", "family_name", "preferred_username", "nickname", "picture",
            "profile", "updated_at", "email", "email_verified", "phone_number", "phone_number_verified", "address"
    );

    private static final List<String> SUPPORTED_SCOPES = List.of(
            "openid", "profile", "email", "phone", "address"
    );

    private static final Set<String> SUPPORTED_PROMPTS = Set.of("none", "login", "consent", "select_account");

    private final OAuth2ServerProperties properties;
    private final OAuth2ClientLoader clientLoader;
    private final OAuth2JwsSigner jwsSigner;
    private final OAuth2JwkSetProvider jwkSetProvider;
    private final OAuth2TokenStore tokenStore;
    private final OAuth2ConsentStore consentStore;
    private final OAuth2SubjectResolver subjectResolver;
    private final OAuth2UserClaimsProvider userClaimsProvider;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;

    public OAuth2ServerTemplate(OAuth2ServerProperties properties,
                                OAuth2ClientLoader clientLoader,
                                OAuth2JwsSigner jwsSigner,
                                OAuth2JwkSetProvider jwkSetProvider,
                                OAuth2TokenStore tokenStore,
                                Clock clock,
                                ApplicationEventPublisher eventPublisher) {
        this(properties, clientLoader, jwsSigner, jwkSetProvider, tokenStore, null, null, null, clock, eventPublisher);
    }

    public OAuth2ServerTemplate(OAuth2ServerProperties properties,
                                OAuth2ClientLoader clientLoader,
                                OAuth2JwsSigner jwsSigner,
                                OAuth2JwkSetProvider jwkSetProvider,
                                OAuth2TokenStore tokenStore,
                                OAuth2ConsentStore consentStore,
                                OAuth2SubjectResolver subjectResolver,
                                OAuth2UserClaimsProvider userClaimsProvider,
                                Clock clock,
                                ApplicationEventPublisher eventPublisher) {
        if (properties == null || clientLoader == null || jwsSigner == null
                || jwkSetProvider == null || tokenStore == null) {
            throw new IllegalArgumentException("OAuth2ServerTemplate 核心依赖不能为 null");
        }
        this.properties = properties;
        this.clientLoader = clientLoader;
        this.jwsSigner = jwsSigner;
        this.jwkSetProvider = jwkSetProvider;
        this.tokenStore = tokenStore;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.consentStore = consentStore != null
                ? consentStore : new InMemoryOAuth2ConsentStore(properties.getStore().getMaxLocalEntries(), this.clock);
        this.subjectResolver = subjectResolver != null ? subjectResolver : defaultSubjectResolver();
        this.userClaimsProvider = userClaimsProvider != null ? userClaimsProvider : defaultUserClaimsProvider();
        this.eventPublisher = eventPublisher;
    }

    /**
     * 基于配置 {@code issuer} 生成 OIDC Discovery 元数据
     *
     * @return {@link OAuth2DiscoveryMetadata}
     */
    public OAuth2DiscoveryMetadata getDiscoveryMetadata() {
        return getDiscoveryMetadata(null);
    }

    /**
     * 生成 OIDC Discovery 元数据（优先使用静态配置 {@code issuer}，未配置时使用请求来源基础 URL）
     *
     * @param fallbackBaseUri 请求来源基础 URL（如 https://auth.example.com）
     * @return {@link OAuth2DiscoveryMetadata}
     */
    public OAuth2DiscoveryMetadata getDiscoveryMetadata(String fallbackBaseUri) {
        String effectiveIssuer = resolveIssuer(fallbackBaseUri);
        OAuth2ServerProperties.EndpointsProperties endpoints = properties.getEndpoints();

        List<String> grantTypes = new ArrayList<>(OAuth2GrantType.values().length);
        for (OAuth2GrantType type : OAuth2GrantType.values()) {
            grantTypes.add(type.getCode());
        }

        List<String> authMethods = new ArrayList<>(OAuth2ClientAuthMethod.values().length);
        for (OAuth2ClientAuthMethod method : OAuth2ClientAuthMethod.values()) {
            authMethods.add(method.getCode());
        }

        List<String> scopesSupported = mergeDiscoveryScopes();
        List<String> claimsSupported = mergeDiscoveryClaims();

        return OAuth2DiscoveryMetadata.builder()
                .issuer(effectiveIssuer)
                .authorizationEndpoint(joinUrl(effectiveIssuer, endpoints.getAuthorizePath()))
                .tokenEndpoint(joinUrl(effectiveIssuer, endpoints.getTokenPath()))
                .userinfoEndpoint(joinUrl(effectiveIssuer, endpoints.getUserInfoPath()))
                .jwksUri(joinUrl(effectiveIssuer, endpoints.getJwksPath()))
                .revocationEndpoint(joinUrl(effectiveIssuer, endpoints.getRevokePath()))
                .endSessionEndpoint(joinUrl(effectiveIssuer, endpoints.getLogoutPath()))
                .responseTypesSupported(List.of("code"))
                .grantTypesSupported(Collections.unmodifiableList(grantTypes))
                .subjectTypesSupported(List.of("public"))
                .idTokenSigningAlgValuesSupported(List.of(jwsSigner.getAlgorithm()))
                .codeChallengeMethodsSupported(List.of("S256"))
                .tokenEndpointAuthMethodsSupported(Collections.unmodifiableList(authMethods))
                .scopesSupported(scopesSupported)
                .claimsSupported(claimsSupported)
                .build();
    }

    /**
     * 获取当前对外发布的标准 JWKS 公钥集（包含 {@code ACTIVE} 与 {@code RETIRED_VERIFY_ONLY} 公钥）
     *
     * @return {@link OAuth2JwkSetResponse}
     */
    public OAuth2JwkSetResponse getJwkSet() {
        List<Map<String, Object>> jwks = jwkSetProvider.getPublicJwks();
        return new OAuth2JwkSetResponse(jwks);
    }

    /**
     * 处理 OAuth 2.0 / OIDC {@code authorization_code} 授权请求并决策后续流向
     *
     * @param httpRequest         当前 HTTP 请求（可为 null）
     * @param clientId            客户端标识
     * @param redirectUri         回调地址（严格字节级精确匹配）
     * @param responseType        响应类型（仅支持 code）
     * @param requestedScope      请求的空格分隔 Scope（可为空）
     * @param state               防 CSRF 状态参数（可为空）
     * @param nonce               OIDC 防重放随机串（可为空）
     * @param codeChallenge       PKCE 挑战码
     * @param codeChallengeMethod PKCE 挑战方法（仅支持 S256）
     * @param prompt              OIDC prompt 交互控制参数（可为空）
     * @param maxAgeParam         OIDC max_age 最大静默认证时长（秒，可为空）
     * @return 授权编排决策结果
     */
    public OAuth2AuthorizeResult handleAuthorizeRequest(HttpServletRequest httpRequest,
                                                      String clientId,
                                                      String redirectUri,
                                                      String responseType,
                                                      String requestedScope,
                                                      String state,
                                                      String nonce,
                                                      String codeChallenge,
                                                      String codeChallengeMethod,
                                                      String prompt,
                                                      String maxAgeParam) {
        if (clientId == null || clientId.isBlank()) {
            throw OAuth2ProtocolException.invalidRequest("授权请求缺少必填参数 client_id");
        }
        OAuth2Client client = clientLoader.loadByClientId(clientId.trim(), TenantContextHolder.getTenantId());
        if (client == null) {
            throw OAuth2ProtocolException.invalidClientBadRequest("客户端不存在: " + clientId.trim());
        }

        // 先行校验 redirect_uri，校验失败绝不重定向回传任何参数（RFC 6749 §4.1.2.1）
        String validatedRedirectUri = OAuth2RedirectUriValidator.validateAuthorizeRedirectUri(
                client, redirectUri, properties);
        String safeState = (state != null && !state.isEmpty()) ? state : null;

        if (!client.supportsGrantType(OAuth2GrantType.AUTHORIZATION_CODE)) {
            throw OAuth2ProtocolException.unauthorizedClient(
                    "客户端 [" + client.getClientId() + "] 未授权使用 authorization_code 模式")
                    .withRedirect(validatedRedirectUri, safeState);
        }
        if (responseType == null || responseType.isBlank()) {
            throw OAuth2ProtocolException.invalidRequest("授权请求缺少必填参数 response_type")
                    .withRedirect(validatedRedirectUri, safeState);
        }
        if (!"code".equals(responseType.trim())) {
            throw OAuth2ProtocolException.unsupportedResponseType(
                    "不支持的 response_type: " + responseType.trim() + "（仅支持 code）")
                    .withRedirect(validatedRedirectUri, safeState);
        }

        Set<String> prompts = parsePrompts(prompt, validatedRedirectUri, safeState);
        Long maxAge = parseMaxAge(maxAgeParam, validatedRedirectUri, safeState);

        Set<String> requestedScopes;
        try {
            requestedScopes = resolveGrantedScopes(client, requestedScope);
            OAuth2PkceVerifier.validateAuthorizeRequest(client, codeChallenge, codeChallengeMethod, properties);
        } catch (OAuth2ProtocolException ex) {
            throw ex.withRedirect(validatedRedirectUri, safeState);
        }

        String normalizedChallenge = (codeChallenge != null && !codeChallenge.isBlank()) ? codeChallenge.trim() : null;
        String normalizedChallengeMethod = normalizedChallenge != null ? OAuth2PkceVerifier.METHOD_S256 : null;
        String normalizedNonce = (nonce != null && !nonce.isEmpty()) ? nonce : null;

        OAuth2AuthenticatedSubject subject = subjectResolver.resolveCurrentSubject(httpRequest);
        Instant now = clock.instant();
        boolean authenticated = subject != null && subject.getSubjectId() != null && !subject.getSubjectId().isBlank();
        boolean maxAgeExpired = isMaxAgeExpired(authenticated ? subject.getAuthenticatedAt() : null, maxAge, now);
        boolean needFreshLogin = !authenticated || prompts.contains("login") || maxAgeExpired;

        if (needFreshLogin) {
            if (prompts.contains("none")) {
                throw OAuth2ProtocolException.interactionRequired(
                        "login_required",
                        "静默授权模式下需要用户登录或已超过 max_age 认证时效")
                        .withRedirect(validatedRedirectUri, safeState);
            }
            return createPendingAuthorizationRequest(
                    client,
                    validatedRedirectUri,
                    requestedScopes,
                    safeState,
                    normalizedNonce,
                    normalizedChallenge,
                    normalizedChallengeMethod,
                    prompts,
                    maxAge,
                    null,
                    authenticated ? subject.getSubjectId() : null,
                    authenticated ? subject.getAuthenticatedAt() : null,
                    true,
                    resolveAuthorizeTenantId(subject, client),
                    OAuth2AuthorizeResult.Status.LOGIN_REQUIRED,
                    properties.getLoginPageUrl(),
                    now
            );
        }

        String effectiveTenantId = resolveAuthorizeTenantId(subject, client);
        boolean forceConsent = prompts.contains("consent");
        boolean needConsent = forceConsent
                || (!client.isAutoApprove() && !hasSufficientConsent(
                subject.getSubjectId(), effectiveTenantId, client.getClientId(), requestedScopes, now));

        if (needConsent) {
            if (prompts.contains("none")) {
                throw OAuth2ProtocolException.interactionRequired(
                        "consent_required",
                        "静默授权模式下用户尚未同意全部请求 Scope")
                        .withRedirect(validatedRedirectUri, safeState);
            }
            return createPendingAuthorizationRequest(
                    client,
                    validatedRedirectUri,
                    requestedScopes,
                    safeState,
                    normalizedNonce,
                    normalizedChallenge,
                    normalizedChallengeMethod,
                    prompts,
                    maxAge,
                    subject.getSubjectId(),
                    null,
                    null,
                    false,
                    effectiveTenantId,
                    OAuth2AuthorizeResult.Status.CONSENT_REQUIRED,
                    properties.getConsentPageUrl(),
                    now
            );
        }

        Instant authTime = subject.getAuthenticatedAt() != null ? subject.getAuthenticatedAt() : now;
        return issueAuthorizationCodeResult(
                client,
                validatedRedirectUri,
                subject.getSubjectId(),
                effectiveTenantId,
                requestedScopes,
                safeState,
                normalizedNonce,
                normalizedChallenge,
                normalizedChallengeMethod,
                authTime,
                now
        );
    }

    /**
     * 只读查询待决授权请求元数据（供宿主 SPA 同意页展示客户端名称与请求 Scope 列表，不消费 {@code auth_req_id}）
     *
     * @param authReqId 临时授权请求标识
     * @return 待决授权请求快照
     */
    public OAuth2AuthorizationRequest getAuthorizationRequest(String authReqId) {
        return getAuthorizationRequest(authReqId, null);
    }

    /**
     * 只读查询待决授权请求元数据并执行当前会话主体绑定一致性核验（不消费 {@code auth_req_id}）
     *
     * @param authReqId   临时授权请求标识
     * @param httpRequest 当前 HTTP 请求（可为 null）
     * @return 待决授权请求快照
     */
    public OAuth2AuthorizationRequest getAuthorizationRequest(String authReqId, HttpServletRequest httpRequest) {
        OAuth2AuthorizationRequest authReq = peekPendingRequest(authReqId);
        if (authReq.getSubjectId() != null) {
            OAuth2AuthenticatedSubject current = subjectResolver.resolveCurrentSubject(httpRequest);
            if (current == null || !authReq.getSubjectId().equals(current.getSubjectId())) {
                throw OAuth2ProtocolException.authorizationRequestInvalid(
                        "当前会话主体与待决授权请求绑定主体不一致");
            }
        }
        return authReq;
    }

    /**
     * 在宿主登录页完成认证后凭 {@code auth_req_id} 恢复授权决策流程
     *
     * @param authReqId 登录页回传的临时授权请求标识
     * @return 恢复后的授权结果（可能进入同意页，或已免同意直接回跳授权码）
     */
    public OAuth2AuthorizeResult resumeAuthorization(String authReqId) {
        return resumeAuthorization(authReqId, null);
    }

    /**
     * 在宿主登录页完成认证后凭 {@code auth_req_id} 原子恢复授权决策流程
     *
     * @param authReqId   登录页回传的临时授权请求标识
     * @param httpRequest 当前 HTTP 请求（可为 null）
     * @return 恢复后的授权结果
     */
    public OAuth2AuthorizeResult resumeAuthorization(String authReqId, HttpServletRequest httpRequest) {
        OAuth2AuthorizationRequest authReq = peekPendingRequest(authReqId);
        OAuth2AuthenticatedSubject current = subjectResolver.resolveCurrentSubject(httpRequest);
        if (current == null || current.getSubjectId() == null || current.getSubjectId().isBlank()) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("恢复授权请求前必须先完成用户登录");
        }
        if (authReq.getSubjectId() != null && !authReq.getSubjectId().equals(current.getSubjectId())) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("当前登录主体与授权请求绑定主体不一致");
        }

        Instant now = clock.instant();
        if (authReq.isFreshAuthRequired()) {
            if (authReq.getPreviousSubjectId() != null
                    && authReq.getPreviousSubjectId().equals(current.getSubjectId())
                    && authReq.getPreviousAuthenticatedAt() != null
                    && (current.getAuthenticatedAt() == null
                    || !current.getAuthenticatedAt().isAfter(authReq.getPreviousAuthenticatedAt()))) {
                throw OAuth2ProtocolException.interactionRequired(
                        "login_required",
                        "prompt=login 或 max_age 要求重新认证，当前会话未完成新鲜登录");
            }
            if (isMaxAgeExpired(current.getAuthenticatedAt(), authReq.getMaxAge(), now)) {
                throw OAuth2ProtocolException.interactionRequired(
                        "login_required",
                        "当前会话认证时间仍超出 max_age 限制，请重新登录");
            }
        }

        OAuth2AuthorizationRequest consumed = consumePendingRequest(authReqId);
        OAuth2Client client = clientLoader.loadByClientId(consumed.getClientId(), TenantContextHolder.getTenantId());
        if (client == null) {
            throw OAuth2ProtocolException.invalidClient("客户端不存在: " + consumed.getClientId());
        }

        String effectiveTenantId = resolveAuthorizeTenantId(current, client);
        boolean forceConsent = consumed.getPrompts().contains("consent");
        boolean needConsent = forceConsent
                || (!client.isAutoApprove() && !hasSufficientConsent(
                current.getSubjectId(), effectiveTenantId, client.getClientId(), consumed.getRequestedScopes(), now));

        if (needConsent) {
            return createPendingAuthorizationRequest(
                    client,
                    consumed.getRedirectUri(),
                    consumed.getRequestedScopes(),
                    consumed.getState(),
                    consumed.getNonce(),
                    consumed.getCodeChallenge(),
                    consumed.getCodeChallengeMethod(),
                    consumed.getPrompts(),
                    consumed.getMaxAge(),
                    current.getSubjectId(),
                    null,
                    null,
                    false,
                    effectiveTenantId,
                    OAuth2AuthorizeResult.Status.CONSENT_REQUIRED,
                    properties.getConsentPageUrl(),
                    now
            );
        }

        Instant authTime = current.getAuthenticatedAt() != null ? current.getAuthenticatedAt() : now;
        return issueAuthorizationCodeResult(
                client,
                consumed.getRedirectUri(),
                current.getSubjectId(),
                effectiveTenantId,
                consumed.getRequestedScopes(),
                consumed.getState(),
                consumed.getNonce(),
                consumed.getCodeChallenge(),
                consumed.getCodeChallengeMethod(),
                authTime,
                now
        );
    }

    /**
     * 宿主 SPA 同意页确认批准用户授权（支持对原请求 Scope 做子集裁剪，但严禁剔除 {@code openid}）
     *
     * @param authReqId      待决授权请求标识
     * @param approvedScopes 用户实际同意授予的 Scope 子集（为 null 时按原请求全集批准）
     * @return 签发授权码及客户端回调重定位结果
     */
    public OAuth2AuthorizeResult approveAuthorization(String authReqId, Collection<String> approvedScopes) {
        return approveAuthorization(authReqId, approvedScopes, null);
    }

    /**
     * 宿主 SPA 同意页确认批准用户授权（强制主会话主体校验、范围子集校验与 {@code openid} 防剔除）
     *
     * @param authReqId      待决授权请求标识
     * @param approvedScopes 用户实际同意授予的 Scope 子集（为 null 时按原请求全集批准）
     * @param httpRequest    当前 HTTP 请求（可为 null）
     * @return 签发授权码及客户端回调重定位结果
     */
    public OAuth2AuthorizeResult approveAuthorization(String authReqId,
                                                      Collection<String> approvedScopes,
                                                      HttpServletRequest httpRequest) {
        OAuth2AuthenticatedSubject current = subjectResolver.resolveCurrentSubject(httpRequest);
        if (current == null || current.getSubjectId() == null || current.getSubjectId().isBlank()) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("批准授权前必须处于已登录状态");
        }

        OAuth2AuthorizationRequest authReq = peekPendingRequest(authReqId);
        if (authReq.getSubjectId() == null) {
            throw OAuth2ProtocolException.authorizationRequestInvalid(
                    "该 auth_req_id 尚处于待登录阶段，请先完成登录并调用 resumeAuthorization");
        }
        if (!authReq.getSubjectId().equals(current.getSubjectId())) {
            throw OAuth2ProtocolException.authorizationRequestInvalid(
                    "当前登录主体与授权请求绑定主体不一致，严禁跨账号确认同意");
        }

        Set<String> effectiveScopes = validateAndResolveApprovedScopes(authReq.getRequestedScopes(), approvedScopes);

        OAuth2AuthorizationRequest consumed = consumePendingRequest(authReqId);
        if (!current.getSubjectId().equals(consumed.getSubjectId())) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("当前登录主体与授权请求绑定主体不一致");
        }

        OAuth2Client client = clientLoader.loadByClientId(consumed.getClientId(), TenantContextHolder.getTenantId());
        if (client == null) {
            throw OAuth2ProtocolException.invalidClient("客户端不存在: " + consumed.getClientId());
        }

        Instant now = clock.instant();
        String effectiveTenantId = consumed.getTenantId() != null
                ? consumed.getTenantId() : resolveAuthorizeTenantId(current, client);

        if (!client.isAutoApprove()) {
            consentStore.saveConsent(OAuth2ConsentRecord.builder()
                    .subjectId(current.getSubjectId())
                    .tenantId(effectiveTenantId)
                    .clientId(client.getClientId())
                    .grantedScopes(effectiveScopes)
                    .grantedAt(now)
                    .build());
        }

        Instant authTime = current.getAuthenticatedAt() != null ? current.getAuthenticatedAt() : now;
        return issueAuthorizationCodeResult(
                client,
                consumed.getRedirectUri(),
                current.getSubjectId(),
                effectiveTenantId,
                effectiveScopes,
                consumed.getState(),
                consumed.getNonce(),
                consumed.getCodeChallenge(),
                consumed.getCodeChallengeMethod(),
                authTime,
                now
        );
    }

    /**
     * 宿主 SPA 同意页拒绝授予权限，消费 {@code auth_req_id}、发布 {@link OAuth2AuthorizationDeniedEvent} 并返回 {@code access_denied} 回调地址
     *
     * @param authReqId 待决授权请求标识
     * @return 拒绝授权结果（含携带 {@code error=access_denied} 与 {@code state} 的回调地址）
     */
    public OAuth2AuthorizeResult denyAuthorization(String authReqId) {
        return denyAuthorization(authReqId, "access_denied", null);
    }

    /**
     * 宿主 SPA 同意页拒绝授予权限
     *
     * @param authReqId 待决授权请求标识
     * @param reason    可选拒绝原因描述
     * @return 拒绝授权结果
     */
    public OAuth2AuthorizeResult denyAuthorization(String authReqId, String reason) {
        return denyAuthorization(authReqId, reason, null);
    }

    /**
     * 宿主 SPA 同意页拒绝授予权限（校验主体绑定、消费请求并发布审计事件）
     *
     * @param authReqId   待决授权请求标识
     * @param reason      可选拒绝原因描述
     * @param httpRequest 当前 HTTP 请求（可为 null）
     * @return 拒绝授权结果
     */
    public OAuth2AuthorizeResult denyAuthorization(String authReqId,
                                                   String reason,
                                                   HttpServletRequest httpRequest) {
        OAuth2AuthorizationRequest authReq = peekPendingRequest(authReqId);
        OAuth2AuthenticatedSubject current = subjectResolver.resolveCurrentSubject(httpRequest);
        if (authReq.getSubjectId() != null) {
            if (current == null || !authReq.getSubjectId().equals(current.getSubjectId())) {
                throw OAuth2ProtocolException.authorizationRequestInvalid("当前登录主体与授权请求绑定主体不一致，拒绝操作");
            }
        }

        OAuth2AuthorizationRequest consumed = consumePendingRequest(authReqId);
        Instant now = clock.instant();
        String subjectId = consumed.getSubjectId() != null
                ? consumed.getSubjectId() : (current != null ? current.getSubjectId() : null);

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2AuthorizationDeniedEvent(
                    this,
                    consumed.getClientId(),
                    subjectId,
                    consumed.getTenantId(),
                    consumed.getRequestedScopes(),
                    reason,
                    now
            ));
        }

        Map<String, String> errorParams = new LinkedHashMap<>();
        errorParams.put("error", "access_denied");
        errorParams.put("error_description", "资源拥有者拒绝授予所请求的权限");
        if (consumed.getState() != null && !consumed.getState().isEmpty()) {
            errorParams.put("state", consumed.getState());
        }
        String deniedRedirectUri = OAuth2RedirectUriValidator.appendQueryParams(consumed.getRedirectUri(), errorParams);
        return OAuth2AuthorizeResult.builder()
                .status(OAuth2AuthorizeResult.Status.AUTHORIZATION_DENIED)
                .redirectUri(deniedRedirectUri)
                .clientId(consumed.getClientId())
                .state(consumed.getState())
                .requestedScopes(consumed.getRequestedScopes())
                .build();
    }

    /**
     * 执行 {@code authorization_code} 令牌交换（无请求上下文回退地址重载）
     *
     * @param authentication 已通过认证的客户端上下文
     * @param rawCode        一次性授权码原文
     * @param redirectUri    授权阶段提交的精确回调地址
     * @param codeVerifier   PKCE 验证码原文（触发 PKCE 时必填）
     * @return RFC 6749 / OIDC 标准令牌响应
     */
    public OAuth2TokenResponse exchangeAuthorizationCode(OAuth2ClientAuthentication authentication,
                                                         String rawCode,
                                                         String redirectUri,
                                                         String codeVerifier) {
        return exchangeAuthorizationCode(authentication, rawCode, redirectUri, codeVerifier, null);
    }

    /**
     * 执行 {@code authorization_code} 令牌交换：强制单次原子消费与二次重放整族自毁、客户端及 {@code redirect_uri} 绑定校验、
     * PKCE {@code S256} 恒定时间校验、不透明 AT + RT 家族创建以及 {@code RS256 id_token} 签发
     *
     * @param authentication  已通过认证的客户端上下文
     * @param rawCode         一次性授权码原文
     * @param redirectUri     授权阶段提交的精确回调地址
     * @param codeVerifier    PKCE 验证码原文
     * @param fallbackBaseUri 未静态配置 {@code issuer} 时的请求基础 URL 回退值
     * @return RFC 6749 / OIDC 标准令牌响应
     */
    public OAuth2TokenResponse exchangeAuthorizationCode(OAuth2ClientAuthentication authentication,
                                                         String rawCode,
                                                         String redirectUri,
                                                         String codeVerifier,
                                                         String fallbackBaseUri) {
        if (authentication == null) {
            throw OAuth2ProtocolException.invalidClient("客户端认证上下文不能为空");
        }
        OAuth2Client client = authentication.client();
        if (!client.supportsGrantType(OAuth2GrantType.AUTHORIZATION_CODE)) {
            throw OAuth2ProtocolException.unauthorizedClient(
                    "客户端 [" + client.getClientId() + "] 未授权使用 authorization_code 模式");
        }
        if (rawCode == null || rawCode.isBlank()) {
            throw OAuth2ProtocolException.invalidRequest("缺少必填参数 code");
        }
        if (redirectUri == null || redirectUri.isBlank()) {
            throw OAuth2ProtocolException.invalidRequest("缺少必填参数 redirect_uri");
        }

        Instant now = clock.instant();
        String codeHash = OAuth2TokenGenerator.hashToken(rawCode.trim());
        OAuth2CodeConsumeResult consumeResult = tokenStore.consumeAuthorizationCodeByHash(
                codeHash, properties.getToken().getAuthorizationCodeTtl());

        if (consumeResult.status() == OAuth2CodeConsumeResult.Status.REPLAYED) {
            OAuth2TokenFamily replayedFamily = consumeResult.replayedFamilyId() != null
                    ? tokenStore.findTokenFamily(consumeResult.replayedFamilyId()) : null;
            tokenStore.revokeTokenFamily(consumeResult.replayedFamilyId(), now);
            if (eventPublisher != null) {
                eventPublisher.publishEvent(new OAuth2TokenReuseDetectedEvent(
                        this,
                        consumeResult.replayedClientId(),
                        consumeResult.replayedSubjectId(),
                        replayedFamily != null ? replayedFamily.getTenantId() : null,
                        consumeResult.replayedFamilyId(),
                        "authorization_code",
                        now
                ));
            }
            throw OAuth2ProtocolException.invalidAuthorizationCode(
                    "授权码已被重放消费，关联令牌家族已全部自毁吊销");
        }
        if (consumeResult.status() != OAuth2CodeConsumeResult.Status.VALID
                || consumeResult.authorizationCode() == null) {
            throw OAuth2ProtocolException.invalidAuthorizationCode("授权码无效或已过期");
        }

        OAuth2AuthorizationCode authCode = consumeResult.authorizationCode();
        if (!client.getClientId().equals(authCode.getClientId())) {
            throw OAuth2ProtocolException.invalidAuthorizationCode("授权码所属客户端与当前认证身份不匹配");
        }
        if (!redirectUri.equals(authCode.getRedirectUri())) {
            throw OAuth2ProtocolException.invalidAuthorizationCode("redirect_uri 与授权码绑定的回调地址不匹配");
        }

        OAuth2PkceVerifier.verifyTokenExchange(client, authCode, codeVerifier, properties);

        Duration accessTtl = client.getAccessTokenTtl() != null
                ? client.getAccessTokenTtl() : properties.getToken().getAccessTokenTtl();
        Instant accessExpiresAt = now.plus(accessTtl);

        String rawAccessToken = OAuth2TokenGenerator.generateToken();
        String accessTokenHash = OAuth2TokenGenerator.hashToken(rawAccessToken);

        boolean issueRefreshToken = client.supportsGrantType(OAuth2GrantType.REFRESH_TOKEN);
        Duration maxLifetime = client.getRefreshTokenMaxLifetime() != null
                ? client.getRefreshTokenMaxLifetime() : properties.getToken().getRefreshTokenMaxLifetime();
        Instant familyMaxExpiresAt = (maxLifetime != null && !maxLifetime.isNegative() && !maxLifetime.isZero())
                ? now.plus(maxLifetime) : null;

        String rawRefreshToken = null;
        String refreshTokenHash = null;
        Duration effectiveRefreshTtl = null;
        Instant refreshExpiresAt = null;
        if (issueRefreshToken) {
            Duration refreshTtl = client.getRefreshTokenTtl() != null
                    ? client.getRefreshTokenTtl() : properties.getToken().getRefreshTokenTtl();
            refreshExpiresAt = now.plus(refreshTtl);
            if (familyMaxExpiresAt != null && refreshExpiresAt.isAfter(familyMaxExpiresAt)) {
                refreshExpiresAt = familyMaxExpiresAt;
            }
            effectiveRefreshTtl = Duration.between(now, refreshExpiresAt);
            if (effectiveRefreshTtl.isNegative() || effectiveRefreshTtl.isZero()) {
                effectiveRefreshTtl = Duration.ofSeconds(1);
                refreshExpiresAt = now.plus(effectiveRefreshTtl);
            }
            rawRefreshToken = OAuth2TokenGenerator.generateToken();
            refreshTokenHash = OAuth2TokenGenerator.hashToken(rawRefreshToken);
        }

        OAuth2TokenFamily tokenFamily = OAuth2TokenFamily.builder()
                .familyId(authCode.getFamilyId())
                .clientId(client.getClientId())
                .subjectId(authCode.getSubjectId())
                .tenantId(authCode.getTenantId())
                .scopes(authCode.getScopes())
                .currentRefreshTokenHash(refreshTokenHash)
                .issuedAt(now)
                .maxExpiresAt(familyMaxExpiresAt)
                .revoked(false)
                .build();
        tokenStore.saveTokenFamily(tokenFamily, maxLifetime);

        if (issueRefreshToken) {
            OAuth2RefreshToken refreshTokenRecord = OAuth2RefreshToken.builder()
                    .tokenHash(refreshTokenHash)
                    .familyId(authCode.getFamilyId())
                    .clientId(client.getClientId())
                    .subjectId(authCode.getSubjectId())
                    .tenantId(authCode.getTenantId())
                    .scopes(authCode.getScopes())
                    .authTime(authCode.getAuthTime())
                    .issuedAt(now)
                    .expiresAt(refreshExpiresAt)
                    .rotated(false)
                    .build();
            tokenStore.saveRefreshToken(refreshTokenRecord, effectiveRefreshTtl);
        }

        OAuth2AccessToken accessTokenRecord = OAuth2AccessToken.builder()
                .tokenHash(accessTokenHash)
                .clientId(client.getClientId())
                .subjectId(authCode.getSubjectId())
                .tenantId(authCode.getTenantId())
                .grantType(OAuth2GrantType.AUTHORIZATION_CODE)
                .scopes(authCode.getScopes())
                .familyId(authCode.getFamilyId())
                .issuedAt(now)
                .expiresAt(accessExpiresAt)
                .build();
        tokenStore.saveAccessToken(accessTokenRecord, accessTtl);

        String idToken = null;
        if (authCode.getScopes().contains("openid")) {
            String effectiveIssuer = resolveIssuer(fallbackBaseUri);
            Duration idTokenTtl = client.getIdTokenTtl() != null
                    ? client.getIdTokenTtl() : properties.getToken().getIdTokenTtl();
            Instant idTokenExpiresAt = now.plus(idTokenTtl);
            OAuth2UserClaims embeddedUserClaims = null;
            if (properties.isIncludeUserClaimsInIdToken()) {
                embeddedUserClaims = userClaimsProvider.loadUserClaims(
                        authCode.getSubjectId(), authCode.getTenantId(), authCode.getScopes(), client.getClientId());
            }
            idToken = OAuth2IdTokenBuilder.buildAndSign(
                    effectiveIssuer,
                    authCode.getSubjectId(),
                    client.getClientId(),
                    authCode.getScopes(),
                    rawAccessToken,
                    authCode.getNonce(),
                    authCode.getAuthTime(),
                    now,
                    idTokenExpiresAt,
                    embeddedUserClaims,
                    properties,
                    jwsSigner
            );
        }

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2TokenIssuedEvent(
                    this,
                    client.getClientId(),
                    authCode.getSubjectId(),
                    authCode.getTenantId(),
                    OAuth2GrantType.AUTHORIZATION_CODE,
                    authCode.getScopes(),
                    authCode.getFamilyId(),
                    now,
                    accessExpiresAt
            ));
        }

        return OAuth2TokenResponse.builder()
                .accessToken(rawAccessToken)
                .tokenType("Bearer")
                .expiresIn(accessTtl.getSeconds())
                .refreshToken(rawRefreshToken)
                .scope(OAuth2ScopeUtil.formatScopes(authCode.getScopes()))
                .idToken(idToken)
                .build();
    }

    /**
     * 执行 {@code refresh_token} 零宽限一次一密刷新流（无请求上下文回退地址重载）
     *
     * @param authentication  已通过认证的客户端上下文
     * @param rawRefreshToken 原始不透明刷新令牌
     * @param requestedScope  可选请求缩窄的空格分隔 Scope（严禁超原授权范围）
     * @return RFC 6749 / OIDC 标准刷新响应
     */
    public OAuth2TokenResponse refreshAccessToken(OAuth2ClientAuthentication authentication,
                                                    String rawRefreshToken,
                                                    String requestedScope) {
        return refreshAccessToken(authentication, rawRefreshToken, requestedScope, null);
    }

    /**
     * 执行 {@code refresh_token} 零宽限一次一密刷新流：
     * 强制客户端归属核验、Scope 只缩不扩、{@code refreshTokenMaxLifetime} 家族寿命封顶、
     * 原子轮换及 Reuse Detection 家族全量自毁；含 {@code openid} 时重签新鲜 {@code id_token}（沿用原 {@code auth_time} 且不含 {@code nonce}）
     *
     * @param authentication  已通过认证的客户端上下文
     * @param rawRefreshToken 原始不透明刷新令牌
     * @param requestedScope  可选请求缩窄的空格分隔 Scope
     * @param fallbackBaseUri 未静态配置 {@code issuer} 时的请求基础 URL 回退值
     * @return RFC 6749 / OIDC 标准刷新响应
     */
    public OAuth2TokenResponse refreshAccessToken(OAuth2ClientAuthentication authentication,
                                                    String rawRefreshToken,
                                                    String requestedScope,
                                                    String fallbackBaseUri) {
        if (authentication == null) {
            throw OAuth2ProtocolException.invalidClient("客户端认证上下文不能为空");
        }
        OAuth2Client client = authentication.client();
        if (!client.supportsGrantType(OAuth2GrantType.REFRESH_TOKEN)) {
            throw OAuth2ProtocolException.unauthorizedClient(
                    "客户端 [" + client.getClientId() + "] 未授权使用 refresh_token 模式");
        }
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw OAuth2ProtocolException.invalidRequest("缺少必填参数 refresh_token");
        }

        Set<String> parsedRequestedScopes = OAuth2ScopeUtil.parseScopes(requestedScope);
        Instant now = clock.instant();
        String oldRtHash = OAuth2TokenGenerator.hashToken(rawRefreshToken.trim());
        OAuth2RefreshToken existingRt = tokenStore.findRefreshTokenByHash(oldRtHash);

        OAuth2AccessToken newAccessTokenRecord = null;
        Duration accessTtl = null;
        OAuth2RefreshToken newRefreshTokenRecord = null;
        Duration effectiveRefreshTtl = null;
        String rawNewAccessToken = null;
        String rawNewRefreshToken = null;
        Set<String> grantedScopes = Collections.emptySet();
        Instant newAccessExpiresAt = null;
        Instant newRefreshExpiresAt = null;

        if (existingRt != null) {
            if (!client.getClientId().equals(existingRt.getClientId())) {
                throw OAuth2ProtocolException.invalidRefreshToken("刷新令牌所属客户端与当前认证身份不匹配");
            }
            grantedScopes = resolveNarrowedRefreshScopes(existingRt.getScopes(), parsedRequestedScopes);

            OAuth2TokenFamily existingFamily = tokenStore.findTokenFamily(existingRt.getFamilyId());
            if (existingFamily != null && !existingFamily.isRevoked() && !existingFamily.isExpired(now)) {
                accessTtl = client.getAccessTokenTtl() != null
                        ? client.getAccessTokenTtl() : properties.getToken().getAccessTokenTtl();
                newAccessExpiresAt = now.plus(accessTtl);

                Duration refreshTtl = client.getRefreshTokenTtl() != null
                        ? client.getRefreshTokenTtl() : properties.getToken().getRefreshTokenTtl();
                newRefreshExpiresAt = now.plus(refreshTtl);
                if (existingFamily.getMaxExpiresAt() != null
                        && newRefreshExpiresAt.isAfter(existingFamily.getMaxExpiresAt())) {
                    newRefreshExpiresAt = existingFamily.getMaxExpiresAt();
                }
                Duration remainingToCap = Duration.between(now, newRefreshExpiresAt);
                effectiveRefreshTtl = remainingToCap.getSeconds() <= 0
                        ? Duration.ofSeconds(1) : remainingToCap;

                rawNewAccessToken = OAuth2TokenGenerator.generateToken();
                String newAccessHash = OAuth2TokenGenerator.hashToken(rawNewAccessToken);
                newAccessTokenRecord = OAuth2AccessToken.builder()
                        .tokenHash(newAccessHash)
                        .clientId(client.getClientId())
                        .subjectId(existingRt.getSubjectId())
                        .tenantId(existingRt.getTenantId())
                        .grantType(OAuth2GrantType.REFRESH_TOKEN)
                        .scopes(grantedScopes)
                        .familyId(existingRt.getFamilyId())
                        .issuedAt(now)
                        .expiresAt(newAccessExpiresAt)
                        .build();

                rawNewRefreshToken = OAuth2TokenGenerator.generateToken();
                String newRefreshHash = OAuth2TokenGenerator.hashToken(rawNewRefreshToken);
                newRefreshTokenRecord = OAuth2RefreshToken.builder()
                        .tokenHash(newRefreshHash)
                        .familyId(existingRt.getFamilyId())
                        .clientId(client.getClientId())
                        .subjectId(existingRt.getSubjectId())
                        .tenantId(existingRt.getTenantId())
                        .scopes(grantedScopes)
                        .authTime(existingRt.getAuthTime())
                        .issuedAt(now)
                        .expiresAt(newRefreshExpiresAt)
                        .rotated(false)
                        .build();
            }
        }

        OAuth2RefreshRotateResult rotateResult = tokenStore.rotateRefreshToken(
                oldRtHash,
                client.getClientId(),
                newAccessTokenRecord,
                accessTtl,
                newRefreshTokenRecord,
                effectiveRefreshTtl,
                now
        );

        switch (rotateResult.status()) {
            case REUSE_DETECTED, FAMILY_REVOKED -> {
                if (eventPublisher != null) {
                    eventPublisher.publishEvent(new OAuth2TokenReuseDetectedEvent(
                            this,
                            rotateResult.reusedClientId() != null ? rotateResult.reusedClientId() : client.getClientId(),
                            rotateResult.reusedSubjectId(),
                            rotateResult.reusedTenantId(),
                            rotateResult.reusedFamilyId(),
                            "refresh_token",
                            now
                    ));
                }
                throw OAuth2ProtocolException.invalidRefreshToken(
                        "检测到刷新令牌已被轮换或吊销重用，关联令牌家族已全量自毁吊销");
            }
            case FAMILY_EXPIRED -> throw OAuth2ProtocolException.invalidRefreshToken(
                    "刷新令牌家族已到达绝对最长生命周期上限，请重新授权登录");
            case CLIENT_MISMATCH -> throw OAuth2ProtocolException.invalidRefreshToken(
                    "刷新令牌所属客户端与当前认证身份不匹配");
            case NOT_FOUND_OR_EXPIRED -> throw OAuth2ProtocolException.invalidRefreshToken(
                    "刷新令牌无效或已过期");
            case ROTATED -> {
                // 正常原子轮换，继续后续 id_token 重签与事件发布
            }
        }

        OAuth2RefreshToken consumedRt = rotateResult.previousRefreshToken();
        if (consumedRt == null || rawNewAccessToken == null || rawNewRefreshToken == null) {
            throw OAuth2ProtocolException.invalidRefreshToken("刷新令牌状态已变更或并发失效，请重试或重新授权");
        }

        String idToken = null;
        if (grantedScopes.contains("openid")) {
            String effectiveIssuer = resolveIssuer(fallbackBaseUri);
            Duration idTokenTtl = client.getIdTokenTtl() != null
                    ? client.getIdTokenTtl() : properties.getToken().getIdTokenTtl();
            Instant idTokenExpiresAt = now.plus(idTokenTtl);
            OAuth2UserClaims embeddedUserClaims = null;
            if (properties.isIncludeUserClaimsInIdToken()) {
                embeddedUserClaims = userClaimsProvider.loadUserClaims(
                        consumedRt.getSubjectId(), consumedRt.getTenantId(), grantedScopes, client.getClientId());
            }
            // 按 OIDC Core §12.2：刷新重签 id_token 沿用原始 auth_time，且不得包含旧 nonce
            idToken = OAuth2IdTokenBuilder.buildAndSign(
                    effectiveIssuer,
                    consumedRt.getSubjectId(),
                    client.getClientId(),
                    grantedScopes,
                    rawNewAccessToken,
                    null,
                    consumedRt.getAuthTime(),
                    now,
                    idTokenExpiresAt,
                    embeddedUserClaims,
                    properties,
                    jwsSigner
            );
        }

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2TokenRefreshedEvent(
                    this,
                    client.getClientId(),
                    consumedRt.getSubjectId(),
                    consumedRt.getTenantId(),
                    consumedRt.getFamilyId(),
                    grantedScopes,
                    now,
                    newAccessExpiresAt,
                    newRefreshExpiresAt
            ));
        }

        return OAuth2TokenResponse.builder()
                .accessToken(rawNewAccessToken)
                .tokenType("Bearer")
                .expiresIn(accessTtl.getSeconds())
                .refreshToken(rawNewRefreshToken)
                .scope(OAuth2ScopeUtil.formatScopes(grantedScopes))
                .idToken(idToken)
                .build();
    }

    /**
     * 执行 RFC 7009 标准令牌吊销（严格跨客户端归属隔离，任意有效/无效/他方令牌均幂等正常返回）
     * 吊销 {@code refresh_token} 时自动级联吊销关联 {@code OAuth2TokenFamily} 下全部活跃访问令牌
     *
     * @param authentication 已通过认证的客户端上下文
     * @param rawToken       待吊销原始令牌（AT 或 RT）
     * @param tokenTypeHint  可选类型提示（access_token 或 refresh_token）
     */
    public void revokeToken(OAuth2ClientAuthentication authentication,
                            String rawToken,
                            String tokenTypeHint) {
        if (authentication == null) {
            throw OAuth2ProtocolException.invalidClient("客户端认证上下文不能为空");
        }
        if (rawToken == null || rawToken.isBlank()) {
            throw OAuth2ProtocolException.invalidRequest("缺少必填参数 token");
        }

        OAuth2Client client = authentication.client();
        String tokenHash = OAuth2TokenGenerator.hashToken(rawToken.trim());
        Instant now = clock.instant();
        String normalizedHint = (tokenTypeHint != null && !tokenTypeHint.isBlank())
                ? tokenTypeHint.trim().toLowerCase() : null;

        boolean preferRefreshFirst = "refresh_token".equals(normalizedHint);
        if (preferRefreshFirst) {
            if (tryRevokeRefreshToken(client, tokenHash, now)) {
                return;
            }
            tryRevokeAccessToken(client, tokenHash, now);
        } else {
            if (tryRevokeAccessToken(client, tokenHash, now)) {
                return;
            }
            tryRevokeRefreshToken(client, tokenHash, now);
        }
    }

    /**
     * 执行 OIDC RP-Initiated Logout 登出编排（验签 {@code id_token_hint}、校验 {@code post_logout_redirect_uri}、
     * 按策略吊销客户端或全局令牌家族并联动注销当前宿主主会话）
     *
     * @param httpRequest           当前 HTTP 请求（可为 null）
     * @param idTokenHint           可选 OIDC id_token_hint（兼容已过期签名验证）
     * @param clientIdParam         可选客户端标识参数（与 id_token_hint 同时存在时必须一致）
     * @param postLogoutRedirectUri 可选登出回跳回调地址
     * @param state                 可选透传回客户端的 state 参数
     * @param fallbackBaseUri       未静态配置 {@code issuer} 时的基础 URL 回退值
     * @return 登出编排结果
     */
    public OAuth2LogoutResult handleLogout(HttpServletRequest httpRequest,
                                           String idTokenHint,
                                           String clientIdParam,
                                           String postLogoutRedirectUri,
                                           String state,
                                           String fallbackBaseUri) {
        String normalizedClientIdParam = (clientIdParam != null && !clientIdParam.isBlank())
                ? clientIdParam.trim() : null;
        String normalizedPostLogoutUri = (postLogoutRedirectUri != null && !postLogoutRedirectUri.isBlank())
                ? postLogoutRedirectUri.trim() : null;
        String safeState = (state != null && !state.isEmpty()) ? state : null;

        OAuth2IdTokenVerifier.VerifiedIdTokenHint verifiedHint = null;
        if (idTokenHint != null && !idTokenHint.isBlank()) {
            String expectedIssuer = resolveOptionalIssuer(fallbackBaseUri);
            verifiedHint = OAuth2IdTokenVerifier.verifyIdTokenHint(
                    idTokenHint,
                    expectedIssuer,
                    normalizedClientIdParam,
                    jwkSetProvider,
                    properties.getLogout().getTenantClaimName()
            );
        }

        String targetClientId = verifiedHint != null ? verifiedHint.clientId() : normalizedClientIdParam;
        OAuth2Client targetClient = null;
        if (targetClientId != null) {
            targetClient = clientLoader.loadByClientId(targetClientId, TenantContextHolder.getTenantId());
            if (targetClient == null) {
                throw OAuth2ProtocolException.invalidClientBadRequest("登出目标客户端不存在: " + targetClientId);
            }
        }

        if (normalizedPostLogoutUri != null) {
            if (targetClient == null) {
                throw OAuth2ProtocolException.invalidRedirectUri(
                        "携带 post_logout_redirect_uri 时必须提供合法的 id_token_hint 或 client_id");
            }
            Set<String> allowedLogoutUris = targetClient.getPostLogoutRedirectUris();
            if (allowedLogoutUris == null || !allowedLogoutUris.contains(normalizedPostLogoutUri)) {
                throw OAuth2ProtocolException.invalidRedirectUri(
                        "post_logout_redirect_uri 未在客户端注册列表中精确匹配");
            }
            OAuth2RedirectUriValidator.validateUriSecurity(normalizedPostLogoutUri, properties);
        }

        OAuth2AuthenticatedSubject currentSubject = subjectResolver.resolveCurrentSubject(httpRequest);
        String currentSubjectId = currentSubject != null ? normalizeNonBlank(currentSubject.getSubjectId()) : null;
        String effectiveSubjectId = verifiedHint != null ? verifiedHint.subjectId() : currentSubjectId;
        String effectiveTenantId = resolveLogoutTenantId(verifiedHint, currentSubject, currentSubjectId, targetClient);

        OAuth2LogoutRevocationScope revocationScope = properties.getLogout().getRevocationScope();
        Instant now = clock.instant();
        int revokedFamilyCount = 0;
        if (effectiveSubjectId != null && !effectiveSubjectId.isBlank()) {
            if (revocationScope == OAuth2LogoutRevocationScope.ALL_CLIENTS) {
                revokedFamilyCount = tokenStore.revokeTokenFamiliesBySubject(
                        effectiveSubjectId, effectiveTenantId, null, now);
            } else if (targetClientId != null) {
                revokedFamilyCount = tokenStore.revokeTokenFamiliesBySubject(
                        effectiveSubjectId, effectiveTenantId, targetClientId, now);
            }
        }

        boolean primarySessionLoggedOut = false;
        if (properties.getLogout().isLogoutPrimarySession()) {
            subjectResolver.logoutCurrentSession(httpRequest);
            primarySessionLoggedOut = true;
        }

        String finalRedirectUri = null;
        OAuth2LogoutResult.Status status = OAuth2LogoutResult.Status.COMPLETED;
        if (normalizedPostLogoutUri != null) {
            finalRedirectUri = safeState != null
                    ? OAuth2RedirectUriValidator.appendQueryParams(normalizedPostLogoutUri, Map.of("state", safeState))
                    : normalizedPostLogoutUri;
            status = OAuth2LogoutResult.Status.REDIRECT;
        } else {
            String defaultPostLogout = properties.getLogout().getDefaultPostLogoutRedirectUri();
            if (defaultPostLogout != null && !defaultPostLogout.isBlank()) {
                finalRedirectUri = defaultPostLogout.trim();
                status = OAuth2LogoutResult.Status.REDIRECT;
            }
        }

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2LogoutEvent(
                    this,
                    targetClientId,
                    effectiveSubjectId,
                    effectiveTenantId,
                    revocationScope,
                    revokedFamilyCount,
                    primarySessionLoggedOut,
                    finalRedirectUri,
                    now
            ));
        }

        return OAuth2LogoutResult.builder()
                .status(status)
                .redirectUri(finalRedirectUri)
                .clientId(targetClientId)
                .subjectId(effectiveSubjectId)
                .tenantId(effectiveTenantId)
                .revokedFamilyCount(revokedFamilyCount)
                .primarySessionLoggedOut(primarySessionLoggedOut)
                .build();
    }

    /**
     * 依据 Bearer 访问令牌执行 OIDC UserInfo 声明查询与引擎级 Scope 白名单裁剪
     *
     * @param rawAccessToken 原始 Bearer 访问令牌
     * @return 经过 Scope 白名单裁剪且强制携带权威 {@code sub} 的只读声明字典
     */
    public Map<String, Object> getUserInfo(String rawAccessToken) {
        OAuth2AccessToken accessToken = requireValidAccessToken(rawAccessToken);
        if (accessToken.getGrantType() == OAuth2GrantType.CLIENT_CREDENTIALS
                || accessToken.getSubjectId() == null || accessToken.getSubjectId().isBlank()) {
            throw OAuth2ProtocolException.insufficientScope(
                    "client_credentials 凭证令牌不包含用户主体，禁止访问 UserInfo 端点");
        }

        OAuth2UserClaims userClaims = userClaimsProvider.loadUserClaims(
                accessToken.getSubjectId(),
                accessToken.getTenantId(),
                accessToken.getScopes(),
                accessToken.getClientId()
        );
        return OAuth2ClaimsFilter.filterUserInfoClaims(
                accessToken.getSubjectId(),
                userClaims,
                accessToken.getScopes(),
                properties
        );
    }

    /**
     * 执行 {@code client_credentials} 客户端凭证授权并签发不透明 {@link OAuth2AccessToken}
     * 严禁签发 {@code refresh_token} 与 {@code id_token}
     *
     * @param authentication 已通过认证的机密客户端上下文
     * @param requestedScope 请求的空格分隔 scope（可为空）
     * @param tenantId       可选显式租户标识（为空时回退客户端或当前租户上下文）
     * @return RFC 6749 标准令牌响应
     */
    public OAuth2TokenResponse issueClientCredentialsToken(OAuth2ClientAuthentication authentication,
                                                            String requestedScope,
                                                            String tenantId) {
        if (authentication == null) {
            throw OAuth2ProtocolException.invalidClient("客户端认证上下文不能为空");
        }
        OAuth2Client client = authentication.client();
        if (client.isPublicClient() || !client.supportsGrantType(OAuth2GrantType.CLIENT_CREDENTIALS)) {
            throw OAuth2ProtocolException.unauthorizedClient(
                    "客户端 [" + client.getClientId() + "] 未授权使用 client_credentials 模式");
        }

        Set<String> grantedScopes = resolveGrantedScopes(client, requestedScope);
        String effectiveTenantId = resolveEffectiveTenantId(tenantId, client);
        Duration accessTtl = client.getAccessTokenTtl() != null
                ? client.getAccessTokenTtl() : properties.getToken().getAccessTokenTtl();

        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(accessTtl);
        String rawAccessToken = OAuth2TokenGenerator.generateToken();
        String tokenHash = OAuth2TokenGenerator.hashToken(rawAccessToken);

        OAuth2AccessToken tokenRecord = OAuth2AccessToken.builder()
                .tokenHash(tokenHash)
                .clientId(client.getClientId())
                .subjectId(null)
                .tenantId(effectiveTenantId)
                .grantType(OAuth2GrantType.CLIENT_CREDENTIALS)
                .scopes(grantedScopes)
                .familyId(null)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .build();
        tokenStore.saveAccessToken(tokenRecord, accessTtl);

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2TokenIssuedEvent(
                    this,
                    client.getClientId(),
                    null,
                    effectiveTenantId,
                    OAuth2GrantType.CLIENT_CREDENTIALS,
                    grantedScopes,
                    null,
                    issuedAt,
                    expiresAt
            ));
        }

        return OAuth2TokenResponse.builder()
                .accessToken(rawAccessToken)
                .tokenType("Bearer")
                .expiresIn(accessTtl.getSeconds())
                .scope(OAuth2ScopeUtil.formatScopes(grantedScopes))
                .build();
    }

    /**
     * 在进程内无异常探测校验原始不透明访问令牌是否有效
     *
     * @param rawAccessToken 原始 Bearer 访问令牌
     * @return 有效令牌记录；令牌为空、不存在、已过期或所属家族已吊销时返回 {@code null}
     */
    public OAuth2AccessToken validateAccessToken(String rawAccessToken) {
        if (rawAccessToken == null || rawAccessToken.isBlank()) {
            return null;
        }
        String tokenHash = OAuth2TokenGenerator.hashToken(rawAccessToken.trim());
        OAuth2AccessToken token = tokenStore.findAccessTokenByHash(tokenHash);
        if (token == null) {
            return null;
        }
        if (token.isExpired(clock.instant())) {
            tokenStore.deleteAccessTokenByHash(tokenHash);
            return null;
        }
        return token;
    }

    /**
     * 强制校验原始不透明访问令牌，无效或过期时抛出 RFC 6750 401 {@link OAuth2ProtocolException}
     *
     * @param rawAccessToken 原始 Bearer 访问令牌
     * @return 有效令牌记录
     */
    public OAuth2AccessToken requireValidAccessToken(String rawAccessToken) {
        OAuth2AccessToken token = validateAccessToken(rawAccessToken);
        if (token == null) {
            throw OAuth2ProtocolException.invalidAccessToken("访问令牌无效或已过期");
        }
        return token;
    }

    /**
     * 委托当前 {@link OAuth2JwsSigner} 签发标准 Compact JWS
     *
     * @param header 附加头部参数（可为空）
     * @param claims JWT Claims 字典
     * @return 三段式 Compact JWS
     */
    public String signJwt(Map<String, Object> header, Map<String, Object> claims) {
        return jwsSigner.sign(header, claims);
    }

    /**
     * 获取客户端加载器引用
     *
     * @return {@link OAuth2ClientLoader}
     */
    public OAuth2ClientLoader getClientLoader() {
        return clientLoader;
    }

    private OAuth2AuthorizeResult createPendingAuthorizationRequest(OAuth2Client client,
                                                                  String validatedRedirectUri,
                                                                  Set<String> requestedScopes,
                                                                  String state,
                                                                  String nonce,
                                                                  String codeChallenge,
                                                                  String codeChallengeMethod,
                                                                  Set<String> prompts,
                                                                  Long maxAge,
                                                                  String boundSubjectId,
                                                                  String previousSubjectId,
                                                                  Instant previousAuthenticatedAt,
                                                                  boolean freshAuthRequired,
                                                                  String tenantId,
                                                                  OAuth2AuthorizeResult.Status targetStatus,
                                                                  String targetPageUrl,
                                                                  Instant now) {
        Duration requestTtl = properties.getToken().getAuthorizationRequestTtl();
        String rawAuthReqId = OAuth2TokenGenerator.generateToken();
        String requestHash = OAuth2TokenGenerator.hashToken(rawAuthReqId);

        OAuth2AuthorizationRequest authReq = OAuth2AuthorizationRequest.builder()
                .requestHash(requestHash)
                .clientId(client.getClientId())
                .redirectUri(validatedRedirectUri)
                .responseType("code")
                .requestedScopes(requestedScopes)
                .state(state)
                .nonce(nonce)
                .codeChallenge(codeChallenge)
                .codeChallengeMethod(codeChallengeMethod)
                .prompts(prompts)
                .maxAge(maxAge)
                .subjectId(boundSubjectId)
                .previousSubjectId(previousSubjectId)
                .previousAuthenticatedAt(previousAuthenticatedAt)
                .freshAuthRequired(freshAuthRequired)
                .tenantId(tenantId)
                .createdAt(now)
                .expiresAt(now.plus(requestTtl))
                .build();
        tokenStore.saveAuthorizationRequest(authReq, requestTtl);

        String redirectLocation = null;
        if (targetPageUrl != null && !targetPageUrl.isBlank()) {
            redirectLocation = OAuth2RedirectUriValidator.appendQueryParams(
                    targetPageUrl.trim(), Map.of("auth_req_id", rawAuthReqId));
        }

        return OAuth2AuthorizeResult.builder()
                .status(targetStatus)
                .redirectUri(redirectLocation)
                .authReqId(rawAuthReqId)
                .clientId(client.getClientId())
                .state(state)
                .requestedScopes(requestedScopes)
                .build();
    }

    private OAuth2AuthorizeResult issueAuthorizationCodeResult(OAuth2Client client,
                                                               String validatedRedirectUri,
                                                               String subjectId,
                                                               String tenantId,
                                                               Set<String> grantedScopes,
                                                               String state,
                                                               String nonce,
                                                               String codeChallenge,
                                                               String codeChallengeMethod,
                                                               Instant authTime,
                                                               Instant now) {
        Duration codeTtl = properties.getToken().getAuthorizationCodeTtl();
        String rawCode = OAuth2TokenGenerator.generateToken();
        String codeHash = OAuth2TokenGenerator.hashToken(rawCode);
        String familyId = OAuth2TokenGenerator.generateToken();

        OAuth2AuthorizationCode codeRecord = OAuth2AuthorizationCode.builder()
                .codeHash(codeHash)
                .familyId(familyId)
                .clientId(client.getClientId())
                .redirectUri(validatedRedirectUri)
                .subjectId(subjectId)
                .tenantId(tenantId)
                .scopes(grantedScopes)
                .codeChallenge(codeChallenge)
                .codeChallengeMethod(codeChallengeMethod)
                .nonce(nonce)
                .authTime(authTime)
                .issuedAt(now)
                .expiresAt(now.plus(codeTtl))
                .build();
        tokenStore.saveAuthorizationCode(codeRecord, codeTtl);

        Map<String, String> callbackParams = new LinkedHashMap<>();
        callbackParams.put("code", rawCode);
        if (state != null && !state.isEmpty()) {
            callbackParams.put("state", state);
        }
        String finalRedirectUri = OAuth2RedirectUriValidator.appendQueryParams(validatedRedirectUri, callbackParams);

        return OAuth2AuthorizeResult.builder()
                .status(OAuth2AuthorizeResult.Status.AUTHORIZATION_CODE_ISSUED)
                .redirectUri(finalRedirectUri)
                .code(rawCode)
                .clientId(client.getClientId())
                .state(state)
                .requestedScopes(grantedScopes)
                .approvedScopes(grantedScopes)
                .build();
    }

    private OAuth2AuthorizationRequest peekPendingRequest(String authReqId) {
        if (authReqId == null || authReqId.isBlank()) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("auth_req_id 不能为空");
        }
        String requestHash = OAuth2TokenGenerator.hashToken(authReqId.trim());
        OAuth2AuthorizationRequest request = tokenStore.findAuthorizationRequestByHash(requestHash);
        if (request == null || request.isExpired(clock.instant())) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("待决授权请求 auth_req_id 不存在或已过期");
        }
        return request;
    }

    private OAuth2AuthorizationRequest consumePendingRequest(String authReqId) {
        if (authReqId == null || authReqId.isBlank()) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("auth_req_id 不能为空");
        }
        String requestHash = OAuth2TokenGenerator.hashToken(authReqId.trim());
        OAuth2AuthorizationRequest request = tokenStore.consumeAuthorizationRequestByHash(requestHash);
        if (request == null || request.isExpired(clock.instant())) {
            throw OAuth2ProtocolException.authorizationRequestInvalid("待决授权请求 auth_req_id 不存在、已消费或已过期");
        }
        return request;
    }

    private boolean hasSufficientConsent(String subjectId,
                                         String tenantId,
                                         String clientId,
                                         Set<String> requiredScopes,
                                         Instant now) {
        OAuth2ConsentRecord existing = consentStore.findConsent(subjectId, tenantId, clientId);
        return existing != null && existing.coversAll(requiredScopes, now);
    }

    private static Set<String> validateAndResolveApprovedScopes(Set<String> requestedScopes,
                                                                Collection<String> approvedScopes) {
        if (approvedScopes == null) {
            return requestedScopes;
        }
        Set<String> resolved = new LinkedHashSet<>();
        for (String item : approvedScopes) {
            if (item == null || item.isBlank()) {
                continue;
            }
            String trimmed = item.trim();
            if (!requestedScopes.contains(trimmed)) {
                throw OAuth2ProtocolException.invalidScope("批准的 scope 不允许超出原授权请求范围: " + trimmed);
            }
            resolved.add(trimmed);
        }
        if (!requestedScopes.isEmpty() && resolved.isEmpty()) {
            throw OAuth2ProtocolException.invalidScope("至少需要批准一个 Scope，若全部拒绝请调用 denyAuthorization");
        }
        if (requestedScopes.contains("openid") && !resolved.contains("openid")) {
            throw OAuth2ProtocolException.invalidScope("包含 openid 的授权请求严禁在同意阶段剔除 openid");
        }
        return Collections.unmodifiableSet(resolved);
    }

    private static Set<String> parsePrompts(String rawPrompt, String validatedRedirectUri, String safeState) {
        if (rawPrompt == null || rawPrompt.isBlank()) {
            return Collections.emptySet();
        }
        String[] parts = rawPrompt.trim().split("\\s+");
        Set<String> prompts = new LinkedHashSet<>(parts.length);
        for (String part : parts) {
            if (!part.isEmpty()) {
                if (!SUPPORTED_PROMPTS.contains(part)) {
                    throw OAuth2ProtocolException.invalidRequest("不支持的 OIDC prompt 值: " + part)
                            .withRedirect(validatedRedirectUri, safeState);
                }
                prompts.add(part);
            }
        }
        if (prompts.contains("none") && prompts.size() > 1) {
            throw OAuth2ProtocolException.invalidRequest("OIDC prompt=none 严禁与其他交互指令同时使用")
                    .withRedirect(validatedRedirectUri, safeState);
        }
        return Collections.unmodifiableSet(prompts);
    }

    private static Long parseMaxAge(String maxAgeParam, String validatedRedirectUri, String safeState) {
        if (maxAgeParam == null || maxAgeParam.isBlank()) {
            return null;
        }
        try {
            long value = Long.parseLong(maxAgeParam.trim());
            if (value < 0) {
                throw OAuth2ProtocolException.invalidRequest("OIDC max_age 不能为负数")
                        .withRedirect(validatedRedirectUri, safeState);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw OAuth2ProtocolException.invalidRequest("OIDC max_age 必须为合法的非负整数秒数")
                    .withRedirect(validatedRedirectUri, safeState);
        }
    }

    private static boolean isMaxAgeExpired(Instant authTime, Long maxAge, Instant now) {
        if (maxAge == null) {
            return false;
        }
        if (maxAge == 0L || authTime == null) {
            return true;
        }
        return now.isAfter(authTime.plusSeconds(maxAge));
    }

    private List<String> mergeDiscoveryScopes() {
        Map<String, List<String>> custom = properties.getCustomScopeClaims();
        if (custom == null || custom.isEmpty()) {
            return SUPPORTED_SCOPES;
        }
        Set<String> merged = new LinkedHashSet<>(SUPPORTED_SCOPES);
        for (String key : custom.keySet()) {
            if (key != null && !key.isBlank()) {
                merged.add(key.trim());
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(merged));
    }

    private List<String> mergeDiscoveryClaims() {
        Map<String, List<String>> custom = properties.getCustomScopeClaims();
        if (custom == null || custom.isEmpty()) {
            return SUPPORTED_CLAIMS;
        }
        Set<String> merged = new LinkedHashSet<>(SUPPORTED_CLAIMS);
        for (List<String> claimList : custom.values()) {
            if (claimList != null) {
                for (String claim : claimList) {
                    if (claim != null && !claim.isBlank()) {
                        merged.add(claim.trim());
                    }
                }
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(merged));
    }

    private boolean tryRevokeAccessToken(OAuth2Client client, String tokenHash, Instant now) {
        OAuth2AccessToken token = tokenStore.findAccessTokenByHash(tokenHash);
        if (token == null) {
            return false;
        }
        // RFC 7009 跨客户端隔离：提交他方客户端令牌时静默忽略，返回 true 终止探测但不执行吊销
        if (!client.getClientId().equals(token.getClientId())) {
            return true;
        }
        tokenStore.deleteAccessTokenByHash(tokenHash);
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2TokenRevokedEvent(
                    this,
                    token.getClientId(),
                    token.getSubjectId(),
                    token.getTenantId(),
                    token.getFamilyId(),
                    "access_token",
                    now
            ));
        }
        return true;
    }

    private boolean tryRevokeRefreshToken(OAuth2Client client, String tokenHash, Instant now) {
        OAuth2RefreshToken token = tokenStore.findRefreshTokenByHash(tokenHash);
        if (token == null) {
            return false;
        }
        if (!client.getClientId().equals(token.getClientId())) {
            return true;
        }
        tokenStore.revokeTokenFamily(token.getFamilyId(), now);
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2TokenRevokedEvent(
                    this,
                    token.getClientId(),
                    token.getSubjectId(),
                    token.getTenantId(),
                    token.getFamilyId(),
                    "refresh_token",
                    now
            ));
        }
        return true;
    }

    private static Set<String> resolveNarrowedRefreshScopes(Set<String> originalScopes, Set<String> requestedScopes) {
        if (requestedScopes == null || requestedScopes.isEmpty()) {
            return originalScopes;
        }
        Set<String> narrowed = new LinkedHashSet<>(requestedScopes.size());
        for (String scope : requestedScopes) {
            if (!originalScopes.contains(scope)) {
                throw OAuth2ProtocolException.invalidScope(
                        "刷新令牌请求的 scope 超出原授权许可范围: " + scope);
            }
            narrowed.add(scope);
        }
        return Collections.unmodifiableSet(narrowed);
    }

    private String resolveOptionalIssuer(String fallbackBaseUri) {
        String configured = properties.getIssuer();
        if (configured != null && !configured.isBlank()) {
            return stripTrailingSlash(configured.trim());
        }
        if (fallbackBaseUri != null && !fallbackBaseUri.isBlank()) {
            return stripTrailingSlash(fallbackBaseUri.trim());
        }
        return null;
    }

    private String resolveIssuer(String fallbackBaseUri) {
        String configured = properties.getIssuer();
        if (configured != null && !configured.isBlank()) {
            return stripTrailingSlash(configured.trim());
        }
        if (fallbackBaseUri != null && !fallbackBaseUri.isBlank()) {
            return stripTrailingSlash(fallbackBaseUri.trim());
        }
        throw new IllegalStateException("未配置 ateng.boot.oauth2.server.issuer 且当前调用缺少请求上下文基础 URL");
    }

    private static Set<String> resolveGrantedScopes(OAuth2Client client, String requestedScope) {
        Set<String> allowed = client.getAllowedScopes();
        Set<String> parsed = OAuth2ScopeUtil.parseScopes(requestedScope);
        if (parsed.isEmpty()) {
            return allowed;
        }
        Set<String> granted = new LinkedHashSet<>(parsed.size());
        for (String scope : parsed) {
            if (!allowed.contains(scope)) {
                throw OAuth2ProtocolException.invalidScope("请求的 scope 超出客户端允许范围: " + scope);
            }
            granted.add(scope);
        }
        return Collections.unmodifiableSet(granted);
    }

    private static String resolveLogoutTenantId(OAuth2IdTokenVerifier.VerifiedIdTokenHint verifiedHint,
                                                OAuth2AuthenticatedSubject currentSubject,
                                                String currentSubjectId,
                                                OAuth2Client targetClient) {
        if (verifiedHint != null) {
            // 与 verifiedHint.subjectId 保持同源原子配对，避免切租户或同浏览器换号导致双源混拼
            String hintTenantId = normalizeNonBlank(verifiedHint.tenantId());
            if (hintTenantId != null) {
                return hintTenantId;
            }
            if (currentSubjectId != null && verifiedHint.subjectId().equals(currentSubjectId)) {
                String sessionTenantId = normalizeNonBlank(currentSubject.getTenantId());
                if (sessionTenantId != null) {
                    return sessionTenantId;
                }
            }
        } else if (currentSubject != null) {
            String sessionTenantId = normalizeNonBlank(currentSubject.getTenantId());
            if (sessionTenantId != null) {
                return sessionTenantId;
            }
        }
        String clientTenantId = targetClient != null ? normalizeNonBlank(targetClient.getTenantId()) : null;
        if (clientTenantId != null) {
            return clientTenantId;
        }
        return normalizeNonBlank(TenantContextHolder.getTenantId());
    }

    private static String normalizeNonBlank(String value) {
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }

    private static String resolveAuthorizeTenantId(OAuth2AuthenticatedSubject subject, OAuth2Client client) {
        if (subject != null && subject.getTenantId() != null && !subject.getTenantId().isBlank()) {
            return subject.getTenantId().trim();
        }
        if (client != null && client.getTenantId() != null && !client.getTenantId().isBlank()) {
            return client.getTenantId().trim();
        }
        String ctxTenant = TenantContextHolder.getTenantId();
        return (ctxTenant != null && !ctxTenant.isBlank()) ? ctxTenant.trim() : null;
    }

    private static String resolveEffectiveTenantId(String explicitTenantId, OAuth2Client client) {
        if (explicitTenantId != null && !explicitTenantId.isBlank()) {
            return explicitTenantId.trim();
        }
        if (client.getTenantId() != null && !client.getTenantId().isBlank()) {
            return client.getTenantId().trim();
        }
        String ctxTenant = TenantContextHolder.getTenantId();
        return (ctxTenant != null && !ctxTenant.isBlank()) ? ctxTenant.trim() : null;
    }

    private static OAuth2SubjectResolver defaultSubjectResolver() {
        return request -> {
            String userId = UserContextHolder.getUserId();
            if (userId == null || userId.isBlank()) {
                return null;
            }
            return OAuth2AuthenticatedSubject.builder()
                    .subjectId(userId)
                    .tenantId(TenantContextHolder.getTenantId())
                    .build();
        };
    }

    private static OAuth2UserClaimsProvider defaultUserClaimsProvider() {
        return (subjectId, tenantId, grantedScopes, clientId) ->
                OAuth2UserClaims.builder().subjectId(subjectId).build();
    }

    private static String stripTrailingSlash(String uri) {
        String result = uri;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String joinUrl(String base, String path) {
        String normalizedPath = (path != null && path.startsWith("/")) ? path : ("/" + (path != null ? path : ""));
        return base + normalizedPath;
    }
}
