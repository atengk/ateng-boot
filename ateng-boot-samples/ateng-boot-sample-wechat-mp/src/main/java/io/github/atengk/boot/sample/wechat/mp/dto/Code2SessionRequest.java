package io.github.atengk.boot.sample.wechat.mp.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 小程序登录凭证换码请求 DTO
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
public class Code2SessionRequest {

    /**
     * 可选逻辑应用路由键；留空时路由至 default-app-key
     */
    private String appKey;

    /**
     * 小程序端 wx.login() 返回的一次性登录凭证
     */
    @NotBlank(message = "jsCode 不能为空")
    private String jsCode;
}
