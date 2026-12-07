package io.github.atengk.boot.sample.social.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.social.service.SampleSocialScenarioService;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialDirectLoginRequest;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 社交登录移动端与小程序凭证直传认证 Controller
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Slf4j
@RestController
@RequestMapping("/sample/social/miniapp")
@RequiredArgsConstructor
public class SocialMiniProgramAuthController {

    private final SampleSocialScenarioService scenarioService;
    private final SocialAuthTemplate socialAuthTemplate;

    @PostMapping("/direct-login/{appKey}")
    public Result<SocialAuthResult> directLogin(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectLoginRequest request) {
        return Result.success(scenarioService.directLogin(appKey, request.getCode(), request.getDeviceType()));
    }

    @PostMapping("/auto-signup-login/{appKey}")
    public Result<SocialAuthResult> autoSignUpLogin(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectLoginRequest request) {
        SocialLoginOptions options = SocialLoginOptions.builder()
                .deviceType(request.getDeviceType() != null ? request.getDeviceType() : "MINI_PROGRAM")
                .loginType("USER")
                .build();
        return Result.success(socialAuthTemplate.directLogin(appKey, request.getCode(), options));
    }

    @PostMapping("/snapshot-guard-login")
    public Result<SocialAuthResult> snapshotGuardLogin(
            @Valid @RequestBody SocialDirectLoginRequest request) {
        return Result.success(scenarioService.directLogin("wechat_snapshot_guard_app", request.getCode(), request.getDeviceType()));
    }
}
