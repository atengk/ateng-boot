package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * SSRF 纵深防线场景演练请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class SsrfDrillRequest {

    /**
     * 攻防演练场景：METADATA_IP / PRIVATE_IP / PLAINTEXT_HTTP / DNS_REBINDING / USERINFO_URL / CUSTOM
     */
    @NotBlank(message = "scenario 不能为空")
    private String scenario;

    /**
     * 自定义目标 URL（仅当 scenario=CUSTOM 时生效）
     */
    private String customUrl;
}
