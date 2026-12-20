package io.github.atengk.boot.sample.oauth2.server.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 零凭据 OAuth2 / OIDC 领域审计事件视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OAuth2AuditEventVO {

    /**
     * 事件类型标识（TOKEN_ISSUED / TOKEN_REFRESHED / TOKEN_REVOKED / TOKEN_REUSE_DETECTED / AUTHORIZATION_DENIED / LOGOUT）
     */
    private String eventType;

    /**
     * 所属客户端标识
     */
    private String clientId;

    /**
     * 资源拥有者主体标识（client_credentials 场景可能为 null）
     */
    private String subjectId;

    /**
     * 可选多租户标识
     */
    private String tenantId;

    /**
     * 关联令牌家族标识
     */
    private String familyId;

    /**
     * 非敏感摘要说明
     */
    private String detail;

    /**
     * 事件发生时间戳
     */
    private Instant occurredAt;
}
