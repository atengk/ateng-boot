package io.github.atengk.boot.sample.auditdiff.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 内存异步审计存储流水与四维上下文透传快照视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditDispatchTrailVO {

    private int storedCount;
    private int eventCount;
    private String lastAsyncTraceId;
    private String lastAsyncTenantId;
    private String lastAsyncUserId;
    private List<AuditDiffRecordVO> records;
}
