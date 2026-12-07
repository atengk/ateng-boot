package io.github.atengk.boot.sample.social.service;

import io.github.atengk.boot.social.config.SocialAppConfig;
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

import java.util.List;

/**
 * 社交登录业务场景门面服务样例
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SampleSocialScenarioService {

    private final SocialAuthTemplate socialAuthTemplate;

    public String generateWebAuthorizeUrl(String appKey, String redirectUrl, String tenantId) {
        log.info("业务场景编排：生成第三方授权跳转地址, appKey={}, tenantId={}, redirectUrl={}", appKey, tenantId, redirectUrl);
        StateContext context = StateContext.builder()
                .redirectUrl(redirectUrl)
                .tenantId(tenantId)
                .build();
        return socialAuthTemplate.getAuthorizeUrl(appKey, context);
    }

    public SocialExchangeResult exchangeUser(String appKey, SocialCallback callback) {
        log.info("业务场景编排：执行纯协议换码, appKey={}", appKey);
        return socialAuthTemplate.exchangeUser(appKey, callback);
    }

    public SocialAuthResult completeWebLogin(String appKey, SocialCallback callback) {
        log.info("业务场景编排：执行 Web OAuth2 回调换码登录, appKey={}", appKey);
        SocialLoginOptions options = SocialLoginOptions.builder()
                .deviceType("PC")
                .loginType("USER")
                .build();
        return socialAuthTemplate.login(appKey, callback, options);
    }

    public SocialAuthResult completeWebLogin(String appKey, String code, String state) {
        SocialCallback callback = SocialCallback.builder()
                .code(code)
                .state(state)
                .build();
        return completeWebLogin(appKey, callback);
    }

    public SocialAuthResult directLogin(String appKey, String code, String deviceType) {
        log.info("业务场景编排：执行移动端直传凭证登录, appKey={}, deviceType={}", appKey, deviceType);
        SocialLoginOptions options = SocialLoginOptions.builder()
                .deviceType(deviceType != null ? deviceType : "MINI_PROGRAM")
                .loginType("USER")
                .build();
        return socialAuthTemplate.directLogin(appKey, code, options);
    }

    public SocialAuthResult bindUser(String appKey, String bindTicket, String userId, String deviceType) {
        log.info("业务场景编排：执行社交账号两阶段绑定, appKey={}, userId={}, deviceType={}", appKey, userId, deviceType);
        SocialLoginOptions options = SocialLoginOptions.builder()
                .deviceType(deviceType != null ? deviceType : "PC")
                .loginType("USER")
                .build();
        return socialAuthTemplate.bind(appKey, bindTicket, userId, options);
    }

    public SocialUser bindDirect(String userId, String appKey, String code) {
        log.info("业务场景编排：执行已登录直接绑定, userId={}, appKey={}", userId, appKey);
        return socialAuthTemplate.bindDirect(userId, appKey, code);
    }

    public SocialUser bindDirect(String userId, String appKey, SocialCallback callback) {
        log.info("业务场景编排：执行已登录 Web 回调直接绑定, userId={}, appKey={}", userId, appKey);
        return socialAuthTemplate.bindDirect(userId, appKey, callback);
    }

    public void unbindUser(String userId, String appKey) {
        log.info("业务场景编排：执行社交账号解绑与孤儿防卫前置探测, userId={}, appKey={}", userId, appKey);
        socialAuthTemplate.unbind(userId, appKey);
    }

    public SocialToken refreshToken(String appKey, String refreshToken) {
        log.info("业务场景编排：刷新第三方平台访问令牌, appKey={}", appKey);
        return socialAuthTemplate.refreshToken(appKey, refreshToken);
    }

    public void revokeToken(String appKey, String accessToken) {
        log.info("业务场景编排：吊销第三方平台访问授权, appKey={}", appKey);
        socialAuthTemplate.revokeToken(appKey, accessToken);
    }

    public List<SocialBoundAccount> listBoundAccounts(String userId) {
        log.info("业务场景编排：查询本地用户已绑定账号列表, userId={}", userId);
        return socialAuthTemplate.listBoundAccounts(userId);
    }

    public SocialAppConfig getAppConfig(String appKey) {
        return socialAuthTemplate.getAppConfig(appKey);
    }
}
