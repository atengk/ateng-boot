package io.github.atengk.boot.realtime.auth;

import java.time.Duration;

/**
 * 一次性 WebSocket 握手短票据底层存储与单次原子消费 SPI 扩展点
 * <p>
 * 支持单机有界内存 {@code ReentrantLock} 兜底实现与集群 Redisson 原子消费实现，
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
}
