package io.github.atengk.boot.observability.health;

import io.github.atengk.boot.notification.channel.NotificationChannel;
import io.github.atengk.boot.notification.channel.NotificationChannelRegistry;
import io.github.atengk.boot.notification.model.Platform;
import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.context.support.StaticApplicationContext;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * NotificationSafeHealthIndicator 单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("NotificationSafeHealthIndicator 协同通知安全健康探针单元测试")
class NotificationSafeHealthIndicatorTest {

    @Test
    @DisplayName("未装配 NotificationChannelRegistry 时安全返回 UNKNOWN 且默认 60s 缓存")
    void shouldReturnUnknownWhenRegistryAbsent() {
        StaticApplicationContext context = new StaticApplicationContext();
        context.refresh();

        NotificationSafeHealthIndicator indicator = new NotificationSafeHealthIndicator(
                context.getBeanProvider(NotificationChannelRegistry.class)
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(indicator.getCacheTtl()).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("静态通知渠道为空时默认返回 UNKNOWN；开启 ignore-when-empty=true 后返回 UP 与 mode=dynamic-only")
    void shouldHandleEmptyChannelsAccordingToIgnoreWhenEmpty() {
        NotificationChannelRegistry emptyRegistry = new NotificationChannelRegistry();
        StaticApplicationContext context = new StaticApplicationContext();
        context.registerBean(NotificationChannelRegistry.class, () -> emptyRegistry);
        context.refresh();

        // 默认行为：返回 UNKNOWN
        NotificationSafeHealthIndicator defaultIndicator = new NotificationSafeHealthIndicator(
                context.getBeanProvider(NotificationChannelRegistry.class)
        );
        Health defaultHealth = defaultIndicator.health();
        assertThat(defaultHealth.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(defaultHealth.getDetails()).containsEntry("channelCount", 0);

        // 开启 ignore-when-empty=true：零外呼返回 UP + mode=dynamic-only
        ObservabilityProperties props = new ObservabilityProperties();
        props.getHealth().getNotification().setIgnoreWhenEmpty(true);
        NotificationSafeHealthIndicator dynamicOnlyIndicator = new NotificationSafeHealthIndicator(
                context.getBeanProvider(NotificationChannelRegistry.class),
                props
        );
        Health upHealth = dynamicOnlyIndicator.health();
        assertThat(upHealth.getStatus()).isEqualTo(Status.UP);
        assertThat(upHealth.getDetails())
                .containsEntry("mode", "dynamic-only")
                .containsEntry("channelCount", 0);
    }

    @Test
    @DisplayName("存在有效静态通知渠道时零外呼校验通过并返回 UP，且 Webhook 与 Secret 完整脱敏")
    @SuppressWarnings("unchecked")
    void shouldReturnUpWithMaskedWebhookWhenChannelsValid() {
        NotificationChannelRegistry registry = new NotificationChannelRegistry("ops-dingtalk");
        registry.register(NotificationChannel.builder()
                .name("ops-dingtalk")
                .platform(Platform.DINGTALK)
                .webhook("https://example.invalid/robot/send?access_token=mock_token_1234567890")
                .secret("SEC_MOCK_SECRET_NEVER_LEAK")
                .build());
        registry.register(NotificationChannel.builder()
                .name("alert-wecom")
                .platform(Platform.WECOM)
                .webhook("https://example.invalid/cgi-bin/webhook/send?key=mock_wecom_key_987654")
                .build());

        StaticApplicationContext context = new StaticApplicationContext();
        context.registerBean(NotificationChannelRegistry.class, () -> registry);
        context.refresh();

        ObservabilityProperties props = new ObservabilityProperties();
        props.getHealth().getNotification().setCacheTtl(Duration.ZERO);
        NotificationSafeHealthIndicator indicator = new NotificationSafeHealthIndicator(
                context.getBeanProvider(NotificationChannelRegistry.class),
                props
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails())
                .containsEntry("channelCount", 2)
                .containsEntry("healthyCount", 2)
                .containsEntry("unhealthyCount", 0);

        String detailsText = health.getDetails().toString();
        assertThat(detailsText).doesNotContain("mock_token_1234567890");
        assertThat(detailsText).doesNotContain("mock_wecom_key_987654");
        assertThat(detailsText).doesNotContain("SEC_MOCK_SECRET_NEVER_LEAK");

        Map<String, Map<String, Object>> channels = (Map<String, Map<String, Object>>) health.getDetails().get("channels");
        assertThat(channels).containsKeys("ops-dingtalk", "alert-wecom");
        assertThat(channels.get("ops-dingtalk"))
                .containsEntry("platform", "DINGTALK")
                .containsEntry("secretConfigured", true)
                .containsEntry("status", "UP");
        assertThat(channels.get("alert-wecom"))
                .containsEntry("platform", "WECOM")
                .containsEntry("secretConfigured", false)
                .containsEntry("status", "UP");
    }

    @Test
    @DisplayName("任一静态通知渠道平台或 Webhook 配置缺失时返回 DOWN")
    @SuppressWarnings("unchecked")
    void shouldReturnDownWhenChannelConfigIncomplete() {
        NotificationChannelRegistry registry = mock(NotificationChannelRegistry.class);
        NotificationChannel brokenChannel = mock(NotificationChannel.class);
        when(brokenChannel.getName()).thenReturn("broken-channel");
        when(brokenChannel.getPlatform()).thenReturn(null);
        when(brokenChannel.getWebhook()).thenReturn("   ");
        when(brokenChannel.getSecret()).thenReturn(null);

        Map<String, NotificationChannel> channelsMap = new LinkedHashMap<>();
        channelsMap.put("broken-channel", brokenChannel);
        when(registry.getAll()).thenReturn(Collections.unmodifiableMap(channelsMap));

        StaticApplicationContext context = new StaticApplicationContext();
        context.registerBean(NotificationChannelRegistry.class, () -> registry);
        context.refresh();

        NotificationSafeHealthIndicator indicator = new NotificationSafeHealthIndicator(
                context.getBeanProvider(NotificationChannelRegistry.class),
                Duration.ofSeconds(2),
                Duration.ZERO,
                false,
                null
        );

        Health health = indicator.health();
        assertThat(health.getStatus()).isEqualTo(Status.DOWN);
        assertThat(health.getDetails())
                .containsEntry("channelCount", 1)
                .containsEntry("healthyCount", 0)
                .containsEntry("unhealthyCount", 1);

        Map<String, Map<String, Object>> channels = (Map<String, Map<String, Object>>) health.getDetails().get("channels");
        assertThat(channels.get("broken-channel")).containsEntry("status", "DOWN");
    }
}
