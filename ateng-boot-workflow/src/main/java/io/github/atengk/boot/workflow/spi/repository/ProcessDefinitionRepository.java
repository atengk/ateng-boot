package io.github.atengk.boot.workflow.spi.repository;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.request.ProcessDefinitionQuery;

/**
 * 流程定义主模板纯仓储 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface ProcessDefinitionRepository {

    ProcessDefinition save(ProcessDefinition definition);

    ProcessDefinition findById(String tenantId, Long id);

    ProcessDefinition findByProcessKey(String tenantId, String processKey);

    boolean updateWithVersion(ProcessDefinition definition, Integer expectedVersion);

    boolean softDeleteWithVersion(String tenantId, Long id, Integer expectedVersion, String operatorId);

    PageResult<ProcessDefinition> findPage(String tenantId, ProcessDefinitionQuery query);
}
