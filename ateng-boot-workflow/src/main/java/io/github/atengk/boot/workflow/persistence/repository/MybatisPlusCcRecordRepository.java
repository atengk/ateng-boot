package io.github.atengk.boot.workflow.persistence.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import io.github.atengk.boot.workflow.enums.CcReadStatus;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.request.CcRecordQuery;
import io.github.atengk.boot.workflow.persistence.entity.WfCcRecordEntity;
import io.github.atengk.boot.workflow.persistence.mapper.WfCcRecordMapper;
import io.github.atengk.boot.workflow.spi.repository.CcRecordRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * MyBatis-Plus 持久层实现：抄送收件箱仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class MybatisPlusCcRecordRepository implements CcRecordRepository {

    private final WfCcRecordMapper mapper;

    public MybatisPlusCcRecordRepository(WfCcRecordMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper 不能为空");
    }

    @Override
    public List<CcRecord> saveBatch(List<CcRecord> records) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            List<WfCcRecordEntity> entities = new ArrayList<>(records.size());
            for (CcRecord record : records) {
                WfCcRecordEntity entity = WorkflowPersistenceMapper.toEntity(record);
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
            throw WorkflowPersistenceMapper.persistenceError("批量保存抄送记录失败", ex);
        }
    }

    @Override
    public CcRecord findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        try {
            WfCcRecordEntity entity = mapper.selectOne(new LambdaQueryWrapper<WfCcRecordEntity>()
                    .eq(WfCcRecordEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfCcRecordEntity::getId, id));
            return WorkflowPersistenceMapper.toDomain(entity);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("查询抄送记录详情失败", ex);
        }
    }

    @Override
    public boolean markRead(String tenantId, Long id, String receiverId, LocalDateTime readTime) {
        if (id == null || !StringUtils.hasText(receiverId)) {
            return false;
        }
        try {
            LocalDateTime now = readTime != null ? readTime : LocalDateTime.now();
            int rows = mapper.update(null, new LambdaUpdateWrapper<WfCcRecordEntity>()
                    .set(WfCcRecordEntity::getReadStatus, CcReadStatus.READ.getCode())
                    .set(WfCcRecordEntity::getReadTime, now)
                    .set(WfCcRecordEntity::getUpdateBy, receiverId.trim())
                    .set(WfCcRecordEntity::getUpdateTime, now)
                    .eq(WfCcRecordEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfCcRecordEntity::getId, id)
                    .eq(WfCcRecordEntity::getReceiverId, receiverId.trim())
                    .eq(WfCcRecordEntity::getReadStatus, CcReadStatus.UNREAD.getCode()));
            return rows > 0;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("标记单条抄送已读失败", ex);
        }
    }

    @Override
    public int markReadBatch(String tenantId, List<Long> ids, String receiverId, LocalDateTime readTime) {
        if (ids == null || ids.isEmpty() || !StringUtils.hasText(receiverId)) {
            return 0;
        }
        try {
            LocalDateTime now = readTime != null ? readTime : LocalDateTime.now();
            return mapper.update(null, new LambdaUpdateWrapper<WfCcRecordEntity>()
                    .set(WfCcRecordEntity::getReadStatus, CcReadStatus.READ.getCode())
                    .set(WfCcRecordEntity::getReadTime, now)
                    .set(WfCcRecordEntity::getUpdateBy, receiverId.trim())
                    .set(WfCcRecordEntity::getUpdateTime, now)
                    .eq(WfCcRecordEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .in(WfCcRecordEntity::getId, ids)
                    .eq(WfCcRecordEntity::getReceiverId, receiverId.trim())
                    .eq(WfCcRecordEntity::getReadStatus, CcReadStatus.UNREAD.getCode()));
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("批量标记抄送已读失败", ex);
        }
    }

    @Override
    public long countUnread(String tenantId, String receiverId) {
        if (!StringUtils.hasText(receiverId)) {
            return 0L;
        }
        try {
            Long count = mapper.selectCount(new LambdaQueryWrapper<WfCcRecordEntity>()
                    .eq(WfCcRecordEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId))
                    .eq(WfCcRecordEntity::getReceiverId, receiverId.trim())
                    .eq(WfCcRecordEntity::getReadStatus, CcReadStatus.UNREAD.getCode()));
            return count != null ? count : 0L;
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("统计未读抄送数量失败", ex);
        }
    }

    @Override
    public PageResult<CcRecord> findPage(String tenantId, CcRecordQuery query) {
        try {
            Page<WfCcRecordEntity> mpPage = PageUtil.toPage(query, WfCcRecordEntity.class);
            LambdaQueryWrapper<WfCcRecordEntity> wrapper = new LambdaQueryWrapper<WfCcRecordEntity>()
                    .eq(WfCcRecordEntity::getTenantId, WorkflowPersistenceMapper.safeTenant(tenantId));
            if (query != null) {
                if (query.getInstanceId() != null) {
                    wrapper.eq(WfCcRecordEntity::getInstanceId, query.getInstanceId());
                }
                if (StringUtils.hasText(query.getReceiverId())) {
                    wrapper.eq(WfCcRecordEntity::getReceiverId, query.getReceiverId().trim());
                }
                if (query.getReadStatus() != null) {
                    wrapper.eq(WfCcRecordEntity::getReadStatus, query.getReadStatus().getCode());
                }
            }
            if (mpPage.orders().isEmpty()) {
                wrapper.orderByDesc(WfCcRecordEntity::getId);
            }
            Page<WfCcRecordEntity> result = mapper.selectPage(mpPage, wrapper);
            return PageUtil.toPageResult(result, WorkflowPersistenceMapper::toDomain);
        } catch (RuntimeException ex) {
            throw WorkflowPersistenceMapper.persistenceError("分页查询抄送收件箱失败", ex);
        }
    }
}
