package io.github.atengk.boot.workflow.model.graph;

import io.github.atengk.boot.workflow.enums.ConditionOperator;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * 零反射结构化条件规则叶子节点模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConditionRule implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 点分取数路径（支持 form.*、vars.*、starter.*、tenantId；无前缀先查 formData 再查 variables）
     */
    private String fieldPath;

    /**
     * 安全比较操作符
     */
    private ConditionOperator operator;

    /**
     * 单值比较目标（支持字符串、数字、布尔等标量）
     */
    private Object value;

    /**
     * 多值比较目标集合（供 IN / NOT_IN 使用）
     */
    private List<Object> values;
}
