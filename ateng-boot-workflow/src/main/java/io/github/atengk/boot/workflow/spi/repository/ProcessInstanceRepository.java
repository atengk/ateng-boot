package io.github.atengk.boot.workflow.spi.repository;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.request.ProcessInstanceQuery;

/**
 * 流程实例纯仓储 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface ProcessInstanceRepository {

    ProcessInstance save(ProcessInstance instance);

    ProcessInstance findById(String tenantId, Long id);

    boolean updateWithVersion(ProcessInstance instance, ProcessInstanceStatus expectedStatus, Integer expectedVersion);

    boolean existsActiveByBusinessKey(String tenantId, String processKey, String businessKey);

    boolean existsActiveByProcessDefId(String tenantId, Long processDefId);

    PageResult<ProcessInstance> findPage(String tenantId, ProcessInstanceQuery query);
}
