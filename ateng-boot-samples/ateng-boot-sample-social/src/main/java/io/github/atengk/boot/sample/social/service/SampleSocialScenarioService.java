package io.github.atengk.boot.sample.social.service;

import io.github.atengk.boot.sample.social.dto.SocialAppConfigView;
import io.github.atengk.boot.sample.social.dto.TenantAppNetworkUpdateRequest;
import io.github.atengk.boot.sample.social.provider.SampleSocialAppConfigProvider;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.factory.SocialAppFactory;
import io.github.atengk.boot.social.http.SocialProxyConfig;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialBoundAccount;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.Proxy;
import java.time.Duration;
import java.util.List;

/**
 * 社交登录与 OAuth2 / OIDC 业务场景编排服务样例
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SampleSocialScenarioService {

    private final SocialAuthTemplate socialAuthTemplate;
    private final SocialAppFactory socialAppFactory;
    private final SampleSocialAppConfigProvider dynamicConfigProvider;

    public String generateAuthorizeUrl(String appKey, String redirectUrl, String tenantId) {
        return generateAuthorizeUrl(appKey, redirectUrl, tenantId, null);
    }

    public String generateAuthorizeUrl(String appKey,
                                       String redirectUrl,
                                       String tenantId,
                                       String callbackRedirectUri) {
        StateContext context = StateContext.builder()
                .redirectUrl(redirectUrl)
                .tenantId(tenantId)
                .callbackRedirectUri(callbackRedirectUri)
                .build();
        return socialAuthTemplate.getAuthorizeUrl(appKey, context);
    }

    public SocialExchangeResult exchangeUser(String appKey, SocialCallback callback) {
        return socialAuthTemplate.exchangeUser(appKey, callback);
    }

    public SocialExchangeResult directExchangeUser(String appKey, SocialCallback callback) {
        return socialAuthTemplate.directExchangeUser(appKey, callback);
    }

    public SocialAuthResult completeOAuthLogin(String appKey,
                                                 SocialCallback callback,
                                                 String loginType,
                                                 String deviceType) {
        SocialLoginOptions options = SocialLoginOptions.builder()
                .loginType(hasText(loginType) ? loginType.trim() : null)
                .deviceType(hasText(deviceType) ? deviceType.trim() : "PC")
                .build();
        return socialAuthTemplate.login(appKey, callback, options);
    }

    public String resolveEffectiveLoginType(String appKey, String loginType) {
        SocialLoginOptions options = hasText(loginType)
                ? SocialLoginOptions.builder().loginType(loginType.trim()).build()
                : null;
        return socialAuthTemplate.resolveEffectiveLoginType(appKey, options);
    }

    public SocialAuthResult directLogin(String appKey, SocialCallback callback, String loginType, String deviceType) {
        SocialLoginOptions options = SocialLoginOptions.builder()
                .loginType(hasText(loginType) ? loginType.trim() : null)
                .deviceType(hasText(deviceType) ? deviceType.trim() : "MINI_PROGRAM")
                .build();
        return socialAuthTemplate.directLogin(appKey, callback, options);
    }

    public SocialAuthResult bindUser(String appKey,
                                     String bindTicket,
                                     String userId,
                                     String loginType,
                                     String deviceType) {
        SocialLoginOptions options = SocialLoginOptions.builder()
                .loginType(hasText(loginType) ? loginType.trim() : null)
                .deviceType(hasText(deviceType) ? deviceType.trim() : "PC")
                .build();
        return socialAuthTemplate.bind(appKey, bindTicket, userId, options);
    }

    public SocialUser bindDirect(String userId, String appKey, String code) {
        return socialAuthTemplate.bindDirect(userId, appKey, code);
    }

    public SocialUser bindDirect(String userId, String appKey, SocialCallback callback) {
        return socialAuthTemplate.bindDirect(userId, appKey, callback);
    }

    public void unbindUser(String userId, String appKey) {
        socialAuthTemplate.unbind(userId, appKey);
    }

    public SocialToken refreshToken(String appKey, String refreshToken) {
        return socialAuthTemplate.refreshToken(appKey, refreshToken);
    }

    public void revokeToken(String appKey, String accessToken) {
        socialAuthTemplate.revokeToken(appKey, accessToken);
    }

    public List<SocialBoundAccount> listBoundAccounts(String userId) {
        return socialAuthTemplate.listBoundAccounts(userId);
    }

    public List<String> getRegisteredProviders() {
        return socialAuthTemplate.getRegisteredProviderTypes().stream().sorted().toList();
    }

    public SocialAppConfigView getAppConfigView(String appKey) {
        return SocialAppConfigView.from(socialAuthTemplate.getAppConfig(appKey));
    }

    public SocialAppConfigView updateTenantAppNetwork(TenantAppNetworkUpdateRequest request) {
        Duration connectTimeout = request.getConnectTimeoutSeconds() != null
                ? Duration.ofSeconds(request.getConnectTimeoutSeconds()) : null;
        Duration readTimeout = request.getReadTimeoutSeconds() != null
                ? Duration.ofSeconds(request.getReadTimeoutSeconds()) : null;
        SocialProxyConfig proxy = (hasText(request.getProxyHost()) && request.getProxyPort() != null)
                ? SocialProxyConfig.builder()
                        .type(Proxy.Type.HTTP)
                        .host(request.getProxyHost().trim())
                        .port(request.getProxyPort())
                        .build()
                : null;
        SocialAppConfig updated = dynamicConfigProvider.updateNetworkConfig(
                request.getAppKey(), request.getTenantId(), connectTimeout, readTimeout, proxy);
        socialAppFactory.ensureAppClientConfigured(updated.getAppKey(), updated);
        return SocialAppConfigView.from(updated);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
