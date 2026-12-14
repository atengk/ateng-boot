package io.github.atengk.boot.oauth2.server.event;

import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * OAuth 2.0 令牌签发成功领域事件（零明文凭据事件）
 * 严格排除访问令牌、刷新令牌及签名私钥等敏感凭据，仅携带审计与风控所需的不可变元数据
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class OAuth2TokenIssuedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 所属客户端标识
     */
    private final String clientId;

    /**
     * 资源拥有者主体标识（client_credentials 模式下为 null）
     */
    private final String subjectId;

    /**
     * 可选多租户标识
     */
    private final String tenantId;

    /**
     * 授权类型
     */
    private final OAuth2GrantType grantType;

    /**
     * 已授权 Scope 集合
     */
    private final Set<String> scopes;

    /**
     * 关联令牌家族标识（client_credentials 模式下为 null）
     */
    private final String familyId;

    /**
     * 签发时间戳
     */
    private final Instant issuedAt;

    /**
     * 访问令牌过期时间戳
     */
    private final Instant expiresAt;

    public OAuth2TokenIssuedEvent(Object source,
                                  String clientId,
                                  String subjectId,
                                  String tenantId,
                                  OAuth2GrantType grantType,
                                  Collection<String> scopes,
                                  String familyId,
                                  Instant issuedAt,
                                  Instant expiresAt) {
        super(source);
        this.clientId = clientId;
        this.subjectId = subjectId;
        this.tenantId = tenantId;
        this.grantType = grantType;
        this.scopes = scopes == null || scopes.isEmpty()
                ? Collections.emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
        this.familyId = familyId;
        this.issuedAt = issuedAt != null ? issuedAt : Instant.now();
        this.expiresAt = expiresAt;
    }
}
