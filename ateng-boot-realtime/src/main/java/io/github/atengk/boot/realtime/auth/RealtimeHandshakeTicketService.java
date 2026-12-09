package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.Set;

/**
 * 一次性 WebSocket 握手短票据签发与核销服务门面
 * <p>
 * 生成带 {@code rtkt_} 前缀的高熵（256-bit {@link SecureRandom}）短效一次性凭据，
 * 依托 {@link RealtimeHandshakeTicketStore} 实现单机有界内存与集群 Redis Lua 原子消费，
 * 并在类路径存在 {@code ateng-boot-satoken} 时提供便捷的当前登录态打包签发方法。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RealtimeHandshakeTicketService {

    public static final String DEFAULT_TOKEN_PREFIX = "rtkt_";
    private static final int TOKEN_ENTROPY_BYTES = 32;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final RealtimeHandshakeTicketStore ticketStore;
    private final RealtimeProperties properties;

    public RealtimeHandshakeTicketService(RealtimeHandshakeTicketStore ticketStore, RealtimeProperties properties) {
        this.ticketStore = Objects.requireNonNull(ticketStore, "ticketStore must not be null");
        this.properties = properties != null ? properties : new RealtimeProperties();
    }

    /**
     * 使用默认有效期（默认 30s）签发一次性握手短票据
     *
     * @param ticket 票据载荷
     * @return 带前缀的高熵短票据令牌
     */
    public String issueTicket(RealtimeHandshakeTicket ticket) {
        return issueTicket(ticket, resolveDefaultTtl());
    }

    /**
     * 使用指定有效期签发一次性握手短票据
     *
     * @param ticket 票据载荷（userId 不可为空）
     * @param ttl    有效期（必须为正数且不超过 maxTtl 上限）
     * @return 带前缀的高熵短票据令牌
     */
    public String issueTicket(RealtimeHandshakeTicket ticket, Duration ttl) {
        if (ticket == null || ticket.getUserId() == null || ticket.getUserId().isBlank()) {
            throw new IllegalArgumentException("签发握手短票据失败：userId 不能为空");
        }
        Duration effectiveTtl = normalizeTtl(ttl);
        String tokenPrefix = resolveTokenPrefix();
        String token = tokenPrefix + generateHighEntropySuffix();
        if (ticket.getIssuedAt() <= 0) {
            ticket.setIssuedAt(System.currentTimeMillis());
        }
        if (ticket.getAuthType() == null || ticket.getAuthType().isBlank()) {
            ticket.setAuthType(RealtimeHandshakeTicket.DEFAULT_AUTH_TYPE);
        }
        ticketStore.save(token, ticket, effectiveTtl);
        log.debug("[Realtime] 签发一次性 WS 握手短票据: userId={}, tenantId={}, endpointId={}, ttl={}ms",
                ticket.getUserId(), ticket.getTenantId(), ticket.getEndpointId(), effectiveTtl.toMillis());
        return token;
    }

    /**
     * 原子消费并核销指定短票据（仅首次调用有效，过期或重复使用返回 null）
     *
     * @param token 短票据凭据
     * @return 票据载荷（无效或已核销时返回 null）
     */
    public RealtimeHandshakeTicket consumeTicket(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String trimmed = token.trim();
        String prefix = resolveTokenPrefix();
        if (!trimmed.startsWith(prefix) || trimmed.length() <= prefix.length()) {
            return null;
        }
        return ticketStore.consume(trimmed);
    }

    /**
     * 基于当前 Sa-Token 登录会话及已切换工作租户签发一次性短票据（仅当存在 ateng-boot-satoken 时可用）
     *
     * @param endpointId 可选目标端点标识
     * @param scopes     可选授权范围集合
     * @param ttl        可选有效期（为空使用默认 30s）
     * @return 一次性短票据令牌
     */
    public String issueFromCurrentSaToken(String endpointId, Set<String> scopes, Duration ttl) {
        RealtimeHandshakeTicket ticket = AtengSaTokenSupport.buildTicketFromCurrentSession(endpointId, scopes);
        return issueTicket(ticket, ttl != null ? ttl : resolveDefaultTtl());
    }

    /**
     * 基于 {@code ateng-boot-satoken} 的 {@code TempTokenHelper} 一次性临时令牌原子兑换 WS 握手短票据
     *
     * @param tempToken  Sa-Token TempTokenHelper 签发的临时业务令牌
     * @param endpointId 可选目标端点标识
     * @param scopes     可选授权范围集合
     * @param ttl        可选有效期（为空使用默认 30s）
     * @return 一次性 {@code rtkt_} 握手短票据
     */
    public String issueFromTempToken(String tempToken, String endpointId, Set<String> scopes, Duration ttl) {
        RealtimeHandshakeTicket ticket = AtengSaTokenSupport.consumeTempTokenToTicket(tempToken, endpointId, scopes);
        if (ticket == null) {
            throw new BusinessException(CommonResultCode.UNAUTHORIZED, "临时令牌无效、已过期或已被消费");
        }
        return issueTicket(ticket, ttl != null ? ttl : resolveDefaultTtl());
    }

    /**
     * 基于 {@code ateng-boot-satoken} 的 {@code ChallengeTokenHelper} 挑战令牌原子校验并兑换 WS 握手短票据
     *
     * @param challengeTokenHelper {@code ChallengeTokenHelper} 实例
     * @param challengeToken       挑战令牌字符串
     * @param endpointId           可选目标端点标识
     * @param scopes               可选授权范围集合
     * @param ttl                  可选有效期（为空使用默认 30s）
     * @return 一次性 {@code rtkt_} 握手短票据
     */
    public String issueFromChallengeToken(Object challengeTokenHelper,
                                          String challengeToken,
                                          String endpointId,
                                          Set<String> scopes,
                                          Duration ttl) {
        RealtimeHandshakeTicket ticket = AtengSaTokenSupport.consumeChallengeTokenToTicket(
                challengeTokenHelper, challengeToken, endpointId, scopes);
        if (ticket == null) {
            throw new BusinessException(CommonResultCode.UNAUTHORIZED, "挑战令牌无效、已耗尽或已被消费");
        }
        return issueTicket(ticket, ttl != null ? ttl : resolveDefaultTtl());
    }

    public String resolveTokenPrefix() {
        if (properties.getAuth() != null && properties.getAuth().getTicket() != null) {
            String prefix = properties.getAuth().getTicket().getTokenPrefix();
            if (prefix != null && !prefix.isBlank()) {
                return prefix.trim();
            }
        }
        return DEFAULT_TOKEN_PREFIX;
    }

    private Duration resolveDefaultTtl() {
        if (properties.getAuth() != null && properties.getAuth().getTicket() != null) {
            Duration ttl = properties.getAuth().getTicket().getDefaultTtl();
            if (ttl != null && !ttl.isZero() && !ttl.isNegative()) {
                return ttl;
            }
        }
        return Duration.ofSeconds(30);
    }

    private Duration normalizeTtl(Duration ttl) {
        Duration target = ttl != null ? ttl : resolveDefaultTtl();
        if (target.isZero() || target.isNegative()) {
            throw new IllegalArgumentException("签发握手短票据失败：TTL 必须为正数");
        }
        Duration maxTtl = Duration.ofMinutes(5);
        if (properties.getAuth() != null && properties.getAuth().getTicket() != null) {
            Duration configuredMax = properties.getAuth().getTicket().getMaxTtl();
            if (configuredMax != null && !configuredMax.isZero() && !configuredMax.isNegative()) {
                maxTtl = configuredMax;
            }
        }
        if (target.compareTo(maxTtl) > 0) {
            throw new IllegalArgumentException("签发握手短票据失败：TTL 超出允许上限 " + maxTtl);
        }
        return target;
    }

    private String generateHighEntropySuffix() {
        byte[] bytes = new byte[TOKEN_ENTROPY_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
