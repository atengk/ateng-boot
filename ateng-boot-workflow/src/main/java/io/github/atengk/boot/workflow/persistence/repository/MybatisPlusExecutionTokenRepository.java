package io.github.atengk.boot.workflow.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;
import io.github.atengk.boot.workflow.persistence.entity.WfExecutionTokenEntity;
import io.github.atengk.boot.workflow.persistence.mapper.WfExecutionTokenMapper;
import io.github.atengk.boot.workflow.spi.repository.ExecutionTokenRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * MyBatis-Plus 持久层实现：流程执行令牌仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class MybatisPlusExecutionTokenRepository implements ExecutionTokenRepository {

    private static final List<String> OPEN_STATUSES = List.of(
            ExecutionTokenStatus.ACTIVE.getCode(),
            ExecutionTokenStatus.WAITING_JOIN.getCode()
    );

    private final WfExecutionTokenMapper mapper;

    public MybatisPlusExecutionTokenRepository(WfExecutionTokenMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper 不能为空");
    }

    @Override
    public ExecutionToken save(ExecutionToken token) {
        try {
            LocalDateTime now = LocalDateTime.now();
            WfExecutionTokenEntity entity = WorkflowPersistenceMapper.toEntity(token);
            if (entity.getCreateTime() == null) {
                entity.setCreateTime(now);
            }
            if (entity.getUpdateTime() == null) {
                entity.setUpdateTime(now);
            }
            mapper.insert(entity);
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("保存执行令牌失败", ex);
        }
    }

    @Override
    public List<ExecutionToken> saveBatch(List<ExecutionToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            List<WfExecutionTokenEntity> entities = new ArrayList<>(tokens.size());
            for (ExecutionToken token : tokens) {
                WfExecutionTokenEntity entity = WorkflowPersistenceMapper.toEntity(token);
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
            throw WorkflowPersistenceMapper.persistenceError("批量保存执行令牌失败", ex);
        }
    }

    @Override
    public ExecutionToken findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        try {
            WfExecutionTokenEntity entity = mapper.selectOne(new LambdaQueryWrapper<WfExecutionTokenEntity>()
                    .eq(WfExecutionTokenEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfExecutionTokenEntity::getId, id));
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按主键查询执行令牌失败", ex);
        }
    }

    @Override
    public List<ExecutionToken> listByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfExecutionTokenEntity>()
                            .eq(WfExecutionTokenEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfExecutionTokenEntity::getInstanceId, instanceId)
                            .orderByAsc(WfExecutionTokenEntity::getId))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询实例全部执行令牌失败", ex);
        }
    }

    @Override
    public List<ExecutionToken> listOpenByInstanceId(String tenantId, Long instanceId) {
        if (instanceId == null) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfExecutionTokenEntity>()
                            .eq(WfExecutionTokenEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfExecutionTokenEntity::getInstanceId, instanceId)
                            .in(WfExecutionTokenEntity::getStatus, OPEN_STATUSES)
                            .orderByAsc(WfExecutionTokenEntity::getId))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询实例未决执行令牌失败", ex);
        }
    }

    @Override
    public List<ExecutionToken> listOpenByParentTokenId(String tenantId, Long instanceId, Long parentTokenId, String forkNodeId) {
        if (instanceId == null || parentTokenId == null) {
            return Collections.emptyList();
        }
        try {
            LambdaQueryWrapper<WfExecutionTokenEntity> wrapper = new LambdaQueryWrapper<WfExecutionTokenEntity>()
                    .eq(WfExecutionTokenEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfExecutionTokenEntity::getInstanceId, instanceId)
                    .eq(WfExecutionTokenEntity::getParentTokenId, parentTokenId)
                    .in(WfExecutionTokenEntity::getStatus, OPEN_STATUSES)
                    .orderByAsc(WfExecutionTokenEntity::getId);
            if (StringUtils.hasText(forkNodeId)) {
                wrapper.eq(WfExecutionTokenEntity::getForkNodeId, forkNodeId.trim());
            }
            return mapper.selectList(wrapper).stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按父令牌查询未决分支令牌失败", ex);
        }
    }

    @Override
    public boolean compareAndUpdate(ExecutionToken token, ExecutionTokenStatus expectedStatus, Integer expectedVersion) {
        if (token == null || token.getId() == null) {
            return false;
        }
        try {
            int ver = expectedVersion != null ? expectedVersion : 0;
            int nextVer = ver + 1;
            LocalDateTime now = LocalDateTime.now();

            LambdaUpdateWrapper<WfExecutionTokenEntity> wrapper = new LambdaUpdateWrapper<WfExecutionTokenEntity>()
                    .set(WfExecutionTokenEntity::getCurrentNodeId, token.getCurrentNodeId())
                    .set(WfExecutionTokenEntity::getStatus,
                            token.getStatus() != null ? token.getStatus().getCode() : ExecutionTokenStatus.ACTIVE.getCode())
                    .set(WfExecutionTokenEntity::getUpdateBy, token.getUpdateBy())
                    .set(WfExecutionTokenEntity::getUpdateTime, now)
                    .set(WfExecutionTokenEntity::getVersion, nextVer)
                    .eq(WfExecutionTokenEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(token.getTenantId()))
                    .eq(WfExecutionTokenEntity::getId, token.getId())
                    .eq(WfExecutionTokenEntity::getVersion, ver);
            if (expectedStatus != null) {
                wrapper.eq(WfExecutionTokenEntity::getStatus, expectedStatus.getCode());
            }

            int rows = mapper.update(null, wrapper);
            if (rows <= 0) {
                return false;
            }
            token.setVersion(nextVer);
            token.setUpdateTime(now);
            return true;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("CAS 更新执行令牌状态失败", ex);
        }
    }

    @Override
    public int cancelByIds(String tenantId, Long instanceId, Collection<Long> tokenIds, String operatorId) {
        if (instanceId == null || tokenIds == null || tokenIds.isEmpty()) {
            return 0;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            return mapper.update(null, new LambdaUpdateWrapper<WfExecutionTokenEntity>()
                    .set(WfExecutionTokenEntity::getStatus, ExecutionTokenStatus.CANCELLED.getCode())
                    .set(WfExecutionTokenEntity::getUpdateBy, operatorId)
                    .set(WfExecutionTokenEntity::getUpdateTime, now)
                    .setSql("version = version + 1")
                    .eq(WfExecutionTokenEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfExecutionTokenEntity::getInstanceId, instanceId)
                    .in(WfExecutionTokenEntity::getId, tokenIds)
                    .in(WfExecutionTokenEntity::getStatus, OPEN_STATUSES));
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按集合注销执行令牌失败", ex);
        }
    }

    @Override
    public int cancelAllOpenByInstanceId(String tenantId, Long instanceId, String operatorId) {
        if (instanceId == null) {
            return 0;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            return mapper.update(null, new LambdaUpdateWrapper<WfExecutionTokenEntity>()
                    .set(WfExecutionTokenEntity::getStatus, ExecutionTokenStatus.CANCELLED.getCode())
                    .set(WfExecutionTokenEntity::getUpdateBy, operatorId)
                    .set(WfExecutionTokenEntity::getUpdateTime, now)
                    .setSql("version = version + 1")
                    .eq(WfExecutionTokenEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfExecutionTokenEntity::getInstanceId, instanceId)
                    .in(WfExecutionTokenEntity::getStatus, OPEN_STATUSES));
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("注销实例全部未决令牌失败", ex);
        }
    }
}
