package io.github.atengk.boot.social.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 个人中心已登录态直接绑定第三方社交账号请求契约
 *
 * @author Ateng
 * @since 2026-11-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialDirectBindRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 当前已登录的本地系统用户唯一标识
     */
    @NotBlank(message = "本地用户标识 userId 不能为空")
    private String userId;

    /**
     * 第三方平台返回的授权凭据 code
     */
    private String code;

    /**
     * 防伪状态码 State（可选，Web 重定向场景用于防伪校验与业务上下文恢复）
     */
    private String state;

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
        return SocialDirectCallbackSupport.toSocialCallback(code, state, authCode, extraParams);
    }
}
