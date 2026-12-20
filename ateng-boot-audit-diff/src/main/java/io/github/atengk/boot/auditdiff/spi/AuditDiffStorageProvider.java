package io.github.atengk.boot.auditdiff.spi;

import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;

/**
 * 对象变更审计记录异步持久化与外送扩展 SPI 契约
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface AuditDiffStorageProvider {

    /**
     * 存储或向外投递一条已冻结上下文的不可变变更审计记录
     *
     * @param record 对象变更审计记录（已受三道安全防线与长度截断保护）
     */
    void store(AuditDiffRecord record);
}
