package io.github.atengk.boot.sample.redis.model.stream;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Map;

/**
 * Stream 死信流记录强类型视图对象（替代裸 Map 出参）
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StreamDeadLetterRecordVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 死信流记录 ID
     */
    private String recordId;

    /**
     * 原始业务流名称
     */
    private String originalStream;

    /**
     * 原始业务记录 ID
     */
    private String originalRecordId;

    /**
     * 原始消费组名
     */
    private String group;

    /**
     * 失败消费者名
     */
    private String consumer;

    /**
     * 失败异常摘要
     */
    private String errorMessage;

    /**
     * 已累计重放次数
     */
    private Integer replayCount;

    /**
     * 原始业务载荷字段明细
     */
    private Map<String, Object> payload;
}
