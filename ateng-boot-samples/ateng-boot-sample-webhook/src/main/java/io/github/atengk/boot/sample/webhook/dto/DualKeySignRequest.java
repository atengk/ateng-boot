package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 双密钥零停机轮换线缆签名请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class DualKeySignRequest {

    /**
     * 事件幂等标识（写入 X-Webhook-Id）
     */
    @NotBlank(message = "eventId 不能为空")
    private String eventId;

    /**
     * 待签名的原始 JSON 文本
     */
    @NotBlank(message = "payloadJson 不能为空")
    private String payloadJson;

    /**
     * 当前主签名密钥（生成 v1 摘要）
     */
    @NotBlank(message = "primarySecret 不能为空")
    private String primarySecret;

    /**
     * 可选过渡期旧副密钥（配置时同步输出 v0 摘要）
     */
    private String secondarySecret;
}
