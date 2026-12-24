package io.github.atengk.boot.sample.wechat.mp.dto;

import io.github.atengk.boot.wechat.mp.enums.WechatMpEnvVersion;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 受管逃生舱生成 URL Scheme 请求 DTO
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
public class UrlSchemeRequest {

    /**
     * 可选逻辑应用路由键；留空时路由至 default-app-key
     */
    private String appKey;

    /**
     * 唤起小程序页面路径
     */
    @NotBlank(message = "jumpPath 不能为空")
    private String jumpPath;

    /**
     * 页面查询串（可选）
     */
    private String jumpQuery;

    /**
     * 目标版本
     */
    private WechatMpEnvVersion envVersion;

    /**
     * 有效天数，区间 [1, 30]
     */
    @Min(value = 1, message = "expireDays 不能小于 1")
    @Max(value = 30, message = "expireDays 不能大于 30")
    private Integer expireDays = 7;
}
