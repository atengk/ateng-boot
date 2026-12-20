package io.github.atengk.boot.sample.oauth2.server.service;

import io.github.atengk.boot.oauth2.server.event.OAuth2AuthorizationDeniedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2LogoutEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenIssuedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenRefreshedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenReuseDetectedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenRevokedEvent;
import io.github.atengk.boot.sample.oauth2.server.vo.OAuth2AuditEventVO;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 六类零凭据 OAuth2 / OIDC 领域事件有界记忆采集器
 * 采用纯 JDK {@link ReentrantLock} 并发防卫（适配 JDK 21+ 虚拟线程），供审计观测接口与集成测试实时回显
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
public class OAuth2AuditEventRecorder {

    private static final int MAX_RECORDS = 200;

    private final ReentrantLock lock = new ReentrantLock();
    private final Deque<OAuth2AuditEventVO> events = new ArrayDeque<>();

    @EventListener
    public void onTokenIssued(OAuth2TokenIssuedEvent event) {
        record(OAuth2AuditEventVO.builder()
                .eventType("TOKEN_ISSUED")
                .clientId(event.getClientId())
                .subjectId(event.getSubjectId())
                .tenantId(event.getTenantId())
                .familyId(event.getFamilyId())
                .detail("grantType=" + event.getGrantType() + ", scopes=" + event.getScopes())
                .occurredAt(event.getIssuedAt())
                .build());
    }

    @EventListener
    public void onTokenRefreshed(OAuth2TokenRefreshedEvent event) {
        record(OAuth2AuditEventVO.builder()
                .eventType("TOKEN_REFRESHED")
                .clientId(event.getClientId())
                .subjectId(event.getSubjectId())
                .tenantId(event.getTenantId())
                .familyId(event.getFamilyId())
                .detail("scopes=" + event.getScopes())
                .occurredAt(event.getRefreshedAt())
                .build());
    }

    @EventListener
    public void onTokenRevoked(OAuth2TokenRevokedEvent event) {
        record(OAuth2AuditEventVO.builder()
                .eventType("TOKEN_REVOKED")
                .clientId(event.getClientId())
                .subjectId(event.getSubjectId())
                .tenantId(event.getTenantId())
                .familyId(event.getFamilyId())
                .detail("tokenType=" + event.getTokenType())
                .occurredAt(event.getRevokedAt())
                .build());
    }

    @EventListener
    public void onTokenReuseDetected(OAuth2TokenReuseDetectedEvent event) {
        record(OAuth2AuditEventVO.builder()
                .eventType("TOKEN_REUSE_DETECTED")
                .clientId(event.getClientId())
                .subjectId(event.getSubjectId())
                .tenantId(event.getTenantId())
                .familyId(event.getFamilyId())
                .detail("tokenType=" + event.getTokenType() + ", familyRevoked=true")
                .occurredAt(event.getDetectedAt())
                .build());
    }

    @EventListener
    public void onAuthorizationDenied(OAuth2AuthorizationDeniedEvent event) {
        record(OAuth2AuditEventVO.builder()
                .eventType("AUTHORIZATION_DENIED")
                .clientId(event.getClientId())
                .subjectId(event.getSubjectId())
                .tenantId(event.getTenantId())
                .detail("reason=" + event.getReason() + ", scopes=" + event.getRequestedScopes())
                .occurredAt(event.getDeniedAt())
                .build());
    }

    @EventListener
    public void onLogout(OAuth2LogoutEvent event) {
        record(OAuth2AuditEventVO.builder()
                .eventType("LOGOUT")
                .clientId(event.getClientId())
                .subjectId(event.getSubjectId())
                .tenantId(event.getTenantId())
                .detail("scope=" + event.getRevocationScope()
                        + ", revokedFamilyCount=" + event.getRevokedFamilyCount()
                        + ", primarySessionLoggedOut=" + event.isPrimarySessionLoggedOut())
                .occurredAt(event.getLoggedOutAt())
                .build());
    }

    /**
     * 获取当前已捕获的领域事件只读快照列表
     *
     * @return 按记录时间倒序或顺序排列的只读列表（无数据时返回空列表）
     */
    public List<OAuth2AuditEventVO> listEvents() {
        lock.lock();
        try {
            if (events.isEmpty()) {
                return Collections.emptyList();
            }
            return Collections.unmodifiableList(new ArrayList<>(events));
        } finally {
            lock.unlock();
        }
    }

    /**
     * 清空历史采集的事件记录（供测试隔离或重置演示使用）
     */
    public void clear() {
        lock.lock();
        try {
            events.clear();
        } finally {
            lock.unlock();
        }
    }

    private void record(OAuth2AuditEventVO item) {
        lock.lock();
        try {
            while (events.size() >= MAX_RECORDS) {
                events.pollFirst();
            }
            events.addLast(item);
        } finally {
            lock.unlock();
        }
    }
}
