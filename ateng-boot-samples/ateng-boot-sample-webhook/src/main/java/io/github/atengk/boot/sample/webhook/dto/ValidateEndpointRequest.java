package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 订阅端点入驻合规与 SSRF 预检请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class ValidateEndpointRequest {

    /**
     * 待保存的目标回调 URL
     */
    @NotBlank(message = "url 不能为空")
    private String url;

    /**
     * 签名密钥（为空时采用样例演示密钥）
     */
    private String secret;

    /**
     * 是否立即触发一次原子 DNS 安全解析核验（默认 true）
     */
    private boolean resolveDns = true;
}
