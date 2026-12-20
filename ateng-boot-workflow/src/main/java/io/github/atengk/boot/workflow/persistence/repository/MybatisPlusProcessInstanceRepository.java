package io.github.atengk.boot.workflow.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.model.domain.ProcessInstance;
import io.github.atengk.boot.workflow.model.request.ProcessInstanceQuery;
import io.github.atengk.boot.workflow.persistence.entity.WfInstanceEntity;
import io.github.atengk.boot.workflow.persistence.mapper.WfInstanceMapper;
import io.github.atengk.boot.workflow.spi.repository.ProcessInstanceRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * MyBatis-Plus 持久层实现：流程实例仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class MybatisPlusProcessInstanceRepository implements ProcessInstanceRepository {

    private static final List<String> ACTIVE_STATUSES = List.of(
            ProcessInstanceStatus.RUNNING.getCode(),
            ProcessInstanceStatus.RETURNED.getCode()
    );

    private final WfInstanceMapper mapper;

    public MybatisPlusProcessInstanceRepository(WfInstanceMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper 不能为空");
    }

    @Override
    public ProcessInstance save(ProcessInstance instance) {
        try {
            LocalDateTime now = LocalDateTime.now();
            WfInstanceEntity entity = WorkflowPersistenceMapper.toEntity(instance);
            if (entity.getCreateTime() == null) {
                entity.setCreateTime(now);
            }
            if (entity.getUpdateTime() == null) {
                entity.setUpdateTime(now);
            }
            mapper.insert(entity);
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("保存流程实例失败", ex);
        }
    }

    @Override
    public ProcessInstance findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        try {
            WfInstanceEntity entity = mapper.selectOne(new LambdaQueryWrapper<WfInstanceEntity>()
                    .eq(WfInstanceEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfInstanceEntity::getId, id));
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("按主键查询流程实例失败", ex);
        }
    }

    @Override
    public boolean updateWithVersion(ProcessInstance instance, ProcessInstanceStatus expectedStatus, Integer expectedVersion) {
        if (instance == null || instance.getId() == null) {
            return false;
        }
        try {
            int ver = expectedVersion != null ? expectedVersion : 0;
            WfInstanceEntity updateEntity = WorkflowPersistenceMapper.toEntity(instance);
            updateEntity.setTenantId(null);
            updateEntity.setId(null);
            updateEntity.setDeleted(null);
            updateEntity.setCreateBy(null);
            updateEntity.setCreateTime(null);
            updateEntity.setUpdateTime(LocalDateTime.now());
            updateEntity.setVersion(ver);

            LambdaUpdateWrapper<WfInstanceEntity> wrapper = new LambdaUpdateWrapper<WfInstanceEntity>()
                    .eq(WfInstanceEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(instance.getTenantId()))
                    .eq(WfInstanceEntity::getId, instance.getId());
            if (expectedStatus != null) {
                wrapper.eq(WfInstanceEntity::getStatus, expectedStatus.getCode());
            }

            int rows = mapper.update(updateEntity, wrapper);
            if (rows <= 0) {
                return false;
            }
            int updatedVer = updateEntity.getVersion() != null && !Objects.equals(updateEntity.getVersion(), ver)
                    ? updateEntity.getVersion()
                    : ver + 1;
            instance.setVersion(updatedVer);
            instance.setUpdateTime(updateEntity.getUpdateTime());
            return true;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("CAS 更新流程实例失败", ex);
        }
    }

    @Override
    public boolean existsActiveByBusinessKey(String tenantId, String processKey, String businessKey) {
        if (!StringUtils.hasText(processKey) || !StringUtils.hasText(businessKey)) {
            return false;
        }
        try {
            Long count = mapper.selectCount(new LambdaQueryWrapper<WfInstanceEntity>()
                    .eq(WfInstanceEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfInstanceEntity::getProcessKey, processKey.trim())
                    .eq(WfInstanceEntity::getBusinessKey, businessKey.trim())
                    .in(WfInstanceEntity::getStatus, ACTIVE_STATUSES));
            return count != null && count > 0L;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("校验重复在途业务单据失败", ex);
        }
    }

    @Override
    public boolean existsActiveByProcessDefId(String tenantId, Long processDefId) {
        if (processDefId == null) {
            return false;
        }
        try {
            Long count = mapper.selectCount(new LambdaQueryWrapper<WfInstanceEntity>()
                    .eq(WfInstanceEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfInstanceEntity::getProcessDefId, processDefId)
                    .in(WfInstanceEntity::getStatus, ACTIVE_STATUSES));
            return count != null && count > 0L;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("校验流程定义在途实例失败", ex);
        }
    }

    @Override
    public PageResult<ProcessInstance> findPage(String tenantId, ProcessInstanceQuery query) {
        try {
            Page<WfInstanceEntity> mpPage = PageUtil.toPage(query, WfInstanceEntity.class);
            LambdaQueryWrapper<WfInstanceEntity> wrapper = new LambdaQueryWrapper<WfInstanceEntity>()
                    .eq(WfInstanceEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId));
            if (query != null) {
                if (StringUtils.hasText(query.getProcessKey())) {
                    wrapper.eq(WfInstanceEntity::getProcessKey, query.getProcessKey().trim());
                }
                if (StringUtils.hasText(query.getBusinessKey())) {
                    wrapper.eq(WfInstanceEntity::getBusinessKey, query.getBusinessKey().trim());
                }
                if (StringUtils.hasText(query.getStarterId())) {
                    wrapper.eq(WfInstanceEntity::getStarterId, query.getStarterId().trim());
                }
                if (query.getStatus() != null) {
                    wrapper.eq(WfInstanceEntity::getStatus, query.getStatus().getCode());
                }
                if (StringUtils.hasText(query.getTitleKeyword())) {
                    wrapper.like(WfInstanceEntity::getTitle, query.getTitleKeyword().trim());
                }
            }
            if (mpPage.orders().isEmpty()) {
                wrapper.orderByDesc(WfInstanceEntity::getId);
            }
            Page<WfInstanceEntity> result = mapper.selectPage(mpPage, wrapper);
            return PageUtil.toPageResult(result, WorkflowPersistenceMapper::toDomain);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("分页查询流程实例失败", ex);
        }
    }
}
