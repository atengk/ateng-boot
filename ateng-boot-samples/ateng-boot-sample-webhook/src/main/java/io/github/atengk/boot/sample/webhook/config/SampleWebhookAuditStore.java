package io.github.atengk.boot.sample.webhook.config;

import io.github.atengk.boot.sample.webhook.vo.DeadLetterSummaryVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookAuditRecordVO;
import io.github.atengk.boot.webhook.event.WebhookDeadLetterEvent;
import io.github.atengk.boot.webhook.event.WebhookDeliveredEvent;
import io.github.atengk.boot.webhook.model.WebhookDeadLetter;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.github.atengk.boot.webhook.spi.WebhookDeadLetterHandler;
import io.github.atengk.boot.webhook.spi.WebhookDeliveryListener;
import org.slf4j.MDC;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Sample 工程投递回执监听、死信存档与 Spring 领域事件安全审计仓库
 * <p>
 * 全部共享状态基于 {@link ReentrantLock} 与有界双端队列护卫，确保 JDK 21+ 虚拟线程零 Pinning 且防内存无界增长。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Component
@Order(100)
public class SampleWebhookAuditStore implements WebhookDeliveryListener, WebhookDeadLetterHandler {

    private static final int MAX_RECORDS = 100;

    private final ReentrantLock lock = new ReentrantLock();
    private final Deque<WebhookAuditRecordVO> auditRecords = new ArrayDeque<>(MAX_RECORDS);
    private final Deque<WebhookDeadLetter> deadLetters = new ArrayDeque<>(MAX_RECORDS);
    private final AtomicInteger deliveredEventCount = new AtomicInteger(0);
    private final AtomicInteger deadLetterEventCount = new AtomicInteger(0);

    @Override
    public void onDeliveryCompleted(WebhookDeliveryResult result) {
        if (result == null) {
            return;
        }
        WebhookAuditRecordVO vo = WebhookAuditRecordVO.builder()
                .deliveryId(result.getDeliveryId())
                .eventId(result.getEventId())
                .eventType(result.getEventType())
                .endpointId(result.getEndpointId())
                .maskedTargetUrl(result.getMaskedTargetUrl())
                .status(result.getStatus())
                .failureCategory(result.getFailureCategory())
                .httpStatus(result.getHttpStatus())
                .attempt(result.getAttempt())
                .maxAttempts(result.getMaxAttempts())
                .localTraceId(MDC.get("traceId"))
                .occurredAt(result.getOccurredAt())
                .build();
        lock.lock();
        try {
            while (auditRecords.size() >= MAX_RECORDS) {
                auditRecords.removeLast();
            }
            auditRecords.addFirst(vo);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public void handleDeadLetter(WebhookDeadLetter deadLetter) {
        if (deadLetter == null) {
            return;
        }
        lock.lock();
        try {
            while (deadLetters.size() >= MAX_RECORDS) {
                deadLetters.removeLast();
            }
            deadLetters.addFirst(deadLetter);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 监听零凭据投递完成领域事件
     *
     * @param event 投递完成事件
     */
    @EventListener
    public void onDeliveredEvent(WebhookDeliveredEvent event) {
        if (event != null) {
            deliveredEventCount.incrementAndGet();
        }
    }

    /**
     * 监听零凭据死信终态领域事件
     *
     * @param event 死信事件
     */
    @EventListener
    public void onDeadLetterEvent(WebhookDeadLetterEvent event) {
        if (event != null) {
            deadLetterEventCount.incrementAndGet();
        }
    }

    /**
     * 获取最新审计回执记录快照列表
     *
     * @return 只读审计回执列表
     */
    public List<WebhookAuditRecordVO> listAuditRecords() {
        lock.lock();
        try {
            return Collections.unmodifiableList(new ArrayList<>(auditRecords));
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 获取最新死信快照视图列表（已脱敏，不含签名密钥）
     *
     * @return 只读死信摘要视图列表
     */
    public List<DeadLetterSummaryVO> listDeadLetters() {
        lock.lock();
        try {
            List<DeadLetterSummaryVO> list = new ArrayList<>(deadLetters.size());
            for (WebhookDeadLetter dlq : deadLetters) {
                list.add(DeadLetterSummaryVO.from(dlq));
            }
            return Collections.unmodifiableList(list);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 按 {@code deliveryId} 查找死信快照（若传入为空则返回最新一条）
     *
     * @param deliveryId 投递唯一标识（可为 null）
     * @return 匹配的 {@link WebhookDeadLetter}，未命中返回 null
     */
    public WebhookDeadLetter findDeadLetter(String deliveryId) {
        lock.lock();
        try {
            if (deliveryId == null || deliveryId.isBlank()) {
                return deadLetters.peekFirst();
            }
            String trimmed = deliveryId.trim();
            for (WebhookDeadLetter dlq : deadLetters) {
                if (trimmed.equals(dlq.getDeliveryId())) {
                    return dlq;
                }
            }
            return null;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 获取已捕获的 {@link WebhookDeliveredEvent} 领域事件数量
     *
     * @return 事件计数
     */
    public int getDeliveredEventCount() {
        return deliveredEventCount.get();
    }

    /**
     * 获取已捕获的 {@link WebhookDeadLetterEvent} 死信事件数量
     *
     * @return 死信事件计数
     */
    public int getDeadLetterEventCount() {
        return deadLetterEventCount.get();
    }

    /**
     * 清空全部测试审计记录（供集成测试隔离现场使用）
     */
    public void clear() {
        deliveredEventCount.set(0);
        deadLetterEventCount.set(0);
        lock.lock();
        try {
            auditRecords.clear();
            deadLetters.clear();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}
