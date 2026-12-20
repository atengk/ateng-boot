package io.github.atengk.boot.webhook.constant;

import java.util.Set;

/**
 * Webhook 协议请求头、签名格式与保留头防线常量
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class WebhookHeaderConstants {

    private WebhookHeaderConstants() {
    }

    /**
     * 事件级全局唯一幂等标识请求头（跨重试恒定不变）
     */
    public static final String WEBHOOK_ID = "X-Webhook-Id";

    /**
     * 单次物理投递尝试追踪标识请求头（每次投递/重放重新生成）
     */
    public static final String WEBHOOK_DELIVERY_ID = "X-Webhook-Delivery-Id";

    /**
     * 出站签名 Unix 秒级时间戳请求头
     */
    public static final String WEBHOOK_TIMESTAMP = "X-Webhook-Timestamp";

    /**
     * 双密钥轮换 HMAC-SHA256 签名请求头（格式：t=&lt;ts&gt;,v1=&lt;primaryHex&gt;[,v0=&lt;secondaryHex&gt;]）
     */
    public static final String WEBHOOK_SIGNATURE = "X-Webhook-Signature";

    /**
     * 签名头内时间戳键名
     */
    public static final String SIGNATURE_TIMESTAMP_KEY = "t";

    /**
     * 签名头内当前主密钥签名版本键名
     */
    public static final String SIGNATURE_VERSION_PRIMARY = "v1";

    /**
     * 签名头内过渡副密钥签名版本键名
     */
    public static final String SIGNATURE_VERSION_SECONDARY = "v0";

    /**
     * 高熵随机生成 Webhook 密钥的标准语义前缀
     */
    public static final String SECRET_PREFIX = "whsec_";

    /**
     * 默认出站 User-Agent 前缀
     */
    public static final String DEFAULT_USER_AGENT_PREFIX = "ateng-boot-webhook/";

    /**
     * 严禁通过自定义请求头覆盖的 HTTP 与 Webhook 协议保留头（全小写）
     */
    public static final Set<String> RESERVED_HEADERS = Set.of(
            "x-webhook-id",
            "x-webhook-delivery-id",
            "x-webhook-timestamp",
            "x-webhook-signature",
            "host",
            "content-length",
            "content-type",
            "transfer-encoding"
    );

    /**
     * 严禁外泄至外部第三方端点的框架内部上下文请求头（全小写）
     */
    public static final Set<String> FORBIDDEN_INTERNAL_HEADERS = Set.of(
            "x-trace-id",
            "x-tenant-id",
            "x-user-id",
            "x-ignore-tenant",
            "sa-same-token"
    );
}
