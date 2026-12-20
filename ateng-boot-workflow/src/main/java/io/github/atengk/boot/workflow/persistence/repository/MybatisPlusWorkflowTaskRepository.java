package io.github.atengk.boot.workflow.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.persistence.entity.WfTaskEntity;
import io.github.atengk.boot.workflow.persistence.mapper.WfTaskMapper;
import io.github.atengk.boot.workflow.spi.repository.WorkflowTaskRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * MyBatis-Plus 持久层实现：人工待办任务仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class MybatisPlusWorkflowTaskRepository implements WorkflowTaskRepository {

    private final WfTaskMapper mapper;

    public MybatisPlusWorkflowTaskRepository(WfTaskMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper 不能为空");
    }

    @Override
    public WorkflowTask save(WorkflowTask task) {
        try {
            LocalDateTime now = LocalDateTime.now();
            WfTaskEntity entity = WorkflowPersistenceMapper.toEntity(task);
            if (entity.getCreateTime() == null) {
                entity.setCreateTime(now);
            }
            if (entity.getUpdateTime() == null) {
                entity.setUpdateTime(now);
            }
            mapper.insert(entity);
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("保存人工待办任务失败", ex);
        }
    }

    @Override
    public List<WorkflowTask> saveBatch(List<WorkflowTask> tasks) {
        if (tasks == null || tasks.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            List<WfTaskEntity> entities = new ArrayList<>(tasks.size());
            for (WorkflowTask task : tasks) {
                WfTaskEntity entity = WorkflowPersistenceMapper.toEntity(task);
                if (entity.getId() == null) {
                    entity.setId(IdUtil.getSnowflakeNextId());
                }
                if (entity.getCreateTime() == null) {
                    entity.setCreateTime(now);
                }
                if (entity.getUpdateTime() == null) {
                    entity.setUpdateTime(now);
                }
                entities.add(entity);
            }
            mapper.insertBatchSomeColumn(entities);
            return entities.stream().map(WorkflowPersistenceMapper::toDomain).toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("批量保存人工待办任务失败", ex);
        }
    }

    @Override
    public WorkflowTask findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        try {
            WfTaskEntity entity = mapper.selectOne(new LambdaQueryWrapper<WfTaskEntity>()
                    .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfTaskEntity::getId, id));
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按主键查询待办任务失败", ex);
        }
    }

    @Override
    public List<WorkflowTask> listByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfTaskEntity::getInstanceId, instanceId)
                            .orderByAsc(WfTaskEntity::getId))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询实例全部任务失败", ex);
        }
    }

    @Override
    public List<WorkflowTask> listByTokenId(String tenantId, Long instanceId, Long tokenId) {
        if (instanceId == null || tokenId == null) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfTaskEntity::getInstanceId, instanceId)
                            .eq(WfTaskEntity::getTokenId, tokenId)
                            .orderByAsc(WfTaskEntity::getId))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按令牌查询本轮任务失败", ex);
        }
    }

    @Override
    public List<WorkflowTask> listPendingByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfTaskEntity::getInstanceId, instanceId)
                            .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.getCode())
                            .orderByAsc(WfTaskEntity::getId))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询实例未决待办失败", ex);
        }
    }

    @Override
    public List<WorkflowTask> listPendingByNodeId(String tenantId, Long instanceId, String nodeId) {
        if (instanceId == null || !StringUtils.hasText(nodeId)) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfTaskEntity>()
                            .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfTaskEntity::getInstanceId, instanceId)
                            .eq(WfTaskEntity::getNodeId, nodeId.trim())
                            .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.getCode())
                            .orderByAsc(WfTaskEntity::getId))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按节点查询未决待办失败", ex);
        }
    }

    @Override
    public boolean compareAndUpdate(WorkflowTask task, WorkflowTaskStatus expectedStatus, Integer expectedVersion) {
        if (task == null || task.getId() == null) {
            return false;
        }
        try {
            int ver = expectedVersion != null ? expectedVersion : 0;
            int nextVer = ver + 1;
            LocalDateTime now = LocalDateTime.now();

            LambdaUpdateWrapper<WfTaskEntity> wrapper = new LambdaUpdateWrapper<WfTaskEntity>()
                    .set(WfTaskEntity::getAssigneeId, task.getAssigneeId())
                    .set(WfTaskEntity::getStatus,
                            task.getStatus() != null ? task.getStatus().getCode() : WorkflowTaskStatus.PENDING.getCode())
                    .set(WfTaskEntity::getComment, task.getComment())
                    .set(WfTaskEntity::getFinishTime, task.getFinishTime())
                    .set(WfTaskEntity::getUpdateBy, task.getUpdateBy())
                    .set(WfTaskEntity::getUpdateTime, now)
                    .set(WfTaskEntity::getVersion, nextVer)
                    .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(task.getTenantId()))
                    .eq(WfTaskEntity::getId, task.getId())
                    .eq(WfTaskEntity::getVersion, ver);
            if (expectedStatus != null) {
                wrapper.eq(WfTaskEntity::getStatus, expectedStatus.getCode());
            }

            int rows = mapper.update(null, wrapper);
            if (rows <= 0) {
                return false;
            }
            task.setVersion(nextVer);
            task.setUpdateTime(now);
            return true;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("CAS 更新待办任务失败", ex);
        }
    }

    @Override
    public int cancelPendingByNodeExceptTask(String tenantId, Long instanceId, String nodeId, Long excludeTaskId, String operatorId) {
        if (instanceId == null || !StringUtils.hasText(nodeId)) {
            return 0;
        }
        return cancelPendingWithFilter(tenantId, instanceId, operatorId, wrapper -> {
            wrapper.eq(WfTaskEntity::getNodeId, nodeId.trim());
            if (excludeTaskId != null) {
                wrapper.ne(WfTaskEntity::getId, excludeTaskId);
            }
        });
    }

    @Override
    public int cancelPendingByTokenExceptTask(String tenantId, Long instanceId, Long tokenId, Long excludeTaskId, String operatorId) {
        if (instanceId == null || tokenId == null) {
            return 0;
        }
        return cancelPendingWithFilter(tenantId, instanceId, operatorId, wrapper -> {
            wrapper.eq(WfTaskEntity::getTokenId, tokenId);
            if (excludeTaskId != null) {
                wrapper.ne(WfTaskEntity::getId, excludeTaskId);
            }
        });
    }

    @Override
    public int cancelPendingByTokenIds(String tenantId, Long instanceId, Collection<Long> tokenIds, String operatorId) {
        if (instanceId == null || tokenIds == null || tokenIds.isEmpty()) {
            return 0;
        }
        return cancelPendingWithFilter(tenantId, instanceId, operatorId,
                wrapper -> wrapper.in(WfTaskEntity::getTokenId, tokenIds));
    }

    @Override
    public int cancelAllPendingByInstanceId(String tenantId, Long instanceId, String operatorId) {
        if (instanceId == null) {
            return 0;
        }
        return cancelPendingWithFilter(tenantId, instanceId, operatorId, wrapper -> {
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

    private int cancelPendingWithFilter(String tenantId,
                                        Long instanceId,
                                        String operatorId,
                                        Consumer<LambdaUpdateWrapper<WfTaskEntity>> extraFilter) {
        try {
            LocalDateTime now = LocalDateTime.now();
            LambdaUpdateWrapper<WfTaskEntity> wrapper = new LambdaUpdateWrapper<WfTaskEntity>()
                    .set(WfTaskEntity::getStatus, WorkflowTaskStatus.CANCELLED.getCode())
                    .set(WfTaskEntity::getFinishTime, now)
                    .set(WfTaskEntity::getUpdateBy, operatorId)
                    .set(WfTaskEntity::getUpdateTime, now)
                    .setSql("version = version + 1")
                    .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfTaskEntity::getInstanceId, instanceId)
                    .eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.getCode());
            extraFilter.accept(wrapper);
            return mapper.update(null, wrapper);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("批量取消未决待办任务失败", ex);
        }
    }

    private PageResult<WorkflowTask> findPageInternal(String tenantId, WorkflowTaskQuery query, boolean todo) {
        try {
            Page<WfTaskEntity> mpPage = PageUtil.toPage(query, WfTaskEntity.class);
            LambdaQueryWrapper<WfTaskEntity> wrapper = new LambdaQueryWrapper<WfTaskEntity>()
                    .eq(WfTaskEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId));
            if (todo) {
                wrapper.eq(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.getCode());
            } else {
                wrapper.ne(WfTaskEntity::getStatus, WorkflowTaskStatus.PENDING.getCode());
            }
            if (query != null) {
                if (query.getInstanceId() != null) {
                    wrapper.eq(WfTaskEntity::getInstanceId, query.getInstanceId());
                }
                if (StringUtils.hasText(query.getAssigneeId())) {
                    wrapper.eq(WfTaskEntity::getAssigneeId, query.getAssigneeId().trim());
                }
                if (StringUtils.hasText(query.getNodeId())) {
                    wrapper.eq(WfTaskEntity::getNodeId, query.getNodeId().trim());
                }
                if (query.getStatus() != null) {
                    wrapper.eq(WfTaskEntity::getStatus, query.getStatus().getCode());
                }
            }
            if (mpPage.orders().isEmpty()) {
                wrapper.orderByDesc(WfTaskEntity::getId);
            }
            Page<WfTaskEntity> result = mapper.selectPage(mpPage, wrapper);
            return PageUtil.toPageResult(result, WorkflowPersistenceMapper::toDomain);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("分页查询待办/已办任务失败", ex);
        }
    }
}
