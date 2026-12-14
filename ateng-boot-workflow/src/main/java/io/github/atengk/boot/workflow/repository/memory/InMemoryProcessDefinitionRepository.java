package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.request.ProcessDefinitionQuery;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 内存参考实现：流程定义主模板仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryProcessDefinitionRepository implements ProcessDefinitionRepository {

    private final InMemoryWorkflowStore store;

    public InMemoryProcessDefinitionRepository(InMemoryWorkflowStore store) {
        this.store = store;
    }

    @Override
    public ProcessDefinition save(ProcessDefinition definition) {
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            ProcessDefinition copy = JsonUtil.deepClone(definition);
            copy.setId(store.ensureId(copy.getId()));
            if (copy.getDeleted() == null) {
                copy.setDeleted(0L);
            }
            if (copy.getVersion() == null) {
                copy.setVersion(0);
            }
            if (copy.getCreateTime() == null) {
                copy.setCreateTime(now);
            }
            copy.setUpdateTime(now);
            return store.putBounded(store.definitions, copy.getId(), copy);
        });
    }

    @Override
    public ProcessDefinition findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        return store.inLock(() -> {
            ProcessDefinition def = store.definitions.get(id);
            if (def == null || !Objects.equals(0L, def.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(tenantId, def.getTenantId())) {
                return null;
            }
            return JsonUtil.deepClone(def);
        });
    }

    @Override
    public ProcessDefinition findByProcessKey(String tenantId, String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return null;
        }
        return store.inLock(() -> store.definitions.values().stream()
                .filter(d -> Objects.equals(0L, d.getDeleted()))
                .filter(d -> InMemoryWorkflowStore.sameTenant(tenantId, d.getTenantId()))
                .filter(d -> Objects.equals(processKey, d.getProcessKey()))
                .findFirst()
                .map(JsonUtil::deepClone)
                .orElse(null));
    }

    @Override
    public boolean updateWithVersion(ProcessDefinition definition, Integer expectedVersion) {
        if (definition == null || definition.getId() == null) {
            return false;
        }
        return store.inLock(() -> {
            ProcessDefinition existing = store.definitions.get(definition.getId());
            if (existing == null || !Objects.equals(0L, existing.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(definition.getTenantId(), existing.getTenantId())
                    || !Objects.equals(expectedVersion, existing.getVersion())) {
                return false;
            }
            ProcessDefinition updated = JsonUtil.deepClone(definition);
            updated.setVersion((expectedVersion == null ? 0 : expectedVersion) + 1);
            updated.setUpdateTime(LocalDateTime.now());
            store.putBounded(store.definitions, updated.getId(), updated);
            definition.setVersion(updated.getVersion());
            definition.setUpdateTime(updated.getUpdateTime());
            return true;
        });
    }

    @Override
    public boolean softDeleteWithVersion(String tenantId, Long id, Integer expectedVersion, String operatorId) {
        if (id == null) {
            return false;
        }
        return store.inLock(() -> {
            ProcessDefinition existing = store.definitions.get(id);
            if (existing == null || !Objects.equals(0L, existing.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(tenantId, existing.getTenantId())
                    || !Objects.equals(expectedVersion, existing.getVersion())) {
                return false;
            }
            existing.setDeleted(existing.getId());
            existing.setVersion((expectedVersion == null ? 0 : expectedVersion) + 1);
            existing.setUpdateBy(operatorId);
            existing.setUpdateTime(LocalDateTime.now());
            return true;
        });
    }

    @Override
    public PageResult<ProcessDefinition> findPage(String tenantId, ProcessDefinitionQuery query) {
        return store.inLock(() -> {
            List<ProcessDefinition> filtered = store.definitions.values().stream()
                    .filter(d -> Objects.equals(0L, d.getDeleted()))
                    .filter(d -> InMemoryWorkflowStore.sameTenant(tenantId, d.getTenantId()))
                    .filter(d -> query == null || !StringUtils.hasText(query.getProcessKey())
                            || Objects.equals(query.getProcessKey().trim(), d.getProcessKey()))
                    .filter(d -> query == null || !StringUtils.hasText(query.getCategory())
                            || Objects.equals(query.getCategory().trim(), d.getCategory()))
                    .filter(d -> query == null || query.getStatus() == null
                            || query.getStatus() == d.getStatus())
                    .filter(d -> query == null || !StringUtils.hasText(query.getNameKeyword())
                            || (d.getName() != null && d.getName().contains(query.getNameKeyword().trim())))
                    .sorted(Comparator.comparing(ProcessDefinition::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                    .map(JsonUtil::deepClone)
                    .toList();
            return InMemoryWorkflowStore.paginate(filtered, query);
        });
    }
}
