package io.github.atengk.boot.webhook.autoconfigure;

import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.metrics.WebhookMetrics;
import io.github.atengk.boot.webhook.metrics.WebhookMetricsRecorder;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.retry.WebhookBackoffCalculator;
import io.github.atengk.boot.webhook.security.WebhookSafeApacheDnsResolver;
import io.github.atengk.boot.webhook.security.WebhookSecurityPolicy;
import io.github.atengk.boot.webhook.spi.WebhookDeadLetterHandler;
import io.github.atengk.boot.webhook.spi.WebhookDeliveryListener;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import io.github.atengk.boot.webhook.spi.WebhookHttpClientCustomizer;
import io.github.atengk.boot.webhook.spi.WebhookRetryPolicy;
import io.github.atengk.boot.webhook.template.WebhookTemplate;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.time.Clock;
import java.util.concurrent.Executor;

/**
 * Webhook 安全出站基础设施自动装配配置类
 *
 * @author Ateng
 * @since 2026-12-09
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration",
        "io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration"
})
@ConditionalOnProperty(prefix = "ateng.boot.webhook", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WebhookProperties.class)
@Import(AtengWebhookAutoConfiguration.MicrometerWebhookConfiguration.class)
@RequiredArgsConstructor
public class AtengWebhookAutoConfiguration implements InitializingBean {

    private final WebhookProperties properties;

    /**
     * 启动期立即执行全量配置合法性预检（Fail-Fast）
     */
    @Override
    public void afterPropertiesSet() {
        properties.validate();
    }

    /**
     * 注册引擎无关出站域名解析器 SPI（默认基于系统 DNS 解析）
     *
     * @return {@link WebhookDnsResolver} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookDnsResolver.class)
    public WebhookDnsResolver webhookDnsResolver() {
        return WebhookDnsResolver.systemDefault();
    }

    /**
     * 注册目标物理网络地址安全校验器 SPI（默认仅放行公网可达单播地址）
     *
     * @return {@link WebhookHostAddressValidator} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookHostAddressValidator.class)
    public WebhookHostAddressValidator webhookHostAddressValidator() {
        return WebhookHostAddressValidator.publicOnly();
    }

    /**
     * 注册 Webhook SSRF 安全策略引擎
     *
     * @return {@link WebhookSecurityPolicy} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookSecurityPolicy.class)
    public WebhookSecurityPolicy webhookSecurityPolicy() {
        return new WebhookSecurityPolicy(properties);
    }

    /**
     * 注册具备原子地址核验与连接期 IP Pinning 能力的 Apache HttpClient 5 DNS 解析器
     *
     * @param dnsResolver      出站域名解析器
     * @param addressValidator 物理地址安全校验器
     * @param securityPolicy   SSRF 安全策略引擎
     * @return {@link WebhookSafeApacheDnsResolver} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookSafeApacheDnsResolver.class)
    public WebhookSafeApacheDnsResolver webhookSafeApacheDnsResolver(WebhookDnsResolver dnsResolver,
                                                                     WebhookHostAddressValidator addressValidator,
                                                                     WebhookSecurityPolicy securityPolicy) {
        return new WebhookSafeApacheDnsResolver(dnsResolver, addressValidator, securityPolicy);
    }

    /**
     * 注册 Webhook 确定性 UTF-8 JSON 字节序列化器
     *
     * @return {@link WebhookJsonSerializer} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookJsonSerializer.class)
    public WebhookJsonSerializer webhookJsonSerializer() {
        return new WebhookJsonSerializer();
    }

    /**
     * 注册 Webhook 双密钥线缆签名与恒定时间对称验签引擎
     *
     * @param clockProvider 可选时钟源（缺省回退 {@link Clock#systemUTC()}）
     * @return {@link WebhookSigner} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookSigner.class)
    public WebhookSigner webhookSigner(ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return new WebhookSigner(clock);
    }

    /**
     * 注册 Webhook 外部补偿退避延迟计算器
     *
     * @param clockProvider 可选时钟源（缺省回退 {@link Clock#systemUTC()}）
     * @return {@link WebhookBackoffCalculator} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookBackoffCalculator.class)
    public WebhookBackoffCalculator webhookBackoffCalculator(ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return new WebhookBackoffCalculator(properties, clock);
    }

    /**
     * 注册 Webhook 单次投递失败可重试判定策略 SPI
     *
     * @return {@link WebhookRetryPolicy} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookRetryPolicy.class)
    public WebhookRetryPolicy webhookRetryPolicy() {
        return WebhookRetryPolicy.defaultPolicy();
    }

    /**
     * 注册 Webhook 死信归档与告警处理 SPI（默认结构化日志兜底）
     *
     * @return {@link WebhookDeadLetterHandler} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookDeadLetterHandler.class)
    public WebhookDeadLetterHandler webhookDeadLetterHandler() {
        return WebhookDeadLetterHandler.loggingDefault();
    }

    /**
     * 注册物理隔离的 Apache HttpClient 5 传输内核（容器销毁时自动优雅关闭连接池）
     *
     * @param safeDnsResolver     安全 DNS 解析器
     * @param customizersProvider 客户端定制器扩展集合
     * @return {@link WebhookHttpTransport} 实例
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(WebhookHttpTransport.class)
    public WebhookHttpTransport webhookHttpTransport(WebhookSafeApacheDnsResolver safeDnsResolver,
                                                     ObjectProvider<WebhookHttpClientCustomizer> customizersProvider) {
        return new WebhookHttpTransport(properties, safeDnsResolver, customizersProvider.orderedStream().toList());
    }

    /**
     * 注册 Webhook 安全出站唯一编程主门面 {@link WebhookTemplate}
     *
     * @param jsonSerializer         确定性 JSON 序列化器
     * @param signer                 HMAC-SHA256 双密钥签验引擎
     * @param transport              物理隔离传输内核
     * @param securityPolicy         SSRF 安全策略引擎
     * @param safeDnsResolver        安全 DNS 解析器
     * @param backoffCalculator      退避计算器
     * @param retryPolicy            可重试判定策略 SPI
     * @param listenersProvider      投递回执监听器列表（支持 {@code @Order}）
     * @param deadLetterHandler      死信处理器 SPI
     * @param eventPublisherProvider Spring 领域事件发布器提供者
     * @param metricsRecorderProvider 低基数指标记录器提供者
     * @param taskExecutorProvider   受管异步任务执行器提供者
     * @param clockProvider          可选时钟源（缺省回退 {@link Clock#systemUTC()}）
     * @return {@link WebhookTemplate} 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebhookTemplate.class)
    public WebhookTemplate webhookTemplate(WebhookJsonSerializer jsonSerializer,
                                           WebhookSigner signer,
                                           WebhookHttpTransport transport,
                                           WebhookSecurityPolicy securityPolicy,
                                           WebhookSafeApacheDnsResolver safeDnsResolver,
                                           WebhookBackoffCalculator backoffCalculator,
                                           WebhookRetryPolicy retryPolicy,
                                           ObjectProvider<WebhookDeliveryListener> listenersProvider,
                                           WebhookDeadLetterHandler deadLetterHandler,
                                           ObjectProvider<ApplicationEventPublisher> eventPublisherProvider,
                                           ObjectProvider<WebhookMetricsRecorder> metricsRecorderProvider,
                                           ObjectProvider<Executor> taskExecutorProvider,
                                           ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return new WebhookTemplate(
                properties,
                jsonSerializer,
                signer,
                transport,
                securityPolicy,
                safeDnsResolver,
                backoffCalculator,
                retryPolicy,
                listenersProvider.orderedStream().toList(),
                deadLetterHandler,
                eventPublisherProvider.getIfAvailable(),
                metricsRecorderProvider.getIfAvailable(WebhookMetricsRecorder::noop),
                taskExecutorProvider.getIfUnique(),
                clock
        );
    }

    /**
     * Micrometer 低基数度量指标条件装配配置类
     * <p>
     * 仅当类路径存在 {@code MeterRegistry}、容器注册了 {@code MeterRegistry} Bean 且 {@code metrics.enabled=true} 时激活，
     * 通过内部静态类实现与无 Micrometer 环境的物理类隔离，防止引发 {@link NoClassDefFoundError}。
     * </p>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    @ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
    @ConditionalOnProperty(prefix = "ateng.boot.webhook.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class MicrometerWebhookConfiguration {

        @Bean
        @ConditionalOnMissingBean(WebhookMetricsRecorder.class)
        public WebhookMetrics webhookMetrics(io.micrometer.core.instrument.MeterRegistry meterRegistry) {
            return new WebhookMetrics(meterRegistry);
        }
    }
}
