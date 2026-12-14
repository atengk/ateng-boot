package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 发起人撤回在途流程实例请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WithdrawProcessRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待撤回流程实例 ID
     */
    private Long instanceId;

    /**
     * 撤回原因说明
     */
    private String comment;
}
