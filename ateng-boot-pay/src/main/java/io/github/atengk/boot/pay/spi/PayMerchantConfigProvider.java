package io.github.atengk.boot.pay.spi;

import io.github.atengk.boot.pay.config.properties.AlipayAppProperties;
import io.github.atengk.boot.pay.config.properties.WechatMerchantProperties;

import java.util.Optional;

/**
 * 动态商户与应用配置按需加载 SPI
 * <p>
 * 面向多租户 SaaS 或外部配置中心/数据库托管支付凭据场景：当 {@code NamedMerchantRegistry}
 * 本地静态映射与动态缓存均未命中 {@code merchantKey} 时，按需懒加载对应渠道商户配置。
 * </p>
 * <p>
 * 默认方法返回 {@link Optional#empty()}，仅接入单一支付渠道的业务方无需实现无关渠道方法。
 * 若在多租户场景下启用了异步回调且关闭了默认回退（{@code fallback-to-default=false}），
 * 请在回调路由或上下文中传入与本提供器一致的规范 {@code merchantKey}（或在本实现中同时兼容原生产号检索）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public interface PayMerchantConfigProvider {

    /**
     * 按规范商户路由键按需加载微信支付商户配置
     *
     * @param merchantKey 规范商户路由键（已去除首尾空白）
     * @return 微信商户配置，若当前提供器未托管或商户已停用则返回 {@link Optional#empty()}
     */
    default Optional<WechatMerchantProperties> loadWechatMerchant(String merchantKey) {
        return Optional.empty();
    }

    /**
     * 按规范应用路由键按需加载支付宝应用配置
     *
     * @param merchantKey 规范应用路由键（已去除首尾空白）
     * @return 支付宝应用配置，若当前提供器未托管或应用已停用则返回 {@link Optional#empty()}
     */
    default Optional<AlipayAppProperties> loadAlipayApp(String merchantKey) {
        return Optional.empty();
    }
}
