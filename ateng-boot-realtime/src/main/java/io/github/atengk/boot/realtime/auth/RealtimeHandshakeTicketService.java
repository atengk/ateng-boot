package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.RandomUtil;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;

/**
 * 一次性实时握手短票据签发、核销与对称撤销服务门面
 * <p>
 * 复用底座 {@link RandomUtil#secureTokenBase64Url(int)} 生成带 {@code rtkt_} 前缀的 256-bit 高熵一次性凭据，
 * 依托 {@link RealtimeHandshakeTicketStore} 实现单机有界内存与集群 Redis Lua 原子消费，
 * 支持显式单票撤销（{@link #revokeTicket(String)}）以及登出/封禁联动的用户/令牌级批量撤销水位。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RealtimeHandshakeTicketService {

    public static final String DEFAULT_TOKEN_PREFIX = "rtkt_";
    private static final int TOKEN_ENTROPY_BYTES = 32;
    private static final String DEFAULT_LOGIN_TYPE = "login";

    private final RealtimeHandshakeTicketStore ticketStore;
    private final RealtimeProperties properties;
    private final RealtimeMetricsRecorder metricsRecorder;

    public RealtimeHandshakeTicketService(RealtimeHandshakeTicketStore ticketStore, RealtimeProperties properties) {
        this(ticketStore, properties, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeHandshakeTicketService(RealtimeHandshakeTicketStore ticketStore,
                                          RealtimeProperties properties,
                                          RealtimeMetricsRecorder metricsRecorder) {
        this.ticketStore = Objects.requireNonNull(ticketStore, "ticketStore must not be null");
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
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
        String token = tokenPrefix + RandomUtil.secureTokenBase64Url(TOKEN_ENTROPY_BYTES);
        if (ticket.getIssuedAt() <= 0) {
            ticket.setIssuedAt(System.currentTimeMillis());
        }
        if (ticket.getAuthType() == null || ticket.getAuthType().isBlank()) {
            ticket.setAuthType(RealtimeHandshakeTicket.DEFAULT_AUTH_TYPE);
        }
        try {
            ticketStore.save(token, ticket, effectiveTtl);
            metricsRecorder.recordTicketOperation("issue", "ok");
        } catch (RuntimeException ex) {
            metricsRecorder.recordTicketOperation("issue", "error");
            throw ex;
        }
        log.debug("[Realtime] 签发一次性握手短票据: userId={}, tenantId={}, endpointId={}, channelType={}, ttl={}ms",
                ticket.getUserId(), ticket.getTenantId(), ticket.getEndpointId(), ticket.getChannelType(), effectiveTtl.toMillis());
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
        try {
            RealtimeHandshakeTicket consumed = ticketStore.consume(trimmed);
            metricsRecorder.recordTicketOperation("consume", consumed != null ? "ok" : "invalid");
            return consumed;
        } catch (RuntimeException ex) {
            metricsRecorder.recordTicketOperation("consume", "error");
            throw ex;
        }
    }

    /**
     * 主动撤销并销毁尚未消费的指定短票据（与 {@link #issueTicket} 对称）
     *
     * @param token 待撤销短票据凭据
     * @return {@code true} 表示票据存在且成功撤销
     */
    public boolean revokeTicket(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String trimmed = token.trim();
        String prefix = resolveTokenPrefix();
        if (!trimmed.startsWith(prefix) || trimmed.length() <= prefix.length()) {
            return false;
        }
        boolean removed = ticketStore.delete(trimmed);
        metricsRecorder.recordTicketOperation("revoke", removed ? "ok" : "invalid");
        return removed;
    }

    /**
     * 写入账号级短票据撤销水位，阻断该用户在当前时刻之前预签发的全部存量短票据
     *
     * @param loginType 账号体系类型
     * @param userId    用户标识
     */
    public void revokeUserTickets(String loginType, String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        String key = buildUserRevocationKey(loginType, userId);
        ticketStore.markRevoked(key, System.currentTimeMillis(), resolveMaxTtl());
        metricsRecorder.recordTicketOperation("revoke", "ok");
    }

    /**
     * 写入单令牌级短票据撤销水位，阻断由该源 Token 在当前时刻之前预签发的全部存量短票据
     *
     * @param loginType        账号体系类型
     * @param tokenFingerprint 源令牌不可逆 SHA-256 指纹
     */
    public void revokeTokenTickets(String loginType, String tokenFingerprint) {
        if (tokenFingerprint == null || tokenFingerprint.isBlank()) {
            return;
        }
        String key = buildTokenRevocationKey(loginType, tokenFingerprint);
        ticketStore.markRevoked(key, System.currentTimeMillis(), resolveMaxTtl());
        metricsRecorder.recordTicketOperation("revoke", "ok");
    }

    /**
     * 检查短票据是否已被用户级或源令牌级撤销水位作废
     *
     * @param ticket 已核销票据载荷
     * @return {@code true} 表示该票据已因源账号登出/强退/封禁而作废
     */
    public boolean isTicketRevoked(RealtimeHandshakeTicket ticket) {
        if (ticket == null) {
            return true;
        }
        long issuedAt = ticket.getIssuedAt();
        if (ticket.getUserId() != null && !ticket.getUserId().isBlank()) {
            long userRevokedAt = ticketStore.getRevokedAfter(
                    buildUserRevocationKey(ticket.getLoginType(), ticket.getUserId()));
            if (userRevokedAt > 0L && issuedAt <= userRevokedAt) {
                return true;
            }
        }
        if (ticket.getSourceTokenFingerprint() != null && !ticket.getSourceTokenFingerprint().isBlank()) {
            long tokenRevokedAt = ticketStore.getRevokedAfter(
                    buildTokenRevocationKey(ticket.getLoginType(), ticket.getSourceTokenFingerprint()));
            if (tokenRevokedAt > 0L && issuedAt <= tokenRevokedAt) {
                return true;
            }
        }
        return false;
    }

    /**
     * 基于当前 Sa-Token 登录会话及已切换工作租户签发一次性短票据（仅当存在 ateng-boot-satoken 时可用）
     */
    public String issueFromCurrentSaToken(String endpointId, Set<String> scopes, Duration ttl) {
        return issueFromCurrentSaToken(endpointId, null, scopes, ttl);
    }

    /**
     * 基于当前 Sa-Token 登录会话签发一次性短票据（支持可选绑定通道类型 WEBSOCKET / SSE）
     */
    public String issueFromCurrentSaToken(String endpointId, ChannelType channelType, Set<String> scopes, Duration ttl) {
        RealtimeHandshakeTicket ticket = AtengSaTokenSupport.buildTicketFromCurrentSession(endpointId, scopes);
        if (channelType != null) {
            ticket.setChannelType(channelType);
        }
        return issueTicket(ticket, ttl != null ? ttl : resolveDefaultTtl());
    }

    /**
     * 基于 {@code ateng-boot-satoken} 的 {@code TempTokenHelper} 一次性临时令牌原子兑换 WS 握手短票据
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

    private Duration resolveMaxTtl() {
        if (properties.getAuth() != null && properties.getAuth().getTicket() != null) {
            Duration configuredMax = properties.getAuth().getTicket().getMaxTtl();
            if (configuredMax != null && !configuredMax.isZero() && !configuredMax.isNegative()) {
                return configuredMax;
            }
        }
        return Duration.ofMinutes(5);
    }

    private Duration normalizeTtl(Duration ttl) {
        Duration target = ttl != null ? ttl : resolveDefaultTtl();
        if (target.isZero() || target.isNegative()) {
            throw new IllegalArgumentException("签发握手短票据失败：TTL 必须为正数");
        }
        Duration maxTtl = resolveMaxTtl();
        if (target.compareTo(maxTtl) > 0) {
            throw new IllegalArgumentException("签发握手短票据失败：TTL 超出允许上限 " + maxTtl);
        }
        return target;
    }

    private static String buildUserRevocationKey(String loginType, String userId) {
        String normalizedType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : DEFAULT_LOGIN_TYPE;
        return "u:" + normalizedType + ":" + userId.trim();
    }

    private static String buildTokenRevocationKey(String loginType, String tokenFingerprint) {
        String normalizedType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : DEFAULT_LOGIN_TYPE;
        return "t:" + normalizedType + ":" + tokenFingerprint.trim();
    }
}
