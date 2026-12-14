package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 默认工作流领域事件发布器（委托 Spring ApplicationEventPublisher 并遵守事务提交后派发语义）
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class DefaultWorkflowEventPublisher implements WorkflowEventPublisher {

    private final ApplicationEventPublisher eventPublisher;

    public DefaultWorkflowEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void publish(WorkflowEvent event) {
        if (event == null || eventPublisher == null) {
            return;
        }
        TransactionUtil.executeAfterCommit(() -> eventPublisher.publishEvent(event));
    }
}
