package io.github.atengk.boot.wechat.mp.model;

import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * 微信小程序 {@code jscode2session} 登录换码强类型出参模型
 * 遵循内存真明文不变量：内存中保留原始 {@code sessionKey}，{@code toString()} 强制掩码防止意外落入日志
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
@EqualsAndHashCode
public final class WechatMpSessionResult {

    /**
     * 用户在当前小程序下的唯一标识
     */
    private final String openId;

    /**
     * 用户在开放平台账号下的唯一标识（未绑定开放平台或未满足条件时为 null）
     */
    private final String unionId;

    /**
     * 会话密钥（内存中保持原始明文，toString 强制掩码为 ***）
     */
    private final String sessionKey;

    public WechatMpSessionResult(String openId, String unionId, String sessionKey) {
        this.openId = openId;
        this.unionId = (unionId != null && !unionId.isBlank()) ? unionId : null;
        this.sessionKey = sessionKey;
    }

    @Override
    public String toString() {
        return "WechatMpSessionResult{"
                + "openId='" + openId + '\''
                + ", unionId='" + unionId + '\''
                + ", sessionKey='" + ((sessionKey != null && !sessionKey.isEmpty()) ? "***" : sessionKey) + '\''
                + '}';
    }
}
