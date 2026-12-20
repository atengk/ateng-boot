package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 待办任务就地转办请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TransferTaskRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待转办任务 ID
     */
    private Long taskId;

    /**
     * 目标接收审批人用户标识
     */
    private String targetUserId;

    /**
     * 转办说明备注
     */
    private String comment;

    /**
     * 转办时附带的人工抄送接收人列表
     */
    @Builder.Default
    private List<String> ccUserIds = new ArrayList<>();
}
