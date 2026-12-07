package io.github.atengk.boot.social.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 纯协议换码模式结果领域模型
 * <p>
 * 用于默认非直签模式下的统一授权换码出参，完整承载应用标识、标准化第三方用户画像
 * 与原子消费还原后的服务端 {@link StateContext}（含租户与回跳地址），供宿主认证中心自主决策登录签发。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialExchangeResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 社交应用唯一标识
     */
    private String appKey;

    /**
     * 标准化第三方用户画像
     */
    private SocialUser socialUser;

    /**
     * 原子消费并还原后的服务端上下文（直传换码场景可能为 null）
     */
    private StateContext stateContext;
}
