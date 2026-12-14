package io.github.atengk.boot.workflow.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.persistence.entity.WfTaskHistoryEntity;
import io.github.atengk.boot.workflow.persistence.mapper.WfTaskHistoryMapper;
import io.github.atengk.boot.workflow.spi.repository.TaskHistoryRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * MyBatis-Plus 持久层实现：只追加不可变审批审计流水仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class MybatisPlusTaskHistoryRepository implements TaskHistoryRepository {

    private final WfTaskHistoryMapper mapper;

    public MybatisPlusTaskHistoryRepository(WfTaskHistoryMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper 不能为空");
    }

    @Override
    public TaskHistory save(TaskHistory history) {
        try {
            LocalDateTime now = LocalDateTime.now();
            WfTaskHistoryEntity entity = WorkflowPersistenceMapper.toEntity(history);
            if (entity.getOperateTime() == null) {
                entity.setOperateTime(now);
            }
            if (entity.getCreateTime() == null) {
                entity.setCreateTime(now);
            }
            if (entity.getUpdateTime() == null) {
                entity.setUpdateTime(now);
            }
            mapper.insert(entity);
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("追加审批审计流水失败", ex);
        }
    }

    @Override
    public List<TaskHistory> saveBatch(List<TaskHistory> histories) {
        if (histories == null || histories.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            List<WfTaskHistoryEntity> entities = new ArrayList<>(histories.size());
            for (TaskHistory history : histories) {
                WfTaskHistoryEntity entity = WorkflowPersistenceMapper.toEntity(history);
                if (entity.getId() == null) {
                    entity.setId(IdUtil.getSnowflakeNextId());
                }
                if (entity.getOperateTime() == null) {
                    entity.setOperateTime(now);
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
            throw WorkflowPersistenceMapper.persistenceError("批量追加审批审计流水失败", ex);
        }
    }

    @Override
    public List<TaskHistory> listByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfTaskHistoryEntity>()
                            .eq(WfTaskHistoryEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfTaskHistoryEntity::getInstanceId, instanceId)
                            .orderByAsc(WfTaskHistoryEntity::getId))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询实例审批审计流水失败", ex);
        }
    }
}
