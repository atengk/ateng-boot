package io.github.atengk.boot.sample.workflow.config;

import io.github.atengk.boot.sample.workflow.vo.WorkflowEventSummaryVO;
import io.github.atengk.boot.workflow.event.CcCreatedEvent;
import io.github.atengk.boot.workflow.event.ProcessCompletedEvent;
import io.github.atengk.boot.workflow.event.TaskCompletedEvent;
import io.github.atengk.boot.workflow.event.TaskCreatedEvent;
import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 事务提交后工作流领域事件监听收集器（有界并发安全存储，零 synchronized）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
public class SampleWorkflowEventRecorder {

    private static final int MAX_EVENTS = 500;

    private final ConcurrentLinkedDeque<WorkflowEventSummaryVO> events = new ConcurrentLinkedDeque<>();
    private final AtomicInteger sizeCounter = new AtomicInteger(0);

    /**
     * 监听所有事务提交后派发的工作流领域事件并记录结构化摘要
     *
     * @param event 轻量工作流领域事件
     */
    @EventListener
    public void onWorkflowEvent(WorkflowEvent event) {
        if (event == null) {
            return;
        }
        WorkflowEventSummaryVO.WorkflowEventSummaryVOBuilder builder = WorkflowEventSummaryVO.builder()
                .eventType(event.getClass().getSimpleName())
                .tenantId(event.getTenantId())
                .instanceId(event.getInstanceId())
                .processKey(event.getProcessKey())
                .versionNo(event.getVersionNo())
                .businessKey(event.getBusinessKey())
                .operatorId(event.getOperatorId())
                .occurredAt(event.getOccurredAt());

        if (event instanceof TaskCreatedEvent e) {
            builder.taskId(e.getTaskId())
                    .nodeId(e.getNodeId())
                    .detail("指派待办给: " + e.getAssigneeId() + " (" + e.getSignType() + ")");
        } else if (event instanceof TaskCompletedEvent e) {
            builder.taskId(e.getTaskId())
                    .nodeId(e.getNodeId())
                    .detail("执行动作: " + e.getActionType());
        } else if (event instanceof ProcessCompletedEvent e) {
            builder.detail("终态归档: " + e.getFinalStatus());
        } else if (event instanceof CcCreatedEvent e) {
            builder.taskId(e.getTaskId())
                    .nodeId(e.getNodeId())
                    .detail("抄送接收人: " + e.getReceiverIds());
        } else {
            builder.detail("流程启动或重提");
        }

        events.addFirst(builder.build());
        if (sizeCounter.incrementAndGet() > MAX_EVENTS) {
            if (events.pollLast() != null) {
                sizeCounter.decrementAndGet();
            } else {
                sizeCounter.set(events.size());
            }
        }
    }

    /**
     * 按流程实例过滤最近捕获的提交后事件（按发生时间正序返回）
     *
     * @param tenantId   租户标识
     * @param instanceId 实例 ID（为 null 返回该租户下全部记录）
     * @return 结构化事件摘要列表
     */
    public List<WorkflowEventSummaryVO> listEvents(String tenantId, Long instanceId) {
        List<WorkflowEventSummaryVO> matched = new ArrayList<>();
        for (WorkflowEventSummaryVO item : events) {
            if (tenantId != null && !Objects.equals(tenantId, item.getTenantId())) {
                continue;
            }
            if (instanceId == null || Objects.equals(instanceId, item.getInstanceId())) {
                matched.add(item);
            }
        }
        List<WorkflowEventSummaryVO> chronological = new ArrayList<>(matched.size());
        for (int i = matched.size() - 1; i >= 0; i--) {
            chronological.add(matched.get(i));
        }
        return chronological;
    }

    /**
     * 清空已记录的事件缓存（供测试隔离清理使用）
     */
    public void clear() {
        events.clear();
        sizeCounter.set(0);
    }
}
