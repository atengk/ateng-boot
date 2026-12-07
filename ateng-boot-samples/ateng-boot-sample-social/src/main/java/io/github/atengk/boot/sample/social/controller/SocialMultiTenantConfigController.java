package io.github.atengk.boot.sample.social.controller;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.social.listener.SampleSocialEventListener;
import io.github.atengk.boot.sample.social.service.SampleSocialScenarioService;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 社交登录多租户切源与领域事件审计 Controller
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Slf4j
@RestController
@RequestMapping("/sample/social/tenant")
@RequiredArgsConstructor
public class SocialMultiTenantConfigController {

    private final SampleSocialScenarioService scenarioService;
    private final SocialAuthTemplate socialAuthTemplate;
    private final SampleSocialEventListener eventListener;

    @GetMapping("/app-config")
    public Result<SocialAppConfig> getAppConfig(
            @RequestParam("appKey") String appKey,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        SocialAppConfig config = (tenantId != null && !tenantId.isBlank())
                ? TenantContextHolder.runWithTenant(tenantId, () -> scenarioService.getAppConfig(appKey))
                : scenarioService.getAppConfig(appKey);
        return Result.success(config);
    }

    @GetMapping("/verify-tenant-callback")
    public Result<String> verifyTenantCallback(
            @RequestParam("appKey") String appKey,
            @RequestParam("code") String code,
            @RequestParam("state") String state) {
        SocialCallback callback = SocialCallback.builder()
                .code(code)
                .state(state)
                .build();
        SocialAuthResult result = socialAuthTemplate.login(appKey, callback);
        String restoredTenantId = result.getStateContext() != null ? result.getStateContext().getTenantId() : null;
        return Result.success(restoredTenantId);
    }

    @GetMapping("/audit-events")
    public Result<List<SampleSocialEventListener.AuditEventRecord>> getAuditEvents() {
        return Result.success(eventListener.getAuditEvents());
    }

    @GetMapping("/custom-source-render")
    public Result<String> renderCustomEnterpriseSsoUrl(
            @RequestParam(value = "redirectUrl", required = false) String redirectUrl,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        return Result.success(scenarioService.generateWebAuthorizeUrl("enterprise_sso_app", redirectUrl, tenantId));
    }

    @GetMapping("/custom-source-callback")
    public Result<SocialAuthResult> customEnterpriseSsoCallback(
            @RequestParam("code") String code,
            @RequestParam("state") String state) {
        return Result.success(scenarioService.completeWebLogin("enterprise_sso_app", code, state));
    }
}
