package io.github.atengk.boot.oauth2.server.event;

import io.github.atengk.boot.oauth2.server.enums.OAuth2LogoutRevocationScope;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;

/**
 * OIDC RP-Initiated Logout 登出与会话联动完成领域事件（零敏感凭据事件）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class OAuth2LogoutEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String clientId;
    private final String subjectId;
    private final String tenantId;
    private final OAuth2LogoutRevocationScope revocationScope;
    private final int revokedFamilyCount;
    private final boolean primarySessionLoggedOut;
    private final String postLogoutRedirectUri;
    private final Instant loggedOutAt;

    public OAuth2LogoutEvent(Object source,
                             String clientId,
                             String subjectId,
                             String tenantId,
                             OAuth2LogoutRevocationScope revocationScope,
                             int revokedFamilyCount,
                             boolean primarySessionLoggedOut,
                             String postLogoutRedirectUri,
                             Instant loggedOutAt) {
        super(source);
        this.clientId = clientId;
        this.subjectId = subjectId;
        this.tenantId = tenantId;
        this.revocationScope = revocationScope;
        this.revokedFamilyCount = revokedFamilyCount;
        this.primarySessionLoggedOut = primarySessionLoggedOut;
        this.postLogoutRedirectUri = postLogoutRedirectUri;
        this.loggedOutAt = loggedOutAt != null ? loggedOutAt : Instant.now();
    }
}
