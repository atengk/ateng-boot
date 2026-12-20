package io.github.atengk.boot.webhook.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Webhook 对称验签结果状态与失败原因枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum WebhookVerifyFailureReason implements IBaseEnum<String> {

    /**
     * 验签通过（无失败原因）
     */
    NONE("NONE", "验签通过"),

    /**
     * 缺少必填 Webhook 协议请求头
     */
    MISSING_HEADER("MISSING_HEADER", "缺少签名请求头"),

    /**
     * 时间戳或签名请求头语法格式非法
     */
    INVALID_HEADER_FORMAT("INVALID_HEADER_FORMAT", "请求头格式非法"),

    /**
     * X-Webhook-Timestamp 与签名头内 t=&lt;ts&gt; 不一致
     */
    TIMESTAMP_MISMATCH("TIMESTAMP_MISMATCH", "时间戳不一致"),

    /**
     * 签名时间戳超出允许的防重放或未来时钟偏移窗口
     */
    TIMESTAMP_EXPIRED("TIMESTAMP_EXPIRED", "时间戳过期或超前"),

    /**
     * 恒定时间摘要比对未命中任何候选密钥
     */
    SIGNATURE_MISMATCH("SIGNATURE_MISMATCH", "签名不匹配");

    private final String code;
    private final String label;
}
