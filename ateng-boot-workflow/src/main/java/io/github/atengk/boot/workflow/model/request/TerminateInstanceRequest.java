package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 管理员特权强制终止流程实例请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TerminateInstanceRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待强制终止流程实例 ID
     */
    private Long instanceId;

    /**
     * 管理员强制终止原因说明
     */
    private String comment;
}
