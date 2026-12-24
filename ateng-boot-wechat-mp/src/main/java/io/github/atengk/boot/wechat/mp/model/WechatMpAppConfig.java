package io.github.atengk.boot.wechat.mp.model;

import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * 微信小程序应用不可变配置模型
 * 校验 {@code appKey}、{@code appId} 与 {@code appSecret} 非空，且禁止 {@code appKey}/{@code appId} 包含空白、
 * 控制字符或冒号 {@code ':'}（不硬编码 {@code wx} 前缀以便兼容离线测试标识）；{@code toString()} 强制掩码 {@code appSecret}
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
@EqualsAndHashCode
public final class WechatMpAppConfig {

    private final String appKey;
    private final String appId;
    private final String appSecret;
    private final boolean enabled;

    public WechatMpAppConfig(String appKey, String appId, String appSecret, boolean enabled) {
        this.appKey = validateIdentifier("appKey", appKey);
        this.appId = validateIdentifier("appId", appId);
        if (appSecret == null || appSecret.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序应用 [" + this.appKey + "] 的 appSecret 不能为空");
        }
        this.appSecret = appSecret;
        this.enabled = enabled;
    }

    public static WechatMpAppConfig of(String appKey, String appId, String appSecret) {
        return new WechatMpAppConfig(appKey, appId, appSecret, true);
    }

    public static WechatMpAppConfig of(String appKey, String appId, String appSecret, boolean enabled) {
        return new WechatMpAppConfig(appKey, appId, appSecret, enabled);
    }

    private static String validateIdentifier(String fieldName, String value) {
        if (value == null || value.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                    "微信小程序配置字段 [" + fieldName + "] 不能为空");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == ':') {
                throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                        "微信小程序配置字段 [" + fieldName + "] 禁止包含空白、控制字符或冒号 ':'");
            }
        }
        return value;
    }

    @Override
    public String toString() {
        return "WechatMpAppConfig{"
                + "appKey='" + appKey + '\''
                + ", appId='" + appId + '\''
                + ", appSecret='***'"
                + ", enabled=" + enabled
                + '}';
    }
}
