package io.github.atengk.boot.sample.wechat.mp.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.wechat.mp.dto.Code2SessionRequest;
import io.github.atengk.boot.sample.wechat.mp.dto.PhoneNumberRequest;
import io.github.atengk.boot.sample.wechat.mp.vo.BoundPhoneVO;
import io.github.atengk.boot.sample.wechat.mp.vo.MiniProgramLoginVO;
import io.github.atengk.boot.wechat.mp.model.WechatMpPhoneInfo;
import io.github.atengk.boot.wechat.mp.model.WechatMpSessionResult;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 微信小程序身份认证与手机号换取领域控制器
 * 严格遵循零敏感明文出参：不返回 {@code sessionKey}，手机号由 Jackson {@code @FieldSensitive} 自动脱敏
 *
 * @author Ateng
 * @since 2026-12-24
 */
@RestController
@RequestMapping("/sample/wechat-mp/auth")
@RequiredArgsConstructor
public class WechatMpAuthController {

    private final WechatMpTemplate wechatMpTemplate;
    private final WechatMpProperties properties;

    /**
     * 执行 jscode2session 登录换码
     */
    @PostMapping("/code2session")
    public Result<MiniProgramLoginVO> code2Session(@Valid @RequestBody Code2SessionRequest request) {
        String effectiveAppKey = resolveEffectiveAppKey(request.getAppKey());
        WechatMpSessionResult session = StringUtils.hasText(request.getAppKey())
                ? wechatMpTemplate.code2Session(request.getAppKey(), request.getJsCode())
                : wechatMpTemplate.code2Session(request.getJsCode());
        MiniProgramLoginVO vo = MiniProgramLoginVO.builder()
                .appKey(effectiveAppKey)
                .openId(session.getOpenId())
                .unionId(session.getUnionId())
                .sessionKeyPresent(StringUtils.hasText(session.getSessionKey()))
                .build();
        return Result.success(vo);
    }

    /**
     * 执行新版 getPhoneNumber 手机号换取（开启 watermark.appid Fail-Closed 校验）
     */
    @PostMapping("/phone-number")
    public Result<BoundPhoneVO> getPhoneNumber(@Valid @RequestBody PhoneNumberRequest request) {
        String effectiveAppKey = resolveEffectiveAppKey(request.getAppKey());
        WechatMpPhoneInfo phoneInfo = StringUtils.hasText(request.getAppKey())
                ? wechatMpTemplate.getPhoneNumber(request.getAppKey(), request.getPhoneCode())
                : wechatMpTemplate.getPhoneNumber(request.getPhoneCode());
        BoundPhoneVO vo = BoundPhoneVO.builder()
                .appKey(effectiveAppKey)
                .phoneNumber(phoneInfo.getPhoneNumber())
                .purePhoneNumber(phoneInfo.getPurePhoneNumber())
                .countryCode(phoneInfo.getCountryCode())
                .watermarkAppId(phoneInfo.getWatermarkAppId())
                .watermarkTimestamp(phoneInfo.getWatermarkTimestamp())
                .build();
        return Result.success(vo);
    }

    private String resolveEffectiveAppKey(String appKey) {
        return StringUtils.hasText(appKey) ? appKey.trim() : properties.getDefaultAppKey();
    }
}
