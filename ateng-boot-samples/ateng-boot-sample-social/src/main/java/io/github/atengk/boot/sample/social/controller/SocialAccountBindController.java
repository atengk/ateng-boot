package io.github.atengk.boot.sample.social.controller;

import cn.dev33.satoken.stp.StpLogic;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.sample.social.service.SampleSocialScenarioService;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialBindRequest;
import io.github.atengk.boot.social.model.SocialBoundAccount;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialDirectBindRequest;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialUnbindRequest;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 社交账号绑定、跨号抢占防卫与解绑 Controller
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Slf4j
@RestController
@RequestMapping("/sample/social/bind")
@RequiredArgsConstructor
public class SocialAccountBindController {

    private final SampleSocialScenarioService scenarioService;
    private final SocialAuthTemplate socialAuthTemplate;

    @PostMapping("/two-phase-bind/{appKey}")
    public Result<SocialAuthResult> twoPhaseBind(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialBindRequest request) {
        SocialAuthResult result = scenarioService.bindUser(
                appKey, request.getBindTicket(), request.getUserId(), request.getDeviceType());
        return Result.success(result);
    }

    @PostMapping("/direct-bind/{appKey}")
    public Result<SocialUser> directBind(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectBindRequest request) {
        SocialUser socialUser;
        if (request.getState() != null && !request.getState().isBlank()) {
            SocialCallback callback = SocialCallback.builder()
                    .code(request.getCode())
                    .state(request.getState())
                    .build();
            socialUser = scenarioService.bindDirect(request.getUserId(), appKey, callback);
        } else {
            socialUser = scenarioService.bindDirect(request.getUserId(), appKey, request.getCode());
        }
        return Result.success(socialUser);
    }

    @PostMapping("/conflict-check/{appKey}")
    public Result<SocialUser> conflictCheck(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectBindRequest request) {
        SocialUser socialUser = socialAuthTemplate.bindDirect(request.getUserId(), appKey, request.getCode());
        return Result.success(socialUser);
    }

    @PostMapping("/unbind/{appKey}")
    public Result<Void> unbindUser(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialUnbindRequest request) {
        scenarioService.unbindUser(request.getUserId(), appKey);
        return Result.success();
    }

    @GetMapping("/bindings")
    public Result<List<SocialBoundAccount>> listBindings(
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        String targetUserId = resolveUserId(userId, loginType);
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new IllegalArgumentException("本地用户标识 [userId] 不能为空");
        }
        return Result.success(scenarioService.listBoundAccounts(targetUserId));
    }

    private String resolveUserId(String userId, String loginType) {
        if (userId != null && !userId.isBlank()) {
            return userId;
        }
        String currentUserId = UserContextHolder.get();
        if (currentUserId != null && !currentUserId.isBlank()) {
            return currentUserId;
        }
        String effectiveType = socialAuthTemplate.resolveEffectiveLoginType(
                null,
                loginType != null ? SocialLoginOptions.builder().loginType(loginType).build() : null
        );
        StpLogic stpLogic = LoginHelper.getStpLogic(effectiveType);
        if (stpLogic != null && stpLogic.isLogin()) {
            return stpLogic.getLoginIdAsString();
        }
        return null;
    }
}
