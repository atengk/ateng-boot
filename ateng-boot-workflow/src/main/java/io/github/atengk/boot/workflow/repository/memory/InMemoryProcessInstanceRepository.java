package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.request.ProcessInstanceQuery;
import io.github.atengk.boot.workflow.spi.repository.ProcessInstanceRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 内存参考实现：流程实例仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryProcessInstanceRepository implements ProcessInstanceRepository {

    private final InMemoryWorkflowStore store;

    public InMemoryProcessInstanceRepository(InMemoryWorkflowStore store) {
        this.store = store;
    }

    @Override
    public ProcessInstance save(ProcessInstance instance) {
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            ProcessInstance copy = JsonUtil.deepClone(instance);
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
            return store.putBounded(store.instances, copy.getId(), copy);
        });
    }

    @Override
    public ProcessInstance findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        return store.inLock(() -> {
            ProcessInstance inst = store.instances.get(id);
            if (inst == null || !Objects.equals(0L, inst.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(tenantId, inst.getTenantId())) {
                return null;
            }
            return JsonUtil.deepClone(inst);
        });
    }

    @Override
    public boolean updateWithVersion(ProcessInstance instance, ProcessInstanceStatus expectedStatus, Integer expectedVersion) {
        if (instance == null || instance.getId() == null) {
            return false;
        }
        return store.inLock(() -> {
            ProcessInstance existing = store.instances.get(instance.getId());
            if (existing == null || !Objects.equals(0L, existing.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(instance.getTenantId(), existing.getTenantId())
                    || (expectedStatus != null && existing.getStatus() != expectedStatus)
                    || !Objects.equals(expectedVersion, existing.getVersion())) {
                return false;
            }
            ProcessInstance updated = JsonUtil.deepClone(instance);
            updated.setVersion((expectedVersion == null ? 0 : expectedVersion) + 1);
            updated.setUpdateTime(LocalDateTime.now());
            store.putBounded(store.instances, updated.getId(), updated);
            instance.setVersion(updated.getVersion());
            instance.setUpdateTime(updated.getUpdateTime());
            return true;
        });
    }

    @Override
    public boolean existsActiveByBusinessKey(String tenantId, String processKey, String businessKey) {
        if (!StringUtils.hasText(processKey) || !StringUtils.hasText(businessKey)) {
            return false;
        }
        return store.inLock(() -> store.instances.values().stream()
                .filter(i -> Objects.equals(0L, i.getDeleted()))
                .filter(i -> InMemoryWorkflowStore.sameTenant(tenantId, i.getTenantId()))
                .filter(i -> Objects.equals(processKey, i.getProcessKey()))
                .filter(i -> Objects.equals(businessKey, i.getBusinessKey()))
                .anyMatch(i -> i.getStatus() != null && i.getStatus().isActive()));
    }

    @Override
    public boolean existsActiveByProcessDefId(String tenantId, Long processDefId) {
        if (processDefId == null) {
            return false;
        }
        return store.inLock(() -> store.instances.values().stream()
                .filter(i -> Objects.equals(0L, i.getDeleted()))
                .filter(i -> InMemoryWorkflowStore.sameTenant(tenantId, i.getTenantId()))
                .filter(i -> Objects.equals(processDefId, i.getProcessDefId()))
                .anyMatch(i -> i.getStatus() != null && i.getStatus().isActive()));
    }

    @Override
    public PageResult<ProcessInstance> findPage(String tenantId, ProcessInstanceQuery query) {
        return store.inLock(() -> {
            List<ProcessInstance> filtered = store.instances.values().stream()
                    .filter(i -> Objects.equals(0L, i.getDeleted()))
                    .filter(i -> InMemoryWorkflowStore.sameTenant(tenantId, i.getTenantId()))
                    .filter(i -> query == null || !StringUtils.hasText(query.getProcessKey())
                            || Objects.equals(query.getProcessKey().trim(), i.getProcessKey()))
                    .filter(i -> query == null || !StringUtils.hasText(query.getBusinessKey())
                            || Objects.equals(query.getBusinessKey().trim(), i.getBusinessKey()))
                    .filter(i -> query == null || !StringUtils.hasText(query.getStarterId())
                            || Objects.equals(query.getStarterId().trim(), i.getStarterId()))
                    .filter(i -> query == null || query.getStatus() == null
                            || query.getStatus() == i.getStatus())
                    .filter(i -> query == null || !StringUtils.hasText(query.getTitleKeyword())
                            || (i.getTitle() != null && i.getTitle().contains(query.getTitleKeyword().trim())))
                    .sorted(Comparator.comparing(ProcessInstance::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                    .map(JsonUtil::deepClone)
                    .toList();
            return InMemoryWorkflowStore.paginate(filtered, query);
        });
    }
}
