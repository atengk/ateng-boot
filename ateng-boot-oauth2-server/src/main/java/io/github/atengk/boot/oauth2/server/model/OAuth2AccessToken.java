package io.github.atengk.boot.oauth2.server.model;

import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 不透明访问令牌领域存储记录
 * 持久层仅保存原始 256-bit 随机令牌的 SHA-256 摘要（{@code tokenHash}），绝不落盘可用 Bearer 原文
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2AccessToken implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 访问令牌原文的 SHA-256 小写十六进制摘要
     */
    private final String tokenHash;

    /**
     * 所属客户端标识
     */
    private final String clientId;

    /**
     * 资源拥有者主体标识（client_credentials 模式下为 null）
     */
    private final String subjectId;

    /**
     * 可选租户标识
     */
    private final String tenantId;

    /**
     * 签发该令牌所使用的授权类型
     */
    private final OAuth2GrantType grantType;

    /**
     * 已授权的 Scope 集合
     */
    private final Set<String> scopes;

    /**
     * 所属令牌家族标识（用于级联吊销，client_credentials 模式下可为 null）
     */
    private final String familyId;

    /**
     * 签发时间戳
     */
    private final Instant issuedAt;

    /**
     * 过期时间戳
     */
    private final Instant expiresAt;

    /**
     * 只读扩展属性字典
     */
    private final Map<String, Object> additionalAttributes;

    private OAuth2AccessToken(Builder builder) {
        if (builder.tokenHash == null || builder.tokenHash.isBlank()) {
            throw new IllegalArgumentException("OAuth2AccessToken tokenHash 不能为空");
        }
        if (builder.clientId == null || builder.clientId.isBlank()) {
            throw new IllegalArgumentException("OAuth2AccessToken clientId 不能为空");
        }
        if (builder.issuedAt == null || builder.expiresAt == null) {
            throw new IllegalArgumentException("OAuth2AccessToken issuedAt 与 expiresAt 不能为 null");
        }
        this.tokenHash = builder.tokenHash.trim();
        this.clientId = builder.clientId.trim();
        this.subjectId = (builder.subjectId != null && !builder.subjectId.isBlank())
                ? builder.subjectId.trim() : null;
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.grantType = builder.grantType;
        this.scopes = copyScopes(builder.scopes);
        this.familyId = (builder.familyId != null && !builder.familyId.isBlank())
                ? builder.familyId.trim() : null;
        this.issuedAt = builder.issuedAt;
        this.expiresAt = builder.expiresAt;
        this.additionalAttributes = builder.additionalAttributes == null || builder.additionalAttributes.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(builder.additionalAttributes));
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 判断当前访问令牌在给定时刻是否已过期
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
        return "OAuth2AccessToken{tokenHashPrefix='" + prefix + "', clientId='" + clientId
                + "', subjectId='" + subjectId + "', grantType=" + grantType + ", expiresAt=" + expiresAt + '}';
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
     * {@link OAuth2AccessToken} 流式构建器
     */
    public static final class Builder {
        private String tokenHash;
        private String clientId;
        private String subjectId;
        private String tenantId;
        private OAuth2GrantType grantType;
        private Set<String> scopes = new LinkedHashSet<>();
        private String familyId;
        private Instant issuedAt;
        private Instant expiresAt;
        private Map<String, Object> additionalAttributes = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder tokenHash(String tokenHash) {
            this.tokenHash = tokenHash;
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

        public Builder grantType(OAuth2GrantType grantType) {
            this.grantType = grantType;
            return this;
        }

        public Builder scopes(Collection<String> scopes) {
            this.scopes = scopes != null ? new LinkedHashSet<>(scopes) : new LinkedHashSet<>();
            return this;
        }

        public Builder familyId(String familyId) {
            this.familyId = familyId;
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

        public Builder additionalAttributes(Map<String, Object> additionalAttributes) {
            this.additionalAttributes = additionalAttributes != null
                    ? new LinkedHashMap<>(additionalAttributes) : new LinkedHashMap<>();
            return this;
        }

        public OAuth2AccessToken build() {
            return new OAuth2AccessToken(this);
        }
    }
}
