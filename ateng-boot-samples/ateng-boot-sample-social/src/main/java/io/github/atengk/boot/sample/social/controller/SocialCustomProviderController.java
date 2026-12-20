package io.github.atengk.boot.sample.social.controller;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.social.dto.SocialAppConfigView;
import io.github.atengk.boot.sample.social.dto.TenantAppNetworkUpdateRequest;
import io.github.atengk.boot.sample.social.listener.SampleSocialEventListener;
import io.github.atengk.boot.sample.social.service.SampleSocialScenarioService;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialDirectLoginRequest;
import io.github.atengk.boot.social.model.SocialExchangeResult;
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
 * 领域四：自定义 SPI 扩展（微信小程序直传与快照 7009 防卫）、多租户切源热更新与审计控制器
 *
 * @author Ateng
 * @since 2026-12-07
 */
@RestController
@RequestMapping("/sample/social/custom")
@RequiredArgsConstructor
public class SocialCustomProviderController {

    private final SampleSocialScenarioService scenarioService;
    private final SampleSocialEventListener eventListener;

    /**
     * 微信小程序或 App 凭据直传纯换码（演示 custom SPI directExchangeUser 钩子与 7009 快照拦截）
     *
     * @param appKey  社交应用标识
     * @param request 凭据直传请求 DTO
     * @return 纯换码结果模型
     */
    @PostMapping("/miniapp/direct-exchange/{appKey}")
    public Result<SocialExchangeResult> directExchange(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectLoginRequest request) {
        return Result.success(scenarioService.directExchangeUser(appKey, request.toSocialCallback()));
    }

    /**
     * 微信小程序或 App 凭据直传编排登录（覆盖自动开户 autoSignUp 与快照虚拟号 7009 拦截）
     *
     * @param appKey  社交应用标识
     * @param request 凭据直传请求 DTO
     * @return 三态认证结果
     */
    @PostMapping("/miniapp/direct-login/{appKey}")
    public Result<SocialAuthResult> directLogin(
            @PathVariable("appKey") String appKey,
            @Valid @RequestBody SocialDirectLoginRequest request) {
        return Result.success(scenarioService.directLogin(
                appKey, request.toSocialCallback(), request.getLoginType(), request.getDeviceType()));
    }

    /**
     * 读取多租户动态切源后的社交应用配置（返回严禁包含 clientSecret 的脱敏 VO）
     *
     * @param appKey   社交应用标识
     * @param tenantId 可选租户标识
     * @return 脱敏应用配置视图
     */
    @GetMapping("/tenant/app-config")
    public Result<SocialAppConfigView> getTenantAppConfig(
            @RequestParam("appKey") String appKey,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        SocialAppConfigView view = (tenantId != null && !tenantId.isBlank())
                ? TenantContextHolder.runWithTenant(tenantId, () -> scenarioService.getAppConfigView(appKey))
                : scenarioService.getAppConfigView(appKey);
        return Result.success(view);
    }

    /**
     * 运行期热更新 SaaS 应用的代理与超时指纹配置（立即驱动 SocialAppFactory 重建专有 RestClient）
     *
     * @param request 网络配置热更新请求 DTO
     * @return 更新后的脱敏应用配置视图
     */
    @PostMapping("/tenant/update-network")
    public Result<SocialAppConfigView> updateTenantNetwork(
            @Valid @RequestBody TenantAppNetworkUpdateRequest request) {
        SocialAppConfigView updated = (request.getTenantId() != null && !request.getTenantId().isBlank())
                ? TenantContextHolder.runWithTenant(
                        request.getTenantId(), () -> scenarioService.updateTenantAppNetwork(request))
                : scenarioService.updateTenantAppNetwork(request);
        return Result.success(updated);
    }

    /**
     * 自定义企业自建 SSO SPI 平台授权跳转地址生成
     *
     * @param redirectUrl         业务回跳深链地址
     * @param tenantId            可选租户标识
     * @param callbackRedirectUri 按次覆写的协议级绝对回调地址（可选）
     * @return 授权跳转 URL
     */
    @GetMapping("/sso/render")
    public Result<String> renderEnterpriseSso(
            @RequestParam(value = "redirectUrl", required = false) String redirectUrl,
            @RequestParam(value = "tenantId", required = false) String tenantId,
            @RequestParam(value = "callbackRedirectUri", required = false) String callbackRedirectUri) {
        return Result.success(scenarioService.generateAuthorizeUrl(
                "enterprise_sso_app", redirectUrl, tenantId, callbackRedirectUri));
    }

    /**
     * 自定义企业自建 SSO SPI 平台回调认证登录（携带 StateContext 还原）
     *
     * @param code  授权码
     * @param state 防伪状态码
     * @return 编排认证结果
     */
    @GetMapping("/sso/callback")
    public Result<SocialAuthResult> callbackEnterpriseSso(
            @RequestParam("code") String code,
            @RequestParam("state") String state) {
        SocialCallback callback = SocialCallback.builder()
                .code(code)
                .state(state)
                .build();
        return Result.success(scenarioService.completeOAuthLogin("enterprise_sso_app", callback, null, "PC"));
    }

    /**
     * 查询内存采集的四大领域事件审计流水（含 sessionIssued 标记）
     *
     * @return 审计事件快照列表
     */
    @GetMapping("/audit-events")
    public Result<List<SampleSocialEventListener.AuditEventRecord>> listAuditEvents() {
        return Result.success(eventListener.getAuditEvents());
    }
}
