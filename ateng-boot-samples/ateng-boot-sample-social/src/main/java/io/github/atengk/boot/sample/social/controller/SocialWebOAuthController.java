package io.github.atengk.boot.sample.social.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.social.service.SampleSocialScenarioService;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialTokenRefreshRequest;
import io.github.atengk.boot.social.model.SocialTokenRevokeRequest;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 社交登录 Web OAuth2 认证与令牌生命周期 Controller
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Slf4j
@RestController
@RequestMapping("/sample/social/oauth")
@RequiredArgsConstructor
public class SocialWebOAuthController {

    private final SampleSocialScenarioService scenarioService;
    private final SocialAuthTemplate socialAuthTemplate;

    @GetMapping("/render/{appKey}")
    public Result<String> renderAuthorizeUrl(
            @PathVariable("appKey") String appKey,
            @RequestParam(value = "redirectUrl", required = false) String redirectUrl,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        return Result.success(scenarioService.generateWebAuthorizeUrl(appKey, redirectUrl, tenantId));
    }

    @GetMapping("/render-whitelist")
    public Result<String> renderWithWhitelistCheck(@RequestParam("redirectUrl") String redirectUrl) {
        StateContext context = StateContext.builder().redirectUrl(redirectUrl).build();
        return Result.success(socialAuthTemplate.getAuthorizeUrl("github_app", context));
    }

    @GetMapping("/render-pkce/{appKey}")
    public Result<String> renderPkceAuthorizeUrl(
            @PathVariable("appKey") String appKey,
            @RequestParam(value = "redirectUrl", required = false) String redirectUrl,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        return Result.success(scenarioService.generateWebAuthorizeUrl(appKey, redirectUrl, tenantId));
    }

    @RequestMapping(value = "/exchange/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<SocialExchangeResult> exchangeUser(
            @PathVariable("appKey") String appKey,
            SocialCallback callback) {
        return Result.success(scenarioService.exchangeUser(appKey, callback));
    }

    @RequestMapping(value = "/callback/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<SocialAuthResult> completeWebLogin(
            @PathVariable("appKey") String appKey,
            SocialCallback callback) {
        return Result.success(scenarioService.completeWebLogin(appKey, callback));
    }

    @PostMapping("/refresh-token/{appKey}")
    public Result<SocialToken> refreshToken(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialTokenRefreshRequest request) {
        return Result.success(scenarioService.refreshToken(appKey, request.getRefreshToken()));
    }

    @PostMapping("/revoke-token/{appKey}")
    public Result<Void> revokeToken(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialTokenRevokeRequest request) {
        scenarioService.revokeToken(appKey, request.getAccessToken());
        return Result.success();
    }
}
