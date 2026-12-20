package io.github.atengk.boot.sample.social.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.social.service.SampleSocialScenarioService;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialTokenRefreshRequest;
import io.github.atengk.boot.social.model.SocialTokenRevokeRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 领域二：显式会话直签、四级多 {@code loginType} 治理与令牌生命周期控制器
 *
 * @author Ateng
 * @since 2026-12-07
 */
@RestController
@RequestMapping("/sample/social/login")
@RequiredArgsConstructor
public class SocialOAuthLoginController {

    private final SampleSocialScenarioService scenarioService;

    /**
     * 生成授权跳转 URL 并执行开放重定向白名单拦截校验（非法域名抛出 7008）
     *
     * @param appKey              社交应用标识
     * @param redirectUrl         业务跳转深链地址
     * @param tenantId            可选租户标识
     * @param callbackRedirectUri 按次覆写的协议级绝对回调地址（可选）
     * @return 授权跳转 URL
     */
    @GetMapping("/render/{appKey}")
    public Result<String> renderAuthorizeUrl(
            @PathVariable("appKey") String appKey,
            @RequestParam(value = "redirectUrl", required = false) String redirectUrl,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "callbackRedirectUri", required = false) String callbackRedirectUri) {
        return Result.success(scenarioService.generateAuthorizeUrl(appKey, redirectUrl, tenantId, callbackRedirectUri));
    }

    /**
     * Web 回调编排认证登录（支持四级 loginType 优先级与多端 deviceType 隔离签发）
     *
     * @param appKey     社交应用标识
     * @param callback   平台回调参数
     * @param loginType  可选 Sa-Token 账号体系标识（覆盖应用与全局默认）
     * @param deviceType 可选设备终端标识
     * @return 三态认证结果（LOGGED_IN / AUTHENTICATED / REQUIRE_BIND）
     */
    @RequestMapping(value = "/callback/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<SocialAuthResult> loginCallback(
            @PathVariable("appKey") String appKey,
            SocialCallback callback,
            @RequestParam(value = "loginType", required = false) String loginType,
            @RequestParam(value = "deviceType", required = false) String deviceType) {
        return Result.success(scenarioService.completeOAuthLogin(appKey, callback, loginType, deviceType));
    }

    /**
     * 探测四级优先级生效后的实际 {@code loginType}
     *
     * @param appKey    社交应用标识
     * @param loginType 可选单次请求覆盖值
     * @return 生效的 Sa-Token loginType
     */
    @GetMapping("/effective-login-type/{appKey}")
    public Result<String> resolveEffectiveLoginType(
            @PathVariable("appKey") String appKey,
            @RequestParam(value = "loginType", required = false) String loginType) {
        return Result.success(scenarioService.resolveEffectiveLoginType(appKey, loginType));
    }

    /**
     * 刷新第三方 OAuth2 / OIDC 访问令牌
     *
     * @param appKey  社交应用标识
     * @param request 刷新令牌请求 DTO
     * @return 续期后的强类型令牌模型
     */
    @PostMapping("/refresh-token/{appKey}")
    public Result<SocialToken> refreshToken(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialTokenRefreshRequest request) {
        return Result.success(scenarioService.refreshToken(appKey, request.getRefreshToken()));
    }

    /**
     * 吊销第三方 OAuth2 / OIDC 授权凭据（不支持该能力的平台抛出 7011）
     *
     * @param appKey  社交应用标识
     * @param request 吊销令牌请求 DTO
     * @return 空成功响应
     */
    @PostMapping("/revoke-token/{appKey}")
    public Result<Void> revokeToken(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialTokenRevokeRequest request) {
        scenarioService.revokeToken(appKey, request.getAccessToken());
        return Result.success();
    }
}
