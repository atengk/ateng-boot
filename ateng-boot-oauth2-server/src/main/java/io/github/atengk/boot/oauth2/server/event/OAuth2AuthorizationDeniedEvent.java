package io.github.atengk.boot.oauth2.server.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * OAuth 2.0 用户拒绝授权领域事件（零敏感凭据事件）
 * 当资源拥有者在同意页主动拒绝或通过 {@code denyAuthorization} 中止授权请求时发布，便于审计与风控订阅
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class OAuth2AuthorizationDeniedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 发起授权请求的客户端标识
     */
    private final String clientId;

    /**
     * 拒绝本次授权的资源拥有者主体标识（可能为空）
     */
    private final String subjectId;

    /**
     * 可选多租户标识
     */
    private final String tenantId;

    /**
     * 本次请求申请的 Scope 集合
     */
    private final Set<String> requestedScopes;

    /**
     * 拒绝原因代码或说明（默认 access_denied）
     */
    private final String reason;

    /**
     * 拒绝发生时间戳
     */
    private final Instant deniedAt;

    public OAuth2AuthorizationDeniedEvent(Object source,
                                          String clientId,
                                          String subjectId,
                                          String tenantId,
                                          Collection<String> requestedScopes,
                                          String reason,
                                          Instant deniedAt) {
        super(source);
        this.clientId = clientId;
        this.subjectId = subjectId;
        this.tenantId = tenantId;
        this.requestedScopes = requestedScopes == null || requestedScopes.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<>(requestedScopes));
        this.reason = (reason != null && !reason.isBlank()) ? reason.trim() : "access_denied";
        this.deniedAt = deniedAt != null ? deniedAt : Instant.now();
    }
}
