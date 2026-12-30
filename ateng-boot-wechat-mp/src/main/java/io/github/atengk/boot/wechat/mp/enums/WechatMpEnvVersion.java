package io.github.atengk.boot.wechat.mp.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 微信小程序码目标版本强类型枚举
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
@AllArgsConstructor
public enum WechatMpEnvVersion implements IBaseEnum<String> {

    /**
     * 正式版
     */
    RELEASE("release", "正式版"),

    /**
     * 体验版
     */
    TRIAL("trial", "体验版"),

    /**
     * 开发版
     */
    DEVELOP("develop", "开发版");

    @JsonValue
    private final String code;
    private final String label;
}
