package io.github.atengk.boot.social.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 第三方 OAuth2 / OIDC 授权回调自有强类型载体
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialCallback implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 标准 OAuth2 授权码 code
     */
    private String code;

    /**
     * 防伪状态码 state
     */
    private String state;

    /**
     * 部分平台兼容授权码 auth_code（可选）
     */
    private String authCode;

    /**
     * 第三方回调错误编码（如 access_denied）
     */
    private String error;

    /**
     * 第三方回调错误详情描述
     */
    private String errorDescription;

    /**
     * 扩展回调参数字典
     */
    @Builder.Default
    private Map<String, String> extraParams = new LinkedHashMap<>();

    /**
     * 解析实际生效的授权码（优先 code，回退 authCode）
     *
     * @return 授权码字符串；若均为空则返回 null
     */
    public String resolveEffectiveCode() {
        if (code != null && !code.isBlank()) {
            return code.trim();
        }
        if (authCode != null && !authCode.isBlank()) {
            return authCode.trim();
        }
        return null;
    }

    /**
     * 获取不可变扩展回调参数字典
     *
     * @return 扩展回调参数字典
     */
    public Map<String, String> getExtraParams() {
        if (extraParams == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(extraParams);
    }
}
