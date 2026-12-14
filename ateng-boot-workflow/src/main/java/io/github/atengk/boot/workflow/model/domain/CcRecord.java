package io.github.atengk.boot.workflow.model.domain;

import io.github.atengk.boot.workflow.enums.CcReadStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 抄送收件箱知会记录领域实体
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CcRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String tenantId;
    private Long instanceId;
    private Long taskId;
    private String nodeId;
    private String nodeName;
    private String receiverId;
    private String senderId;
    private String comment;
    @Builder.Default
    private CcReadStatus readStatus = CcReadStatus.UNREAD;
    private LocalDateTime readTime;
    private String createBy;
    private String updateBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
