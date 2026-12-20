package io.github.atengk.boot.pay.config.properties;

import lombok.Data;

import java.io.Serializable;
import java.time.Duration;

/**
 * 支付异步 Webhook 回调与防重配置属性
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Data
public class PayCallbackProperties implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 是否启用支付异步 Webhook 回调网关自动装配，默认为 true
     */
    private boolean enabled = true;

    /**
     * 自动装配的回调端点统一前缀，默认为 /ateng-pay/callback
     */
    private String pathPrefix = "/ateng-pay/callback";

    /**
     * 回调并发防重锁过期超时时间，默认为 10 秒
     */
    private Duration idempotentTimeout = Duration.ofSeconds(10);

    /**
     * 是否允许无商户路由参数（/{channel}、/{channel}/refund）回退到默认商户，默认为 true 向后兼容。
     * 多租户严格隔离或防枚举场景可设为 false，强制要求显式携带 {merchantId} 路径参数。
     */
    private boolean allowDefaultRoute = true;
}
