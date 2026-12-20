package io.github.atengk.boot.oauth2.server.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;

/**
 * OAuth 2.0 RFC 7009 令牌主动吊销成功领域事件（零敏感凭据事件）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class OAuth2TokenRevokedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String clientId;
    private final String subjectId;
    private final String tenantId;
    private final String familyId;
    private final String tokenType;
    private final Instant revokedAt;

    public OAuth2TokenRevokedEvent(Object source,
                                   String clientId,
                                   String subjectId,
                                   String tenantId,
                                   String familyId,
                                   String tokenType,
                                   Instant revokedAt) {
        super(source);
        this.clientId = clientId;
        this.subjectId = subjectId;
        this.tenantId = tenantId;
        this.familyId = familyId;
        this.tokenType = (tokenType != null && !tokenType.isBlank()) ? tokenType.trim() : "access_token";
        this.revokedAt = revokedAt != null ? revokedAt : Instant.now();
    }
}
