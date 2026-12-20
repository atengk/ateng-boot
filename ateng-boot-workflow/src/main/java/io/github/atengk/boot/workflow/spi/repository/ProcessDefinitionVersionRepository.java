package io.github.atengk.boot.workflow.spi.repository;

import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;

import java.util.List;

/**
 * 不可变流程发布版本快照纯仓储 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface ProcessDefinitionVersionRepository {

    ProcessDefinitionVersion save(ProcessDefinitionVersion version);

    ProcessDefinitionVersion findByProcessKeyAndVersion(String tenantId, String processKey, Integer versionNo);

    ProcessDefinitionVersion findLatestByProcessKey(String tenantId, String processKey);

    List<ProcessDefinitionVersion> listByProcessKey(String tenantId, String processKey);
}
