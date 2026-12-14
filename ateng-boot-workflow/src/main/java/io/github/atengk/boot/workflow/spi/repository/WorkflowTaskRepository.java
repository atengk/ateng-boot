package io.github.atengk.boot.workflow.spi.repository;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;

import java.util.Collection;
import java.util.List;

/**
 * 人工待办任务纯仓储 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface WorkflowTaskRepository {

    WorkflowTask save(WorkflowTask task);

    List<WorkflowTask> saveBatch(List<WorkflowTask> tasks);

    WorkflowTask findById(String tenantId, Long id);

    List<WorkflowTask> listByInstanceId(String tenantId, Long instanceId);

    List<WorkflowTask> listByTokenId(String tenantId, Long instanceId, Long tokenId);

    List<WorkflowTask> listPendingByInstanceId(String tenantId, Long instanceId);

    List<WorkflowTask> listPendingByNodeId(String tenantId, Long instanceId, String nodeId);

    boolean compareAndUpdate(WorkflowTask task, WorkflowTaskStatus expectedStatus, Integer expectedVersion);

    int cancelPendingByNodeExceptTask(String tenantId, Long instanceId, String nodeId, Long excludeTaskId, String operatorId);

    int cancelPendingByTokenExceptTask(String tenantId, Long instanceId, Long tokenId, Long excludeTaskId, String operatorId);

    int cancelPendingByTokenIds(String tenantId, Long instanceId, Collection<Long> tokenIds, String operatorId);

    int cancelAllPendingByInstanceId(String tenantId, Long instanceId, String operatorId);

    PageResult<WorkflowTask> findTodoPage(String tenantId, WorkflowTaskQuery query);

    PageResult<WorkflowTask> findDonePage(String tenantId, WorkflowTaskQuery query);
}
