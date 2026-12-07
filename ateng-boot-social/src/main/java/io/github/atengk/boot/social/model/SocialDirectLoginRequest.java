package io.github.atengk.boot.social.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 社交凭证直传登录请求对象
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialDirectLoginRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 授权凭证 code（小程序 js_code 或 App 授权码）
     */
    private String code;

    /**
     * 平台专用扩展授权码 authCode（可选）
     */
    private String authCode;

    /**
     * 扩展回调参数字典（可选）
     */
    @Builder.Default
    private Map<String, String> extraParams = new LinkedHashMap<>();

    /**
     * 客户端设备类型（如 PC、MOBILE、MINI_PROGRAM）
     */
    private String deviceType;

    /**
     * Sa-Token 多账号体系登录类型标识
     */
    private String loginType;

    /**
     * JSR-303 组合凭证非空校验：code 与 authCode 至少提供一项
     *
     * @return true 表示至少携带一项有效授权凭据
     */
    @JsonIgnore
    @AssertTrue(message = "授权凭证 (code / authCode) 不能为空")
    public boolean isCredentialPresent() {
        return SocialDirectCallbackSupport.isCredentialPresent(code, authCode);
    }

    /**
     * 是否携带了除普通 code 外的平台扩展回调字段
     *
     * @return true 表示包含扩展回调字段
     */
    @JsonIgnore
    public boolean hasExtendedCallbackFields() {
        return SocialDirectCallbackSupport.hasExtendedCallbackFields(authCode, extraParams);
    }

    /**
     * 转换为自有标准化 {@link SocialCallback} 回调模型
     *
     * @return SocialCallback 实例
     */
    public SocialCallback toSocialCallback() {
        return SocialDirectCallbackSupport.toSocialCallback(code, null, authCode, extraParams);
    }
}
