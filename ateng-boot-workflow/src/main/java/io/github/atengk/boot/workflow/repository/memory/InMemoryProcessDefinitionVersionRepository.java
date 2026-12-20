package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionVersionRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 内存参考实现：不可变流程发布版本快照仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryProcessDefinitionVersionRepository implements ProcessDefinitionVersionRepository {

    private final InMemoryWorkflowStore store;

    public InMemoryProcessDefinitionVersionRepository(InMemoryWorkflowStore store) {
        this.store = store;
    }

    @Override
    public ProcessDefinitionVersion save(ProcessDefinitionVersion version) {
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            ProcessDefinitionVersion copy = JsonUtil.deepClone(version);
            copy.setId(store.ensureId(copy.getId()));
            if (copy.getCreateTime() == null) {
                copy.setCreateTime(now);
            }
            copy.setUpdateTime(now);
            return store.putBounded(store.versions, copy.getId(), copy);
        });
    }

    @Override
    public ProcessDefinitionVersion findByProcessKeyAndVersion(String tenantId, String processKey, Integer versionNo) {
        if (!StringUtils.hasText(processKey) || versionNo == null) {
            return null;
        }
        return store.inLock(() -> store.versions.values().stream()
                .filter(v -> InMemoryWorkflowStore.sameTenant(tenantId, v.getTenantId()))
                .filter(v -> Objects.equals(processKey, v.getProcessKey()))
                .filter(v -> Objects.equals(versionNo, v.getVersionNo()))
                .findFirst()
                .map(JsonUtil::deepClone)
                .orElse(null));
    }

    @Override
    public ProcessDefinitionVersion findLatestByProcessKey(String tenantId, String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return null;
        }
        return store.inLock(() -> store.versions.values().stream()
                .filter(v -> InMemoryWorkflowStore.sameTenant(tenantId, v.getTenantId()))
                .filter(v -> Objects.equals(processKey, v.getProcessKey()))
                .max(Comparator.comparing(ProcessDefinitionVersion::getVersionNo, Comparator.nullsFirst(Integer::compareTo)))
                .map(JsonUtil::deepClone)
                .orElse(null));
    }

    @Override
    public List<ProcessDefinitionVersion> listByProcessKey(String tenantId, String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.versions.values().stream()
                .filter(v -> InMemoryWorkflowStore.sameTenant(tenantId, v.getTenantId()))
                .filter(v -> Objects.equals(processKey, v.getProcessKey()))
                .sorted(Comparator.comparing(ProcessDefinitionVersion::getVersionNo, Comparator.nullsLast(Comparator.reverseOrder())))
                .map(JsonUtil::deepClone)
                .toList());
    }
}
