package io.github.atengk.boot.pay.controller;

import io.github.atengk.boot.pay.config.properties.PayCallbackProperties;
import io.github.atengk.boot.pay.core.callback.PayCallbackHandler;
import io.github.atengk.boot.pay.core.merchant.NamedMerchantRegistry;
import io.github.atengk.boot.pay.enums.PayChannel;
import io.github.atengk.boot.pay.model.callback.PayCallbackResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Objects;

/**
 * 支付异步 Webhook 回调统配控制器
 * <p>
 * 默认映射统一网关端点 {@code /ateng-pay/callback/{channel}/{merchantId}}，
 * 自动拦截微信支付与支付宝的异步通知请求，执行底层统一验签、解密、并发防重锁与强类型业务监听器分发，
 * 并向渠道回复合规的 ACK 报文（支持官方阶梯式重试机制）。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-23
 */
@RestController
@RequestMapping("${ateng.boot.pay.callback.path-prefix:/ateng-pay/callback}")
public class PayWebhookController {

    private static final Logger log = LoggerFactory.getLogger(PayWebhookController.class);

    private final PayCallbackHandler payCallbackHandler;
    private final PayCallbackProperties callbackProperties;

    public PayWebhookController(PayCallbackHandler payCallbackHandler) {
        this(payCallbackHandler, new PayCallbackProperties());
    }

    public PayWebhookController(PayCallbackHandler payCallbackHandler, PayCallbackProperties callbackProperties) {
        this.payCallbackHandler = Objects.requireNonNull(payCallbackHandler, "PayCallbackHandler 不能为空");
        this.callbackProperties = callbackProperties != null ? callbackProperties : new PayCallbackProperties();
    }

    /**
     * 统一接收并处理各支付渠道的异步 Webhook 回调（支付成功、退款完成等事件自动智能识别）
     *
     * @param channel    支付渠道标识（wechat / alipay）
     * @param merchantId 商户键或商户号 / 应用 AppId（可选，默认 default）
     * @param request    Servlet 原生请求对象
     * @return 官方标准渠道 ACK 响应
     */
    @PostMapping(value = {
            "/{channel}/{merchantId}",
            "/{channel}",
            "/{channel}/{merchantId}/refund",
            "/{channel}/refund"
    })
    public ResponseEntity<String> handleCallback(
            @PathVariable("channel") String channel,
            @PathVariable(value = "merchantId", required = false) String merchantId,
            HttpServletRequest request) {

        boolean missingExplicitMerchant = (merchantId == null || merchantId.isBlank() || "refund".equalsIgnoreCase(merchantId.trim()));
        if (missingExplicitMerchant && !callbackProperties.isAllowDefaultRoute()) {
            log.warn("Rejected default payment webhook route without explicit merchantId: channel=[{}], uri=[{}]",
                    channel, request != null ? request.getRequestURI() : null);
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body("Default payment callback route is disabled; merchantId path variable is required");
        }

        String effectiveMerchantId = !missingExplicitMerchant
                ? merchantId.trim()
                : NamedMerchantRegistry.DEFAULT_KEY;

        log.info("Received incoming payment/refund webhook notification: channel=[{}], merchantId=[{}], uri=[{}]",
                channel, effectiveMerchantId, request != null ? request.getRequestURI() : null);

        PayChannel payChannel = resolveChannel(channel);
        if (payChannel == null) {
            log.warn("Unsupported payment webhook channel: [{}]", channel);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body("Unsupported payment callback channel: " + channel);
        }

        PayCallbackResponse response = switch (payChannel) {
            case WECHAT_PAY -> payCallbackHandler.handleWechat(effectiveMerchantId, request);
            case ALIPAY -> payCallbackHandler.handleAlipay(effectiveMerchantId, request);
        };

        return response.toResponseEntity();
    }

    private static PayChannel resolveChannel(String channelStr) {
        if (channelStr == null || channelStr.isBlank()) {
            return null;
        }
        return switch (channelStr.trim().toLowerCase()) {
            case "wechat", "wechatpay", "wechat_pay", "wxpay", "wx" -> PayChannel.WECHAT_PAY;
            case "alipay", "ali", "alipay_trade" -> PayChannel.ALIPAY;
            default -> null;
        };
    }
}
