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
 * 一次性 OAuth 2.0 授权码领域存储记录
 * 仅以 SHA-256 摘要作为存储键，绑定 {@code clientId}、{@code redirectUri}、PKCE {@code S256} 挑战及预分配 {@code familyId}，
 * 以便原子消费与二次重放自毁
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2AuthorizationCode implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 授权码原文的 SHA-256 小写十六进制摘要
     */
    private final String codeHash;

    /**
     * 预分配的令牌家族标识（用于一次重放后追溯吊销整族 AT/RT）
     */
    private final String familyId;

    /**
     * 客户端标识
     */
    private final String clientId;

    /**
     * 授权请求绑定的精确回调地址
     */
    private final String redirectUri;

    /**
     * 资源拥有者主体标识
     */
    private final String subjectId;

    /**
     * 可选多租户标识
     */
    private final String tenantId;

    /**
     * 最终批准授予的 Scope 集合
     */
    private final Set<String> scopes;

    /**
     * 可选 PKCE code_challenge
     */
    private final String codeChallenge;

    /**
     * 可选 PKCE code_challenge_method（合法值仅限 S256）
     */
    private final String codeChallengeMethod;

    /**
     * 可选 OIDC 防重放 nonce
     */
    private final String nonce;

    /**
     * 资源拥有者最近认证时间戳（用于 id_token auth_time 声明）
     */
    private final Instant authTime;

    /**
     * 授权码签发时间戳
     */
    private final Instant issuedAt;

    /**
     * 授权码过期时间戳
     */
    private final Instant expiresAt;

    private OAuth2AuthorizationCode(Builder builder) {
        if (builder.codeHash == null || builder.codeHash.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationCode codeHash 不能为空");
        }
        if (builder.familyId == null || builder.familyId.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationCode familyId 不能为空");
        }
        if (builder.clientId == null || builder.clientId.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationCode clientId 不能为空");
        }
        if (builder.redirectUri == null || builder.redirectUri.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationCode redirectUri 不能为空");
        }
        if (builder.subjectId == null || builder.subjectId.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationCode subjectId 不能为空");
        }
        if (builder.issuedAt == null || builder.expiresAt == null) {
            throw new IllegalArgumentException("OAuth2AuthorizationCode issuedAt 与 expiresAt 不能为 null");
        }
        this.codeHash = builder.codeHash.trim();
        this.familyId = builder.familyId.trim();
        this.clientId = builder.clientId.trim();
        this.redirectUri = builder.redirectUri.trim();
        this.subjectId = builder.subjectId.trim();
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.scopes = copyScopes(builder.scopes);
        this.codeChallenge = (builder.codeChallenge != null && !builder.codeChallenge.isBlank())
                ? builder.codeChallenge.trim() : null;
        this.codeChallengeMethod = (builder.codeChallengeMethod != null && !builder.codeChallengeMethod.isBlank())
                ? builder.codeChallengeMethod.trim() : null;
        this.nonce = (builder.nonce != null && !builder.nonce.isEmpty()) ? builder.nonce : null;
        this.authTime = builder.authTime;
        this.issuedAt = builder.issuedAt;
        this.expiresAt = builder.expiresAt;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 判断当前授权码在给定时刻是否已过期
     *
     * @param now 当前时刻
     * @return true 表示已过期
     */
    public boolean isExpired(Instant now) {
        return now == null || !now.isBefore(expiresAt);
    }

    @Override
    public String toString() {
        String prefix = codeHash.length() > 8 ? codeHash.substring(0, 8) + "***" : "***";
        return "OAuth2AuthorizationCode{codeHashPrefix='" + prefix + "', familyId='" + familyId
                + "', clientId='" + clientId + "', subjectId='" + subjectId
                + "', expiresAt=" + expiresAt + '}';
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
     * {@link OAuth2AuthorizationCode} 流式构建器
     */
    public static final class Builder {
        private String codeHash;
        private String familyId;
        private String clientId;
        private String redirectUri;
        private String subjectId;
        private String tenantId;
        private Set<String> scopes = new LinkedHashSet<>();
        private String codeChallenge;
        private String codeChallengeMethod;
        private String nonce;
        private Instant authTime;
        private Instant issuedAt;
        private Instant expiresAt;

        private Builder() {
        }

        public Builder codeHash(String codeHash) {
            this.codeHash = codeHash;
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

        public Builder redirectUri(String redirectUri) {
            this.redirectUri = redirectUri;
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

        public Builder codeChallenge(String codeChallenge) {
            this.codeChallenge = codeChallenge;
            return this;
        }

        public Builder codeChallengeMethod(String codeChallengeMethod) {
            this.codeChallengeMethod = codeChallengeMethod;
            return this;
        }

        public Builder nonce(String nonce) {
            this.nonce = nonce;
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

        public OAuth2AuthorizationCode build() {
            return new OAuth2AuthorizationCode(this);
        }
    }
}
