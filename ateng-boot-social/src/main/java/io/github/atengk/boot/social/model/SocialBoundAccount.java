package io.github.atengk.boot.social.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Instant;

/**
 * 已绑定第三方社交账号标准化视图模型
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialBoundAccount implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 社交应用唯一标识
     */
    private String appKey;

    /**
     * 社交平台类型标识（如 GITHUB、GITEE、WECOM、OIDC 等）
     */
    private String provider;

    /**
     * 平台侧租户或发行方作用域标识
     */
    private String tenantScopeId;

    /**
     * 平台侧不可变主用户标识
     */
    private String providerUserId;

    /**
     * 第三方应用级用户唯一标识
     */
    private String openId;

    /**
     * 第三方开发者平台级用户唯一标识
     */
    private String unionId;

    /**
     * 第三方平台用户名 / 账号
     */
    private String username;

    /**
     * 第三方平台用户昵称
     */
    private String nickname;

    /**
     * 用户头像地址
     */
    private String avatar;

    /**
     * 账号绑定时间戳
     */
    private Instant boundAt;
}
