package io.github.atengk.boot.pay.core.merchant;

import io.github.atengk.boot.pay.config.properties.AlipayAppProperties;
import io.github.atengk.boot.pay.config.properties.WechatMerchantProperties;
import io.github.atengk.boot.pay.enums.PayChannel;

/**
 * 商户/应用缓存驱逐或注销联动事件
 * <p>
 * 由 {@link NamedMerchantRegistry} 在执行动态注册覆盖、注销或热驱逐时向已注册模板分发，
 * 用于联动释放旧的渠道 SDK 客户端实例、自动证书轮换任务及静态公钥缓存。
 * </p>
 *
 * @param channel        发生变更的支付渠道；当 {@code clearAll == true} 且全渠道清理时可为 {@code null}
 * @param merchantKey    被驱逐或变更的规范逻辑键；当 {@code clearAll == true} 时可为 {@code null}
 * @param wechatMerchant 被驱逐的微信商户配置快照（可能为 {@code null}）
 * @param alipayApp      被驱逐的支付宝应用配置快照（可能为 {@code null}）
 * @param clearAll       是否全量清空所有动态缓存
 * @author Ateng
 * @since 2026-12-16
 */
public record MerchantEvictEvent(
        PayChannel channel,
        String merchantKey,
        WechatMerchantProperties wechatMerchant,
        AlipayAppProperties alipayApp,
        boolean clearAll
) {
}
