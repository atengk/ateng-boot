package io.github.atengk.boot.social.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 社交登录编排流程统一认证结果领域模型
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialAuthResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 认证流转结果状态（LOGGED_IN / AUTHENTICATED / REQUIRE_BIND）
     */
    private SocialAuthState state;

    /**
     * 绑定的本地用户唯一标识（LOGGED_IN 或 AUTHENTICATED 状态下非空）
     */
    private String userId;

    /**
     * 签发的登录会话凭据（仅 LOGGED_IN 状态下非空；AUTHENTICATED 与 REQUIRE_BIND 下为 null）
     */
    private Object tokenInfo;

    /**
     * 两阶段安全绑定票据（REQUIRE_BIND 状态下非空）
     */
    private String bindTicket;

    /**
     * 第三方标准化用户画像
     */
    private SocialUser socialUser;

    /**
     * 还原的深链与多租户业务上下文
     */
    private StateContext stateContext;

    /**
     * 构建已匹配本地用户并签发登录会话的结果
     *
     * @param userId       本地用户唯一标识
     * @param tokenInfo    会话凭据对象
     * @param socialUser   第三方用户画像
     * @param stateContext 深链与业务上下文
     * @return 认证结果对象
     */
    public static SocialAuthResult loggedIn(String userId, Object tokenInfo, SocialUser socialUser, StateContext stateContext) {
        return SocialAuthResult.builder()
                .state(SocialAuthState.LOGGED_IN)
                .userId(userId)
                .tokenInfo(tokenInfo)
                .socialUser(socialUser)
                .stateContext(stateContext)
                .build();
    }

    /**
     * 构建已匹配本地用户但未自动签发会话（非直签模式）的结果
     *
     * @param userId       本地用户唯一标识
     * @param socialUser   第三方用户画像
     * @param stateContext 深链与业务上下文
     * @return 认证结果对象
     */
    public static SocialAuthResult authenticated(String userId, SocialUser socialUser, StateContext stateContext) {
        return SocialAuthResult.builder()
                .state(SocialAuthState.AUTHENTICATED)
                .userId(userId)
                .socialUser(socialUser)
                .stateContext(stateContext)
                .build();
    }

    /**
     * 构建待两阶段绑定的认证结果
     *
     * @param bindTicket   两阶段绑定票据
     * @param socialUser   第三方用户画像
     * @param stateContext 深链与业务上下文
     * @return 认证结果对象
     */
    public static SocialAuthResult requireBind(String bindTicket, SocialUser socialUser, StateContext stateContext) {
        return SocialAuthResult.builder()
                .state(SocialAuthState.REQUIRE_BIND)
                .bindTicket(bindTicket)
                .socialUser(socialUser)
                .stateContext(stateContext)
                .build();
    }

    /**
     * 是否已成功签发系统会话
     *
     * @return true 表示处于 LOGGED_IN 状态
     */
    public boolean isLoggedIn() {
        return SocialAuthState.LOGGED_IN.equals(this.state);
    }

    /**
     * 是否已完成本地用户身份匹配（含 LOGGED_IN 与 AUTHENTICATED 两种已匹配状态）
     *
     * @return true 表示已匹配到本地用户
     */
    public boolean isAuthenticated() {
        return SocialAuthState.LOGGED_IN.equals(this.state)
                || SocialAuthState.AUTHENTICATED.equals(this.state);
    }

    /**
     * 本次认证流程是否实际签发了会话凭据
     *
     * @return true 表示已签发会话凭据
     */
    public boolean isSessionIssued() {
        return isLoggedIn() && this.tokenInfo != null;
    }

    /**
     * 是否需要进行两阶段身份绑定或注册
     *
     * @return true 表示需要绑定
     */
    public boolean isRequireBind() {
        return SocialAuthState.REQUIRE_BIND.equals(this.state);
    }
}
