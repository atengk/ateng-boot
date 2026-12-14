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
 * 不透明刷新令牌领域存储记录
 * 仅持久化 256-bit 随机令牌的 SHA-256 摘要（{@code tokenHash}），绑定所属 {@link OAuth2TokenFamily} 以支撑一次一密轮换与级联吊销
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2RefreshToken implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 刷新令牌原文的 SHA-256 小写十六进制摘要
     */
    private final String tokenHash;

    /**
     * 所属令牌家族标识
     */
    private final String familyId;

    /**
     * 所属客户端标识
     */
    private final String clientId;

    /**
     * 资源拥有者主体标识
     */
    private final String subjectId;

    /**
     * 可选多租户标识
     */
    private final String tenantId;

    /**
     * 该刷新令牌承载的最大已授权 Scope 集合
     */
    private final Set<String> scopes;

    /**
     * 资源拥有者最近主动认证时间戳
     */
    private final Instant authTime;

    /**
     * 签发时间戳
     */
    private final Instant issuedAt;

    /**
     * 单次轮换过期时间戳
     */
    private final Instant expiresAt;

    /**
     * 是否已被一次性轮换消费
     */
    private final boolean rotated;

    private OAuth2RefreshToken(Builder builder) {
        if (builder.tokenHash == null || builder.tokenHash.isBlank()) {
            throw new IllegalArgumentException("OAuth2RefreshToken tokenHash 不能为空");
        }
        if (builder.familyId == null || builder.familyId.isBlank()) {
            throw new IllegalArgumentException("OAuth2RefreshToken familyId 不能为空");
        }
        if (builder.clientId == null || builder.clientId.isBlank()) {
            throw new IllegalArgumentException("OAuth2RefreshToken clientId 不能为空");
        }
        if (builder.subjectId == null || builder.subjectId.isBlank()) {
            throw new IllegalArgumentException("OAuth2RefreshToken subjectId 不能为空");
        }
        if (builder.issuedAt == null || builder.expiresAt == null) {
            throw new IllegalArgumentException("OAuth2RefreshToken issuedAt 与 expiresAt 不能为 null");
        }
        this.tokenHash = builder.tokenHash.trim();
        this.familyId = builder.familyId.trim();
        this.clientId = builder.clientId.trim();
        this.subjectId = builder.subjectId.trim();
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.scopes = copyScopes(builder.scopes);
        this.authTime = builder.authTime;
        this.issuedAt = builder.issuedAt;
        this.expiresAt = builder.expiresAt;
        this.rotated = builder.rotated;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 判断当前刷新令牌在给定时刻是否已过期
     *
     * @param now 当前时刻
     * @return true 表示已过期
     */
    public boolean isExpired(Instant now) {
        return now == null || !now.isBefore(expiresAt);
    }

    @Override
    public String toString() {
        String prefix = tokenHash.length() > 8 ? tokenHash.substring(0, 8) + "***" : "***";
        return "OAuth2RefreshToken{tokenHashPrefix='" + prefix + "', familyId='" + familyId
                + "', clientId='" + clientId + "', subjectId='" + subjectId
                + "', rotated=" + rotated + ", expiresAt=" + expiresAt + '}';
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
     * {@link OAuth2RefreshToken} 流式构建器
     */
    public static final class Builder {
        private String tokenHash;
        private String familyId;
        private String clientId;
        private String subjectId;
        private String tenantId;
        private Set<String> scopes = new LinkedHashSet<>();
        private Instant authTime;
        private Instant issuedAt;
        private Instant expiresAt;
        private boolean rotated;

        private Builder() {
        }

        public Builder tokenHash(String tokenHash) {
            this.tokenHash = tokenHash;
            return this;
        }

        public Builder familyId(String familyId) {
            this.familyId = familyId;
            return this;
        }

        public Builder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public Builder subjectId(String subjectId) {
            this.subjectId = subjectId;
            return this;
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder scopes(Collection<String> scopes) {
            this.scopes = scopes != null ? new LinkedHashSet<>(scopes) : new LinkedHashSet<>();
            return this;
        }

        public Builder authTime(Instant authTime) {
            this.authTime = authTime;
            return this;
        }

        public Builder issuedAt(Instant issuedAt) {
            this.issuedAt = issuedAt;
            return this;
        }

        public Builder expiresAt(Instant expiresAt) {
            this.expiresAt = expiresAt;
            return this;
        }

        public Builder rotated(boolean rotated) {
            this.rotated = rotated;
            return this;
        }

        public OAuth2RefreshToken build() {
            return new OAuth2RefreshToken(this);
        }
    }
}
