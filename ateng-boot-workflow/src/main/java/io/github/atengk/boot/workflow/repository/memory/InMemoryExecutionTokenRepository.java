package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;
import io.github.atengk.boot.workflow.spi.repository.ExecutionTokenRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 内存参考实现：流程执行令牌仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryExecutionTokenRepository implements ExecutionTokenRepository {

    private final InMemoryWorkflowStore store;

    public InMemoryExecutionTokenRepository(InMemoryWorkflowStore store) {
        this.store = store;
    }

    @Override
    public ExecutionToken save(ExecutionToken token) {
        return store.inLock(() -> saveInternal(token, LocalDateTime.now()));
    }

    @Override
    public List<ExecutionToken> saveBatch(List<ExecutionToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return Collections.emptyList();
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            List<ExecutionToken> saved = new ArrayList<>(tokens.size());
            for (ExecutionToken token : tokens) {
                saved.add(saveInternal(token, now));
            }
            return saved;
        });
    }

    private ExecutionToken saveInternal(ExecutionToken token, LocalDateTime now) {
        ExecutionToken copy = JsonUtil.deepClone(token);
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
        return store.putBounded(store.tokens, copy.getId(), copy);
    }

    @Override
    public ExecutionToken findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        return store.inLock(() -> {
            ExecutionToken t = store.tokens.get(id);
            if (t == null || !Objects.equals(0L, t.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())) {
                return null;
            }
            return JsonUtil.deepClone(t);
        });
    }

    @Override
    public List<ExecutionToken> listByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.tokens.values().stream()
                .filter(t -> Objects.equals(0L, t.getDeleted()))
                .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                .filter(t -> Objects.equals(instanceId, t.getInstanceId()))
                .sorted(Comparator.comparing(ExecutionToken::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }

    @Override
    public List<ExecutionToken> listOpenByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.tokens.values().stream()
                .filter(t -> Objects.equals(0L, t.getDeleted()))
                .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                .filter(t -> Objects.equals(instanceId, t.getInstanceId()))
                .filter(t -> t.getStatus() != null && t.getStatus().isOpen())
                .sorted(Comparator.comparing(ExecutionToken::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }

    @Override
    public List<ExecutionToken> listOpenByParentTokenId(String tenantId,
                                                        Long instanceId,
                                                        Long parentTokenId,
                                                        String forkNodeId) {
        if (instanceId == null || parentTokenId == null) {
            return Collections.emptyList();
        }
        return store.inLock(() -> store.tokens.values().stream()
                .filter(t -> Objects.equals(0L, t.getDeleted()))
                .filter(t -> InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId()))
                .filter(t -> Objects.equals(instanceId, t.getInstanceId()))
                .filter(t -> Objects.equals(parentTokenId, t.getParentTokenId()))
                .filter(t -> !StringUtils.hasText(forkNodeId) || Objects.equals(forkNodeId.trim(), t.getForkNodeId()))
                .filter(t -> t.getStatus() != null && t.getStatus().isOpen())
                .sorted(Comparator.comparing(ExecutionToken::getId))
                .map(JsonUtil::deepClone)
                .toList());
    }

    @Override
    public boolean compareAndUpdate(ExecutionToken token, ExecutionTokenStatus expectedStatus, Integer expectedVersion) {
        if (token == null || token.getId() == null) {
            return false;
        }
        return store.inLock(() -> {
            ExecutionToken existing = store.tokens.get(token.getId());
            if (existing == null || !Objects.equals(0L, existing.getDeleted())
                    || !InMemoryWorkflowStore.sameTenant(token.getTenantId(), existing.getTenantId())
                    || (expectedStatus != null && existing.getStatus() != expectedStatus)
                    || !Objects.equals(expectedVersion, existing.getVersion())) {
                return false;
            }
            ExecutionToken updated = JsonUtil.deepClone(token);
            updated.setVersion((expectedVersion == null ? 0 : expectedVersion) + 1);
            updated.setUpdateTime(LocalDateTime.now());
            store.putBounded(store.tokens, updated.getId(), updated);
            token.setVersion(updated.getVersion());
            token.setUpdateTime(updated.getUpdateTime());
            return true;
        });
    }

    @Override
    public int cancelByIds(String tenantId, Long instanceId, Collection<Long> tokenIds, String operatorId) {
        if (instanceId == null || tokenIds == null || tokenIds.isEmpty()) {
            return 0;
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            int count = 0;
            for (ExecutionToken t : store.tokens.values()) {
                if (Objects.equals(0L, t.getDeleted())
                        && InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())
                        && Objects.equals(instanceId, t.getInstanceId())
                        && tokenIds.contains(t.getId())
                        && t.getStatus() != null && t.getStatus().isOpen()) {
                    t.setStatus(ExecutionTokenStatus.CANCELLED);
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
    public int cancelAllOpenByInstanceId(String tenantId, Long instanceId, String operatorId) {
        if (instanceId == null) {
            return 0;
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            int count = 0;
            for (ExecutionToken t : store.tokens.values()) {
                if (Objects.equals(0L, t.getDeleted())
                        && InMemoryWorkflowStore.sameTenant(tenantId, t.getTenantId())
                        && Objects.equals(instanceId, t.getInstanceId())
                        && t.getStatus() != null && t.getStatus().isOpen()) {
                    t.setStatus(ExecutionTokenStatus.CANCELLED);
                    t.setVersion((t.getVersion() == null ? 0 : t.getVersion()) + 1);
                    t.setUpdateBy(operatorId);
                    t.setUpdateTime(now);
                    count++;
                }
            }
            return count;
        });
    }
}
