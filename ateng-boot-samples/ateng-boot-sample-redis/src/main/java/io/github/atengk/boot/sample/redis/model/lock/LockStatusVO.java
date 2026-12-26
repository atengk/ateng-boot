package io.github.atengk.boot.sample.redis.model.lock;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 分布式锁运行态诊断视图对象
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LockStatusVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 资源标识
     */
    private String resourceId;

    /**
     * 当前是否处于持锁状态
     */
    private Boolean locked;

    /**
     * 剩余租约毫秒数（未持有或无 TTL 时为负值）
     */
    private Long remainTimeToLiveMs;
}
