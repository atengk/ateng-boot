package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.spi.repository.TaskHistoryRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 内存参考实现：只追加审批流水仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryTaskHistoryRepository implements TaskHistoryRepository {

    private final InMemoryWorkflowStore store;

    public InMemoryTaskHistoryRepository(InMemoryWorkflowStore store) {
        this.store = store;
    }

    @Override
    public TaskHistory save(TaskHistory history) {
        return store.inLock(() -> saveInternal(history, LocalDateTime.now()));
    }

    @Override
    public List<TaskHistory> saveBatch(List<TaskHistory> histories) {
        if (histories == null || histories.isEmpty()) {
            return Collections.emptyList();
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            List<TaskHistory> saved = new ArrayList<>(histories.size());
            for (TaskHistory history : histories) {
                saved.add(saveInternal(history, now));
            }
            return saved;
        });
    }

    private TaskHistory saveInternal(TaskHistory history, LocalDateTime now) {
        TaskHistory copy = JsonUtil.deepClone(history);
        copy.setId(store.ensureId(copy.getId()));
        if (copy.getOperateTime() == null) {
            copy.setOperateTime(now);
        }
        if (copy.getCreateTime() == null) {
            copy.setCreateTime(now);
        }
        copy.setUpdateTime(now);
        return store.putBounded(store.histories, copy.getId(), copy);
    }

    @Override
    public List<TaskHistory> listByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.histories.values().stream()
                .filter(h -> InMemoryWorkflowStore.sameTenant(tenantId, h.getTenantId()))
                .filter(h -> Objects.equals(instanceId, h.getInstanceId()))
                .sorted(Comparator.comparing(TaskHistory::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }
}
