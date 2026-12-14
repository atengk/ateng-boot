package io.github.atengk.boot.workflow.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.request.ProcessDefinitionQuery;
import io.github.atengk.boot.workflow.persistence.entity.WfProcessDefEntity;
import io.github.atengk.boot.workflow.persistence.mapper.WfProcessDefMapper;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * MyBatis-Plus 持久层实现：流程定义主模板仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class MybatisPlusProcessDefinitionRepository implements ProcessDefinitionRepository {

    private final WfProcessDefMapper mapper;

    public MybatisPlusProcessDefinitionRepository(WfProcessDefMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper 不能为空");
    }

    @Override
    public ProcessDefinition save(ProcessDefinition definition) {
        try {
            LocalDateTime now = LocalDateTime.now();
            WfProcessDefEntity entity = WorkflowPersistenceMapper.toEntity(definition);
            if (entity.getCreateTime() == null) {
                entity.setCreateTime(now);
            }
            if (entity.getUpdateTime() == null) {
                entity.setUpdateTime(now);
            }
            mapper.insert(entity);
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("保存流程定义主模板失败", ex);
        }
    }

    @Override
    public ProcessDefinition findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        try {
            WfProcessDefEntity entity = mapper.selectOne(new LambdaQueryWrapper<WfProcessDefEntity>()
                    .eq(WfProcessDefEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfProcessDefEntity::getId, id));
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按主键查询流程定义失败", ex);
        }
    }

    @Override
    public ProcessDefinition findByProcessKey(String tenantId, String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return null;
        }
        try {
            WfProcessDefEntity entity = mapper.selectOne(new LambdaQueryWrapper<WfProcessDefEntity>()
                    .eq(WfProcessDefEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfProcessDefEntity::getProcessKey, processKey.trim()));
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按 processKey 查询流程定义失败", ex);
        }
    }

    @Override
    public boolean updateWithVersion(ProcessDefinition definition, Integer expectedVersion) {
        if (definition == null || definition.getId() == null) {
            return false;
        }
        try {
            int ver = expectedVersion != null ? expectedVersion : 0;
            WfProcessDefEntity updateEntity = WorkflowPersistenceMapper.toEntity(definition);
            updateEntity.setTenantId(null);
            updateEntity.setId(null);
            updateEntity.setDeleted(null);
            updateEntity.setCreateBy(null);
            updateEntity.setCreateTime(null);
            updateEntity.setUpdateTime(LocalDateTime.now());
            // OptimisticLockerInnerInterceptor 读取该版本号并在 SQL 中自动 +1 且回写实体 version 字段
            updateEntity.setVersion(ver);

            LambdaUpdateWrapper<WfProcessDefEntity> wrapper = new LambdaUpdateWrapper<WfProcessDefEntity>()
                    .eq(WfProcessDefEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(definition.getTenantId()))
                    .eq(WfProcessDefEntity::getId, definition.getId());
            int rows = mapper.update(updateEntity, wrapper);
            if (rows <= 0) {
                return false;
            }
            int updatedVer = updateEntity.getVersion() != null && !Objects.equals(updateEntity.getVersion(), ver)
                    ? updateEntity.getVersion()
                    : ver + 1;
            definition.setVersion(updatedVer);
            definition.setUpdateTime(updateEntity.getUpdateTime());
            return true;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("乐观锁更新流程定义主模板失败", ex);
        }
    }

    @Override
    public boolean softDeleteWithVersion(String tenantId, Long id, Integer expectedVersion, String operatorId) {
        if (id == null) {
            return false;
        }
        try {
            int ver = expectedVersion != null ? expectedVersion : 0;
            int rows = mapper.delete(new LambdaQueryWrapper<WfProcessDefEntity>()
                    .eq(WfProcessDefEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfProcessDefEntity::getId, id)
                    .eq(WfProcessDefEntity::getVersion, ver));
            return rows > 0;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("软删除流程定义主模板失败", ex);
        }
    }

    @Override
    public PageResult<ProcessDefinition> findPage(String tenantId, ProcessDefinitionQuery query) {
        try {
            Page<WfProcessDefEntity> mpPage = PageUtil.toPage(query, WfProcessDefEntity.class);
            LambdaQueryWrapper<WfProcessDefEntity> wrapper = new LambdaQueryWrapper<WfProcessDefEntity>()
                    .eq(WfProcessDefEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId));
            if (query != null) {
                if (StringUtils.hasText(query.getProcessKey())) {
                    wrapper.eq(WfProcessDefEntity::getProcessKey, query.getProcessKey().trim());
                }
                if (StringUtils.hasText(query.getNameKeyword())) {
                    wrapper.like(WfProcessDefEntity::getName, query.getNameKeyword().trim());
                }
                if (StringUtils.hasText(query.getCategory())) {
                    wrapper.eq(WfProcessDefEntity::getCategory, query.getCategory().trim());
                }
                if (query.getStatus() != null) {
                    wrapper.eq(WfProcessDefEntity::getStatus, query.getStatus().getCode());
                }
            }
            if (mpPage.orders().isEmpty()) {
                wrapper.orderByDesc(WfProcessDefEntity::getId);
            }
            Page<WfProcessDefEntity> result = mapper.selectPage(mpPage, wrapper);
            return PageUtil.toPageResult(result, WorkflowPersistenceMapper::toDomain);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("分页查询流程定义失败", ex);
        }
    }
}
