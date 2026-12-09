package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.Data;

import java.util.List;

/**
 * 入站 Webhook 线缆签名无状态对称验签请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class SignatureVerifyRequest {

    /**
     * 收到的原始 JSON 请求体文本
     */
    @NotBlank(message = "rawBody 不能为空")
    private String rawBody;

    /**
     * 收到的 X-Webhook-Id 请求头
     */
    @NotBlank(message = "webhookId 不能为空")
    private String webhookId;

    /**
     * 收到的 X-Webhook-Timestamp 请求头
     */
    @NotBlank(message = "timestampHeader 不能为空")
    private String timestampHeader;

    /**
     * 收到的 X-Webhook-Signature 请求头
     */
    @NotBlank(message = "signatureHeader 不能为空")
    private String signatureHeader;

    /**
     * 候选签名密钥集合（支持轮换期新旧双密钥平滑验签）
     */
    @NotEmpty(message = "candidateSecrets 不能为空")
    private List<@NotBlank(message = "候选密钥元素不能为空") String> candidateSecrets;

    /**
     * 可选防重放容差秒数（为空时采用全局配置默认值）
     */
    private Long toleranceSeconds;
}
