package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 人工抄送请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CcProcessRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 流程实例 ID
     */
    private Long instanceId;

    /**
     * 可选关联任务 ID
     */
    private Long taskId;

    /**
     * 抄送目标用户标识列表
     */
    @Builder.Default
    private List<String> targetUserIds = new ArrayList<>();

    /**
     * 抄送附言
     */
    private String comment;
}
