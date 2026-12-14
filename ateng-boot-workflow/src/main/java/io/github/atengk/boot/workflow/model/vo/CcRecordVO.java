package io.github.atengk.boot.workflow.model.vo;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import io.github.atengk.boot.workflow.enums.CcReadStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 抄送记录只读视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CcRecordVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = NumericLongSerializer.class)
    private Long id;
    private String tenantId;
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long instanceId;
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long taskId;
    private String nodeId;
    private String nodeName;
    private String receiverId;
    private String senderId;
    private String comment;
    private CcReadStatus readStatus;
    private LocalDateTime readTime;
    private LocalDateTime createTime;
}
