package io.github.atengk.boot.realtime.auth;

import java.time.Duration;

/**
 * 一次性实时握手短票据底层存储、对称删除与撤销水位 SPI 扩展点
 * <p>
 * 支持单机有界内存 {@code ReentrantLock} 兜底实现与集群 Redisson Lua 原子消费实现，
 * 实现类必须保证并发核销同一票据时至多只有一次返回有效载荷。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public interface RealtimeHandshakeTicketStore {

    /**
     * 保存短票据并设置过期时间
     *
     * @param ticketId 票据唯一凭据标识
     * @param ticket   票据载荷
     * @param ttl      有效期（必须为正数）
     */
    void save(String ticketId, RealtimeHandshakeTicket ticket, Duration ttl);

    /**
     * 原子读取并立即销毁指定票据（单次消费防双花）
     *
     * @param ticketId 票据唯一凭据标识
     * @return 票据载荷；若不存在、已消费或已过期则返回 {@code null}
     */
    RealtimeHandshakeTicket consume(String ticketId);

    /**
     * 主动删除并作废尚未消费的短票据（与 {@link #save} 对称）
     *
     * @param ticketId 票据唯一凭据标识
     * @return {@code true} 表示票据存在并已成功删除
     */
    default boolean delete(String ticketId) {
        return false;
    }

    /**
     * 记录用户或令牌级撤销水位时间戳（用于阻断登出/强退/封禁前预签发的存量短票据）
     *
     * @param revocationKey  撤销作用域键（如 {@code u:<loginType>:<userId>} 或 {@code t:<loginType>:<fp>}）
     * @param revokedAtMillis 撤销时间戳（毫秒）
     * @param ttl            水位保留时长（通常对齐 {@code ticket.max-ttl}）
     */
    default void markRevoked(String revocationKey, long revokedAtMillis, Duration ttl) {
    }

    /**
     * 查询指定作用域的最新撤销水位时间戳（毫秒）
     *
     * @param revocationKey 撤销作用域键
     * @return 撤销时间戳（毫秒）；无撤销记录或已过期时返回 {@code 0L}
     */
    default long getRevokedAfter(String revocationKey) {
        return 0L;
    }
}
