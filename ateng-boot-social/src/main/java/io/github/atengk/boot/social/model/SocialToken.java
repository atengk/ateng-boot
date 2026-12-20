package io.github.atengk.boot.social.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 标准化第三方社交平台授权令牌强类型领域模型
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialToken implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 访问令牌 (Access Token)
     */
    private String accessToken;

    /**
     * 刷新令牌 (Refresh Token)
     */
    private String refreshToken;

    /**
     * 访问令牌有效时长（单位：秒）
     */
    private long expireIn;

    /**
     * 访问令牌类型（如 Bearer）
     */
    private String tokenType;

    /**
     * 授权作用域
     */
    private String scope;

    /**
     * OIDC 身份令牌（ID Token）
     */
    private String idToken;

    /**
     * 第三方应用级用户唯一标识（如微信 openid）
     */
    private String openId;

    /**
     * 第三方开发者平台级用户唯一标识（如微信/钉钉/飞书 unionId）
     */
    private String unionId;

    /**
     * 平台侧租户或发行方作用域标识（如企微 corpid、飞书 tenant_key、OIDC iss）
     */
    private String tenantScopeId;

    /**
     * 平台原始令牌响应属性字典（不可变视图）
     */
    @Builder.Default
    private Map<String, Object> rawAttributes = new LinkedHashMap<>();

    /**
     * 获取不可变的平台原始令牌属性字典
     *
     * @return 原始令牌属性字典
     */
    public Map<String, Object> getRawAttributes() {
        if (rawAttributes == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(rawAttributes);
    }

    /**
     * 获取访问令牌有效时长 Duration 抽象
     *
     * @return 访问令牌有效时长 Duration
     */
    public Duration getExpireDuration() {
        return Duration.ofSeconds(Math.max(0L, this.expireIn));
    }
}
