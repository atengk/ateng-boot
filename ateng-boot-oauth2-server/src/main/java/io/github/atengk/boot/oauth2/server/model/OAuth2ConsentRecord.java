package io.github.atengk.boot.oauth2.server.model;

import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 用户对 OAuth 2.0 客户端的授权范围同意持久化记录
 * 以 {@code (subjectId, tenantId, clientId)} 三元组作为多租户隔离主键
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2ConsentRecord implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 资源拥有者主体标识
     */
    private final String subjectId;

    /**
     * 可选多租户标识
     */
    private final String tenantId;

    /**
     * 客户端标识
     */
    private final String clientId;

    /**
     * 用户实际勾选同意的 Scope 集合
     */
    private final Set<String> grantedScopes;

    /**
     * 最近一次确认同意的时间戳
     */
    private final Instant grantedAt;

    /**
     * 可选同意记忆过期时间（为 null 表示长期有效直至主动撤销）
     */
    private final Instant expiresAt;

    private OAuth2ConsentRecord(Builder builder) {
        if (builder.subjectId == null || builder.subjectId.isBlank()) {
            throw new IllegalArgumentException("OAuth2ConsentRecord subjectId 不能为空");
        }
        if (builder.clientId == null || builder.clientId.isBlank()) {
            throw new IllegalArgumentException("OAuth2ConsentRecord clientId 不能为空");
        }
        if (builder.grantedAt == null) {
            throw new IllegalArgumentException("OAuth2ConsentRecord grantedAt 不能为 null");
        }
        this.subjectId = builder.subjectId.trim();
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.clientId = builder.clientId.trim();
        this.grantedScopes = copyScopes(builder.grantedScopes);
        this.grantedAt = builder.grantedAt;
        this.expiresAt = builder.expiresAt;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 判断当前同意记录在给定时刻是否已过期
     *
     * @param now 当前时刻
     * @return true 表示已过期
     */
    public boolean isExpired(Instant now) {
        return expiresAt != null && (now == null || !now.isBefore(expiresAt));
    }

    /**
     * 判断未过期的历史同意记录是否已完整覆盖本次请求的全部 Scope
     *
     * @param requiredScopes 本次请求所需 Scope 集合
     * @param now            当前时刻
     * @return true 表示完全覆盖且无需重复交互确认
     */
    public boolean coversAll(Collection<String> requiredScopes, Instant now) {
        if (isExpired(now)) {
            return false;
        }
        if (requiredScopes == null || requiredScopes.isEmpty()) {
            return true;
        }
        return grantedScopes.containsAll(requiredScopes);
    }

    private static Set<String> copyScopes(Collection<String> scopes) {
        if (scopes == null || scopes.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> copy = new LinkedHashSet<>();
        for (String scope : scopes) {
            if (scope != null && !scope.isBlank()) {
                copy.add(scope.trim());
            }
        }
        return copy.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(copy);
    }

    /**
     * {@link OAuth2ConsentRecord} 流式构建器
     */
    public static final class Builder {
        private String subjectId;
        private String tenantId;
        private String clientId;
        private Set<String> grantedScopes = new LinkedHashSet<>();
        private Instant grantedAt;
        private Instant expiresAt;

        private Builder() {
        }

        public Builder subjectId(String subjectId) {
            this.subjectId = subjectId;
            return this;
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public Builder grantedScopes(Collection<String> grantedScopes) {
            this.grantedScopes = grantedScopes != null ? new LinkedHashSet<>(grantedScopes) : new LinkedHashSet<>();
            return this;
        }

        public Builder grantedAt(Instant grantedAt) {
            this.grantedAt = grantedAt;
            return this;
        }

        public Builder expiresAt(Instant expiresAt) {
            this.expiresAt = expiresAt;
            return this;
        }

        public OAuth2ConsentRecord build() {
            return new OAuth2ConsentRecord(this);
        }
    }
}
