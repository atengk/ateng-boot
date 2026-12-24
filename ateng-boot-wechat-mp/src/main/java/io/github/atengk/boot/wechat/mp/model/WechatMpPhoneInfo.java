package io.github.atengk.boot.wechat.mp.model;

import io.github.atengk.boot.core.util.DesensitizeUtil;
import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * 微信小程序新版 {@code getPhoneNumber} 手机号换取出参模型
 * 遵循内存真明文不变量：内存属性保持原始手机号，{@code toString()} 强制调用 {@link DesensitizeUtil#mobilePhone(String)} 脱敏
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
@EqualsAndHashCode
public final class WechatMpPhoneInfo {

    /**
     * 用户绑定的手机号（国外手机号会包含区号）
     */
    private final String phoneNumber;

    /**
     * 没有区号的纯净手机号
     */
    private final String purePhoneNumber;

    /**
     * 区号
     */
    private final String countryCode;

    /**
     * 数据水印中的来源小程序 AppId
     */
    private final String watermarkAppId;

    /**
     * 数据水印时间戳（秒）
     */
    private final Long watermarkTimestamp;

    public WechatMpPhoneInfo(String phoneNumber,
                             String purePhoneNumber,
                             String countryCode,
                             String watermarkAppId,
                             Long watermarkTimestamp) {
        this.phoneNumber = phoneNumber;
        this.purePhoneNumber = purePhoneNumber;
        this.countryCode = countryCode;
        this.watermarkAppId = watermarkAppId;
        this.watermarkTimestamp = watermarkTimestamp;
    }

    @Override
    public String toString() {
        return "WechatMpPhoneInfo{"
                + "phoneNumber='" + DesensitizeUtil.mobilePhone(phoneNumber) + '\''
                + ", purePhoneNumber='" + DesensitizeUtil.mobilePhone(purePhoneNumber) + '\''
                + ", countryCode='" + countryCode + '\''
                + ", watermarkAppId='" + watermarkAppId + '\''
                + ", watermarkTimestamp=" + watermarkTimestamp
                + '}';
    }
}
