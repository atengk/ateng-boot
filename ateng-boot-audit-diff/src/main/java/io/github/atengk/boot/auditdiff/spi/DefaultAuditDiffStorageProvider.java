package io.github.atengk.boot.auditdiff.spi;

import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.core.util.JsonUtil;
import lombok.extern.slf4j.Slf4j;

/**
 * 默认对象变更审计记录存储保底实现
 * 未注册自定义 {@link AuditDiffStorageProvider} 时以 SLF4J 输出紧凑 JSON 格式审计日志
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
public class DefaultAuditDiffStorageProvider implements AuditDiffStorageProvider {

    @Override
    public void store(AuditDiffRecord record) {
        if (record == null) {
            return;
        }
        try {
            String json = JsonUtil.toJsonString(record);
            log.info("[AUDIT_DIFF] {}", json);
        } catch (Throwable ex) {
            log.warn("[AUDIT_DIFF] 审计记录序列化输出失败: recordId={}, bizType={}, error={}",
                    record.getRecordId(), record.getBizType(), ex.getMessage());
        }
    }
}
