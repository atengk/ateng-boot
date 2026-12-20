package io.github.atengk.boot.workflow.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinitionVersion;
import io.github.atengk.boot.workflow.persistence.entity.WfProcessDefVersionEntity;
import io.github.atengk.boot.workflow.persistence.mapper.WfProcessDefVersionMapper;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionVersionRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * MyBatis-Plus 持久层实现：不可变流程发布版本快照仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class MybatisPlusProcessDefinitionVersionRepository implements ProcessDefinitionVersionRepository {

    private final WfProcessDefVersionMapper mapper;

    public MybatisPlusProcessDefinitionVersionRepository(WfProcessDefVersionMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper 不能为空");
    }

    @Override
    public ProcessDefinitionVersion save(ProcessDefinitionVersion version) {
        try {
            LocalDateTime now = LocalDateTime.now();
            WfProcessDefVersionEntity entity = WorkflowPersistenceMapper.toEntity(version);
            if (entity.getCreateTime() == null) {
                entity.setCreateTime(now);
            }
            if (entity.getUpdateTime() == null) {
                entity.setUpdateTime(now);
            }
            mapper.insert(entity);
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("保存流程版本快照失败", ex);
        }
    }

    @Override
    public ProcessDefinitionVersion findByProcessKeyAndVersion(String tenantId, String processKey, Integer versionNo) {
        if (!StringUtils.hasText(processKey) || versionNo == null) {
            return null;
        }
        try {
            WfProcessDefVersionEntity entity = mapper.selectOne(new LambdaQueryWrapper<WfProcessDefVersionEntity>()
                    .eq(WfProcessDefVersionEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfProcessDefVersionEntity::getProcessKey, processKey.trim())
                    .eq(WfProcessDefVersionEntity::getVersionNo, versionNo));
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询指定流程版本快照失败", ex);
        }
    }

    @Override
    public ProcessDefinitionVersion findLatestByProcessKey(String tenantId, String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return null;
        }
        try {
            Page<WfProcessDefVersionEntity> page = mapper.selectPage(
                    new Page<>(1, 1, false),
                    new LambdaQueryWrapper<WfProcessDefVersionEntity>()
                            .eq(WfProcessDefVersionEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfProcessDefVersionEntity::getProcessKey, processKey.trim())
                            .orderByDesc(WfProcessDefVersionEntity::getVersionNo)
            );
            List<WfProcessDefVersionEntity> records = page.getRecords();
            if (records == null || records.isEmpty()) {
                return null;
            }
            return WorkflowPersistenceMapper.toDomain(records.get(0));
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询最新流程版本快照失败", ex);
        }
    }

    @Override
    public List<ProcessDefinitionVersion> listByProcessKey(String tenantId, String processKey) {
        if (!StringUtils.hasText(processKey)) {
            return Collections.emptyList();
        }
        try {
            return mapper.selectList(new LambdaQueryWrapper<WfProcessDefVersionEntity>()
                            .eq(WfProcessDefVersionEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                            .eq(WfProcessDefVersionEntity::getProcessKey, processKey.trim())
                            .orderByDesc(WfProcessDefVersionEntity::getVersionNo))
                    .stream()
                    .map(WorkflowPersistenceMapper::toDomain)
                    .toList();
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询流程版本快照列表失败", ex);
        }
    }
}
