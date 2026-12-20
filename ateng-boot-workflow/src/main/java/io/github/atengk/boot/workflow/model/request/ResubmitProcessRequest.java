package io.github.atengk.boot.workflow.model.request;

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
 * 发起人重提已退回流程实例请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResubmitProcessRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 处于 RETURNED 暂停态的流程实例 ID
     */
    private Long instanceId;

    /**
     * 重提时提交的表单增量更新（受 START 节点字段权限守卫校验保护）
     */
    @Builder.Default
    private Map<String, Object> formData = new LinkedHashMap<>();

    /**
     * 服务端同步补充或更新的流程控制变量（仅合入 variables，与 formData 物理隔离）
     */
    @Builder.Default
    private Map<String, Object> variables = new LinkedHashMap<>();

    /**
     * 重提时更新的发起人自选节点审批人映射（按 nodeId 覆盖或补充）
     */
    @Builder.Default
    private Map<String, List<String>> starterSelectedAssignees = new LinkedHashMap<>();

    /**
     * 重提说明备注
     */
    private String comment;

    /**
     * 重提时附带的人工抄送接收人列表
     */
    @Builder.Default
    private List<String> ccUserIds = new ArrayList<>();
}
