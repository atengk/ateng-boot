package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 大报文配置快照模型（用于演示单值长度、明细条数与摘要三重截断防爆护栏）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "LARGE_PAYLOAD", name = "大报文配置")
public class LargePayloadSnapshot {

    /**
     * 超长文本说明
     */
    @DiffField(label = "大段说明", order = 1)
    private String description;

    /**
     * 多键值对动态属性映射
     */
    @DiffField(label = "扩展配置项", order = 2)
    private Map<String, String> properties;
}
