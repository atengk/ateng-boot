package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.workflow.enums.CcReadStatus;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.request.CcRecordQuery;
import io.github.atengk.boot.workflow.spi.repository.CcRecordRepository;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 内存参考实现：抄送收件箱仓储
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryCcRecordRepository implements CcRecordRepository {

    private final InMemoryWorkflowStore store;

    public InMemoryCcRecordRepository(InMemoryWorkflowStore store) {
        this.store = store;
    }

    @Override
    public List<CcRecord> saveBatch(List<CcRecord> records) {
        if (records == null || records.isEmpty()) {
            return Collections.emptyList();
        }
        return store.inLock(() -> {
            LocalDateTime now = LocalDateTime.now();
            List<CcRecord> saved = new ArrayList<>(records.size());
            for (CcRecord record : records) {
                CcRecord copy = JsonUtil.deepClone(record);
                copy.setId(store.ensureId(copy.getId()));
                if (copy.getReadStatus() == null) {
                    copy.setReadStatus(CcReadStatus.UNREAD);
                }
                if (copy.getCreateTime() == null) {
                    copy.setCreateTime(now);
                }
                copy.setUpdateTime(now);
                saved.add(store.putBounded(store.ccRecords, copy.getId(), copy));
            }
            return saved;
        });
    }

    @Override
    public CcRecord findById(String tenantId, Long id) {
        if (id == null) {
            return null;
        }
        return store.inLock(() -> {
            CcRecord r = store.ccRecords.get(id);
            if (r == null || !InMemoryWorkflowStore.sameTenant(tenantId, r.getTenantId())) {
                return null;
            }
            return JsonUtil.deepClone(r);
        });
    }

    @Override
    public boolean markRead(String tenantId, Long id, String receiverId, LocalDateTime readTime) {
        if (id == null || !StringUtils.hasText(receiverId)) {
            return false;
        }
        return store.inLock(() -> {
            CcRecord r = store.ccRecords.get(id);
            if (r == null || !InMemoryWorkflowStore.sameTenant(tenantId, r.getTenantId())
                    || !Objects.equals(receiverId, r.getReceiverId())) {
                return false;
            }
            if (r.getReadStatus() == CcReadStatus.READ) {
                return true;
            }
            r.setReadStatus(CcReadStatus.READ);
            r.setReadTime(readTime != null ? readTime : LocalDateTime.now());
            r.setUpdateBy(receiverId);
            r.setUpdateTime(LocalDateTime.now());
            return true;
        });
    }

    @Override
    public int markReadBatch(String tenantId, List<Long> ids, String receiverId, LocalDateTime readTime) {
        if (ids == null || ids.isEmpty() || !StringUtils.hasText(receiverId)) {
            return 0;
        }
        return store.inLock(() -> {
            LocalDateTime effectiveReadTime = readTime != null ? readTime : LocalDateTime.now();
            int count = 0;
            for (Long id : ids) {
                if (id == null) {
                    continue;
                }
                CcRecord r = store.ccRecords.get(id);
                if (r != null && InMemoryWorkflowStore.sameTenant(tenantId, r.getTenantId())
                        && Objects.equals(receiverId, r.getReceiverId())
                        && r.getReadStatus() != CcReadStatus.READ) {
                    r.setReadStatus(CcReadStatus.READ);
                    r.setReadTime(effectiveReadTime);
                    r.setUpdateBy(receiverId);
                    r.setUpdateTime(LocalDateTime.now());
                    count++;
                }
            }
            return count;
        });
    }

    @Override
    public long countUnread(String tenantId, String receiverId) {
        if (!StringUtils.hasText(receiverId)) {
            return 0L;
        }
        return store.inLock(() -> store.ccRecords.values().stream()
                .filter(r -> InMemoryWorkflowStore.sameTenant(tenantId, r.getTenantId()))
                .filter(r -> Objects.equals(receiverId, r.getReceiverId()))
                .filter(r -> r.getReadStatus() == CcReadStatus.UNREAD)
                .count());
    }

    @Override
    public PageResult<CcRecord> findPage(String tenantId, CcRecordQuery query) {
        return store.inLock(() -> {
            List<CcRecord> filtered = store.ccRecords.values().stream()
                    .filter(r -> InMemoryWorkflowStore.sameTenant(tenantId, r.getTenantId()))
                    .filter(r -> query == null || query.getInstanceId() == null || Objects.equals(query.getInstanceId(), r.getInstanceId()))
                    .filter(r -> query == null || !StringUtils.hasText(query.getReceiverId())
                            || Objects.equals(query.getReceiverId().trim(), r.getReceiverId()))
                    .filter(r -> query == null || query.getReadStatus() == null || query.getReadStatus() == r.getReadStatus())
                    .sorted(Comparator.comparing(CcRecord::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                    .map(JsonUtil::deepClone)
                    .toList();
            return InMemoryWorkflowStore.paginate(filtered, query);
        });
    }
}
