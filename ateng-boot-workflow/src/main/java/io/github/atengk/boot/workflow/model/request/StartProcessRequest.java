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
 * 发起流程实例请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StartProcessRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 流程唯一编码（必填）
     */
    private String processKey;

    /**
     * 指定发起的版本号（可为空，为空时使用最新已发布版本）
     */
    private Integer versionNo;

    /**
     * 关联业务单据唯一标识
     */
    private String businessKey;

    /**
     * 实例展示标题
     */
    private String title;

    /**
     * 发起提交的表单数据（受 START 节点字段权限守卫保护）
     */
    @Builder.Default
    private Map<String, Object> formData = new LinkedHashMap<>();

    /**
     * 仅服务端注入的初始流程控制变量（与 formData 物理隔离）
     */
    @Builder.Default
    private Map<String, Object> variables = new LinkedHashMap<>();

    /**
     * 发起人自选审批人映射（nodeId -> 有序用户 ID 列表）
     */
    @Builder.Default
    private Map<String, List<String>> starterSelectedAssignees = new LinkedHashMap<>();

    /**
     * 发起时附带人工抄送接收人列表
     */
    @Builder.Default
    private List<String> ccUserIds = new ArrayList<>();

    /**
     * 发起意见备注
     */
    private String comment;

    /**
     * 是否覆盖流程策略强制启用同单据在途防重（可为空，空则遵循流程定义策略）
     */
    private Boolean preventDuplicateActiveBusinessKey;
}
