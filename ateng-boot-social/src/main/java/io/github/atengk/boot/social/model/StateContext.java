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
 * OAuth2 / OIDC 防伪 State 服务端防篡改上下文载荷
 * <p>
 * 单条状态记录同时内聚归属 {@code appKey}、多租户标识、前端安全回跳地址、
 * OAuth 2.1 PKCE {@code codeVerifier}、OIDC {@code nonce} 及自定义扩展参数，
 * 并在回调换码前执行一次性原子消费与归属核验。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StateContext implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 发起授权的社交应用唯一标识（换码前用于防御跨应用 State 串用）
     */
    private String appKey;

    /**
     * 多租户上下文租户 ID
     */
    private String tenantId;

    /**
     * 业务登录授权完成后的前端重定向 Deep-Link 地址
     */
    private String redirectUrl;

    /**
     * OAuth 2.1 PKCE 原始校验码（随 State 单次原子消费销毁）
     */
    private String codeVerifier;

    /**
     * OIDC 防重放 nonce（随 State 单次原子消费销毁并在校验 id_token 时比对）
     */
    private String nonce;

    /**
     * 业务自定义扩展上下文参数字典
     */
    @Builder.Default
    private Map<String, Object> extraParams = new LinkedHashMap<>();

    /**
     * 上下文创建时间戳（毫秒）
     */
    @Builder.Default
    private long createdAt = System.currentTimeMillis();

    /**
     * 获取不可变的业务扩展参数字典
     *
     * @return 业务扩展参数
     */
    public Map<String, Object> getExtraParams() {
        if (extraParams == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(extraParams);
    }
}
