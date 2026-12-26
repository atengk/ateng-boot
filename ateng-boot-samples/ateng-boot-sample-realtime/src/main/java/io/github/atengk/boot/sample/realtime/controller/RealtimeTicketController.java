package io.github.atengk.boot.sample.realtime.controller;

import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicket;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketService;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdentity;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.sample.realtime.dto.IssueScreenShareTicketRequest;
import io.github.atengk.boot.sample.realtime.dto.IssueWsTicketRequest;
import io.github.atengk.boot.sample.realtime.vo.TicketIssueVo;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 一次性 WebSocket 握手短票据与只读大屏分享票据签发控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
@RestController
@RequestMapping("/sample/realtime/ticket")
@RequiredArgsConstructor
public class RealtimeTicketController {

    private final RealtimeHandshakeTicketService ticketService;
    private final RealtimeUserIdResolver userIdResolver;
    private final RealtimeProperties realtimeProperties;

    /**
     * 凭已认证的 Sa-Token 会话签发一次性 WS 建连短票据（支持绑定端点与细粒度作用域）
     */
    @PostMapping("/ws")
    public Result<TicketIssueVo> issueWsTicket(@Valid @RequestBody(required = false) IssueWsTicketRequest request) {
        if (!StpUtil.isLogin()) {
            throw new BusinessException(CommonResultCode.UNAUTHORIZED, "当前未登录 Sa-Token 会话，无法签发短票据");
        }
        String loginId = StpUtil.getLoginIdAsString();
        RealtimeUserIdentity identity = userIdResolver.resolve(StpUtil.TYPE, loginId, null);
        Set<String> scopes = (request != null && request.getScopes() != null)
                ? request.getScopes()
                : Collections.emptySet();
        String endpointId = (request != null && StringUtils.hasText(request.getEndpointId()))
                ? request.getEndpointId().trim()
                : null;
        Duration ttl = (request != null && request.getTtlSeconds() != null)
                ? Duration.ofSeconds(request.getTtlSeconds())
                : null;

        RealtimeHandshakeTicket ticketPayload = RealtimeHandshakeTicket.builder()
                .userId(identity.userId())
                .tenantId(identity.tenantId())
                .originTenantId(identity.tenantId())
                .loginType(StpUtil.TYPE)
                .deviceType(StpUtil.getLoginDeviceType())
                .authType(RealtimeHandshakeTicket.DEFAULT_AUTH_TYPE)
                .readOnly(false)
                .endpointId(endpointId)
                .scopes(scopes)
                .roles(new LinkedHashSet<>(StpUtil.getRoleList()))
                .permissions(new LinkedHashSet<>(StpUtil.getPermissionList()))
                .build();

        String rawTicket = ttl != null
                ? ticketService.issueTicket(ticketPayload, ttl)
                : ticketService.issueTicket(ticketPayload);

        return Result.success(TicketIssueVo.builder()
                .ticket(rawTicket)
                .authType(ticketPayload.getAuthType())
                .endpointId(ticketPayload.getEndpointId())
                .readOnly(false)
                .scopes(ticketPayload.getScopes())
                .ttlSeconds(ttl != null ? ttl.toSeconds() : resolveDefaultTtlSeconds())
                .build());
    }

    /**
     * 签发只读大屏共享票据（绑定 /ws/screen 端点与 share_ticket 认证方式）
     */
    @PostMapping("/screen-share")
    public Result<TicketIssueVo> issueScreenShareTicket(@Valid @RequestBody IssueScreenShareTicketRequest request) {
        if (!StpUtil.isLogin()) {
            throw new BusinessException(CommonResultCode.UNAUTHORIZED, "请登录后再签发只读大屏共享票据");
        }
        String loginId = StpUtil.getLoginIdAsString();
        RealtimeUserIdentity identity = userIdResolver.resolve(StpUtil.TYPE, loginId, null);
        String screenId = request.getScreenId().trim();
        Set<String> scopes = Set.of("screen:view", "screen:" + screenId);
        Duration ttl = request.getTtlSeconds() != null ? Duration.ofSeconds(request.getTtlSeconds()) : null;

        RealtimeHandshakeTicket sharePayload = RealtimeHandshakeTicket.builder()
                .userId("share:" + identity.userId())
                .tenantId(identity.tenantId())
                .originTenantId(identity.tenantId())
                .deviceType("screen")
                .authType("share_ticket")
                .readOnly(true)
                .endpointId("screen")
                .scopes(scopes)
                .build();

        String rawTicket = ttl != null
                ? ticketService.issueTicket(sharePayload, ttl)
                : ticketService.issueTicket(sharePayload);

        log.info("[Sample] 签发只读大屏共享票据成功: screenId={}, scopes={}", screenId, scopes);
        return Result.success(TicketIssueVo.builder()
                .ticket(rawTicket)
                .authType("share_ticket")
                .endpointId("screen")
                .readOnly(true)
                .scopes(scopes)
                .ttlSeconds(ttl != null ? ttl.toSeconds() : resolveDefaultTtlSeconds())
                .build());
    }

    /**
     * 主动撤销尚未核销的一次性握手短票据（与签发对称）
     */
    @PostMapping("/revoke")
    public Result<Boolean> revokeTicket(@RequestParam String ticket) {
        boolean revoked = ticketService.revokeTicket(ticket);
        return Result.success(revoked);
    }

    private long resolveDefaultTtlSeconds() {
        if (realtimeProperties != null && realtimeProperties.getAuth() != null
                && realtimeProperties.getAuth().getTicket() != null
                && realtimeProperties.getAuth().getTicket().getDefaultTtl() != null) {
            return realtimeProperties.getAuth().getTicket().getDefaultTtl().toSeconds();
        }
        return 30L;
    }
}
