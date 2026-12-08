package io.github.atengk.boot.sample.social.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.social.service.SampleSocialScenarioService;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 领域一：纯协议 OAuth2 / OIDC 回调换码控制器（演示零直签与七大主流平台打通）
 *
 * @author Ateng
 * @since 2026-12-07
 */
@RestController
@RequestMapping("/sample/social/exchange")
@RequiredArgsConstructor
public class SocialExchangeController {

    private final SampleSocialScenarioService scenarioService;

    /**
     * 渲染第三方平台授权跳转地址（附带 256-bit 防伪 State、可选 PKCE S256、OIDC nonce 与按次覆写 callbackRedirectUri）
     *
     * @param appKey              社交应用标识
     * @param redirectUrl         业务回跳深链地址（允许站内相对路径，绝对 URL 受白名单守护）
     * @param tenantId            可选租户标识
     * @param callbackRedirectUri 按次覆写的协议级绝对回调地址（可选；须命中 allowed-redirect-domains 白名单）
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
     * 纯协议回调换码（不检索本地用户也不签发会话，返回标准化 SocialUser 与完整 StateContext）
     *
     * @param appKey   社交应用标识
     * @param callback 平台授权回调载体
     * @return 纯换码结果模型
     */
    @RequestMapping(value = "/callback/{appKey}", method = {RequestMethod.GET, RequestMethod.POST})
    public Result<SocialExchangeResult> callbackExchange(
            @PathVariable("appKey") String appKey,
            SocialCallback callback) {
        return Result.success(scenarioService.exchangeUser(appKey, callback));
    }

    /**
     * 查看当前注册中心全部可用的社交平台类型清单（含 7 类内置与扩展自定义平台）
     *
     * @return 已注册平台类型标识列表
     */
    @GetMapping("/providers")
    public Result<List<String>> listProviders() {
        return Result.success(scenarioService.getRegisteredProviders());
    }
}
