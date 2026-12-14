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
 * 短生命周期一次性待决授权请求快照
 * <p>
 * 用于桥接前后端分离架构下的外部登录页与 SPA 同意页，以随机高熵 {@code auth_req_id} 摘要作为主键存储，
 * 并记录发起请求时的绑定主体与重认证约束，防止跨账号篡改同意或跳过 {@code prompt=login} 重放。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2AuthorizationRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * auth_req_id 原文的 SHA-256 小写十六进制摘要
     */
    private final String requestHash;

    /**
     * 客户端标识
     */
    private final String clientId;

    /**
     * 已校验通过的精确回调地址
     */
    private final String redirectUri;

    /**
     * 授权响应类型（首期固定 code）
     */
    private final String responseType;

    /**
     * 已校验通过客户端白名单的请求 Scope 集合
     */
    private final Set<String> requestedScopes;

    /**
     * 客户端防 CSRF 状态参数
     */
    private final String state;

    /**
     * OIDC 防重放随机串 nonce
     */
    private final String nonce;

    /**
     * PKCE 挑战码（Base64URL SHA-256 摘要）
     */
    private final String codeChallenge;

    /**
     * PKCE 挑战方法（合法值仅限 S256）
     */
    private final String codeChallengeMethod;

    /**
     * 解析后的 OIDC prompt 指令集
     */
    private final Set<String> prompts;

    /**
     * 可选 OIDC max_age 最大认证静默时长（秒）
     */
    private final Long maxAge;

    /**
     * 已绑定主体标识（进入同意页时非空；等待登录态时为 null）
     */
    private final String subjectId;

    /**
     * 触发强制重登录前的原主体标识（用于校验 prompt=login 确已发生重认证）
     */
    private final String previousSubjectId;

    /**
     * 触发强制重登录前的原认证时间
     */
    private final Instant previousAuthenticatedAt;

    /**
     * 是否要求恢复授权前必须完成一次新鲜交互认证
     */
    private final boolean freshAuthRequired;

    /**
     * 可选多租户标识
     */
    private final String tenantId;

    /**
     * 请求创建时间戳
     */
    private final Instant createdAt;

    /**
     * 请求过期时间戳
     */
    private final Instant expiresAt;

    private OAuth2AuthorizationRequest(Builder builder) {
        if (builder.requestHash == null || builder.requestHash.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationRequest requestHash 不能为空");
        }
        if (builder.clientId == null || builder.clientId.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationRequest clientId 不能为空");
        }
        if (builder.redirectUri == null || builder.redirectUri.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthorizationRequest redirectUri 不能为空");
        }
        if (builder.createdAt == null || builder.expiresAt == null) {
            throw new IllegalArgumentException("OAuth2AuthorizationRequest createdAt 与 expiresAt 不能为 null");
        }
        this.requestHash = builder.requestHash.trim();
        this.clientId = builder.clientId.trim();
        this.redirectUri = builder.redirectUri.trim();
        this.responseType = (builder.responseType != null && !builder.responseType.isBlank())
                ? builder.responseType.trim() : "code";
        this.requestedScopes = copyTrimmedSet(builder.requestedScopes);
        this.state = (builder.state != null && !builder.state.isEmpty()) ? builder.state : null;
        this.nonce = (builder.nonce != null && !builder.nonce.isEmpty()) ? builder.nonce : null;
        this.codeChallenge = (builder.codeChallenge != null && !builder.codeChallenge.isBlank())
                ? builder.codeChallenge.trim() : null;
        this.codeChallengeMethod = (builder.codeChallengeMethod != null && !builder.codeChallengeMethod.isBlank())
                ? builder.codeChallengeMethod.trim() : null;
        this.prompts = copyTrimmedSet(builder.prompts);
        this.maxAge = builder.maxAge;
        this.subjectId = (builder.subjectId != null && !builder.subjectId.isBlank())
                ? builder.subjectId.trim() : null;
        this.previousSubjectId = (builder.previousSubjectId != null && !builder.previousSubjectId.isBlank())
                ? builder.previousSubjectId.trim() : null;
        this.previousAuthenticatedAt = builder.previousAuthenticatedAt;
        this.freshAuthRequired = builder.freshAuthRequired;
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.createdAt = builder.createdAt;
        this.expiresAt = builder.expiresAt;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 判断当前待决授权请求在给定时刻是否已过期
     *
     * @param now 当前时刻
     * @return true 表示已过期
     */
    public boolean isExpired(Instant now) {
        return now == null || !now.isBefore(expiresAt);
    }

    @Override
    public String toString() {
        String prefix = requestHash.length() > 8 ? requestHash.substring(0, 8) + "***" : "***";
        return "OAuth2AuthorizationRequest{requestHashPrefix='" + prefix + "', clientId='" + clientId
                + "', subjectId='" + subjectId + "', expiresAt=" + expiresAt + '}';
    }

    private static Set<String> copyTrimmedSet(Collection<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> copy = new LinkedHashSet<>();
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                copy.add(item.trim());
            }
        }
        return copy.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(copy);
    }

    /**
     * {@link OAuth2AuthorizationRequest} 流式构建器
     */
    public static final class Builder {
        private String requestHash;
        private String clientId;
        private String redirectUri;
        private String responseType = "code";
        private Set<String> requestedScopes = new LinkedHashSet<>();
        private String state;
        private String nonce;
        private String codeChallenge;
        private String codeChallengeMethod;
        private Set<String> prompts = new LinkedHashSet<>();
        private Long maxAge;
        private String subjectId;
        private String previousSubjectId;
        private Instant previousAuthenticatedAt;
        private boolean freshAuthRequired;
        private String tenantId;
        private Instant createdAt;
        private Instant expiresAt;

        private Builder() {
        }

        public Builder requestHash(String requestHash) {
            this.requestHash = requestHash;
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

        public Builder responseType(String responseType) {
            this.responseType = responseType;
            return this;
        }

        public Builder requestedScopes(Collection<String> requestedScopes) {
            this.requestedScopes = requestedScopes != null
                    ? new LinkedHashSet<>(requestedScopes) : new LinkedHashSet<>();
            return this;
        }

        public Builder state(String state) {
            this.state = state;
            return this;
        }

        public Builder nonce(String nonce) {
            this.nonce = nonce;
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

        public Builder prompts(Collection<String> prompts) {
            this.prompts = prompts != null ? new LinkedHashSet<>(prompts) : new LinkedHashSet<>();
            return this;
        }

        public Builder maxAge(Long maxAge) {
            this.maxAge = maxAge;
            return this;
        }

        public Builder subjectId(String subjectId) {
            this.subjectId = subjectId;
            return this;
        }

        public Builder previousSubjectId(String previousSubjectId) {
            this.previousSubjectId = previousSubjectId;
            return this;
        }

        public Builder previousAuthenticatedAt(Instant previousAuthenticatedAt) {
            this.previousAuthenticatedAt = previousAuthenticatedAt;
            return this;
        }

        public Builder freshAuthRequired(boolean freshAuthRequired) {
            this.freshAuthRequired = freshAuthRequired;
            return this;
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder createdAt(Instant createdAt) {
            this.createdAt = createdAt;
            return this;
        }

        public Builder expiresAt(Instant expiresAt) {
            this.expiresAt = expiresAt;
            return this;
        }

        public OAuth2AuthorizationRequest build() {
            return new OAuth2AuthorizationRequest(this);
        }
    }
}
