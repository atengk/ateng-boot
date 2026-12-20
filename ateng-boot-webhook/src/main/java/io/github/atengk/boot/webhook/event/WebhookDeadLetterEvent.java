package io.github.atengk.boot.webhook.event;

import io.github.atengk.boot.webhook.model.WebhookDeadLetter;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Objects;

/**
 * Webhook 投递进入死信终态领域事件（零凭据安全审计事件）
 * <p>
 * 当不可重试错误发生或达到最大尝试次数进入死信时触发，方便宿主应用异步对接告警中心或死信监控看板，
 * 可通过 {@code ateng.boot.webhook.events.enabled=false} 关闭发布。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public class WebhookDeadLetterEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 不可变死信快照（已脱敏，零密钥）
     */
    private final WebhookDeadLetter deadLetter;

    /**
     * 死信事件发生 UTC 时刻
     */
    private final Instant occurredAt;

    /**
     * 构建死信终态领域事件
     *
     * @param source     事件源对象
     * @param deadLetter 不可变死信快照（非空）
     */
    public WebhookDeadLetterEvent(Object source, WebhookDeadLetter deadLetter) {
        super(source);
        this.deadLetter = Objects.requireNonNull(deadLetter, "deadLetter 不能为空");
        this.occurredAt = deadLetter.getOccurredAt() != null ? deadLetter.getOccurredAt() : Instant.now();
    }

    @Override
    public String toString() {
        return "WebhookDeadLetterEvent{"
                + "deadLetter=" + deadLetter
                + ", occurredAt=" + occurredAt
                + '}';
    }
}
