package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;

/**
 * 工作流生命周期轻量领域事件发布器 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface WorkflowEventPublisher {

    /**
     * 发布工作流领域事件（默认于事务提交成功后派发）
     *
     * @param event 工作流轻量事件
     */
    void publish(WorkflowEvent event);
}
