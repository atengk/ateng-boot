package io.github.atengk.boot.sample.wechat.mp.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.wechat.mp.dto.UrlSchemeRequest;
import io.github.atengk.boot.sample.wechat.mp.vo.AccessTokenStatusVO;
import io.github.atengk.boot.sample.wechat.mp.vo.GatewayCallVO;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信小程序受管通用逃生舱与访问令牌治理领域控制器
 * 严禁向外部调用方回吐完整明文 {@code access_token}，仅输出掩码预览与长度摘要
 *
 * @author Ateng
 * @since 2026-12-24
 */
@RestController
@RequestMapping("/sample/wechat-mp/gateway")
@RequiredArgsConstructor
public class WechatMpGatewayController {

    private static final String PATH_GENERATE_SCHEME = "/wxa/generatescheme";
    private static final String PATH_GET_TEMPLATES = "/wxaapi/newtmpl/gettemplate";

    private final WechatMpTemplate wechatMpTemplate;
    private final WechatMpProperties properties;

    /**
     * 通过受管 POST 逃生舱调用微信 {@code /wxa/generatescheme} 生成加密 URL Scheme
     */
    @PostMapping("/url-scheme")
    public Result<GatewayCallVO> generateUrlScheme(@Valid @RequestBody UrlSchemeRequest request) {
        String effectiveAppKey = resolveEffectiveAppKey(request.getAppKey());
        Map<String, Object> jumpWxa = new LinkedHashMap<>();
        jumpWxa.put("path", request.getJumpPath());
        if (StringUtils.hasText(request.getJumpQuery())) {
            jumpWxa.put("query", request.getJumpQuery());
        }
        if (request.getEnvVersion() != null) {
            jumpWxa.put("env_version", request.getEnvVersion().getCode());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jump_wxa", jumpWxa);
        payload.put("expire_type", 0);
        int days = request.getExpireDays() != null ? request.getExpireDays() : 7;
        payload.put("expire_time", Instant.now().plus(days, ChronoUnit.DAYS).getEpochSecond());

        String raw = StringUtils.hasText(request.getAppKey())
                ? wechatMpTemplate.postJsonWithAccessToken(request.getAppKey(), PATH_GENERATE_SCHEME, payload)
                : wechatMpTemplate.postJsonWithAccessToken(PATH_GENERATE_SCHEME, payload);
        return Result.success(GatewayCallVO.builder()
                .appKey(effectiveAppKey)
                .path(PATH_GENERATE_SCHEME)
                .rawResponse(raw)
                .build());
    }

    /**
     * 通过受管 GET 逃生舱拉取当前小程序订阅消息模板列表
     */
    @GetMapping("/templates")
    public Result<GatewayCallVO> listTemplates(@RequestParam(required = false) String appKey) {
        String effectiveAppKey = resolveEffectiveAppKey(appKey);
        String raw = StringUtils.hasText(appKey)
                ? wechatMpTemplate.getWithAccessToken(appKey, PATH_GET_TEMPLATES, Map.of())
                : wechatMpTemplate.getWithAccessToken(PATH_GET_TEMPLATES, Map.of());
        return Result.success(GatewayCallVO.builder()
                .appKey(effectiveAppKey)
                .path(PATH_GET_TEMPLATES)
                .rawResponse(raw)
                .build());
    }

    /**
     * 获取指定或默认小程序当前访问令牌脱敏状态
     */
    @GetMapping("/token")
    public Result<AccessTokenStatusVO> getToken(@RequestParam(required = false) String appKey) {
        String effectiveAppKey = resolveEffectiveAppKey(appKey);
        String token = StringUtils.hasText(appKey)
                ? wechatMpTemplate.getAccessToken(appKey)
                : wechatMpTemplate.getAccessToken();
        return Result.success(toTokenStatus(effectiveAppKey, token, false));
    }

    /**
     * 强制刷新指定或默认小程序访问令牌（受冷却窗口保护）
     */
    @PostMapping("/token/refresh")
    public Result<AccessTokenStatusVO> forceRefreshToken(@RequestParam(required = false) String appKey) {
        String effectiveAppKey = resolveEffectiveAppKey(appKey);
        String token = StringUtils.hasText(appKey)
                ? wechatMpTemplate.forceRefreshAccessToken(appKey)
                : wechatMpTemplate.forceRefreshAccessToken();
        return Result.success(toTokenStatus(effectiveAppKey, token, true));
    }

    private AccessTokenStatusVO toTokenStatus(String appKey, String token, boolean refreshed) {
        String preview = maskToken(token);
        return AccessTokenStatusVO.builder()
                .appKey(appKey)
                .tokenPreview(preview)
                .tokenLength(token != null ? token.length() : 0)
                .refreshed(refreshed)
                .build();
    }

    private static String maskToken(String token) {
        if (!StringUtils.hasText(token)) {
            return "";
        }
        if (token.length() <= 10) {
            return "***";
        }
        return token.substring(0, 6) + "***" + token.substring(token.length() - 4);
    }

    private String resolveEffectiveAppKey(String appKey) {
        return StringUtils.hasText(appKey) ? appKey.trim() : properties.getDefaultAppKey();
    }
}
