package io.github.atengk.boot.sample.mfa.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * otpauth://totp/ 绑定链接对称解析请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class TotpParseUriRequest {

    /**
     * 待解析的 otpauth://totp/ URI 字符串
     */
    @NotBlank(message = "uri 不能为空")
    private String uri;
}
