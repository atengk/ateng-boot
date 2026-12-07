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
import io.github.atengk.boot.social.model.SocialUnbindRequest;
import io.github.atengk.boot.social.model.SocialUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 领域三：两阶段 BindTicket 绑定、个人中心直绑、跨号冲突与孤儿账号防卫控制器
 *
 * @author Ateng
 * @since 2026-11-07
 */
@RestController
@RequestMapping("/sample/social/bind")
@RequiredArgsConstructor
public class SocialAccountBindController {

    private final SampleSocialScenarioService scenarioService;

    /**
     * 消费一次性高熵 BindTicket 完成两阶段安全绑定（重复使用抛出 7005）
     *
     * @param appKey  社交应用标识
     * @param request 绑定请求 DTO
     * @return 编排认证结果
     */
    @PostMapping("/two-phase/{appKey}")
    public Result<SocialAuthResult> twoPhaseBind(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialBindRequest request) {
        return Result.success(scenarioService.bindUser(
                appKey, request.getBindTicket(), request.getUserId(),
                request.getLoginType(), request.getDeviceType()));
    }

    /**
     * 个人中心已登录态直接绑定第三方账号（被他人占用时抛出 7007 冲突防卫）
     *
     * @param appKey  社交应用标识
     * @param request 直接绑定请求 DTO
     * @return 标准化第三方用户画像
     */
    @PostMapping("/direct/{appKey}")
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

    /**
     * 安全解绑第三方账号（无密码且无手机号的孤儿账号触发 canUnbind 拦截抛出 7002）
     *
     * @param appKey  社交应用标识
     * @param request 解绑请求 DTO
     * @return 空成功响应
     */
    @PostMapping("/unbind/{appKey}")
    public Result<Void> unbindUser(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialUnbindRequest request) {
        scenarioService.unbindUser(request.getUserId(), appKey);
        return Result.success();
    }

    /**
     * 查询已绑定第三方社交账号清单（支持按指定 loginType 路由 Sa-Token 会话读取当前登录人）
     *
     * @param userId    可选显式用户标识
     * @param loginType 可选 Sa-Token 多账号体系标识
     * @return 已绑定社交账号标准化视图列表
     */
    @GetMapping("/bindings")
    public Result<List<SocialBoundAccount>> listBindings(
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        String targetUserId = resolveTargetUserId(userId, loginType);
        if (targetUserId == null || targetUserId.isBlank()) {
            throw new IllegalArgumentException("本地用户标识 [userId] 不能为空");
        }
        return Result.success(scenarioService.listBoundAccounts(targetUserId));
    }

    private String resolveTargetUserId(String userId, String loginType) {
        if (userId != null && !userId.isBlank()) {
            return userId;
        }
        String currentUserId = UserContextHolder.get();
        if (currentUserId != null && !currentUserId.isBlank()) {
            return currentUserId;
        }
        String effectiveLoginType = scenarioService.resolveEffectiveLoginType(null, loginType);
        StpLogic stpLogic = LoginHelper.getStpLogic(effectiveLoginType);
        if (stpLogic != null && stpLogic.isLogin()) {
            return stpLogic.getLoginIdAsString();
        }
        return null;
    }
}
