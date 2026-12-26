package io.github.atengk.boot.sample.redis.model.lock;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 栅栏锁受保护写入结果视图对象
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FencedLockResultVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 受保护资源标识
     */
    private String resourceId;

    /**
     * Redisson 颁发的严格单调递增 Fencing Token（用于下游存储防脑裂脏写）
     */
    private Long fencingToken;

    /**
     * 执行状态说明
     */
    private String message;
}
