package io.github.atengk.boot.storage.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 基于游标令牌的存储对象真分页结果模型
 * <p>
 * 面向海量对象桶按页流式检索，彻底规避全量列举加载至堆内存引起的 OOM 风险。
 * 调用方凭 {@link #nextContinuationToken} 继续拉取下一页，直至 {@link #truncated} 为 {@code false}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StorageCursorPage {

    /**
     * 当前页命中的存储对象列表（空页时保底返回不可变空集合，绝不为 {@code null}）
     */
    @Builder.Default
    private List<StorageObject> objects = Collections.emptyList();

    /**
     * 下一页游标令牌（当 {@link #truncated} 为 {@code false} 时为 {@code null}）
     */
    private String nextContinuationToken;

    /**
     * 是否还有后续未列举的存储对象
     */
    private boolean truncated;

    /**
     * 本次游标查询生效的单页上限
     */
    private int maxKeys;
}
