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
 * OAuth 2.0 令牌家族主记录
 * <p>
 * 将单次授权许可派生出的全部 {@link OAuth2AccessToken} 与轮换链上的 {@link OAuth2RefreshToken}
 * 归属于同一个 {@code familyId} 根家族下，用于支撑授权码二次重放、刷新令牌轮换重放、客户端凭据吊销
 * 以及会话登出时的 {@code O(1)} 级联整族吊销。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2TokenFamily implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 令牌家族全局唯一标识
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
     * 该令牌家族获批的最高 Scope 集合
     */
    private final Set<String> scopes;

    /**
     * 当前家族下最新有效的刷新令牌摘要
     */
    private final String currentRefreshTokenHash;

    /**
     * 家族创建时间戳
     */
    private final Instant issuedAt;

    /**
     * 家族绝对最长生命周期到期时间（为 null 表示不受 maxLifetime 绝对封顶限制）
     */
    private final Instant maxExpiresAt;

    /**
     * 当前家族是否已被整体吊销
     */
    private final boolean revoked;

    /**
     * 吊销发生时间戳
     */
    private final Instant revokedAt;

    private OAuth2TokenFamily(Builder builder) {
        if (builder.familyId == null || builder.familyId.isBlank()) {
            throw new IllegalArgumentException("OAuth2TokenFamily familyId 不能为空");
        }
        if (builder.clientId == null || builder.clientId.isBlank()) {
            throw new IllegalArgumentException("OAuth2TokenFamily clientId 不能为空");
        }
        if (builder.subjectId == null || builder.subjectId.isBlank()) {
            throw new IllegalArgumentException("OAuth2TokenFamily subjectId 不能为空");
        }
        if (builder.issuedAt == null) {
            throw new IllegalArgumentException("OAuth2TokenFamily issuedAt 不能为 null");
        }
        this.familyId = builder.familyId.trim();
        this.clientId = builder.clientId.trim();
        this.subjectId = builder.subjectId.trim();
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.scopes = copyScopes(builder.scopes);
        this.currentRefreshTokenHash = (builder.currentRefreshTokenHash != null && !builder.currentRefreshTokenHash.isBlank())
                ? builder.currentRefreshTokenHash.trim() : null;
        this.issuedAt = builder.issuedAt;
        this.maxExpiresAt = builder.maxExpiresAt;
        this.revoked = builder.revoked;
        this.revokedAt = builder.revokedAt;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 判断当前令牌家族是否已达到绝对最长生命周期上限
     *
     * @param now 当前时刻
     * @return true 表示家族已绝对过期
     */
    public boolean isExpired(Instant now) {
        return maxExpiresAt != null && (now == null || !now.isBefore(maxExpiresAt));
    }

    /**
     * 派生已标记吊销状态的不可变副本
     *
     * @param revokedAt 吊销发生时刻
     * @return 已吊销的家族副本
     */
    public OAuth2TokenFamily withRevoked(Instant revokedAt) {
        return builder()
                .familyId(familyId)
                .clientId(clientId)
                .subjectId(subjectId)
                .tenantId(tenantId)
                .scopes(scopes)
                .currentRefreshTokenHash(currentRefreshTokenHash)
                .issuedAt(issuedAt)
                .maxExpiresAt(maxExpiresAt)
                .revoked(true)
                .revokedAt(revokedAt != null ? revokedAt : Instant.now())
                .build();
    }

    @Override
    public String toString() {
        return "OAuth2TokenFamily{familyId='" + familyId + "', clientId='" + clientId
                + "', subjectId='" + subjectId + "', revoked=" + revoked
                + ", maxExpiresAt=" + maxExpiresAt + '}';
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
     * {@link OAuth2TokenFamily} 流式构建器
     */
    public static final class Builder {
        private String familyId;
        private String clientId;
        private String subjectId;
        private String tenantId;
        private Set<String> scopes = new LinkedHashSet<>();
        private String currentRefreshTokenHash;
        private Instant issuedAt;
        private Instant maxExpiresAt;
        private boolean revoked;
        private Instant revokedAt;

        private Builder() {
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

        public Builder currentRefreshTokenHash(String currentRefreshTokenHash) {
            this.currentRefreshTokenHash = currentRefreshTokenHash;
            return this;
        }

        public Builder issuedAt(Instant issuedAt) {
            this.issuedAt = issuedAt;
            return this;
        }

        public Builder maxExpiresAt(Instant maxExpiresAt) {
            this.maxExpiresAt = maxExpiresAt;
            return this;
        }

        public Builder revoked(boolean revoked) {
            this.revoked = revoked;
            return this;
        }

        public Builder revokedAt(Instant revokedAt) {
            this.revokedAt = revokedAt;
            return this;
        }

        public OAuth2TokenFamily build() {
            return new OAuth2TokenFamily(this);
        }
    }
}
