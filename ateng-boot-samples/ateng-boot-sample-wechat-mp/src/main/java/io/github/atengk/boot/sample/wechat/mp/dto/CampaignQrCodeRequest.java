package io.github.atengk.boot.sample.wechat.mp.dto;

import io.github.atengk.boot.wechat.mp.enums.WechatMpEnvVersion;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 营销活动无限制小程序码生成请求 DTO
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
public class CampaignQrCodeRequest {

    /**
     * 可选逻辑应用路由键；留空时路由至 default-app-key
     */
    private String appKey;

    /**
     * 场景参数（最大 32 个可见字符）
     */
    @NotBlank(message = "scene 不能为空")
    @Size(max = 32, message = "scene 长度不能超过 32 个字符")
    private String scene;

    /**
     * 目标已发布页面路径（禁止以 '/' 开头或带 '?'）
     */
    private String page;

    /**
     * 是否检查页面存在
     */
    private Boolean checkPath;

    /**
     * 目标小程序版本
     */
    private WechatMpEnvVersion envVersion;

    /**
     * 二维码宽度（px），区间 [280, 1280]
     */
    @Min(value = 280, message = "width 不能小于 280")
    @Max(value = 1280, message = "width 不能大于 1280")
    private Integer width;

    /**
     * 是否需要透明底色
     */
    private Boolean isHyaline;

    @Min(value = 0, message = "lineColorR 必须在 0 ~ 255 之间")
    @Max(value = 255, message = "lineColorR 必须在 0 ~ 255 之间")
    private Integer lineColorR;

    @Min(value = 0, message = "lineColorG 必须在 0 ~ 255 之间")
    @Max(value = 255, message = "lineColorG 必须在 0 ~ 255 之间")
    private Integer lineColorG;

    @Min(value = 0, message = "lineColorB 必须在 0 ~ 255 之间")
    @Max(value = 255, message = "lineColorB 必须在 0 ~ 255 之间")
    private Integer lineColorB;
}
