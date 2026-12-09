package io.github.atengk.boot.observability.health;

import io.github.atengk.boot.notification.channel.NotificationChannel;
import io.github.atengk.boot.notification.channel.NotificationChannelRegistry;
import io.github.atengk.boot.notification.util.NotificationDesensitizeUtil;
import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;

import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 协同通知基础设施受管安全健康探针
 * <p>
 * 针对 {@link NotificationChannelRegistry} 中已注册的通知渠道执行纯只读配置完整性检查
 * （平台类型与 Webhook 地址有效性校验，全程 0 次真实外呼 Webhook 请求，Webhook 地址与加签密钥自动脱敏）。
 * 静态通知渠道列表为空时默认返回 {@code UNKNOWN}；当显式配置
 * {@code ateng.boot.observability.health.notification.ignore-when-empty=true} 时，
 * 返回 {@code UP} 与 {@code mode=dynamic-only} 诊断详情以适配纯动态供给部署场景。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class NotificationSafeHealthIndicator extends AbstractSafeHealthIndicator {

    /**
     * 通知探针默认防刷缓存 TTL（60 秒）
     */
    public static final Duration DEFAULT_CACHE_TTL = Duration.ofSeconds(60);

    private final ObjectProvider<NotificationChannelRegistry> registryProvider;
    private final boolean ignoreWhenEmpty;

    public NotificationSafeHealthIndicator(ObjectProvider<NotificationChannelRegistry> registryProvider) {
        this(registryProvider, (ObservabilityProperties) null, null);
    }

    public NotificationSafeHealthIndicator(
            ObjectProvider<NotificationChannelRegistry> registryProvider,
            ObservabilityProperties properties) {
        this(registryProvider, properties, null);
    }

    public NotificationSafeHealthIndicator(
            ObjectProvider<NotificationChannelRegistry> registryProvider,
            ObservabilityProperties properties,
            Executor executor) {
        super(
                (properties != null && properties.getHealth() != null) ? properties.getHealth().getTimeout() : null,
                executor,
                resolveNotificationCacheTtl(properties),
                (properties != null && properties.getHealth() != null) ? properties.getHealth().getDegradedEventCooldown() : null
        );
        this.registryProvider = registryProvider;
        this.ignoreWhenEmpty = properties != null
                && properties.getHealth() != null
                && properties.getHealth().getNotification() != null
                && properties.getHealth().getNotification().isIgnoreWhenEmpty();
    }

    public NotificationSafeHealthIndicator(
            ObjectProvider<NotificationChannelRegistry> registryProvider,
            Duration timeout,
            Duration cacheTtl,
            boolean ignoreWhenEmpty,
            Executor executor) {
        super(timeout, executor, cacheTtl != null ? cacheTtl : DEFAULT_CACHE_TTL, Duration.ZERO);
        this.registryProvider = registryProvider;
        this.ignoreWhenEmpty = ignoreWhenEmpty;
    }

    @Override
    protected String getComponentName() {
        return "notification";
    }

    @Override
    protected void doCheck(Health.Builder builder) throws Exception {
        NotificationChannelRegistry registry = registryProvider != null ? registryProvider.getIfAvailable() : null;
        if (registry == null) {
            builder.unknown().withDetail("message", "未检测到已装配的 NotificationChannelRegistry 实例");
            return;
        }

        Map<String, NotificationChannel> rawChannels = registry.getAll();
        if (rawChannels == null || rawChannels.isEmpty()) {
            applyEmptyChannelsStatus(builder, "未配置静态通知渠道，跳过健康探测");
            return;
        }

        List<NotificationChannel> channels = rawChannels.values().stream()
                .filter(ch -> ch != null && hasText(ch.getName()))
                .sorted(Comparator.comparing(NotificationChannel::getName))
                .toList();

        if (channels.isEmpty()) {
            applyEmptyChannelsStatus(builder, "未配置有效的静态通知渠道，跳过健康探测");
            return;
        }

        Map<String, Object> channelsDetail = new LinkedHashMap<>();
        int healthyCount = 0;
        int unhealthyCount = 0;

        for (NotificationChannel channel : channels) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Notification health probe interrupted");
            }
            Map<String, Object> chInfo = inspectChannelConfig(channel);
            channelsDetail.put(channel.getName(), chInfo);
            if ("UP".equals(chInfo.get("status"))) {
                healthyCount++;
            } else {
                unhealthyCount++;
            }
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("channelCount", channels.size());
        details.put("healthyCount", healthyCount);
        details.put("unhealthyCount", unhealthyCount);
        details.put("channels", channelsDetail);

        if (unhealthyCount == 0) {
            builder.up().withDetails(details);
        } else {
            builder.down()
                    .withDetail("reason", unhealthyCount + " 个通知渠道配置校验失败")
                    .withDetails(details);
        }
    }

    private void applyEmptyChannelsStatus(Health.Builder builder, String unknownMessage) {
        if (ignoreWhenEmpty) {
            builder.up()
                    .withDetail("mode", "dynamic-only")
                    .withDetail("message", "未配置静态通知渠道，已按 ignore-when-empty 忽略健康探测（纯动态供给模式）")
                    .withDetail("channelCount", 0);
            return;
        }
        builder.unknown()
                .withDetail("message", unknownMessage)
                .withDetail("channelCount", 0);
    }

    private Map<String, Object> inspectChannelConfig(NotificationChannel channel) {
        Map<String, Object> info = new LinkedHashMap<>();
        boolean hasPlatform = channel.getPlatform() != null;
        boolean hasWebhook = hasText(channel.getWebhook());
        info.put("platform", hasPlatform ? channel.getPlatform().name() : "UNKNOWN");
        if (hasWebhook) {
            info.put("webhook", NotificationDesensitizeUtil.maskWebhook(channel.getWebhook()));
        }
        info.put("secretConfigured", hasText(channel.getSecret()));

        if (hasPlatform && hasWebhook) {
            info.put("status", "UP");
        } else {
            info.put("status", "DOWN");
            info.put("error", "通知渠道平台类型或 Webhook 地址配置不完整");
        }
        return info;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static Duration resolveNotificationCacheTtl(ObservabilityProperties properties) {
        if (properties != null && properties.getHealth() != null && properties.getHealth().getNotification() != null) {
            Duration notificationTtl = properties.getHealth().getNotification().getCacheTtl();
            if (notificationTtl != null) {
                return notificationTtl;
            }
        }
        return DEFAULT_CACHE_TTL;
    }
}
