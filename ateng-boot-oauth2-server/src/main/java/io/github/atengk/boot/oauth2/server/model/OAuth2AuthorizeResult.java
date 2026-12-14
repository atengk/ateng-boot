package io.github.atengk.boot.oauth2.server.model;

import lombok.Getter;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 授权请求编排结果载体
 * 承载授权端点决策结果：跳转登录页、跳转 SPA 同意页、直接签发授权码或用户拒绝授权回跳
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2AuthorizeResult {

    /**
     * 授权决策状态枚举
     */
    public enum Status {
        /**
         * 未登录或需要强制重认证，重定向至登录页并附带 auth_req_id
         */
        LOGIN_REQUIRED,
        /**
         * 需要资源拥有者确认授权范围，重定向至 SPA 同意页并附带 auth_req_id
         */
        CONSENT_REQUIRED,
        /**
         * 已获批准，成功签发授权码并回跳至客户端 redirect_uri
         */
        AUTHORIZATION_CODE_ISSUED,
        /**
         * 资源拥有者拒绝授权，回跳至客户端 redirect_uri 并携带 access_denied
         */
        AUTHORIZATION_DENIED
    }

    private final Status status;
    private final String redirectUri;
    private final String authReqId;
    private final String code;
    private final String clientId;
    private final String state;
    private final Set<String> requestedScopes;
    private final Set<String> approvedScopes;

    private OAuth2AuthorizeResult(Builder builder) {
        if (builder.status == null) {
            throw new IllegalArgumentException("OAuth2AuthorizeResult status 不能为 null");
        }
        this.status = builder.status;
        this.redirectUri = builder.redirectUri;
        this.authReqId = builder.authReqId;
        this.code = builder.code;
        this.clientId = builder.clientId;
        this.state = builder.state;
        this.requestedScopes = copyScopes(builder.requestedScopes);
        this.approvedScopes = copyScopes(builder.approvedScopes);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String toString() {
        return "OAuth2AuthorizeResult{status=" + status + ", clientId='" + clientId
                + "', hasAuthReqId=" + (authReqId != null)
                + ", hasCode=" + (code != null) + '}';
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
     * {@link OAuth2AuthorizeResult} 流式构建器
     */
    public static final class Builder {
        private Status status;
        private String redirectUri;
        private String authReqId;
        private String code;
        private String clientId;
        private String state;
        private Set<String> requestedScopes = new LinkedHashSet<>();
        private Set<String> approvedScopes = new LinkedHashSet<>();

        private Builder() {
        }

        public Builder status(Status status) {
            this.status = status;
            return this;
        }

        public Builder redirectUri(String redirectUri) {
            this.redirectUri = redirectUri;
            return this;
        }

        public Builder authReqId(String authReqId) {
            this.authReqId = authReqId;
            return this;
        }

        public Builder code(String code) {
            this.code = code;
            return this;
        }

        public Builder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public Builder state(String state) {
            this.state = state;
            return this;
        }

        public Builder requestedScopes(Collection<String> requestedScopes) {
            this.requestedScopes = requestedScopes != null
                    ? new LinkedHashSet<>(requestedScopes) : new LinkedHashSet<>();
            return this;
        }

        public Builder approvedScopes(Collection<String> approvedScopes) {
            this.approvedScopes = approvedScopes != null
                    ? new LinkedHashSet<>(approvedScopes) : new LinkedHashSet<>();
            return this;
        }

        public OAuth2AuthorizeResult build() {
            return new OAuth2AuthorizeResult(this);
        }
    }
}
