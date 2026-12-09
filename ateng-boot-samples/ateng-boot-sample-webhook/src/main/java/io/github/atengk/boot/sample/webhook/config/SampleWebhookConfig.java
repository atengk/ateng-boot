package io.github.atengk.boot.sample.webhook.config;

import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Sample 工程离线 DNS Rebinding 演示与扩展装配配置
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Configuration(proxyBeanMethods = false)
public class SampleWebhookConfig {

    /**
     * 离线模式下模拟 DNS Rebinding 混合记录域名解析（{@code rebind-demo.invalid} 混入云元数据地址，触发整批 Fail-Closed 拦截）
     *
     * @return 自定义 {@link WebhookDnsResolver}
     */
    @Bean
    @Profile("!local")
    public WebhookDnsResolver sampleWebhookDnsResolver() {
        WebhookDnsResolver systemDefault = WebhookDnsResolver.systemDefault();
        return host -> {
            if (host == null) {
                throw new UnknownHostException("目标主机为空");
            }
            String normalized = host.trim().toLowerCase(Locale.ROOT);
            if ("rebind-demo.invalid".equals(normalized)) {
                return new InetAddress[]{
                        InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34}),
                        InetAddress.getByAddress(host, new byte[]{(byte) 169, (byte) 254, (byte) 169, (byte) 254})
                };
            }
            if ("internal-demo.invalid".equals(normalized)) {
                return new InetAddress[]{
                        InetAddress.getByAddress(host, new byte[]{10, 10, 0, 8})
                };
            }
            return systemDefault.resolve(host);
        };
    }
}
