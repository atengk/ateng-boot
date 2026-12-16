package io.github.atengk.boot.pay.config.properties;

import io.github.atengk.boot.pay.autoconfigure.AtengPayAutoConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 支付配置属性绑定与默认值单元测试
 *
 * @author Ateng
 * @since 2026-10-23
 */
class PayPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengPayAutoConfiguration.class));

    @Test
    @DisplayName("默认配置属性装配与生产合理默认值测试")
    void testDefaultProperties() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(PayProperties.class);
            PayProperties properties = context.getBean(PayProperties.class);

            assertThat(properties.isEnabled()).isTrue();
            assertThat(properties.getRegistry().isFallbackToDefault()).isTrue();
            assertThat(properties.getRegistry().getDynamicCacheMaxSize()).isEqualTo(1024);
            assertThat(properties.getRegistry().getDynamicCacheTtl()).isEqualTo(Duration.ofMinutes(30));
            assertThat(properties.getRegistry().getNegativeCacheTtl()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.getCallback().getPathPrefix()).isEqualTo("/ateng-pay/callback");
            assertThat(properties.getCallback().getIdempotentTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.getCallback().isAllowDefaultRoute()).isTrue();
            assertThat(properties.getBarcode().getMaxWaitTime()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.getBarcode().getPollInterval()).isEqualTo(Duration.ofSeconds(3));
            assertThat(properties.getBarcode().isAutoCancelOnTimeout()).isTrue();
            assertThat(properties.getTransfer().isEnabled()).isFalse();
            assertThat(properties.getProfitSharing().isEnabled()).isFalse();

            assertThat(properties.getWechat().isEnabled()).isTrue();
            assertThat(properties.getWechat().getDefaultMerchant()).isEqualTo("default");
            assertThat(properties.getWechat().isServiceProviderMode()).isFalse();
            assertThat(properties.getWechat().getHttp().getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getWechat().getHttp().getReadTimeout()).isEqualTo(Duration.ofSeconds(15));
            assertThat(properties.getWechat().getHttp().getWriteTimeout()).isEqualTo(Duration.ofSeconds(15));
            assertThat(properties.getWechat().getReverseRetry().isEnabled()).isTrue();
            assertThat(properties.getWechat().getReverseRetry().getMaxAttempts()).isEqualTo(3);
            assertThat(properties.getWechat().getReverseRetry().getDelay()).isEqualTo(Duration.ofSeconds(1));
            assertThat(properties.getWechat().getReverseRetry().getMultiplier()).isEqualTo(2.0);
            assertThat(properties.getWechat().getReverseRetry().getMaxDelay()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getWechat().getReverseFallback().isEnabled()).isFalse();
            assertThat(properties.getWechat().getReverseFallback().getPaidPolicy())
                    .isEqualTo(WechatPayProperties.ReverseFallbackProperties.PaidPolicy.REJECT);

            assertThat(properties.getAlipay().isEnabled()).isTrue();
            assertThat(properties.getAlipay().getDefaultApp()).isEqualTo("default");
            assertThat(properties.getAlipay().isServiceProviderMode()).isFalse();
            assertThat(properties.getWechat().getHttp().getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getWechat().getDefaultTransferSceneId()).isEqualTo("1000");
            assertThat(properties.getAlipay().getHttp().getConnectTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getAlipay().getHttp().getReadTimeout()).isEqualTo(Duration.ofSeconds(15));
            assertThat(properties.getAlipay().getHttp().getWriteTimeout()).isEqualTo(Duration.ofSeconds(15));
        });
    }

    @Test
    @DisplayName("自定义多商户与自定义超时时间绑定测试")
    void testCustomPropertiesBinding() {
        runner.withPropertyValues(
                "ateng.boot.pay.enabled=true",
                "ateng.boot.pay.registry.fallback-to-default=false",
                "ateng.boot.pay.registry.dynamic-cache-max-size=256",
                "ateng.boot.pay.registry.dynamic-cache-ttl=10m",
                "ateng.boot.pay.registry.negative-cache-ttl=5s",
                "ateng.boot.pay.callback.path-prefix=/custom/pay/callback",
                "ateng.boot.pay.callback.idempotent-timeout=30s",
                "ateng.boot.pay.callback.allow-default-route=false",
                "ateng.boot.pay.barcode.max-wait-time=45s",
                "ateng.boot.pay.barcode.poll-interval=5s",
                "ateng.boot.pay.barcode.auto-cancel-on-timeout=false",
                "ateng.boot.pay.transfer.enabled=true",
                "ateng.boot.pay.profit-sharing.enabled=true",
                "ateng.boot.pay.wechat.default-merchant=store1",
                "ateng.boot.pay.wechat.default-transfer-scene-id=1005",
                "ateng.boot.pay.wechat.merchants.store1.app-id=wx1234567890",
                "ateng.boot.pay.wechat.merchants.store1.mch-id=1900000109",
                "ateng.boot.pay.wechat.merchants.store1.api-v3-key=test_api_v3_key_32_bytes_long!!",
                "ateng.boot.pay.wechat.merchants.store1.wechat-pay-public-key-path=classpath:certs/test_public_key.pem",
                "ateng.boot.pay.wechat.merchants.store1.sub-mch-id=sub999",
                "ateng.boot.pay.wechat.http.connect-timeout=2s",
                "ateng.boot.pay.wechat.http.read-timeout=8s",
                "ateng.boot.pay.wechat.http.write-timeout=10s",
                "ateng.boot.pay.wechat.reverse-retry.enabled=false",
                "ateng.boot.pay.wechat.reverse-retry.max-attempts=4",
                "ateng.boot.pay.wechat.reverse-retry.delay=2s",
                "ateng.boot.pay.wechat.reverse-retry.multiplier=1.5",
                "ateng.boot.pay.wechat.reverse-retry.max-delay=8s",
                "ateng.boot.pay.wechat.reverse-fallback.enabled=true",
                "ateng.boot.pay.wechat.reverse-fallback.paid-policy=AUTO_REFUND",
                "ateng.boot.pay.alipay.default-app=app1",
                "ateng.boot.pay.alipay.apps.app1.app-id=2021000000000000",
                "ateng.boot.pay.alipay.apps.app1.app-auth-token=token_abc_123",
                "ateng.boot.pay.alipay.http.connect-timeout=3s",
                "ateng.boot.pay.alipay.http.read-timeout=9s",
                "ateng.boot.pay.alipay.http.write-timeout=12s"
        ).run(context -> {
            assertThat(context).hasSingleBean(PayProperties.class);
            PayProperties properties = context.getBean(PayProperties.class);

            assertThat(properties.getRegistry().isFallbackToDefault()).isFalse();
            assertThat(properties.getRegistry().getDynamicCacheMaxSize()).isEqualTo(256);
            assertThat(properties.getRegistry().getDynamicCacheTtl()).isEqualTo(Duration.ofMinutes(10));
            assertThat(properties.getRegistry().getNegativeCacheTtl()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getCallback().getPathPrefix()).isEqualTo("/custom/pay/callback");
            assertThat(properties.getCallback().getIdempotentTimeout()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.getCallback().isAllowDefaultRoute()).isFalse();
            assertThat(properties.getBarcode().getMaxWaitTime()).isEqualTo(Duration.ofSeconds(45));
            assertThat(properties.getBarcode().getPollInterval()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getBarcode().isAutoCancelOnTimeout()).isFalse();
            assertThat(properties.getTransfer().isEnabled()).isTrue();
            assertThat(properties.getProfitSharing().isEnabled()).isTrue();
            assertThat(properties.getWechat().getDefaultTransferSceneId()).isEqualTo("1005");

            WechatMerchantProperties store1 = properties.getWechat().getMerchants().get("store1");
            assertThat(store1).isNotNull();
            assertThat(store1.getAppId()).isEqualTo("wx1234567890");
            assertThat(store1.getMchId()).isEqualTo("1900000109");
            assertThat(store1.getApiV3Key()).isEqualTo("test_api_v3_key_32_bytes_long!!");
            assertThat(store1.getWechatPayPublicKeyPath()).isEqualTo("classpath:certs/test_public_key.pem");
            assertThat(store1.getSubMchId()).isEqualTo("sub999");

            AlipayAppProperties app1 = properties.getAlipay().getApps().get("app1");
            assertThat(app1).isNotNull();
            assertThat(app1.getAppId()).isEqualTo("2021000000000000");
            assertThat(app1.getAppAuthToken()).isEqualTo("token_abc_123");

            assertThat(properties.getWechat().getHttp().getConnectTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(properties.getWechat().getHttp().getReadTimeout()).isEqualTo(Duration.ofSeconds(8));
            assertThat(properties.getWechat().getHttp().getWriteTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.getWechat().getReverseRetry().isEnabled()).isFalse();
            assertThat(properties.getWechat().getReverseRetry().getMaxAttempts()).isEqualTo(4);
            assertThat(properties.getWechat().getReverseRetry().getDelay()).isEqualTo(Duration.ofSeconds(2));
            assertThat(properties.getWechat().getReverseRetry().getMultiplier()).isEqualTo(1.5);
            assertThat(properties.getWechat().getReverseRetry().getMaxDelay()).isEqualTo(Duration.ofSeconds(8));
            assertThat(properties.getWechat().getReverseFallback().isEnabled()).isTrue();
            assertThat(properties.getWechat().getReverseFallback().getPaidPolicy())
                    .isEqualTo(WechatPayProperties.ReverseFallbackProperties.PaidPolicy.AUTO_REFUND);
            assertThat(properties.getAlipay().getHttp().getConnectTimeout()).isEqualTo(Duration.ofSeconds(3));
            assertThat(properties.getAlipay().getHttp().getReadTimeout()).isEqualTo(Duration.ofSeconds(9));
            assertThat(properties.getAlipay().getHttp().getWriteTimeout()).isEqualTo(Duration.ofSeconds(12));
        });
    }

    @Test
    @DisplayName("全局开关关闭时跳过自动装配测试")
    void testDisabledAutoConfiguration() {
        runner.withPropertyValues("ateng.boot.pay.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(PayProperties.class));
    }
}
