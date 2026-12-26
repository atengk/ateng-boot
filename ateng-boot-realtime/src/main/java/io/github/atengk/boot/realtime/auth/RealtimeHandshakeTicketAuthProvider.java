package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import org.springframework.http.HttpStatus;

import java.util.Objects;
import java.util.Set;

/**
 * 一次性实时握手短票据鉴权提供者
 * <p>
 * 在复合握手鉴权链中处于高优先级（默认 {@code order = -100}），
 * 仅对以 {@code rtkt_}（可配）开头的凭据生效，避免对普通长效 Token 产生无效 Redis 穿透；
 * 严格核验单次消费、撤销水位、{@code endpointId} 绑定（无上下文时 Fail-Closed）、
 * {@code channelType} 绑定、{@code loginType} 账号体系一致以及来源账号非封禁态，
 * 任一校验失败直接抛出 {@link RealtimeAuthRejectedException} 阻断连接。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class RealtimeHandshakeTicketAuthProvider implements RealtimeAuthHandshakeProvider {

    public static final int DEFAULT_ORDER = -100;
    private static final String DEFAULT_LOGIN_TYPE = "login";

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
            throw new RealtimeAuthRejectedException(HttpStatus.UNAUTHORIZED, "Invalid, expired or already consumed handshake ticket");
        }

        // 1. 校验用户级 / 源令牌级撤销水位（阻断登出/强退/封禁前预签发的短票据）
        if (ticketService.isTicketRevoked(ticket)) {
            throw new RealtimeAuthRejectedException(HttpStatus.UNAUTHORIZED, "Handshake ticket has been revoked");
        }

        // 2. 强制校验 endpointId 绑定（Fail-Closed：绑定了端点但调用上下文缺失时一律拒绝）
        String requiredEndpoint = ticket.getEndpointId();
        if (requiredEndpoint != null && !requiredEndpoint.isBlank()) {
            if (context == null || context.getEndpointId() == null
                    || !requiredEndpoint.trim().equals(context.getEndpointId())) {
                String actualEndpoint = context != null ? context.getEndpointId() : "<unknown>";
                throw new RealtimeAuthRejectedException(
                        HttpStatus.FORBIDDEN,
                        "Handshake ticket is bound to endpoint [" + requiredEndpoint + "] and cannot access [" + actualEndpoint + "]"
                );
            }
        }

        // 3. 强制校验 channelType 绑定（WEBSOCKET / SSE 防跨通道重放）
        ChannelType requiredChannel = ticket.getChannelType();
        if (requiredChannel != null) {
            if (context == null || context.getChannelType() != requiredChannel) {
                ChannelType actualChannel = context != null ? context.getChannelType() : null;
                throw new RealtimeAuthRejectedException(
                        HttpStatus.FORBIDDEN,
                        "Handshake ticket is bound to channel [" + requiredChannel + "] and cannot access [" + actualChannel + "]"
                );
            }
        }

        // 4. 校验 ticket.loginType 与目标端点/全局账号体系一致，防 member 票据跨体系接入 admin 域
        String ticketLoginType = normalizeBlankToNull(ticket.getLoginType());
        if (ticketLoginType != null) {
            String expectedLoginType = resolveExpectedLoginType(context);
            if (!expectedLoginType.equals(ticketLoginType)) {
                throw new RealtimeAuthRejectedException(
                        HttpStatus.FORBIDDEN,
                        "Handshake ticket loginType [" + ticketLoginType + "] does not match target domain [" + expectedLoginType + "]"
                );
            }
        }

        // 5. 若票据来源于 Sa-Token 登录态，核销前复核账号是否已被封禁
        if (ticket.getSourceLoginId() != null && !ticket.getSourceLoginId().isBlank() && AtengSaTokenSupport.isAvailable()) {
            Set<String> disableServices = properties.getAuth() != null
                    ? properties.getAuth().getKickoutDisableServices()
                    : null;
            if (AtengSaTokenSupport.isAccountDisabled(ticketLoginType, ticket.getSourceLoginId(), disableServices)) {
                throw new RealtimeAuthRejectedException(HttpStatus.FORBIDDEN, "Account is disabled");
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
                .loginType(ticketLoginType)
                .tokenFingerprint(ticket.getSourceTokenFingerprint())
                .readOnly(ticket.isReadOnly())
                .scopes(ticket.getScopes())
                .roles(ticket.getRoles())
                .permissions(ticket.getPermissions())
                .anonymous(false)
                .extraAttributes(ticket.getExtraAttributes())
                .build();
    }

    private String resolveExpectedLoginType(RealtimeHandshakeContext context) {
        if (context != null && context.getLoginType() != null && !context.getLoginType().isBlank()) {
            return context.getLoginType().trim();
        }
        if (properties.getAuth() != null && properties.getAuth().getLoginType() != null
                && !properties.getAuth().getLoginType().isBlank()) {
            return properties.getAuth().getLoginType().trim();
        }
        return DEFAULT_LOGIN_TYPE;
    }

    private static String normalizeBlankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
