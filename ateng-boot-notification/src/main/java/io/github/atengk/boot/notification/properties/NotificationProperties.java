package io.github.atengk.boot.notification.properties;

import io.github.atengk.boot.notification.model.CardActionFallbackStrategy;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ateng-boot 协同通知全局配置属性
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.notification")
public class NotificationProperties {

    /**
     * 是否启用协同通知基础设施，默认开启
     */
    private boolean enabled = true;

    /**
     * 默认通知渠道名称，未显式指定渠道时默认投递至此通道
     */
    private String defaultChannel = "ops-alert";

    /**
     * 全局默认网络建立连接超时，默认 3 秒
     */
    private Duration connectTimeout = Duration.ofSeconds(3);

    /**
     * 全局默认网络读取超时，默认 5 秒
     */
    private Duration readTimeout = Duration.ofSeconds(5);

    /**
     * 单张图片消息最大允许体积上限，默认 2MB（对齐企业微信官方图片大小限制并防御 OOM）
     */
    private DataSize maxImageSize = DataSize.ofMegabytes(2);

    /**
     * 无按钮且无跳转链接的 CardMessage 在企微/钉钉平台降级适配策略，默认 DOWNGRADE_TO_MARKDOWN（降级为原生 Markdown 消除伪造官网链接）
     */
    private CardActionFallbackStrategy cardActionFallbackStrategy = CardActionFallbackStrategy.DOWNGRADE_TO_MARKDOWN;

    /**
     * 是否在消息体清洗阶段默认中和正文中未授权的 {@code <@all>} / {@code <@userId>} / {@code <at>} 提及标签，默认开启
     */
    private boolean sanitizeUntrustedMentions = true;

    /**
     * 动态渠道注册中心有界 LRU+TTL 与 Redis 集群热驱逐配置
     */
    @NestedConfigurationProperty
    private NotificationRegistryProperties registry = new NotificationRegistryProperties();

    /**
     * 客户端主动频控配置
     */
    @NestedConfigurationProperty
    private NotificationRateLimitProperties rateLimit = new NotificationRateLimitProperties();

    /**
     * 声明式异常告警与防风暴抑制配置
     */
    @NestedConfigurationProperty
    private NotificationAlertProperties alert = new NotificationAlertProperties();

    /**
     * 多命名渠道配置映射表 (channelName -> NotificationChannelProperties)
     */
    private Map<String, NotificationChannelProperties> channels = new LinkedHashMap<>();
}
