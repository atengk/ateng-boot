package io.github.atengk.boot.sample.webhook.dto;

import lombok.Data;

/**
 * 基于死信池原文的无损重放请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class DeadLetterReplayRequest {

    /**
     * 待重放的死信投递标识（为空时默认重放最新一条死信）
     */
    private String deliveryId;

    /**
     * 可选覆写健康恢复回调地址（为空时自动重放至本地 200 健康接收端）
     */
    private String targetUrl;

    /**
     * 可选主密钥
     */
    private String primarySecret;

    /**
     * 可选轮换旧副密钥（用于无损重放期平滑切换密钥）
     */
    private String secondarySecret;
}
