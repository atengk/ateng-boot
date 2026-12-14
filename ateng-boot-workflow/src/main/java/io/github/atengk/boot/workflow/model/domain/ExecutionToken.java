package io.github.atengk.boot.workflow.model.domain;

import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 流程执行指针令牌领域实体
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExecutionToken implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String tenantId;
    private Long instanceId;
    private Long parentTokenId;
    private String forkNodeId;
    private String joinNodeId;
    private String currentNodeId;
    @Builder.Default
    private ExecutionTokenStatus status = ExecutionTokenStatus.ACTIVE;
    private String createBy;
    private String updateBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    @Builder.Default
    private Long deleted = 0L;
    @Builder.Default
    private Integer version = 0;
}
