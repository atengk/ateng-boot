package io.github.atengk.boot.oauth2.server.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;

/**
 * OAuth 2.0 授权码或刷新令牌二次重放安全告警领域事件（零敏感凭据事件）
 * 当系统检测到已消费授权码重放或已轮换刷新令牌触发 Reuse Detection 并完成关联家族自毁吊销时发布
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class OAuth2TokenReuseDetectedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String clientId;
    private final String subjectId;
    private final String tenantId;
    private final String familyId;
    private final String tokenType;
    private final Instant detectedAt;

    public OAuth2TokenReuseDetectedEvent(Object source,
                                         String clientId,
                                         String subjectId,
                                         String tenantId,
                                         String familyId,
                                         String tokenType,
                                         Instant detectedAt) {
        super(source);
        this.clientId = clientId;
        this.subjectId = subjectId;
        this.tenantId = tenantId;
        this.familyId = familyId;
        this.tokenType = (tokenType != null && !tokenType.isBlank()) ? tokenType.trim() : "refresh_token";
        this.detectedAt = detectedAt != null ? detectedAt : Instant.now();
    }
}
