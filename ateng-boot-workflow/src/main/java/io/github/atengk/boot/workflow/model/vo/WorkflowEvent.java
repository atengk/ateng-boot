package io.github.atengk.boot.workflow.model.vo;

import java.io.Serializable;
import java.time.Instant;

/**
 * 工作流生命周期轻量领域事件契约接口
 * 严格限定仅承载标识、状态与时间戳元数据，不携带大块表单明文载荷
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface WorkflowEvent extends Serializable {

    /**
     * 获取租户标识
     *
     * @return 租户标识
     */
    String getTenantId();

    /**
     * 获取流程实例 ID
     *
     * @return 流程实例 ID
     */
    Long getInstanceId();

    /**
     * 获取流程唯一编码
     *
     * @return 流程编码
     */
    String getProcessKey();

    /**
     * 获取绑定的发布版本号
     *
     * @return 版本号
     */
    Integer getVersionNo();

    /**
     * 获取业务单据号
     *
     * @return 业务单据号
     */
    String getBusinessKey();

    /**
     * 获取操作人标识
     *
     * @return 操作人标识
     */
    String getOperatorId();

    /**
     * 获取事件触发时间
     *
     * @return 事件时间戳
     */
    Instant getOccurredAt();
}
