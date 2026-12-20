package io.github.atengk.boot.workflow.spi.repository;

import io.github.atengk.boot.workflow.model.domain.TaskHistory;

import java.util.List;

/**
 * 只追加不可变审批审计流水纯仓储 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface TaskHistoryRepository {

    TaskHistory save(TaskHistory history);

    List<TaskHistory> saveBatch(List<TaskHistory> histories);

    List<TaskHistory> listByInstanceId(String tenantId, Long instanceId);
}
