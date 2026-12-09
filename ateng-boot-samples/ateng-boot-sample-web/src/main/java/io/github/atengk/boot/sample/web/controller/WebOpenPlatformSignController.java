package io.github.atengk.boot.sample.web.controller;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.web.dto.OrderSignDTO;
import io.github.atengk.boot.sample.web.vo.OpenPlatformOrderVO;
import io.github.atengk.boot.web.sign.annotation.ApiSign;
import io.github.atengk.boot.web.sign.aspect.ApiSignAspect;
import io.github.atengk.boot.web.sign.enums.ScopeMode;
import io.github.atengk.boot.web.sign.model.SignAppPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;

/**
 * 开放平台多应用签名、Scope 授权、双密钥轮换与租户上下文透传示例控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/web/open-platform")
public class WebOpenPlatformSignController {

    /**
     * 严苛权限模式：要求同时具备 order:read 与 order:export 权限
     *
     * @param request HTTP 请求
     * @return 多租户及认证主体上下文摘要
     */
    @ApiSign(scopes = {"order:read", "order:export"}, scopeMode = ScopeMode.ALL)
    @GetMapping("/orders")
    public Result<OpenPlatformOrderVO> listOrders(HttpServletRequest request) {
        return Result.success(buildSnapshot(request, "ALL_SCOPES_GRANTED"));
    }

    /**
     * 宽松权限模式：具备 order:read 或 audit:read 任一权限即放行
     *
     * @param request HTTP 请求
     * @return 多租户及认证主体上下文摘要
     */
    @ApiSign(scopes = {"order:read", "audit:read"}, scopeMode = ScopeMode.ANY)
    @GetMapping("/orders/summary")
    public Result<OpenPlatformOrderVO> summarizeOrders(HttpServletRequest request) {
        return Result.success(buildSnapshot(request, "ANY_SCOPE_GRANTED"));
    }

    /**
     * 开放平台下单写接口：校验写权限、请求体防篡改，并将合作方租户与机器账号透传至业务层
     *
     * @param dto     订单入参
     * @param request HTTP 请求
     * @return 处理结果
     */
    @ApiSign(scopes = {"order:write"})
    @PostMapping("/orders")
    public Result<OpenPlatformOrderVO> createOrder(@Valid @RequestBody OrderSignDTO dto, HttpServletRequest request) {
        return Result.success(buildSnapshot(request, "ORDER_ACCEPTED:" + dto.getOrderNo()));
    }

    private OpenPlatformOrderVO buildSnapshot(HttpServletRequest request, String status) {
        Object attr = request.getAttribute(ApiSignAspect.VERIFIED_PRINCIPAL_ATTRIBUTE);
        SignAppPrincipal principal = attr instanceof SignAppPrincipal p ? p : null;
        return new OpenPlatformOrderVO(
                principal != null ? principal.getAppId() : null,
                TenantContextHolder.getTenantId(),
                UserContextHolder.get(),
                principal != null ? principal.getScopes() : Collections.emptySet(),
                status
        );
    }
}
