package io.github.atengk.boot.wechat.mp.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 微信小程序订阅消息跳转小程序类型强类型枚举
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
@AllArgsConstructor
public enum WechatMpMiniprogramState implements IBaseEnum<String> {

    /**
     * 开发版
     */
    DEVELOPER("developer", "开发版"),

    /**
     * 体验版
     */
    TRIAL("trial", "体验版"),

    /**
     * 正式版
     */
    FORMAL("formal", "正式版");

    @JsonValue
    private final String code;
    private final String label;
}
