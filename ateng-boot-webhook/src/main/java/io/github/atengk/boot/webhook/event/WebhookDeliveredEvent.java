package io.github.atengk.boot.webhook.event;

import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Objects;

/**
 * Webhook 单次物理投递完成领域事件（零凭据安全审计事件）
 * <p>
 * 仅携带脱敏后的不可变 {@link WebhookDeliveryResult} 回执与发生时刻，绝不暴露签名密钥或完整鉴权 URL，
 * 可通过 {@code ateng.boot.webhook.events.enabled=false} 关闭发布。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public class WebhookDeliveredEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 结构化投递回执（已脱敏，零密钥）
     */
    private final WebhookDeliveryResult result;

    /**
     * 事件发生 UTC 时刻
     */
    private final Instant occurredAt;

    /**
     * 构建投递完成领域事件
     *
     * @param source 事件源对象
     * @param result 结构化投递回执（非空）
     */
    public WebhookDeliveredEvent(Object source, WebhookDeliveryResult result) {
        super(source);
        this.result = Objects.requireNonNull(result, "result 不能为空");
        this.occurredAt = result.getOccurredAt() != null ? result.getOccurredAt() : Instant.now();
    }

    @Override
    public String toString() {
        return "WebhookDeliveredEvent{"
                + "result=" + result
                + ", occurredAt=" + occurredAt
                + '}';
    }
}
