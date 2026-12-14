package io.github.atengk.boot.workflow.model.graph;

import io.github.atengk.boot.workflow.enums.AssigneeType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 节点审批人或抄送人选人配置模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AssigneeConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 选人来源类型
     */
    private AssigneeType type;

    /**
     * 静态选人目标标识列表（如用户 ID 列表、角色编码列表、部门 ID 列表等）
     */
    @Builder.Default
    private List<String> values = new ArrayList<>();

    /**
     * 表单内选人字段路径（当 type 为 FORM_FIELD 时生效）
     */
    private String formField;

    /**
     * 多级汇报线层级（当 type 为 REPORT_LINE 时生效，1 表示直属主管）
     */
    private Integer level;

    /**
     * 扩展选人参数映射（供自定义选人 SPI 使用）
     */
    @Builder.Default
    private Map<String, Object> params = new LinkedHashMap<>();
}
