package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.spi.repository.WorkflowTaskRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 内存参考实现：人工待办任务仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryWorkflowTaskRepository implements WorkflowTaskRepository {

    private final InMemoryWorkflowStore store;

    public InMemoryWorkflowTaskRepository(InMemoryWorkflowStore store) {
        this.store = store;
    }

    @Override
    public WorkflowTask save(WorkflowTask task) {
        return store.inLock(() -> saveInternal(task, LocalDateTime.now()));
    }

    @Override
    public List<WorkflowTask> saveBatch(List<WorkflowTask> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return Collections.emptyList();
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            List<WorkflowTask> saved = new ArrayList<>(tasks.size());
            for (WorkflowTask task : tasks) {
                saved.add(saveInternal(task, now));
            }
            return saved;
        });
    }

    private WorkflowTask saveInternal(WorkflowTask task, LocalDateTime now) {
        WorkflowTask copy = JsonUtil.deepClone(task);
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
        return store.putBounded(store.tasks, copy.getId(), copy);
    }

    @Override
    public WorkflowTask findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        return store.inLock(() -> {
            WorkflowTask t = store.tasks.get(id);
            if (t == null || !Objects.equals(0L, t.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())) {
                return null;
            }
            return JsonUtil.deepClone(t);
        });
    }

    @Override
    public List<WorkflowTask> listByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.tasks.values().stream()
                .filter(t -> Objects.equals(0L, t.getDeleted()))
                .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                .filter(t -> Objects.equals(instanceId, t.getInstanceId()))
                .sorted(Comparator.comparing(WorkflowTask::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }

    @Override
    public List<WorkflowTask> listByTokenId(String tenantId, Long instanceId, Long tokenId) {
        if (instanceId == null || tokenId == null) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.tasks.values().stream()
                .filter(t -> Objects.equals(0L, t.getDeleted()))
                .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                .filter(t -> Objects.equals(instanceId, t.getInstanceId()))
                .filter(t -> Objects.equals(tokenId, t.getTokenId()))
                .sorted(Comparator.comparing(WorkflowTask::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }

    @Override
    public List<WorkflowTask> listPendingByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.tasks.values().stream()
                .filter(t -> Objects.equals(0L, t.getDeleted()))
                .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                .filter(t -> Objects.equals(instanceId, t.getInstanceId()))
                .filter(t -> t.getStatus() == WorkflowTaskStatus.PENDING)
                .sorted(Comparator.comparing(WorkflowTask::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }

    @Override
    public List<WorkflowTask> listPendingByNodeId(String tenantId, Long instanceId, String nodeId) {
        if (instanceId == null || !StringUtils.hasText(nodeId)) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.tasks.values().stream()
                .filter(t -> Objects.equals(0L, t.getDeleted()))
                .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                .filter(t -> Objects.equals(instanceId, t.getInstanceId()))
                .filter(t -> Objects.equals(nodeId, t.getNodeId()))
                .filter(t -> t.getStatus() == WorkflowTaskStatus.PENDING)
                .sorted(Comparator.comparing(WorkflowTask::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }

    @Override
    public boolean compareAndUpdate(WorkflowTask task, WorkflowTaskStatus expectedStatus, Integer expectedVersion) {
        if (task == null || task.getId() == null) {
            return false;
        }
        return store.inLock(() -> {
            WorkflowTask existing = store.tasks.get(task.getId());
            if (existing == null || !Objects.equals(0L, existing.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(task.getTenantId(), existing.getTenantId())
                    || (expectedStatus != null && existing.getStatus() != expectedStatus)
                    || !Objects.equals(expectedVersion, existing.getVersion())) {
                return false;
            }
            WorkflowTask updated = JsonUtil.deepClone(task);
            updated.setVersion((expectedVersion == null ? 0 : expectedVersion) + 1);
            updated.setUpdateTime(LocalDateTime.now());
            store.putBounded(store.tasks, updated.getId(), updated);
            task.setVersion(updated.getVersion());
            task.setUpdateTime(updated.getUpdateTime());
            return true;
        });
    }

    @Override
    public int cancelPendingByNodeExceptTask(String tenantId, Long instanceId, String nodeId, Long excludeTaskId, String operatorId) {
        if (instanceId == null || !StringUtils.hasText(nodeId)) {
            return 0;
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            int count = 0;
            for (WorkflowTask t : store.tasks.values()) {
                if (Objects.equals(0L, t.getDeleted())
                        && InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())
                        && Objects.equals(instanceId, t.getInstanceId())
                        && Objects.equals(nodeId, t.getNodeId())
                        && t.getStatus() == WorkflowTaskStatus.PENDING
                        && !Objects.equals(excludeTaskId, t.getId())) {
                    t.setStatus(WorkflowTaskStatus.CANCELLED);
                    t.setFinishTime(now);
                    t.setVersion((t.getVersion() == null ? 0 : t.getVersion()) + 1);
                    t.setUpdateBy(operatorId);
                    t.setUpdateTime(now);
                    count++;
                }
            }
            return count;
        });
    }

    @Override
    public int cancelPendingByTokenExceptTask(String tenantId,
                                              Long instanceId,
                                              Long tokenId,
                                              Long excludeTaskId,
                                              String operatorId) {
        if (instanceId == null || tokenId == null) {
            return 0;
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            int count = 0;
            for (WorkflowTask t : store.tasks.values()) {
                if (Objects.equals(0L, t.getDeleted())
                        && InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())
                        && Objects.equals(instanceId, t.getInstanceId())
                        && Objects.equals(tokenId, t.getTokenId())
                        && t.getStatus() == WorkflowTaskStatus.PENDING
                        && !Objects.equals(excludeTaskId, t.getId())) {
                    t.setStatus(WorkflowTaskStatus.CANCELLED);
                    t.setFinishTime(now);
                    t.setVersion((t.getVersion() == null ? 0 : t.getVersion()) + 1);
                    t.setUpdateBy(operatorId);
                    t.setUpdateTime(now);
                    count++;
                }
            }
            return count;
        });
    }

    @Override
    public int cancelPendingByTokenIds(String tenantId,
                                       Long instanceId,
                                       Collection<Long> tokenIds,
                                       String operatorId) {
        if (instanceId == null || tokenIds == null || tokenIds.isEmpty()) {
            return 0;
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            int count = 0;
            for (WorkflowTask t : store.tasks.values()) {
                if (Objects.equals(0L, t.getDeleted())
                        && InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())
                        && Objects.equals(instanceId, t.getInstanceId())
                        && tokenIds.contains(t.getTokenId())
                        && t.getStatus() == WorkflowTaskStatus.PENDING) {
                    t.setStatus(WorkflowTaskStatus.CANCELLED);
                    t.setFinishTime(now);
                    t.setVersion((t.getVersion() == null ? 0 : t.getVersion()) + 1);
                    t.setUpdateBy(operatorId);
                    t.setUpdateTime(now);
                    count++;
                }
            }
            return count;
        });
    }

    @Override
    public int cancelAllPendingByInstanceId(String tenantId, Long instanceId, String operatorId) {
        if (instanceId == null) {
            return 0;
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            int count = 0;
            for (WorkflowTask t : store.tasks.values()) {
                if (Objects.equals(0L, t.getDeleted())
                        && InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())
                        && Objects.equals(instanceId, t.getInstanceId())
                        && t.getStatus() == WorkflowTaskStatus.PENDING) {
                    t.setStatus(WorkflowTaskStatus.CANCELLED);
                    t.setFinishTime(now);
                    t.setVersion((t.getVersion() == null ? 0 : t.getVersion()) + 1);
                    t.setUpdateBy(operatorId);
                    t.setUpdateTime(now);
                    count++;
                }
            }
            return count;
        });
    }

    @Override
    public PageResult<WorkflowTask> findTodoPage(String tenantId, WorkflowTaskQuery query) {
        return findPageInternal(tenantId, query, true);
    }

    @Override
    public PageResult<WorkflowTask> findDonePage(String tenantId, WorkflowTaskQuery query) {
        return findPageInternal(tenantId, query, false);
    }

    private PageResult<WorkflowTask> findPageInternal(String tenantId, WorkflowTaskQuery query, boolean todo) {
        return store.inLock(() -> {
            List<WorkflowTask> filtered = store.tasks.values().stream()
                    .filter(t -> Objects.equals(0L, t.getDeleted()))
                    .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                    .filter(t -> todo ? t.getStatus() == WorkflowTaskStatus.PENDING : t.getStatus() != WorkflowTaskStatus.PENDING)
                    .filter(t -> query == null || query.getInstanceId() == null || Objects.equals(query.getInstanceId(), t.getInstanceId()))
                    .filter(t -> query == null || !StringUtils.hasText(query.getAssigneeId())
                            || Objects.equals(query.getAssigneeId().trim(), t.getAssigneeId()))
                    .filter(t -> query == null || !StringUtils.hasText(query.getNodeId())
                            || Objects.equals(query.getNodeId().trim(), t.getNodeId()))
                    .filter(t -> query == null || query.getStatus() == null || query.getStatus() == t.getStatus())
                    .sorted(Comparator.comparing(WorkflowTask::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                    .map(JsonUtil::deepClone)
                    .toList();
            return InMemoryWorkflowStore.paginate(filtered, query);
        });
    }
}
