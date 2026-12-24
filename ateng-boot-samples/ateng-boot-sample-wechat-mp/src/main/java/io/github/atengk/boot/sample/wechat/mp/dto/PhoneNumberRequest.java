package io.github.atengk.boot.sample.wechat.mp.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 小程序新版手机号凭证换取请求 DTO
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
public class PhoneNumberRequest {

    /**
     * 可选逻辑应用路由键；留空时路由至 default-app-key
     */
    private String appKey;

    /**
     * 小程序端 getPhoneNumber 事件返回的一次性动态令牌 code
     */
    @NotBlank(message = "phoneCode 不能为空")
    private String phoneCode;
}
