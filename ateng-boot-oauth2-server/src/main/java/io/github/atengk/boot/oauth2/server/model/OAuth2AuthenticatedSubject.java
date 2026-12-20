package io.github.atengk.boot.oauth2.server.model;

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
 * 已认证资源拥有者主体上下文模型
 * 用于表示当前登录用户标识、多租户归属与最近一次主动认证时间（支撑 OIDC {@code auth_time} 与 {@code max_age} 判定）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2AuthenticatedSubject implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 资源拥有者全局唯一主体标识 sub
     */
    private final String subjectId;

    /**
     * 可选多租户标识
     */
    private final String tenantId;

    /**
     * 本次会话最近一次主动交互认证时间戳（支持 max_age 超期重登录判断与 auth_time 写入）
     */
    private final Instant authenticatedAt;

    /**
     * 可选认证方法标识列表 amr（如 pwd、mfa、sms）
     */
    private final Set<String> authenticationMethods;

    /**
     * 可选扩展属性字典
     */
    private final Map<String, Object> attributes;

    private OAuth2AuthenticatedSubject(Builder builder) {
        if (builder.subjectId == null || builder.subjectId.isBlank()) {
            throw new IllegalArgumentException("OAuth2AuthenticatedSubject subjectId 不能为空");
        }
        this.subjectId = builder.subjectId.trim();
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.authenticatedAt = builder.authenticatedAt;
        this.authenticationMethods = copyTrimmedSet(builder.authenticationMethods);
        this.attributes = builder.attributes == null || builder.attributes.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(builder.attributes));
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String toString() {
        return "OAuth2AuthenticatedSubject{subjectId='" + subjectId
                + "', tenantId='" + tenantId
                + "', authenticatedAt=" + authenticatedAt + '}';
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
     * {@link OAuth2AuthenticatedSubject} 流式构建器
     */
    public static final class Builder {
        private String subjectId;
        private String tenantId;
        private Instant authenticatedAt;
        private Set<String> authenticationMethods = new LinkedHashSet<>();
        private Map<String, Object> attributes = new LinkedHashMap<>();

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

        public Builder authenticatedAt(Instant authenticatedAt) {
            this.authenticatedAt = authenticatedAt;
            return this;
        }

        public Builder authenticationMethods(Collection<String> authenticationMethods) {
            this.authenticationMethods = authenticationMethods != null
                    ? new LinkedHashSet<>(authenticationMethods) : new LinkedHashSet<>();
            return this;
        }

        public Builder attributes(Map<String, Object> attributes) {
            this.attributes = attributes != null ? new LinkedHashMap<>(attributes) : new LinkedHashMap<>();
            return this;
        }

        public OAuth2AuthenticatedSubject build() {
            return new OAuth2AuthenticatedSubject(this);
        }
    }
}
