package io.github.atengk.boot.satoken.model;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 挑战令牌强类型状态快照（不可变值对象）
 * 统一用于原子消费成功回执与只读状态探查，完整承载业务载荷、只读扩展元数据、试错配额与剩余 TTL
 *
 * @param payload             强类型业务载荷对象
 * @param metadata            关联扩展元数据不可变字典（永不为 null）
 * @param maxAttempts         允许的最大失败次数上限
 * @param failedAttempts      当前累计已失败次数
 * @param remainingAttempts   当前剩余允许试错次数
 * @param remainingTtlSeconds 剩余有效时间（秒）
 * @param <T>                 业务载荷类型泛型
 * @author Ateng
 * @since 2026-12-09
 */
public record ChallengeTokenSnapshot<T>(
        T payload,
        Map<String, String> metadata,
        int maxAttempts,
        int failedAttempts,
        int remainingAttempts,
        long remainingTtlSeconds
) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public ChallengeTokenSnapshot {
        metadata = (metadata == null || metadata.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }
}
