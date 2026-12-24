package io.github.atengk.boot.sample.wechat.mp.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.wechat.mp.dto.CampaignQrCodeRequest;
import io.github.atengk.boot.sample.wechat.mp.dto.OrderShipmentNoticeRequest;
import io.github.atengk.boot.sample.wechat.mp.vo.QrCodeAssetVO;
import io.github.atengk.boot.sample.wechat.mp.vo.SubscribeNoticeVO;
import io.github.atengk.boot.wechat.mp.model.WechatMpQrCodeRequest;
import io.github.atengk.boot.wechat.mp.model.WechatMpQrCodeResult;
import io.github.atengk.boot.wechat.mp.model.WechatMpSubscribeMessageRequest;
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
 * 微信小程序营销物料与订阅消息通知领域控制器
 * 覆盖无限制小程序码二进制生成（防 OOM 体积上限与 JSON 误报双嗅探）与扁平化订阅消息发送
 *
 * @author Ateng
 * @since 2026-12-24
 */
@RestController
@RequestMapping("/sample/wechat-mp/marketing")
@RequiredArgsConstructor
public class WechatMpMarketingController {

    private final WechatMpTemplate wechatMpTemplate;
    private final WechatMpProperties properties;

    /**
     * 生成营销活动无限制小程序码并返回 Data URI 与 Base64 预览摘要
     */
    @PostMapping("/qrcode")
    public Result<QrCodeAssetVO> generateQrCode(@Valid @RequestBody CampaignQrCodeRequest request) {
        String effectiveAppKey = resolveEffectiveAppKey(request.getAppKey());
        WechatMpQrCodeRequest qrRequest = WechatMpQrCodeRequest.of(request.getScene())
                .setPage(request.getPage())
                .setCheckPath(request.getCheckPath())
                .setEnvVersion(request.getEnvVersion())
                .setWidth(request.getWidth())
                .setIsHyaline(request.getIsHyaline());
        if (request.getLineColorR() != null
                && request.getLineColorG() != null
                && request.getLineColorB() != null) {
            qrRequest.setAutoColor(false)
                    .setLineColor(WechatMpQrCodeRequest.RgbColor.of(
                            request.getLineColorR(),
                            request.getLineColorG(),
                            request.getLineColorB()
                    ));
        }

        WechatMpQrCodeResult result = StringUtils.hasText(request.getAppKey())
                ? wechatMpTemplate.getUnlimitedQrCode(request.getAppKey(), qrRequest)
                : wechatMpTemplate.getUnlimitedQrCode(qrRequest);
        String base64 = result.toBase64();
        String preview = base64.length() > 32 ? base64.substring(0, 32) + "..." : base64;

        QrCodeAssetVO vo = QrCodeAssetVO.builder()
                .appKey(effectiveAppKey)
                .contentType(result.getContentType())
                .contentLength(result.getContentLength())
                .dataUri(result.toDataUri())
                .base64Preview(preview)
                .build();
        return Result.success(vo);
    }

    /**
     * 发送订单发货订阅消息通知
     */
    @PostMapping("/subscribe-message")
    public Result<SubscribeNoticeVO> sendSubscribeMessage(@Valid @RequestBody OrderShipmentNoticeRequest request) {
        String effectiveAppKey = resolveEffectiveAppKey(request.getAppKey());
        WechatMpSubscribeMessageRequest notice = WechatMpSubscribeMessageRequest
                .of(request.getToUser(), request.getTemplateId())
                .setPage(request.getPage())
                .setMiniprogramState(request.getMiniprogramState())
                .setLang("zh_CN")
                .addData("character_string1", request.getOrderNo())
                .addData("thing2", request.getExpressCompany())
                .addData("character_string3", request.getTrackingNo());

        if (StringUtils.hasText(request.getAppKey())) {
            wechatMpTemplate.sendSubscribeMessage(request.getAppKey(), notice);
        } else {
            wechatMpTemplate.sendSubscribeMessage(notice);
        }
        SubscribeNoticeVO vo = SubscribeNoticeVO.builder()
                .appKey(effectiveAppKey)
                .toUser(request.getToUser())
                .templateId(request.getTemplateId())
                .accepted(true)
                .build();
        return Result.success(vo);
    }

    private String resolveEffectiveAppKey(String appKey) {
        return StringUtils.hasText(appKey) ? appKey.trim() : properties.getDefaultAppKey();
    }
}
