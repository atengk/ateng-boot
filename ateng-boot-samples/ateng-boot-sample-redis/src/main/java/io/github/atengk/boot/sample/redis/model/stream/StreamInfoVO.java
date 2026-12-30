package io.github.atengk.boot.sample.redis.model.stream;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.List;

/**
 * Stream 运维概览视图对象
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StreamInfoVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * Stream 名称
     */
    private String stream;

    /**
     * 当前队列消息总数 (XLEN)
     */
    private Long length;

    /**
     * 已注册消费组名称列表
     */
    private List<String> groupNames;
}
