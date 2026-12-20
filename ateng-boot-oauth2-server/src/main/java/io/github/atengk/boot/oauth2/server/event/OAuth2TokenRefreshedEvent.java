package io.github.atengk.boot.oauth2.server.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * OAuth 2.0 刷新令牌一次一密轮换成功领域事件（零敏感凭据事件）
 * 严格排除访问令牌、刷新令牌及签名私钥明文，仅携带审计与风控所需的不可变家族及有效期元数据
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class OAuth2TokenRefreshedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String clientId;
    private final String subjectId;
    private final String tenantId;
    private final String familyId;
    private final Set<String> scopes;
    private final Instant refreshedAt;
    private final Instant accessTokenExpiresAt;
    private final Instant refreshTokenExpiresAt;

    public OAuth2TokenRefreshedEvent(Object source,
                                     String clientId,
                                     String subjectId,
                                     String tenantId,
                                     String familyId,
                                     Collection<String> scopes,
                                     Instant refreshedAt,
                                     Instant accessTokenExpiresAt,
                                     Instant refreshTokenExpiresAt) {
        super(source);
        this.clientId = clientId;
        this.subjectId = subjectId;
        this.tenantId = tenantId;
        this.familyId = familyId;
        this.scopes = scopes == null || scopes.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
        this.refreshedAt = refreshedAt != null ? refreshedAt : Instant.now();
        this.accessTokenExpiresAt = accessTokenExpiresAt;
        this.refreshTokenExpiresAt = refreshTokenExpiresAt;
    }
}
