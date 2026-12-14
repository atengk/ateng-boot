package io.github.atengk.boot.workflow.spi.repository;

import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;

import java.util.List;

/**
 * 流程执行令牌纯仓储 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface ExecutionTokenRepository {

    ExecutionToken save(ExecutionToken token);

    List<ExecutionToken> saveBatch(List<ExecutionToken> tokens);

    ExecutionToken findById(String tenantId, Long id);

    List<ExecutionToken> listByInstanceId(String tenantId, Long instanceId);

    List<ExecutionToken> listOpenByInstanceId(String tenantId, Long instanceId);

    boolean compareAndUpdate(ExecutionToken token, ExecutionTokenStatus expectedStatus, Integer expectedVersion);

    int cancelAllOpenByInstanceId(String tenantId, Long instanceId, String operatorId);
}
