package io.github.atengk.boot.social.controller;

import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.social.exception.SocialRedirectUriInvalidException;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialBindRequest;
import io.github.atengk.boot.social.model.SocialBoundAccount;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialDirectBindRequest;
import io.github.atengk.boot.social.model.SocialDirectLoginRequest;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialTokenRefreshRequest;
import io.github.atengk.boot.social.model.SocialTokenRevokeRequest;
import io.github.atengk.boot.social.model.SocialUnbindRequest;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.support.SocialRedirectUriValidator;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 社交登录与 OAuth2 / OIDC 统一 REST 接入端点控制器
 * <p>
 * 默认不开启（{@code ateng.boot.social.controller.enabled=false}），按需激活后显式返回强类型 {@link Result}；
 * 全链路支持纯协议换码 {@code /exchange/{appKey}} 与多账号体系 {@code loginType} 动态路由（零静态 {@code StpUtil} 硬编码）。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Slf4j
@RestController
@RequestMapping("${ateng.boot.social.controller.prefix:/auth/social}")
@RequiredArgsConstructor
public class SocialAuthController {

    private final SocialAuthTemplate socialAuthTemplate;

    /**
     * 生成第三方平台授权跳转 URL
     *
     * @param appKey              社交应用唯一标识
     * @param redirectUrl         认证成功后最终重定向地址（业务站内或跨站深链）
     * @param tenantId            租户标识
     * @param callbackRedirectUri 按次覆写的协议级绝对回调地址（可选；启用时须已配置非空白域名白名单）
     * @return 授权跳转 URL
     */
    @GetMapping("/render/{appKey}")
    public Result<String> renderAuthorizeUrl(
            @PathVariable("appKey") String appKey,
            @RequestParam(value = "redirectUrl", required = false) String redirectUrl,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "callbackRedirectUri", required = false) String callbackRedirectUri) {
        if (hasText(callbackRedirectUri)) {
            AtengSocialProperties properties = socialAuthTemplate.getProperties();
            if (!SocialRedirectUriValidator.hasConfiguredAllowedDomains(
                    properties != null ? properties.getAllowedRedirectDomains() : null)) {
                throw new SocialRedirectUriInvalidException(
                        "通过内置控制器覆写 callbackRedirectUri 时必须配置非空的 ateng.boot.social.allowed-redirect-domains 白名单");
            }
        }
        StateContext context = StateContext.builder()
                .redirectUrl(redirectUrl)
                .tenantId(tenantId)
                .callbackRedirectUri(callbackRedirectUri)
                .build();
        return Result.success(socialAuthTemplate.getAuthorizeUrl(appKey, context));
    }

    /**
     * 纯协议回调换码端点（返回标准化用户画像与消费还原后的 StateContext，绝不签发会话）
     *
     * @param appKey   社交应用唯一标识
     * @param callback 平台回调载体
     * @return 纯换码结果
     */
    @RequestMapping(value = "/exchange/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<SocialExchangeResult> exchange(
            @PathVariable("appKey") String appKey,
            SocialCallback callback) {
        return Result.success(socialAuthTemplate.exchangeUser(appKey, callback));
    }

    /**
     * 标准 Web OAuth2 / OIDC 回调换码编排登录端点（支持可选 loginType 与 deviceType）
     *
     * @param appKey     社交应用唯一标识
     * @param callback   平台回调载体
     * @param loginType  可选 Sa-Token 账号体系标识
     * @param deviceType 可选终端设备类型
     * @return 编排认证结果
     */
    @RequestMapping(value = "/callback/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<SocialAuthResult> callback(
            @PathVariable("appKey") String appKey,
            SocialCallback callback,
            @RequestParam(value = "loginType", required = false) String loginType,
            @RequestParam(value = "deviceType", required = false) String deviceType) {
        SocialLoginOptions options = (hasText(loginType) || hasText(deviceType))
                ? SocialLoginOptions.builder().loginType(loginType).deviceType(deviceType).build()
                : null;
        return Result.success(socialAuthTemplate.login(appKey, callback, options));
    }

    /**
     * 小程序或 App 原生授权直传凭证登录
     *
     * @param appKey  社交应用唯一标识
     * @param request 直传登录请求
     * @return 编排认证结果
     */
    @PostMapping("/direct-login/{appKey}")
    public Result<SocialAuthResult> directLogin(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectLoginRequest request) {
        SocialLoginOptions options = SocialLoginOptions.builder()
                .deviceType(request.getDeviceType())
                .loginType(request.getLoginType())
                .build();
        SocialAuthResult result = request.hasExtendedCallbackFields()
                ? socialAuthTemplate.directLogin(appKey, request.toSocialCallback(), options)
                : socialAuthTemplate.directLogin(appKey, request.getCode(), options);
        return Result.success(result);
    }

    /**
     * 消费两阶段绑定票据 BindTicket 完成本地账号绑定
     *
     * @param appKey  社交应用唯一标识
     * @param request 绑定请求
     * @return 编排认证结果
     */
    @PostMapping("/bind/{appKey}")
    public Result<SocialAuthResult> bind(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialBindRequest request) {
        SocialLoginOptions options = SocialLoginOptions.builder()
                .deviceType(request.getDeviceType())
                .loginType(request.getLoginType())
                .build();
        return Result.success(socialAuthTemplate.bind(appKey, request.getBindTicket(), request.getUserId(), options));
    }

    /**
     * 解除本地用户与第三方账号的绑定关系
     *
     * @param appKey  社交应用唯一标识
     * @param request 解绑请求
     * @return 空成功响应
     */
    @PostMapping("/unbind/{appKey}")
    public Result<Void> unbind(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialUnbindRequest request) {
        socialAuthTemplate.unbind(request.getUserId(), appKey);
        return Result.success();
    }

    /**
     * 刷新第三方 OAuth2 / OIDC 访问令牌
     *
     * @param appKey  社交应用唯一标识
     * @param request 刷新令牌请求
     * @return 续期后的令牌模型
     */
    @PostMapping({"/refresh-token/{appKey}", "/refresh/{appKey}"})
    public Result<SocialToken> refresh(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialTokenRefreshRequest request) {
        return Result.success(socialAuthTemplate.refreshToken(appKey, request.getRefreshToken()));
    }

    /**
     * 吊销第三方 OAuth2 / OIDC 授权凭据
     *
     * @param appKey  社交应用唯一标识
     * @param request 吊销令牌请求
     * @return 空成功响应
     */
    @PostMapping({"/revoke-token/{appKey}", "/revoke/{appKey}"})
    public Result<Void> revoke(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialTokenRevokeRequest request) {
        socialAuthTemplate.revokeToken(appKey, request.getAccessToken());
        return Result.success();
    }

    /**
     * 个人中心已登录态直接绑定第三方社交账号
     *
     * @param appKey  社交应用唯一标识
     * @param request 直接绑定请求
     * @return 绑定的标准化用户画像
     */
    @PostMapping("/bind-direct/{appKey}")
    public Result<SocialUser> bindDirect(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectBindRequest request) {
        SocialUser socialUser;
        if (hasText(request.getState())) {
            socialUser = socialAuthTemplate.bindDirect(request.getUserId(), appKey, request.toSocialCallback());
        } else if (request.hasExtendedCallbackFields()) {
            socialUser = socialAuthTemplate.bindDirect(request.getUserId(), appKey, request.toSocialCallback(), false);
        } else {
            socialUser = socialAuthTemplate.bindDirect(request.getUserId(), appKey, request.getCode());
        }
        return Result.success(socialUser);
    }

    /**
     * 查询指定本地用户已绑定的第三方社交账号列表（支持通过 loginType 从指定 Sa-Token 账号体系提取登录态）
     *
     * @param userId    本地用户标识（可选，为空时自动按多账号体系解析当前登录态）
     * @param loginType Sa-Token 账号体系标识（可选）
     * @return 已绑定社交账号列表
     */
    @GetMapping("/bindings")
    public Result<List<SocialBoundAccount>> listBindings(
            @RequestParam(value = "userId", required = false) String userId,
            @RequestParam(value = "loginType", required = false) String loginType) {
        String targetUserId = resolveCurrentUserId(userId, loginType);
        if (!hasText(targetUserId)) {
            throw new IllegalArgumentException("本地用户标识 [userId] 不能为空");
        }
        return Result.success(socialAuthTemplate.listBoundAccounts(targetUserId));
    }

    private String resolveCurrentUserId(String userId, String loginType) {
        if (hasText(userId)) {
            return userId;
        }
        String currentUserId = UserContextHolder.get();
        if (hasText(currentUserId)) {
            return currentUserId;
        }
        if (SaTokenBridge.isAvailable()) {
            SocialLoginOptions options = hasText(loginType)
                    ? SocialLoginOptions.builder().loginType(loginType).build()
                    : null;
            String effectiveLoginType = socialAuthTemplate.resolveEffectiveLoginType(null, options);
            return SaTokenBridge.getLoginId(effectiveLoginType);
        }
        return null;
    }

    private static boolean hasText(String str) {
        return str != null && !str.isBlank();
    }

    private static final class SaTokenBridge {
        private static final boolean AVAILABLE = ClassUtils.isPresent(
                "io.github.atengk.boot.satoken.util.LoginHelper",
                SocialAuthController.class.getClassLoader()
        );

        static boolean isAvailable() {
            return AVAILABLE;
        }

        static String getLoginId(String loginType) {
            if (!AVAILABLE) {
                return null;
            }
            return SaTokenAccessor.getLoginId(loginType);
        }

        private static final class SaTokenAccessor {
            static String getLoginId(String loginType) {
                try {
                    String resolvedType = hasText(loginType)
                            ? loginType
                            : io.github.atengk.boot.satoken.util.LoginHelper.getPrimaryLoginType();
                    cn.dev33.satoken.stp.StpLogic stpLogic =
                            io.github.atengk.boot.satoken.util.LoginHelper.getStpLogic(resolvedType);
                    return stpLogic != null && stpLogic.isLogin() ? stpLogic.getLoginIdAsString() : null;
                } catch (Throwable ex) {
                    return null;
                }
            }
        }
    }
}
