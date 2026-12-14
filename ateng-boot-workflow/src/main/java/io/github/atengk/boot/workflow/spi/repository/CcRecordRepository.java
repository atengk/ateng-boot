package io.github.atengk.boot.workflow.spi.repository;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.workflow.model.domain.CcRecord;
import io.github.atengk.boot.workflow.model.request.CcRecordQuery;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 抄送收件箱纯仓储 SPI
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface CcRecordRepository {

    List<CcRecord> saveBatch(List<CcRecord> records);

    CcRecord findById(String tenantId, Long id);

    boolean markRead(String tenantId, Long id, String receiverId, LocalDateTime readTime);

    int markReadBatch(String tenantId, List<Long> ids, String receiverId, LocalDateTime readTime);

    long countUnread(String tenantId, String receiverId);

    PageResult<CcRecord> findPage(String tenantId, CcRecordQuery query);
}
