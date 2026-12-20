package io.github.atengk.boot.social.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 纯化后的标准化第三方社交平台用户画像领域模型
 * <p>
 * 通过身份四元组（{@code provider}、{@code appKey}、{@code tenantScopeId}、{@code providerUserId}）
 * 叠加微信/钉钉/飞书跨端 {@code unionId} 与 {@code openId}，防卫多企业与多 OIDC 发行方主键撞车；
 * 并通过三态 {@code emailVerified}/{@code phoneVerified} 阻止未验证邮箱自动合并导致账号接管风险。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialUser implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 社交平台类型标识（如 GITHUB、GITEE、WECOM、DINGTALK、FEISHU、WECHAT_OPEN、OIDC）
     */
    private String provider;

    /**
     * 发起授权认证的应用唯一标识（如 github_app、oidc_keycloak）
     */
    private String appKey;

    /**
     * 平台侧租户或发行方作用域标识（如企微 corpid、钉钉 corpId、飞书 tenant_key、OIDC iss；无租户域平台为 null）
     */
    private String tenantScopeId;

    /**
     * 平台侧不可变主用户标识（如 GitHub/Gitee 数字 id、OIDC sub、企微 userid/open_userid、微信 openid）
     */
    private String providerUserId;

    /**
     * 第三方开发者平台级用户唯一标识（如微信 unionid、钉钉 unionId、飞书 union_id）
     */
    private String unionId;

    /**
     * 第三方应用级用户唯一标识（如微信 openid、钉钉 openId、飞书 open_id）
     */
    private String openId;

    /**
     * 第三方平台用户昵称
     */
    private String nickname;

    /**
     * 第三方平台登录名 / 账号
     */
    private String username;

    /**
     * 用户头像地址
     */
    private String avatar;

    /**
     * 用户邮箱
     */
    private String email;

    /**
     * 邮箱可信验证标记（true=明确已验证，false=明确未验证，null=平台未提供验证状态）
     */
    private Boolean emailVerified;

    /**
     * 用户手机号
     */
    private String phone;

    /**
     * 手机号可信验证标记（true=明确已验证，false=明确未验证，null=平台未提供验证状态）
     */
    private Boolean phoneVerified;

    /**
     * 是否为第三方平台快照虚拟账号（如微信未关注快照页虚拟账号）
     */
    private boolean snapshotUser;

    /**
     * 强类型第三方授权令牌模型
     */
    private SocialToken token;

    /**
     * 第三方平台返回的原始完整响应属性字典（不可变视图）
     */
    @Builder.Default
    private Map<String, Object> rawAttributes = new LinkedHashMap<>();

    /**
     * 获取带租户或发行方作用域前缀的防撞车用户标识
     * <p>
     * 当 {@code tenantScopeId} 非空时返回 {@code tenantScopeId + "#" + providerUserId}，
     * 否则返回 {@code providerUserId}，有效避免不同企业微信或不同 OIDC {@code iss} 之间同号撞车。
     * </p>
     *
     * @return 作用域限定后的唯一用户标识；若 {@code providerUserId} 为空则回退 {@code openId}
     */
    public String getScopedUserId() {
        String baseId = (providerUserId != null && !providerUserId.isBlank()) ? providerUserId : openId;
        if (baseId == null || baseId.isBlank()) {
            return null;
        }
        if (tenantScopeId != null && !tenantScopeId.isBlank()) {
            return tenantScopeId + "#" + baseId;
        }
        return baseId;
    }

    /**
     * 获取不可变的平台原始用户属性字典
     *
     * @return 原始用户属性字典
     */
    public Map<String, Object> getRawAttributes() {
        if (rawAttributes == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(rawAttributes);
    }
}
