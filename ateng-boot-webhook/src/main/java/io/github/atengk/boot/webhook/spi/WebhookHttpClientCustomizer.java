package io.github.atengk.boot.webhook.spi;

import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;

/**
 * Webhook 物理隔离 Apache HttpClient 5 客户端定制扩展 SPI
 * <p>
 * 允许宿主应用在不覆写自动装配与安全 DnsResolver 的前提下，对客户端构建器与连接池管理器执行深度微调。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface WebhookHttpClientCustomizer {

    /**
     * 定制底层 Apache HttpClient 5 构建器与池化连接管理器构建器
     *
     * @param clientBuilder            Apache HttpClient 5 客户端构建器
     * @param connectionManagerBuilder 池化连接管理器构建器
     */
    void customize(HttpClientBuilder clientBuilder, PoolingHttpClientConnectionManagerBuilder connectionManagerBuilder);
}
