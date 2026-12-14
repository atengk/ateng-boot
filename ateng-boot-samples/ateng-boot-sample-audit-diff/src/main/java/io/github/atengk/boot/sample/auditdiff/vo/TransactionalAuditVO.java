package io.github.atengk.boot.sample.auditdiff.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 事务提交后异步留痕与回滚零幻影对照结果视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransactionalAuditVO {

    private boolean committed;
    private boolean rolledBack;
    private String rollbackReason;
    private String recordId;
    private int storedCountBefore;
    private int storedCountAfter;
}
