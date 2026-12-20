package io.github.atengk.boot.social.model;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 社交登录编排结果三态状态枚举
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Getter
@AllArgsConstructor
public enum SocialAuthState implements IBaseEnum<String> {

    /**
     * 已匹配（或自动开户）本地用户，且已自动签发登录会话
     */
    LOGGED_IN("LOGGED_IN", "已认证并签发会话"),

    /**
     * 已匹配（或自动开户）本地用户，但因关闭自动直签未签发会话，交由宿主认证层统一签发
     */
    AUTHENTICATED("AUTHENTICATED", "已认证待宿主签发会话"),

    /**
     * 第三方认证通过但尚未关联本地用户，已签发两阶段绑定票据
     */
    REQUIRE_BIND("REQUIRE_BIND", "待两阶段绑定");

    private final String code;
    private final String label;

    public String getDescription() {
        return label;
    }
}
