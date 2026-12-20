package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;

import java.util.Objects;

/**
 * 一次性 WebSocket 握手短票据鉴权提供者
 * <p>
 * 在复合握手鉴权链中处于高优先级（默认 {@code order = -100}），
 * 仅对以 {@code rtkt_}（可配）开头的凭据生效，避免对普通长效 Token 产生无效 Redis 穿透；
 * 核销失败、过期重放或目标 {@code endpointId} 不匹配时直接抛出 {@link RealtimeAuthRejectedException}
 * 阻断连接，防止回落至其他提供者或匿名通道。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RealtimeHandshakeTicketAuthProvider implements RealtimeAuthHandshakeProvider {

    public static final int DEFAULT_ORDER = -100;

    private final RealtimeHandshakeTicketService ticketService;
    private final RealtimeProperties properties;

    public RealtimeHandshakeTicketAuthProvider(RealtimeHandshakeTicketService ticketService,
                                               RealtimeProperties properties) {
        this.ticketService = Objects.requireNonNull(ticketService, "ticketService must not be null");
        this.properties = properties != null ? properties : new RealtimeProperties();
    }

    @Override
    public int getOrder() {
        return DEFAULT_ORDER;
    }

    @Override
    public boolean supports(RealtimeHandshakeContext context, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        return token.trim().startsWith(ticketService.resolveTokenPrefix());
    }

    @Override
    public RealtimeAuthPayload authenticate(String token) {
        return authenticate((RealtimeHandshakeContext) null, token);
    }

    @Override
    public RealtimeAuthPayload authenticate(RealtimeHandshakeContext context, String token) {
        if (!supports(context, token)) {
            return null;
        }
        RealtimeHandshakeTicket ticket = ticketService.consumeTicket(token.trim());
        if (ticket == null) {
            log.warn("[Realtime] 一次性 WS 握手短票据无效、已过期或已被重复消费");
            throw new RealtimeAuthRejectedException(HttpStatus.UNAUTHORIZED, "Invalid, expired or already consumed handshake ticket");
        }
        String requiredEndpoint = ticket.getEndpointId();
        if (requiredEndpoint != null && !requiredEndpoint.isBlank() && context != null) {
            String actualEndpoint = context.getEndpointId();
            if (!requiredEndpoint.trim().equals(actualEndpoint)) {
                log.warn("[Realtime] 握手短票据绑定端点不匹配，拒绝跨端重放: expectedEndpoint={}, actualEndpoint={}",
                        requiredEndpoint, actualEndpoint);
                throw new RealtimeAuthRejectedException(
                        HttpStatus.FORBIDDEN,
                        "Handshake ticket is bound to endpoint [" + requiredEndpoint + "] and cannot access [" + actualEndpoint + "]"
                );
            }
        }
        String authType = (ticket.getAuthType() != null && !ticket.getAuthType().isBlank())
                ? ticket.getAuthType().trim()
                : RealtimeHandshakeTicket.DEFAULT_AUTH_TYPE;
        return RealtimeAuthPayload.builder()
                .userId(ticket.getUserId())
                .deviceType(ticket.getDeviceType())
                .tenantId(ticket.getTenantId())
                .originTenantId(ticket.getOriginTenantId())
                .authType(authType)
                .readOnly(ticket.isReadOnly())
                .scopes(ticket.getScopes())
                .roles(ticket.getRoles())
                .permissions(ticket.getPermissions())
                .anonymous(false)
                .extraAttributes(ticket.getExtraAttributes())
                .build();
    }
}
